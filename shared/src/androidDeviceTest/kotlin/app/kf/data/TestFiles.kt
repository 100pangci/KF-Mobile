package app.kf.data

import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID

/** Synthetic records only. Each test owns a separate SQLite directory in the test APK. */
internal class TestFiles : SecureFiles, AutoCloseable {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val root = File(base, "forum-test-${UUID.randomUUID()}")
    @Volatile private var ticket: ByteArray? = null
    @Volatile var failBeforeClear = false
    val hasDatabase get() = root.listFiles()?.any { it.extension == "db" } == true

    override fun readSession() = ticket?.copyOf()
    override fun writeSession(bytes: ByteArray) { ticket = bytes.copyOf() }
    override fun seal(bytes: ByteArray) = bytes.copyOf()
    override fun open(bytes: ByteArray) = bytes.copyOf()

    override fun databasePath(namespace: String): String {
        require(namespace.matches(Regex("[a-z0-9-]+")))
        check(root.isDirectory || root.mkdirs())
        return File(root, "$namespace.db").absolutePath
    }

    override fun clear() {
        check(!failBeforeClear)
        close()
    }

    override fun close() {
        ticket = null
        check(root.deleteRecursively())
    }
}
