package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.ui.Appearance
import app.kf.ui.byteSize
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.*

class LibraryListTest {
    private val a = Topic(TopicRef(10, "aa"), "星空", "摄影", "Alice")
    private val b = Topic(TopicRef(20, "bb"), "River", "旅行", "山月")
    private val c = Topic(TopicRef(30, "cc"), "forest", "摄影", "清晨")
    private val board = Board(9, "摄影", "生活")
    private val stop = ReadingPosition(3, 83, 2, 0, 12)
    private val data = AccountData(1, bookmarks = listOf(a, b, c)).record(b, stop).record(a, stop)
    private val cache = CachedPages(setOf("r2:10:1", "r2:20:3", "r2:30:1"))

    @Test fun onlyACompleteForumListCanRemoveAMirroredBookmarkAndItCannotRemoveLocalHistory() {
        val old = Json.decodeFromString<AccountData>(Json.encodeToString(data))
        val renamed = a.copy(title = "新版标题")
        val merged = old.syncBookmarks(listOf(renamed, b, renamed), complete = true)
        assertEquals(listOf(renamed, b, c), merged.bookmarks)
        assertEquals(setOf(10L, 20L), merged.confirmedBookmarks)
        val partial = merged.syncBookmarks(listOf(renamed), complete = false)
        assertEquals(merged, partial)
        val removed = partial.syncBookmarks(emptyList(), complete = true)
        assertEquals(listOf(c), removed.bookmarks)
        assertEquals(data.positions, removed.positions)
        assertEquals(data.history, removed.history)
        assertTrue(removed.confirmedBookmarks.isEmpty())
    }

    @Test fun filterAndSortOnlyChangeTheDisplayedItems() {
        fun rows(q: String, mode: LibraryOrder = LibraryOrder.Recent, history: Boolean = false) = data.listTopics(history, q, mode, cache)
        assertEquals(listOf(a), rows(" alice "))
        assertEquals(listOf(b), rows("riv"))
        assertEquals(listOf(c, a), rows("摄影", LibraryOrder.Oldest))
        assertEquals(listOf(c, b, a), rows("", LibraryOrder.Title))
        assertEquals(listOf(b, c, a), rows("", LibraryOrder.Offline))
        assertEquals(listOf(b, a), rows("", LibraryOrder.Offline, true))
        assertEquals(listOf(a), rows("摄影", history = true))
        assertEquals(listOf(a, b, c), data.bookmarks)
    }

    @Test fun onlyContiguousPagesCollapseAndSimilarIdsStaySeparate() {
        val keys = listOf(11, 9, 7, 8, 5, 1, 2, 0).map { "r2:10:$it" } + listOf("r2:100:3", "r2:10:broken")
        assertEquals("1–2、5、7–9、11", CachedPages(keys.toSet()).numbers(10).pageRanges())
        assertEquals("", cache.numbers(77).pageRanges())
    }

    @Test fun oldBoardsDecodeAndPinsMoveByIdentity() {
        val old = Json.decodeFromString<AccountData>("""{"version":1,"boards":[{"id":9,"title":"摄影","group":"生活"}]}""")
        assertTrue(old.recentBoards.isEmpty())
        val extra = board.copy(id = 12)
        val both = old.pin(board, true).pin(extra, true)
        assertEquals(listOf(extra, board), both.moveBoard(12, -1).boards)
        assertEquals(both, both.moveBoard(12, 1))
        assertEquals(both, both.moveBoard(11, 1))
        assertEquals(old, both.pin(extra, false))
        assertEquals(both, Json.decodeFromString<AccountData>(Json.encodeToString(both)))
    }

    @Test fun pauseAndClearIncludeVisitsButKeepPinnedBoards() {
        val visited = (1L..12L).fold(data.pin(board, true)) { result, id -> result.visit(board.copy(id = id)) }.visit(board)
        assertEquals(listOf<Long>(9, 12, 11, 10, 8, 7, 6, 5), visited.recentBoards.map { it.id })
        val paused = visited.copy(preferences = AccountPreferences(false, ImagePolicy.TextOnly))
        assertEquals(paused, paused.visit(board.copy(id = 2)))
        val cleared = paused.forgetTopics(null)
        assertTrue(cleared.history.isEmpty() && cleared.recentBoards.isEmpty() && cleared.positions.isEmpty() && cleared.furthest.isEmpty())
        assertEquals(paused.preferences, cleared.preferences)
        assertEquals(listOf(board), cleared.boards)
        assertEquals(data.bookmarks, cleared.bookmarks)
    }

    @Test fun batchRemovalIsOneWriteAndPendingStopsCannotReappear() = runTest {
        val store = object : LibraryStore {
            var current = data.visit(board)
            var writes = 0
            override suspend fun read() = current
            override suspend fun update(transform: (AccountData) -> AccountData) = transform(current).also { current = it; writes++ }
        }
        val library = Library(this, store) { error("Unexpected failure") }
        library.removeBookmarks(setOf(10, 30))
        assertEquals(1, store.writes)
        assertEquals(listOf(b), store.current.bookmarks)
        assertEquals(data.positions, store.current.positions)
        library.observed(a, stop)
        library.forgetTopics(setOf(10, 30))
        library.flush()
        assertEquals(2, store.writes)
        assertEquals(setOf(20L), store.current.positions.keys)
        assertEquals(store.current.positions, store.current.furthest)
        assertEquals(listOf(b), store.current.history.map { it.topic })
        assertEquals(listOf(board), store.current.recentBoards)
        library.removeRecent(board.id)
        assertTrue(store.current.recentBoards.isEmpty())
    }

    @Test fun deviceSettingsRespectTheExistingTypographyAndBounds() {
        val original = Appearance()
        assertEquals(16, original.font)
        assertEquals(26, original.height(false))
        assertEquals(14, original.size(true))
        assertEquals(22, original.height(true))
        val largest = original.copy(font = 999, spacing = 10).normalized()
        assertEquals(24, largest.font)
        assertEquals(44, largest.height(false))
        val smallest = original.copy(font = -1, spacing = -30).normalized()
        assertTrue(smallest.height(true) > smallest.size(true))
        assertEquals(14, smallest.font)
    }

    @Test fun diskAndMemoryCountsUseBinaryUnits() {
        assertEquals("0 B", 0L.byteSize())
        assertEquals("1023 B", 1023L.byteSize())
        assertEquals("1.5 KiB", 1536L.byteSize())
        assertEquals("2.0 MiB", 2097152L.byteSize())
        assertEquals("1.0 GiB", 1073741824L.byteSize())
    }
}
