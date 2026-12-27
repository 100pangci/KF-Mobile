package app.kf.data

import app.kf.domain.Draft
import app.kf.domain.Extras
import app.kf.domain.Operation
import app.kf.domain.PostId
import kotlinx.serialization.json.Json
import kotlin.test.*

/** Inputs were written by the old serializers. No synthetic values for fields absent in those versions. */
class RoundSixCompatibilityTest {
    @Test fun roundSixHistoricalEditsAndRemainingReads() {
        for ((version, wire) in listOf(256 to old256, 261 to old261)) {
            val newer = version == 261
            assertEquals(newer, "awaitingBody" in wire)
            assertEquals(newer, "unpagedPost" in wire)
            assertFalse("recoveryWindow" in wire)
            val baseline = Json.decodeFromString<AccountData>(wire)
            val first = baseline.migrateDrafts().recoverInterrupted()
            assertEquals(RecoveryWindow(), first.recoveryWindow)
            assertEquals(baseline, first)
            repeat(3) {
                val current = Json.decodeFromString<AccountData>(Json.encodeToString(first)).migrateDrafts().recoverInterrupted()
                assertEquals(first, current)
                val rows = current.operations.associateBy { it.id }
                assertEquals(4, rows.size)
                val kept = rows.getValue("kept")
                assertNull(kept.editCheck)
                val text = assertNotNull(kept.creation)
                assertTrue(kept.canRead())
                assertEquals(2, kept.checks)
                assertEquals(1234000L, kept.nextAt)
                assertEquals(0, text.files)
                assertEquals(listOf(6L), text.originals)
                assertEquals(" ", text.title)
                assertEquals("保留山景 [attachment=6]", text.body)
                assertEquals(kept, current.duplicate(text, Extras()))
                assertNull(current.duplicate(text.copy(body = "另一次修改 [attachment=6]"), Extras()))
                val pending = rows.getValue("tail")
                assertEquals(2, pending.checks)
                assertEquals(1278000L, pending.nextAt)
                assertEquals(newer, pending.replyCheck?.unpagedPost)
                assertEquals(if (newer) PostId.Reply(41) else null, pending.replyCheck?.expected)
                assertTrue(pending.canRead())
                assertEquals(pending, current.duplicate(assertNotNull(pending.creation), Extras()))
                val added = rows.getValue("added")
                assertEquals(1, added.checks)
                assertEquals(1256000L, added.nextAt)
                assertTrue(added.editCheck?.receipt == true)
                assertEquals(newer, added.awaitingEdit)
                assertEquals(rows.getValue("prior"), current.operations.single { row -> row.ownsProof("2/33") })
            }
        }
    }

    @Test fun roundSixU6AndIndependent241KeepTheirOwnGuards() {
        val u6 = Json.decodeFromString<AccountData>(old223).migrateDrafts().recoverInterrupted()
        val other = Json.decodeFromString<AccountData>(other223)
        assertEquals("隔离草稿", other.drafts.single().title)
        assertTrue(other.operations.isEmpty())
        assertTrue(u6.drafts.none { it.title == other.drafts.single().title })
        val draft = u6.drafts.single { it.target.operation == Operation.Edit }
        assertEquals(listOf(31L, 32L), draft.originals)
        assertEquals(setOf(32L), draft.removed)
        assertEquals(2, draft.files)
        assertEquals(4102444800000L, u6.readLimits.until)
        assertEquals(10, u6.operations.size)
        val late = u6.operations.single { it.id == "last" }
        assertEquals(3, late.checks)
        assertEquals(ResultState.Unverifiable, late.state)
        assertTrue(late.archived && !late.checkingNow)
        assertEquals(2, u6.operations.single { it.id == "prior" }.checks)
        assertTrue(u6.operations.single { it.id == "old-edit" }.superseded)
        val independent = Json.decodeFromString<AccountData>(old241).migrateDrafts().recoverInterrupted()
        assertEquals(5, independent.operations.size)
        for ((id, category) in listOf("legacy" to "4", "named" to "3")) {
            val move = independent.attempts.single { it.id == id }
            assertTrue(move.archived && move.checks == 3 && !move.superseded)
            assertEquals(move, independent.duplicate(Draft(move.target, category = category), Extras(), "第三类"))
        }
        val pic = independent.operations.single { it.id == "pic" }
        assertEquals(ResultState.Partial, pic.state)
        assertFalse(pic.awaitingEdit)
        assertFalse(pic.superseded)
        assertNull(pic.editCheck)
        assertEquals(setOf(32L), pic.creation?.removed)
        assertTrue(pic.blocks(assertNotNull(pic.creation)))
        for (account in listOf(u6, independent)) {
            assertEquals(1, account.operations.count { it.ownsProof("1/44") })
            assertEquals(account, Json.decodeFromString<AccountData>(Json.encodeToString(account)).migrateDrafts().recoverInterrupted())
        }
    }
}
