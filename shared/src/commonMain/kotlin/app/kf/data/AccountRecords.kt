package app.kf.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ReadingPosition(val page: Int, val floor: Int?, val paragraph: Int, val offset: Int, val updatedAt: Long)

@Serializable
internal data class Visit(val topic: Topic, val visitedAt: Long)

@Serializable
internal data class AccountPreferences(val recordHistory: Boolean = true)

/** Separate from all evictable page data. A newer schema must never be rewritten as an empty profile. */
@Serializable
internal class AccountData(
    val version: Int,
    val bookmarks: List<Topic> = emptyList(),
    val positions: Map<Long, ReadingPosition> = emptyMap(),
    val history: List<Visit> = emptyList(),
    val boards: List<Board> = emptyList(),
    val preferences: AccountPreferences = AccountPreferences(),
) {
    fun withBookmarks(topics: List<Topic>) = AccountData(version, topics, positions, history, boards, preferences)
}

internal class AccountRecords(private val files: SecureFiles, private val slot: String?) : Bookmarks {
    private val mutex = Mutex()
    private val priority = MutableStateFlow<List<String>>(emptyList())

    fun preferredPages() = priority.value

    private fun remember(data: AccountData) {
        priority.value = data.bookmarks.take(24).map { PageKey.Read(it.ref).cacheKey }
    }

    private fun load(): AccountData {
        try {
            val bytes = files.readRecords(slot) ?: return AccountData(1)
            return Json.decodeFromString<AccountData>(bytes.decodeToString()).also { check(it.version == 1) }
        } catch (_: Exception) {
            throw ForumFailure(Problem.UserData)
        }
    }

    suspend fun read(): AccountData = mutex.withLock { storage { load().also(::remember) } }

    suspend fun update(transform: (AccountData) -> AccountData) = mutex.withLock {
        storage {
            val data = transform(load())
            check(data.version == 1)
            val bytes = Json.encodeToString(data).encodeToByteArray()
            files.writeRecords(slot, bytes)
            check(bytes.contentEquals(files.readRecords(slot)))
            remember(data)
        }
    }

    override suspend fun all() = read().bookmarks

    override suspend fun set(topic: Topic, saved: Boolean) = update { data ->
        val others = data.bookmarks.filterNot { it.ref.id == topic.ref.id }
        data.withBookmarks(if (saved) listOf(topic) + others else others)
    }

    /** The caller has already authenticated the original v0.1 ticket against the live homepage. */
    suspend fun migrate(namespace: String) {
        checkNotNull(slot)
        val old = storage {
            BundledSQLiteDriver().open(files.legacyDatabasePath(namespace)).use { db ->
                db.prepare("SELECT id, data FROM bookmarks ORDER BY rowid DESC").use { sql ->
                    buildList {
                        while (sql.step()) {
                            val raw = files.openLegacy(sql.getBlob(1))
                            val topic = Json.decodeFromString<Topic>(raw.decodeToString())
                            check(topic.ref.id == sql.getLong(0))
                            add(topic)
                        }
                    }
                }
            }
        }
        if (old.isNotEmpty()) update { data ->
            data.withBookmarks((data.bookmarks + old).distinctBy { it.ref.id })
        }
    }
}
