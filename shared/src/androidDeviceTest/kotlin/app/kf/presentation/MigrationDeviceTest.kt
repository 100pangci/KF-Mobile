package app.kf.presentation

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.data.AccountRecords
import app.kf.data.TestFiles.Failure
import app.kf.domain.Problem
import app.kf.site.Session
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import kotlin.test.*

class MigrationDeviceTest {
    private fun upgrade(test: suspend OfflineForum.() -> Unit) = runBlocking {
        OfflineForum().use { forum ->
            withTimeout(20_000) {
                forum.model.state.first { it is AppState.SignIn }
                val session = Session().apply { receive(listOf("sample=legacy; Secure; Max-Age=3600; Path=/")) }
                // Reproduce v0.1's two-field ticket and bookmark schema without using live cookies.
                val bytes = Json.encodeToString(session.encode())
                forum.files.legacy = """{"namespace":"old","session":$bytes}""".encodeToByteArray()
                BundledSQLiteDriver().open(forum.files.legacyDatabasePath("old")).use { db ->
                    db.prepare("CREATE TABLE bookmarks (id INTEGER UNIQUE, data BLOB)").use { it.step() }
                    db.prepare("INSERT INTO bookmarks VALUES(?, ?)").use {
                        it.bindLong(1, forum.topic.ref.id)
                        it.bindBlob(2, Json.encodeToString(forum.topic).encodeToByteArray())
                        it.step()
                    }
                }
                withContext(Dispatchers.Main) { forum.test() }
            }
        }
    }

    @Test fun interruptedImportIsVerifiedBeforeCleanupAndCanBeReplayed() = upgrade {
        val target = AccountRecords(files, files.accountSlot(71))
        val existing = topic.copy(ref = topic.ref.copy(id = 7))
        target.set(existing, true)
        files.failMigrationCleanup = true
        assertEquals(Problem.Storage, assertIs<AppState.Migration>(recreate()).problem)
        assertTrue(verifiedLegacyCookie)
        assertTrue(files.hasLegacySession())
        assertEquals(listOf(existing, topic), target.all())
        files.failMigrationCleanup = false
        val active = assertIs<AppState.Active>(recreate())
        assertEquals(listOf(existing, topic), active.reader.favorites.first { it.isNotEmpty() })
        assertFalse(files.hasLegacyData())
        assertNotNull(files.readSession())
    }

    @Test fun fullDiskDuringImportPreservesBothStoresAndRetryMergesOnce() = upgrade {
        val slot = files.accountSlot(71)
        val records = AccountRecords(files, slot)
        val pinned = topic.copy(ref = topic.ref.copy(id = 7))
        records.set(pinned, true)
        val original = files.readRecords(slot)!!.copyOf()
        val ticket = files.readLegacySession().copyOf()
        files.failAt = Failure.DiskFull
        assertEquals(Problem.Storage, assertIs<AppState.Migration>(recreate()).problem)
        assertContentEquals(original, files.readRecords(slot))
        assertContentEquals(ticket, files.readLegacySession())
        assertNull(files.readSession())
        files.failAt = null
        model.retryMigration()
        val migrated = model.state.first { it is AppState.Active } as AppState.Active
        assertEquals(listOf(pinned, topic), migrated.reader.favorites.first { it.isNotEmpty() })
        assertFalse(files.hasLegacyData())
        assertEquals(listOf(pinned, topic), assertIs<AppState.Active>(recreate()).reader.favorites.first { it.isNotEmpty() })
    }

    @Test fun unknownOwnerIsIsolatedEvenAfterLoginWithIdenticalName() = upgrade {
        uid = null
        assertEquals(Problem.UnknownOwner, assertIs<AppState.Migration>(recreate()).problem)
        assertTrue(files.listAccounts().isEmpty())
        model.isolateLegacy()
        model.state.first { it is AppState.SignIn && it.isolated }
        assertFalse(files.hasLegacySession())
        uid = 71
        val reader = signIn()
        val other = topic.copy(ref = topic.ref.copy(id = 3))
        reader.library.toggle(other)
        assertEquals(listOf(other), reader.favorites.first { it.isNotEmpty() })
        model.logout()
        model.state.first { it is AppState.SignIn }
        model.deleteLocal(null)
        model.state.first { it is AppState.SignIn && !it.isolated }
        assertEquals(listOf(other), AccountRecords(files, files.accountSlot(71)).all())
    }

    @Test fun transientFailureKeepsOriginalUntilVerificationSucceeds() = upgrade {
        homeStatus = HttpStatusCode.ServiceUnavailable
        assertEquals(Problem.Busy, assertIs<AppState.Migration>(recreate()).problem)
        assertTrue(files.hasLegacySession())
        assertTrue(files.listAccounts().isEmpty())
        homeStatus = HttpStatusCode.OK
        model.retryMigration()
        model.state.first { it is AppState.Active }
        assertFalse(files.hasLegacyData())
        assertEquals(listOf(topic), AccountRecords(files, files.accountSlot(71)).all())
    }

    @Test fun expiredOriginalIsQuarantinedAndCannotBeReplayedOnRestart() = upgrade {
        homeStatus = HttpStatusCode.Unauthorized
        val form = assertIs<AppState.SignIn>(recreate())
        assertEquals(Problem.Expired, form.problem)
        assertTrue(form.isolated)
        assertFalse(files.hasLegacySession())
        assertTrue(files.hasLegacyData())
        assertTrue(files.listAccounts().isEmpty())
        homeStatus = HttpStatusCode.OK
        assertTrue(assertIs<AppState.SignIn>(recreate()).isolated)
    }

    @Test fun originalSurvivesRejectedWritesAndCannotBeClaimedTwice() = upgrade {
        val original = files.readLegacySession().copyOf()
        for (failure in listOf(Failure.SaveRecords, Failure.SaveTicket)) {
            files.failAt = failure
            assertEquals(Problem.Storage, assertIs<AppState.Migration>(recreate()).problem)
            assertContentEquals(original, files.readLegacySession())
            assertNull(files.readSession())
        }
        files.failAt = null
        uid = 82
        assertEquals(Problem.UnknownOwner, assertIs<AppState.Migration>(recreate()).problem)
        assertNull(files.readRecords(files.accountSlot(82)))
        uid = 71
        val active = assertIs<AppState.Active>(recreate())
        assertEquals(listOf(topic), active.reader.favorites.first { it.isNotEmpty() })
        assertFalse(files.hasLegacyData())
    }
}
