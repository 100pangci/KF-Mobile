package app.kf.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.domain.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ReadingPosition(
    val page: Int, val floor: Int?, val paragraph: Int, val offset: Int, val updatedAt: Long,
    val post: PostId? = null, val entry: PageKey.Read? = null, val fraction: Float = 0f,
    val ordinal: Int = 0,
    val gap: Int = 0,
    val compactBar: Boolean = false,
) {
    fun furtherThan(other: ReadingPosition): Boolean {
        val samePost = post != null && post == other.post
        if (!samePost && floor != null && other.floor != null && floor != other.floor) return floor > other.floor
        if (!samePost && page != other.page) return page > other.page
        if (!samePost && ordinal != other.ordinal) return ordinal > other.ordinal
        return paragraph > other.paragraph || (paragraph == other.paragraph && fraction > other.fraction)
    }
}

@Serializable
internal data class Visit(val topic: Topic, val visitedAt: Long)

@Serializable
internal enum class ImagePolicy { OnDemand, Automatic, TextOnly }

@Serializable
internal data class AccountPreferences(val recordHistory: Boolean = true, val images: ImagePolicy = ImagePolicy.OnDemand)

/** Separate from all evictable page data. A newer schema must never be rewritten as an empty profile. */
@Serializable
internal data class AccountData(
    val version: Int,
    val bookmarks: List<Topic> = emptyList(),
    val positions: Map<Long, ReadingPosition> = emptyMap(),
    val history: List<Visit> = emptyList(),
    val boards: List<Board> = emptyList(),
    val preferences: AccountPreferences = AccountPreferences(),
    val furthest: Map<Long, ReadingPosition> = emptyMap(),
    val recentBoards: List<Board> = emptyList(),
    val drafts: List<Draft> = emptyList(),
    val searches: List<String> = emptyList(),
    val confirmedBookmarks: Set<Long> = emptySet(),
) {
    fun withBookmarks(topics: List<Topic>) = copy(bookmarks = topics,
        confirmedBookmarks = confirmedBookmarks.intersect(topics.map { it.ref.id }.toSet()))

    /** Old versions only wrote bookmarks. Never interpret those rows as permission to upload them. */
    fun syncBookmarks(topics: List<Topic>, complete: Boolean): AccountData {
        val ids = topics.mapTo(mutableSetOf()) { it.ref.id }
        val keep = bookmarks.filter { it.ref.id !in ids && (!complete || it.ref.id !in confirmedBookmarks) }
        return copy(bookmarks = topics.distinctBy { it.ref.id } + keep,
            confirmedBookmarks = if (complete) ids else confirmedBookmarks + ids)
    }

    fun record(topic: Topic, position: ReadingPosition): AccountData {
        if (!preferences.recordHistory) return this
        val id = topic.ref.id
        val max = furthest[id] ?: positions[id]
        return copy(
            history = listOf(Visit(topic, position.updatedAt)) + history.filterNot { it.topic.ref.id == id },
            positions = positions + (id to position),
            furthest = furthest + (id to if (max == null || position.furtherThan(max)) position else max),
        )
    }

    fun visit(board: Board) = if (!preferences.recordHistory) this else copy(
        recentBoards = (listOf(board) + recentBoards.filterNot { it.id == board.id }).take(8),
    )

    fun pin(board: Board, pinned: Boolean): AccountData {
        if (pinned == boards.any { it.id == board.id }) return this
        return copy(boards = if (pinned) boards + board else boards.filterNot { it.id == board.id })
    }

    fun moveBoard(id: Long, direction: Int): AccountData {
        val source = boards.indexOfFirst { it.id == id }
        val target = source + direction
        if (source < 0 || target !in boards.indices) return this
        return copy(boards = boards.toMutableList().apply { add(target, removeAt(source)) })
    }

    fun forgetTopics(ids: Set<Long>?) = if (ids == null) copy(
        history = emptyList(), positions = emptyMap(), furthest = emptyMap(), recentBoards = emptyList(),
    ) else copy(history = history.filterNot { it.topic.ref.id in ids }, positions = positions - ids, furthest = furthest - ids)
}

internal class AccountRecords(private val files: SecureFiles, private val slot: String?) : LibraryStore {
    private val mutex = Mutex()
    private val priority = MutableStateFlow<List<String>>(emptyList())

    fun preferredPages() = priority.value

    private fun remember(data: AccountData) {
        val recent = data.history.mapNotNull { visit ->
            data.positions[visit.topic.ref.id]?.entry?.takeIf { it.topic.id == visit.topic.ref.id }?.cacheKey
        }.take(16)
        priority.value = (recent + data.bookmarks.take(24).map { PageKey.Read(it.ref).cacheKey }).distinct()
    }

    private fun load(): AccountData {
        try {
            val bytes = files.readRecords(slot) ?: return AccountData(1)
            val data = Json.decodeFromString<AccountData>(bytes.decodeToString()).also { check(it.version == 1) }
            // The old client kept empty search locks in drafts. They have no recoverable content.
            return data.copy(drafts = data.drafts.filterNot { it.target.operation.search })
        } catch (_: Exception) {
            throw ForumFailure(Problem.UserData)
        }
    }

    override suspend fun read(): AccountData = mutex.withLock { storage { load().also(::remember) } }

    override suspend fun update(transform: (AccountData) -> AccountData) = mutex.withLock {
        storage {
            val original = load()
            val data = transform(original)
            check(data.version == 1)
            if (data == original) return@storage original.also(::remember)
            val bytes = Json.encodeToString(data).encodeToByteArray()
            files.writeRecords(slot, bytes)
            check(bytes.contentEquals(files.readRecords(slot)))
            remember(data)
            data
        }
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
