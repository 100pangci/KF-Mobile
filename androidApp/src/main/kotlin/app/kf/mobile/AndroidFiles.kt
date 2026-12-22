package app.kf.mobile

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.AtomicFile
import app.kf.data.SecureFiles
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class AndroidFiles(context: Context) : SecureFiles {
    private val root = File(context.noBackupFilesDir, "reader")
    private val file = AtomicFile(File(root, "session"))
    private val alias = "kf-reader-v1"
    private val store by lazy { KeyStore.getInstance("AndroidKeyStore").apply { load(null) } }
    private var cached: SecretKey? = null

    @Synchronized
    private fun key(): SecretKey {
        cached?.let { return it }
        val existing = store.getKey(alias, null) as? SecretKey
        return (existing ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }).also { cached = it }
    }

    override fun seal(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.ENCRYPT_MODE, key())
        check(iv.size == 12)
        iv + doFinal(bytes)
    }

    override fun open(bytes: ByteArray): ByteArray = Cipher.getInstance("AES/GCM/NoPadding").run {
        init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        doFinal(bytes, 12, bytes.size - 12)
    }

    override fun readSession(): ByteArray? = if (file.baseFile.exists()) open(file.readFully()) else null

    override fun writeSession(bytes: ByteArray) {
        val payload = seal(bytes)
        val stream = file.startWrite()
        try {
            stream.write(payload)
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    override fun databasePath(namespace: String): String {
        check(root.isDirectory || root.mkdirs())
        require(namespace.matches(Regex("[0-9a-f-]+")))
        return File(root, "$namespace.db").absolutePath
    }

    @Synchronized
    override fun clear() {
        cached = null
        store.deleteEntry(alias)
        check(root.deleteRecursively())
    }
}
