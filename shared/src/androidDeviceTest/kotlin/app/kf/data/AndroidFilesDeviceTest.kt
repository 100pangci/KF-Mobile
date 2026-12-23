package app.kf.data

import androidx.test.platform.app.InstrumentationRegistry
import app.kf.domain.ForumFailure
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.domain.TopicRef
import kotlinx.coroutines.runBlocking
import java.io.File
import java.security.KeyStore
import java.util.UUID
import kotlin.test.*

/** The shared library's standalone test APK has its own Android UID, storage and Keystore. */
class AndroidFilesDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext.also {
        check(it.packageName.startsWith("app.kf.mobile.shared"))
    }
    private val sample = "synthetic-only-record-for-android-storage".encodeToByteArray()

    @Test fun platformKeysAndPendingDeletionSurviveReopeningTheStore() {
        val files = AndroidFiles(context)
        val first = files.accountSlot(71)
        val second = files.accountSlot(82)
        assertNotEquals(first, second)
        assertEquals(first, AndroidFiles(context).accountSlot(71))
        val marker = SessionCleanup(first)
        val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        try {
            files.writeSession(sample)
            files.writeRecords(null, sample)
            files.writeRecords(first, sample)
            files.writeRecords(second, sample)
            val page = files.sealPage(sample)
            val db = File(files.databasePath(UUID.randomUUID().toString()))
            db.writeBytes(page)
            assertContentEquals(sample, AndroidFiles(context).openPage(page))
            assertFalse(page.contentEquals(sample))
            assertTrue(keys.containsAlias("kf-profile-$first"))
            assertTrue(keys.containsAlias("kf-profile-$second"))
            files.clearPages()
            assertFalse(db.exists())
            assertFalse(keys.containsAlias("kf-pages-v2"))
            assertContentEquals(sample, files.readSession())
            assertContentEquals(sample, files.readRecords(null))
            files.revokeSession(marker)
            val reopened = AndroidFiles(context)
            assertEquals(first, reopened.pendingCleanup()?.deleteSlot)
            assertNull(reopened.readSession())
            assertFails { reopened.writeSession(sample) }
            reopened.clearSession()
            assertFalse(keys.containsAlias("kf-session-v2"))
            assertFalse(keys.containsAlias("kf-temporary-v2"))
            assertEquals(first, AndroidFiles(context).pendingCleanup()?.deleteSlot)
            assertContentEquals(sample, reopened.readRecords(first))
            reopened.deleteAccount(first)
            reopened.completeCleanup(marker)
            assertFalse(keys.containsAlias("kf-profile-$first"))
            assertTrue(keys.containsAlias("kf-profile-$second"))
            assertNull(AndroidFiles(context).pendingCleanup())
            assertEquals(listOf(second), reopened.listAccounts())
            assertContentEquals(sample, reopened.readRecords(second))
        } finally {
            files.clearSession()
            files.deleteAccount(first)
            files.deleteAccount(second)
            files.completeCleanup(marker)
        }
    }

    @Test fun lostAccountKeyCannotReplaceAnUnreadableOriginal() = runBlocking<Unit> {
        val files = AndroidFiles(context)
        val slot = files.accountSlot(71)
        val topic = Topic(TopicRef(2, "abc"), sample.decodeToString())
        try {
            AccountRecords(files, slot).set(topic, true)
            val file = File(context.noBackupFilesDir, "reader-v2/accounts/$slot")
            val original = file.readBytes()
            assertFalse(sample.decodeToString() in original.decodeToString())
            val keys = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
            keys.deleteEntry("kf-profile-$slot")
            val records = AccountRecords(AndroidFiles(context), slot)
            assertEquals(Problem.UserData, assertFailsWith<ForumFailure> { records.all() }.problem)
            assertEquals(Problem.UserData, assertFailsWith<ForumFailure> { records.set(topic, false) }.problem)
            assertContentEquals(original, file.readBytes())
            assertFalse(keys.containsAlias("kf-profile-$slot"))
        } finally {
            files.deleteAccount(slot)
        }
    }
}
