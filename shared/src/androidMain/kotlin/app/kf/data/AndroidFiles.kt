package app.kf.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import app.kf.domain.ForumFailure
import app.kf.domain.Problem
import coil3.SingletonImageLoader
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AndroidFiles(context: Context) : SecureFiles {
    private val app = context.applicationContext
    private val legacy = File(app.noBackupFilesDir, "reader")
    private val root = File(app.noBackupFilesDir, "reader-v2")
    private val session = File(root, "session")
    private val pages = File(session, "pages")
    private val accounts = File(root, "accounts")
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    private val keys = mutableMapOf<String, SecretKey>()

    @Synchronized
    private fun key(alias: String, create: Boolean): SecretKey = keys.getOrPut(alias) {
        (store.getKey(alias, null) as? SecretKey) ?: run {
            check(create)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        }
    }

    @Synchronized
    private fun forget(alias: String) {
        keys.remove(alias)
        store.deleteEntry(alias)
    }

    private fun seal(alias: String, bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key(alias, true))
        check(iv.size == 12)
        iv + doFinal(bytes)
    }

    private fun open(alias: String, bytes: ByteArray) = Cipher.getInstance("AES/GCM/NoPadding").run {
        require(bytes.size >= 28)
        init(Cipher.DECRYPT_MODE, key(alias, false), GCMParameterSpec(128, bytes, 0, 12))
        doFinal(bytes, 12, bytes.size - 12)
    }

    private fun exists(file: File) = file.exists() || File(file.path + ".bak").exists()

    private fun read(file: File, alias: String): ByteArray? =
        if (exists(file)) open(alias, AtomicFile(file).readFully()) else null

    private fun write(file: File, alias: String, bytes: ByteArray) {
        val payload = seal(alias, bytes)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(payload)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
        check(atomic.readFully().contentEquals(payload))
    }

    // Put the opaque slot in the filename so a zero-length marker is already a complete instruction.
    private fun cleanupMarker(cleanup: SessionCleanup): File {
        val slot = cleanup.deleteSlot ?: return File(root, "revoked")
        require(slot.matches(SLOT_PATTERN))
        return File(root, "revoked-$slot")
    }

    @Synchronized
    override fun pendingCleanup(): SessionCleanup? {
        if (!root.exists()) return null
        val markers = checkNotNull(root.list()).filter { it == "revoked" || it.startsWith("revoked-") }
        if (markers.isEmpty()) return null
        val marker = markers.single()
        if (marker == "revoked") return SessionCleanup()
        return SessionCleanup(marker.removePrefix("revoked-").also { require(it.matches(SLOT_PATTERN)) })
    }

    // This marker lives outside the directory being removed. A crash or a failed key deletion
    // must not cause the next process to interpret a surviving ticket as an active session.
    @Synchronized
    override fun revokeSession(cleanup: SessionCleanup) {
        check(root.isDirectory || root.mkdirs())
        val marker = cleanupMarker(cleanup)
        if (!marker.exists()) marker.outputStream().use { it.fd.sync() }
    }

    @Synchronized
    override fun completeCleanup(cleanup: SessionCleanup) {
        val marker = cleanupMarker(cleanup)
        check(!session.exists())
        check(!marker.exists() || marker.delete())
    }

    override fun hasSessionData() = session.exists()

    @Synchronized
    override fun readSession() = if (pendingCleanup() != null) null else read(File(session, "ticket"), SESSION)

    @Synchronized
    override fun writeSession(bytes: ByteArray) {
        check(pendingCleanup() == null)
        write(File(session, "ticket"), SESSION, bytes)
    }

    override fun clearSession() {
        try { AtomicFile(File(session, "ticket")).delete() } finally { forget(SESSION) }
        synchronized(this) { keys.clear() }
        forget(TEMPORARY)
        clearPages()
        clearImages()
        check(session.deleteRecursively())
    }

    override fun clearPages() {
        forget(PAGES)
        check(pages.deleteRecursively())
    }

    override fun cacheUsage(): CacheUsage {
        val images = SingletonImageLoader.get(app)
        val bytes = if (pages.exists()) checkNotNull(pages.listFiles()).sumOf { it.length() } else 0L
        return CacheUsage(bytes, images.diskCache?.size ?: 0L, images.memoryCache?.size ?: 0L)
    }

    override fun clearImages() {
        val images = SingletonImageLoader.get(app)
        images.memoryCache?.clear()
        images.diskCache?.clear()
    }

    override fun databasePath(namespace: String): String {
        require(namespace.matches(UUID_PATTERN))
        check(pages.isDirectory || pages.mkdirs())
        return File(pages, "$namespace.db").absolutePath
    }

    override fun sealPage(bytes: ByteArray) = seal(PAGES, bytes)
    override fun openPage(bytes: ByteArray) = open(PAGES, bytes)

    @Synchronized
    override fun accountSlot(uid: Long): String {
        require(uid > 0)
        val index = store.getKey(INDEX, null) as? SecretKey ?: run {
            // Never silently replace an unavailable index if there are still user records.
            if (listAccounts().isNotEmpty()) throw ForumFailure(Problem.UserData)
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(INDEX, KeyProperties.PURPOSE_SIGN).build())
                generateKey()
            }
        }
        return Mac.getInstance("HmacSHA256").run {
            init(index)
            doFinal("kf:$uid".encodeToByteArray()).toHexString()
        }
    }

    private fun records(slot: String?): File {
        if (slot == null) return File(session, "temporary")
        require(slot.matches(SLOT_PATTERN))
        return File(accounts, slot)
    }

    private fun accountAlias(slot: String?) = if (slot == null) TEMPORARY else "kf-profile-$slot"

    override fun listAccounts(): List<String> = if (!accounts.exists()) emptyList() else
        checkNotNull(accounts.list()).map { it.removeSuffix(".bak") }.filter { it.matches(SLOT_PATTERN) }.distinct().sorted()

    override fun readRecords(slot: String?) = read(records(slot), accountAlias(slot))
    override fun writeRecords(slot: String?, bytes: ByteArray) = write(records(slot), accountAlias(slot), bytes)

    override fun deleteAccount(slot: String) {
        val file = records(slot)
        forget(accountAlias(slot))
        AtomicFile(file).delete()
        check(!exists(file))
    }

    override fun hasLegacyData() = legacy.exists()
    override fun hasLegacySession() = exists(File(legacy, "session"))
    override fun readLegacySession() = checkNotNull(read(File(legacy, "session"), LEGACY))

    @Synchronized
    override fun bindLegacyOwner(slot: String): Boolean {
        require(slot.matches(SLOT_PATTERN))
        val name = "owner-$slot"
        val owners = checkNotNull(legacy.list()).filter { it.startsWith("owner-") }
        if (owners.isNotEmpty()) return owners.singleOrNull() == name
        File(legacy, name).outputStream().use { it.fd.sync() }
        return true
    }

    override fun legacyDatabasePath(namespace: String): String {
        require(namespace.matches(UUID_PATTERN))
        return File(legacy, "$namespace.db").also { check(it.isFile) }.absolutePath
    }
    override fun openLegacy(bytes: ByteArray) = open(LEGACY, bytes)
    override fun discardLegacySession() {
        AtomicFile(File(legacy, "session")).delete()
        check(!hasLegacySession())
    }
    override fun deleteLegacyData() {
        discardLegacySession()
        forget(LEGACY)
        check(legacy.deleteRecursively())
    }

    private companion object {
        const val LEGACY = "kf-reader-v1"
        const val SESSION = "kf-session-v2"
        const val PAGES = "kf-pages-v2"
        const val TEMPORARY = "kf-temporary-v2"
        const val INDEX = "kf-account-index-v2"
        val UUID_PATTERN = Regex("[0-9a-f-]{36}")
        val SLOT_PATTERN = Regex("[a-f0-9]{64}")
    }
}
