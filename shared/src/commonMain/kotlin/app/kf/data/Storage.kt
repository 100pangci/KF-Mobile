package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.Topic

/** Persist the user's deletion choice until every cleanup step has completed. */
class SessionCleanup(val deleteSlot: String? = null)

data class CacheUsage(val pages: Long, val imageDisk: Long, val imageMemory: Long)
internal enum class CacheTarget { Pages, Images, All }

/** Platform operations are blocking. Call only from the storage dispatcher. */
interface SecureFiles {
    fun pendingCleanup(): SessionCleanup?
    fun revokeSession(cleanup: SessionCleanup)
    fun clearSession()
    fun completeCleanup(cleanup: SessionCleanup)
    fun hasSessionData(): Boolean
    fun readSession(): ByteArray?
    fun writeSession(bytes: ByteArray)
    fun clearPages()
    fun clearImages()
    fun cacheUsage(): CacheUsage
    fun databasePath(namespace: String): String
    fun sealPage(bytes: ByteArray): ByteArray
    fun openPage(bytes: ByteArray): ByteArray

    // A null slot belongs to the current, unverified session. It never becomes a durable account.
    fun accountSlot(uid: Long): String
    fun listAccounts(): List<String>
    fun readRecords(slot: String?): ByteArray?
    fun writeRecords(slot: String?, bytes: ByteArray)
    fun deleteAccount(slot: String)

    fun hasLegacyData(): Boolean
    fun hasLegacySession(): Boolean
    fun readLegacySession(): ByteArray
    fun bindLegacyOwner(slot: String): Boolean
    fun legacyDatabasePath(namespace: String): String
    fun openLegacy(bytes: ByteArray): ByteArray
    fun discardLegacySession()
    fun deleteLegacyData()
}

internal data class Snapshot(val page: ForumPage, val savedAt: Long)

internal interface PageStore {
    suspend fun get(key: String): Snapshot?
    suspend fun put(key: String, value: Snapshot)
    suspend fun keys(): Set<String>
    suspend fun searchableKeys(): List<String> = keys().toList()
    suspend fun markStale(topicId: Long?, boardId: Long?, all: Boolean) {}
    suspend fun removeTopic(topicId: Long)
}

internal interface LibraryStore {
    suspend fun read(): AccountData
    suspend fun update(transform: (AccountData) -> AccountData): AccountData

    suspend fun all() = read().bookmarks
    suspend fun set(topic: Topic, saved: Boolean) = update { data ->
        val others = data.bookmarks.filterNot { it.ref.id == topic.ref.id }
        data.withBookmarks(if (saved) listOf(topic) + others else others)
    }
}
