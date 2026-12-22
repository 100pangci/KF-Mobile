package app.kf.presentation

import app.kf.data.Bookmarks
import app.kf.data.ForumRepository
import app.kf.data.PageStore
import app.kf.data.Snapshot
import app.kf.domain.*
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderTest {
    private class Memory : PageStore, Bookmarks {
        val pages = mutableMapOf<String, Snapshot>()
        val topics = mutableMapOf<Long, Topic>()
        override suspend fun get(key: String) = pages[key]
        override suspend fun put(key: String, value: Snapshot) { pages[key] = value }
        override suspend fun all() = topics.values.toList()
        override suspend fun set(topic: Topic, saved: Boolean) {
            if (saved) topics[topic.ref.id] = topic else topics.remove(topic.ref.id)
        }
    }

    private val board = Board(1, "示例版块", "示例")
    private val topic = Topic(TopicRef(2, "abc"), "主题一")
    private val other = Topic(TopicRef(3, "def"), "主题二")
    private val first = ForumPage.Threads(listOf(topic), PageKey.Listing(1, 2))
    private val home = ForumPage.Home(listOf(board), listOf(topic), emptyList(), emptyList())

    @Test fun failedRefreshPreservesMergedPagesAndCanRecover() = runTest {
        val store = Memory()
        var offline = false
        val repository = ForumRepository(backgroundScope, store, { key ->
            if (offline) throw ForumFailure(Problem.Offline)
            when (key) {
                PageKey.Home -> home
                PageKey.Listing(1) -> first
                PageKey.Listing(1, 2) -> ForumPage.Threads(listOf(topic, other), null)
                else -> fail("Unexpected page")
            }
        })
        val reader = Reader(backgroundScope, repository, store) { fail("Unexpected logout") }
        reader.open(board)
        runCurrent()
        reader.moreTopics()
        runCurrent()
        val state = reader.listing.state
        assertEquals(listOf(topic, other), state.value.value?.topics)
        offline = true
        reader.listing.refresh()
        runCurrent()
        assertEquals(Problem.Offline, state.value.problem)
        assertEquals(listOf(topic, other), state.value.value?.topics)
        offline = false
        reader.recoverOfflinePages()
        runCurrent()
        assertNull(state.value.problem)
        assertEquals(first, state.value.value)
    }

    @Test fun backDoesNotReloadBoardAndBookmarksStayLocal() = runTest {
        val store = Memory()
        var calls = 0
        val repository = ForumRepository(backgroundScope, store, { key ->
            calls++
            when (key) {
                PageKey.Home -> home
                is PageKey.Listing -> first
                is PageKey.Read -> ForumPage.Reading(topic.title, board.title, emptyList(), null)
            }
        })
        val reader = Reader(backgroundScope, repository, store) { fail("Unexpected logout") }
        reader.select(Tab.Boards)
        reader.open(board)
        runCurrent()
        reader.open(topic)
        runCurrent()
        reader.toggle(topic)
        runCurrent()
        reader.back()
        assertEquals(Navigation(Tab.Boards, board), reader.navigation.value)
        assertEquals(first, reader.listing.state.value.value)
        assertEquals(listOf(topic), reader.favorites.value)
        reader.toggle(topic)
        runCurrent()
        assertTrue(reader.favorites.value.isEmpty())
        reader.back()
        assertEquals(Navigation(Tab.Boards), reader.navigation.value)
        assertEquals(3, calls)
    }
}
