package app.kf.data

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID

/** Synthetic records only. Each test owns a separate SQLite directory in the test APK. */
internal class TestFiles : SecureFiles, AutoCloseable {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val root = File(base, "forum-test-${UUID.randomUUID()}")
    private val pages = File(root, "pages")
    private val users = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
    private val slots = java.util.concurrent.ConcurrentHashMap<Long, String>()
    @Volatile private var ticket: ByteArray? = null
    @Volatile private var revoked: SessionCleanup? = null
    @Volatile var legacy: ByteArray? = null
    @Volatile private var legacyOwner: String? = null
    @Volatile var failMigrationCleanup = false
    @Volatile var badPage = false
    @Volatile var failAt: Failure? = null
    enum class Failure { Revoke, BeforeClear, ClearPages, DeleteAccount, Complete, SaveTicket, SaveRecords, DiskFull }
    val hasDatabase get() = pages.listFiles()?.any { it.extension == "db" } == true

    override fun pendingCleanup() = revoked
    override fun revokeSession(cleanup: SessionCleanup) {
        check(failAt != Failure.Revoke)
        revoked = cleanup
    }
    override fun completeCleanup(cleanup: SessionCleanup) {
        check(failAt != Failure.Complete)
        check(revoked?.deleteSlot == cleanup.deleteSlot)
        revoked = null
    }
    override fun hasSessionData() = ticket != null || hasDatabase || users.containsKey("temporary")
    override fun readSession() = if (revoked != null) null else ticket?.copyOf()
    override fun writeSession(bytes: ByteArray) {
        check(revoked == null && failAt != Failure.SaveTicket)
        ticket = bytes.copyOf()
    }
    override fun sealPage(bytes: ByteArray) = bytes.copyOf()
    override fun openPage(bytes: ByteArray): ByteArray { check(!badPage); return bytes.copyOf() }

    override fun databasePath(namespace: String): String {
        require(namespace.matches(Regex("[a-z0-9-]+")))
        check(pages.isDirectory || pages.mkdirs())
        return File(pages, "$namespace.db").absolutePath
    }

    override fun clearSession() {
        check(failAt != Failure.BeforeClear)
        ticket = null
        clearPages()
        clearImages()
        users.remove("temporary")
    }

    override fun clearPages() {
        check(failAt != Failure.ClearPages)
        check(pages.deleteRecursively())
    }
    var imageBytes = 0L
    override fun clearImages() { imageBytes = 0L }
    override fun cacheUsage() = CacheUsage(pages.listFiles()?.sumOf { it.length() } ?: 0L, imageBytes, 0L)
    override fun accountSlot(uid: Long) = slots.getOrPut(uid) { UUID.randomUUID().toString() }
    override fun listAccounts() = users.keys.filterNot { it == "temporary" }.sorted()
    override fun readRecords(slot: String?) = users[slot ?: "temporary"]?.copyOf()
    override fun writeRecords(slot: String?, bytes: ByteArray) {
        if (failAt == Failure.DiskFull) throw android.system.ErrnoException("write", android.system.OsConstants.ENOSPC)
        check(failAt != Failure.SaveRecords)
        users[slot ?: "temporary"] = bytes.copyOf()
    }
    override fun deleteAccount(slot: String) {
        check(failAt != Failure.DeleteAccount)
        users.remove(slot)
    }

    private val oldDir = File(root, "legacy")
    override fun hasLegacyData() = oldDir.exists() || legacy != null
    override fun hasLegacySession() = legacy != null
    override fun readLegacySession() = checkNotNull(legacy)
    override fun bindLegacyOwner(slot: String): Boolean {
        if (legacyOwner == null) legacyOwner = slot
        return slot == legacyOwner
    }
    override fun legacyDatabasePath(namespace: String): String {
        check(oldDir.isDirectory || oldDir.mkdirs())
        return File(oldDir, "$namespace.db").absolutePath
    }
    override fun openLegacy(bytes: ByteArray) = bytes.copyOf()
    override fun discardLegacySession() { legacy = null }
    override fun deleteLegacyData() {
        check(!failMigrationCleanup)
        discardLegacySession()
        legacyOwner = null
        check(oldDir.deleteRecursively())
    }

    override fun close() {
        ticket = null
        check(root.deleteRecursively())
    }
}
