package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.Topic

/** Platform operations are blocking. Call only from the storage dispatcher. */
interface SecureFiles {
    fun readSession(): ByteArray?
    fun writeSession(bytes: ByteArray)
    fun databasePath(namespace: String): String
    fun seal(bytes: ByteArray): ByteArray
    fun open(bytes: ByteArray): ByteArray
    fun clear()
}

internal data class Snapshot(val page: ForumPage, val savedAt: Long)

internal interface PageStore {
    suspend fun get(key: String): Snapshot?
    suspend fun put(key: String, value: Snapshot)
}

internal interface Bookmarks {
    suspend fun all(): List<Topic>
    suspend fun set(topic: Topic, saved: Boolean)
}
