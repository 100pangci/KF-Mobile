package app.kf.presentation

import app.kf.data.AccountData
import app.kf.data.LibraryStore
import app.kf.data.ForumRepository
import app.kf.data.PageStore
import app.kf.data.Snapshot
import app.kf.domain.*
import app.kf.domain.Target
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderTest {
    private class Memory : PageStore, LibraryStore {
        val pages = mutableMapOf<String, Snapshot>()
        var data = AccountData(1)
        override suspend fun get(key: String) = pages[key]
        override suspend fun put(key: String, value: Snapshot) { pages[key] = value }
        override suspend fun keys() = pages.keys.toSet()
        override suspend fun removeTopic(topicId: Long) { pages.keys.removeAll { it.startsWith("r2:$topicId:") } }
        override suspend fun read() = data
        override suspend fun update(transform: (AccountData) -> AccountData) = transform(data).also { data = it }
    }

    private val board = Board(1, "示例版块", "示例")
    private val topic = Topic(TopicRef(2, "abc"), "主题一")
    private val other = Topic(TopicRef(3, "def"), "主题二")
    private val first = ForumPage.Threads(listOf(topic), PageKey.Listing(1, 2))
    private val home = ForumPage.Home(listOf(board), listOf(topic), emptyList(), emptyList())

    @Test fun reviewFromNestedDraftsReturnsThroughTheRightBoardAndReply() = runTest {
        val store = Memory()
        val repo = ForumRepository(backgroundScope, store, { key -> when (key) {
            PageKey.Home -> home
            is PageKey.Listing -> first
            is PageKey.Read -> ForumPage.Reading("示例", null, emptyList(), null)
        } })
        val reader = Reader(backgroundScope, repo, store) { fail() }
        runCurrent(); reader.open(board); runCurrent(); reader.open(topic); runCurrent()
        reader.show(Section.Drafts)
        val panel = reader.navigation.value.panel
        reader.review(Draft(Target(Operation.New, board = 9), pending = true)); runCurrent()
        assertEquals(9L, reader.navigation.value.board?.id)
        reader.open(other); runCurrent(); reader.followBoard(PageKey.Listing(11), "站内链接"); runCurrent()
        reader.back(); runCurrent(); assertEquals(other, reader.navigation.value.topic)
        reader.back(); reader.back(); runCurrent(); assertSame(panel, reader.navigation.value.panel)
        reader.back(); runCurrent(); assertEquals(topic, reader.navigation.value.topic)
        reader.back(); runCurrent(); assertEquals(board, reader.navigation.value.board)
        reader.back(); runCurrent(); assertTrue(reader.navigation.value.atRoot)
    }

    @Test fun reopeningSearchKeepsMergedResultsWithoutNetworkOrDuplicateTopics() = runTest {
        val store = Memory()
        var calls = 0
        val repo = ForumRepository(backgroundScope, store, { calls++; home })
        val reader = Reader(backgroundScope, repo, store) { fail() }
        runCurrent(); reader.show(Section.Local)
        reader.show(CommunityRoute(Section.Results), CommunityPage(rows = listOf(Entry("一", topic = topic))))
        reader.navigation.value.panel!!.append(CommunityPage(rows = listOf(Entry("重复", topic = topic), Entry("二", topic = other))))
        reader.back(); reader.reopenResults(); runCurrent()
        assertEquals(listOf(topic, other), reader.navigation.value.panel!!.state.value.page!!.rows.map { it.topic })
        reader.back()
        assertNotNull(reader.lastResults.value)
        assertTrue(store.data.searches.isEmpty())
        reader.forgetSearches(); reader.reopenResults(); runCurrent()
        assertNull(reader.lastResults.value)
        assertEquals(Section.Local, reader.navigation.value.panel?.route?.section)
        assertEquals(1, calls)
    }

    @Test fun localSearchDoesNotFetchOrDuplicateAndReturnsThroughNestedPanels() = runTest {
        val store = Memory()
        store.data = AccountData(1, bookmarks = listOf(topic), history = listOf(app.kf.data.Visit(topic, 1)))
        var calls = 0
        val repo = ForumRepository(backgroundScope, store, { key ->
            calls++
            if (key == PageKey.Home) home else ForumPage.Reading("主题", null, emptyList(), null)
        })
        val reader = Reader(backgroundScope, repo, store) { fail() }
        runCurrent()
        reader.show(Section.Local)
        val frame = reader.navigation.value.panel!!
        frame.keyword = "主题"
        assertNull(frame.state.value.page)
        frame.search(); frame.search(); frame.cancel(); runCurrent()
        assertNull(frame.state.value.page)
        frame.search(); frame.state.first { !it.loading }
        assertEquals(1, frame.state.value.page?.rows?.size)
        frame.search(); runCurrent(); assertEquals(1, frame.state.value.version)
        frame.keyword = "不存在"; frame.search(); frame.state.first { !it.loading }
        assertTrue(frame.state.value.page!!.rows.isEmpty())
        assertEquals(1, calls)
        reader.open(topic); runCurrent()
        reader.show(CommunityRoute(Section.Member, MemberRef(8))); runCurrent()
        val profile = reader.navigation.value.panel
        reader.show(CommunityRoute(Section.Local, MemberRef(8))); runCurrent()
        reader.open(other); runCurrent(); reader.back(); reader.back()
        assertSame(profile, reader.navigation.value.panel)
        reader.back(); runCurrent(); assertEquals(topic, reader.navigation.value.topic)
        reader.back(); assertSame(frame, reader.navigation.value.panel)
        assertEquals("不存在", frame.keyword)
        reader.back(); assertEquals(Navigation(), reader.navigation.value)
    }

    @Test fun switchingFiltersCancelsLateDataAndRestoresOnlyTheSelectedWindow() = runTest {
        val store = Memory()
        val delayed = CompletableDeferred<Unit>()
        val category = BoardFilter(4)
        val order = BoardFilter(order = BoardOrder.Replied)
        val base = first.copy(options = listOf(BoardOption("分类", category), BoardOption("排序", order)))
        val repo = ForumRepository(backgroundScope, store, { key ->
            when (key) {
                PageKey.Home -> home
                is PageKey.Read -> ForumPage.Reading("例", null, emptyList(), null)
                is PageKey.Listing -> when (key.filter) {
                    category -> { withContext(NonCancellable) { delayed.await() }; base }
                    order -> base.copy(topics = listOf(other)) // Deliberately supplies an unfiltered neighbour.
                    else -> base
                }
            }
        })
        val reader = Reader(backgroundScope, repo, store) { fail() }
        reader.open(board); runCurrent()
        reader.filterBy(category); runCurrent()
        reader.filterBy(order); runCurrent()
        delayed.complete(Unit); runCurrent()
        assertNull(reader.listing.state.value.next)
        assertEquals(other, reader.listing.state.value.value?.topics?.single())
        assertFalse(store.pages.containsKey(PageKey.Listing(1, filter = category).cacheKey))
        reader.open(other); runCurrent(); reader.back()
        assertEquals(order, reader.navigation.value.filter)
        reader.filterBy(BoardFilter()); runCurrent()
        assertEquals(base, reader.listing.state.value.value)
    }

    @Test fun additionsCompareTopicIdsAcrossDifferentFeedsWithoutGuessingReplyCounts() = runTest {
        val store = Memory()
        var result = home
        val reader = Reader(backgroundScope, ForumRepository(backgroundScope, store, { result }), store) { fail() }
        runCurrent()
        assertTrue(reader.feedAdditions.value.isEmpty())
        result = home.copy(feed = listOf(other, topic.copy(title = "改名", replies = 99)))
        reader.home.refresh()
        runCurrent()
        assertEquals(setOf(3L), reader.feedAdditions.value)
        result = home.copy(feed = listOf(topic, other))
        reader.home.refresh()
        runCurrent()
        assertTrue(reader.feedAdditions.value.isEmpty())
    }

    private fun page(vararg numbers: Int?, next: Int? = null, title: String = topic.title) = ForumPage.Reading(
        title, board.title, numbers.map { Post(it, null, null, emptyList()) }, next?.let { PageKey.Read(topic.ref, it) },
    )

    @Test fun refreshingTheThirdPagePreservesBothNeighborsAndUnknownRows() = runTest {
        val store = Memory()
        val requests = mutableListOf<Int>()
        var offline = false
        val reader = Reader(backgroundScope, ForumRepository(backgroundScope, store, { key ->
            if (key !is PageKey.Read) return@ForumRepository home
            requests += key.page
            if (offline) throw ForumFailure(Problem.Offline)
            when (key.page) {
                1 -> page(0, 1, next = 2, title = if (requests.size == 1) "旧标题" else "新标题")
                2 -> page(1, 2, null, next = 3)
                3 -> if (requests.size == 3) page(2, null, 4, 5) else page(2, null, 4, 5, 6, title = "新标题")
                else -> fail("Unexpected page")
            }
        }), store) { fail("Unexpected logout") }

        reader.open(topic)
        runCurrent()
        repeat(2) { reader.reading.next(); runCurrent() }
        reader.reading.viewport(3)
        val state = reader.reading.state
        val merged = state.value.pages
        assertEquals(listOf(0, 1, 2, null, null, 4, 5), merged.postRows().rows.map { it.item.number })
        assertEquals(listOf(1, 2, 3), requests)

        offline = true
        reader.reading.refresh()
        runCurrent()
        assertEquals(Problem.Offline, state.value.problem)
        assertEquals(merged, state.value.pages)
        offline = false
        reader.recoverOfflinePages()
        reader.reading.refresh() // The same in-flight request satisfies both events.
        runCurrent()
        assertNull(state.value.problem)
        assertEquals(merged.take(2), state.value.pages.take(2))
        assertEquals(page(2, null, 4, 5, 6, title = "新标题"), state.value.value)
        assertEquals(3, state.value.focus)
        assertEquals(listOf(1, 2, 3, 3, 3), requests)
        assertTrue((1..3).all { PageKey.Read(topic.ref, it).cacheKey in store.pages })
    }

    @Test fun aHundredPagesForwardAndBackUseFiveContentPagesAndNoRepeatNetwork() = runTest {
        val store = Memory()
        val requests = mutableListOf<Int>()
        val repo = ForumRepository(backgroundScope, store, { key ->
            if (key !is PageKey.Read) return@ForumRepository home
            requests += key.page
            val posts = List(10) { index -> Post((key.page - 1) * 10 + index, null, null, emptyList()) }
            val next = if (key.page < 100) key.copy(page = key.page + 1) else null
            val previous = if (key.page > 1) key.copy(page = key.page - 1) else null
            ForumPage.Reading(topic.title, null, posts, next, previous)
        })
        val reader = Reader(backgroundScope, repo, store) { fail("Unexpected logout") }
        reader.open(topic)
        runCurrent()
        val pager = reader.reading
        val windows = mutableListOf<IntRange>()
        for (direction in listOf(1..100, 99 downTo 1)) for (number in direction) {
            pager.viewport(number)
            repeat(2) {
                pager.prefetch(backwards = direction.step < 0)
                runCurrent()
            }
            val state = pager.state.value
            val range = maxOf(1, number - 2)..minOf(100, number + 2)
            windows += range
            assertEquals(number, state.focus)
            assertEquals(range.toList(), state.pages.map { it.number })
            assertEquals((number - 1) * 10, state.value?.posts?.first()?.number)
            val posts = state.pages.postRows().rows
            assertEquals(((range.first - 1) * 10 until range.last * 10).toList(), posts.map { it.item.number })
            assertTrue(posts.size <= 50)
            assertTrue(repo.memoryPageCount() <= 24)
            if (number == 100) assertNull(state.next)
        }
        assertEquals(199, windows.size)
        assertEquals((1..100).toList(), requests)
        assertEquals(24, repo.memoryPageCount())
        assertNull(pager.state.value.previous)
        reader.back()
        assertNull(reader.reading.state.value.value)
    }

    @Test fun latePageAfterBackCannotReplaceTheNextTopic() = runTest {
        val store = Memory()
        val finish = CompletableDeferred<Unit>()
        val started = CompletableDeferred<Unit>()
        val reader = Reader(backgroundScope, ForumRepository(backgroundScope, store, { key ->
            when (key) {
                PageKey.Home -> home
                PageKey.Read(topic.ref) -> {
                    started.complete(Unit)
                    withContext(NonCancellable) { finish.await() }
                    page(0)
                }
                PageKey.Read(other.ref) -> page(0, 1, title = other.title)
                else -> fail("Unexpected request")
            }
        }), store) { fail("Unexpected logout") }
        reader.open(topic)
        started.await()
        reader.back()
        reader.open(other)
        runCurrent()
        val current = reader.reading.state.value
        assertEquals(other.title, current.value?.title)
        finish.complete(Unit)
        runCurrent()
        assertEquals(current, reader.reading.state.value)
        assertEquals(other, reader.navigation.value.topic)
        assertNull(store.pages[PageKey.Read(topic.ref).cacheKey])
    }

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
        reader.listing.next()
        runCurrent()
        val state = reader.listing.state
        assertEquals(listOf(topic, other), state.value.pages.topicRows().rows.map { it.item })
        offline = true
        reader.listing.refresh()
        runCurrent()
        assertEquals(Problem.Offline, state.value.problem)
        assertEquals(listOf(topic, other), state.value.pages.topicRows().rows.map { it.item })
        offline = false
        reader.recoverOfflinePages()
        runCurrent()
        assertNull(state.value.problem)
        assertEquals(first, state.value.value)
        assertEquals(listOf(topic, other), state.value.pages.topicRows().rows.map { it.item })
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
        runCurrent()
        reader.select(Tab.Boards)
        reader.open(board)
        runCurrent()
        reader.open(topic)
        runCurrent()
        reader.library.toggle(topic)
        runCurrent()
        reader.back()
        assertEquals(Navigation(Tab.Boards, board), reader.navigation.value)
        assertEquals(first, reader.listing.state.value.value)
        assertEquals(listOf(topic), reader.favorites.value)
        reader.library.toggle(topic)
        runCurrent()
        assertTrue(reader.favorites.value.isEmpty())
        reader.back()
        assertEquals(Navigation(Tab.Boards), reader.navigation.value)
        assertEquals(3, calls)
    }
}
