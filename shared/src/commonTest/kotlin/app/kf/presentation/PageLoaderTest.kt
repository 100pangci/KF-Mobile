package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.data.PageStore
import app.kf.data.Snapshot
import app.kf.domain.*
import app.kf.domain.ForumPage.Reading
import app.kf.domain.ForumPage.Threads
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class PageLoaderTest {
    private val topic = TopicRef(12, "sample")
    private fun key(n: Int) = PageKey.Read(topic, n)
    private fun post(n: Int?, pid: Long? = null) = Post(n, null, null, emptyList(), pid?.let(PostId::Reply))
    private fun page(n: Int) = Reading("主题", null, listOf(post(n)), key(n + 1), if (n > 1) key(n - 1) else null)
    private val disk = object : PageStore {
        val entries = mutableMapOf<String, Snapshot>()
        override suspend fun get(key: String) = entries[key]
        override suspend fun keys() = entries.keys.toSet()
        override suspend fun removeTopic(topicId: Long) { entries.keys.removeAll { it.startsWith("r2:$topicId:") } }
        override suspend fun put(key: String, value: Snapshot) { entries[key] = value }
    }
    private fun TestScope.pager(fetch: suspend (Int) -> Reading): PageLoader<Reading> {
        val repo = ForumRepository(backgroundScope, disk, { fetch(it.page) }, { 900_000L })
        return PageLoader(backgroundScope, repo, { fail("Unexpected expiration") }) { it as Reading }
    }

    @Test fun oldSnapshotsRemainReadableAndNewIdsAndBothDirectionsRoundTrip() {
        val oldPage = """{"title":null,"board":null,"posts":[{"number":5,"author":null,"time":null,"content":[]}],"next":{"topic":{"id":12,"locator":"sample"},"page":3}}"""
        val old = Json.decodeFromString<Reading>(oldPage)
        assertNull(old.previous)
        assertNull(old.posts.single().id)
        assertEquals(key(3), old.next)
        val current = page(2).copy(posts = listOf(post(0).copy(id = PostId.Original), post(1, 91)))
        val restored = Json.decodeFromString<ForumPage>(Json.encodeToString<ForumPage>(current))
        assertEquals(current, restored)
    }

    @Test fun staleNeighborThenNetworkReplacesOnlyThatPageWithItsActualTimestamp() = runTest {
        val release = CompletableDeferred<Unit>()
        disk.put(key(2).cacheKey, Snapshot(page(2).copy(title = "缓存"), 5))
        val calls = mutableListOf<Int>()
        val pager = pager {
            calls += it
            if (it == 2) release.await()
            page(it)
        }
        pager.open(key(1))
        runCurrent()
        pager.prefetch(false)
        pager.next()
        runCurrent()
        val before = pager.state.value
        assertEquals(listOf(900_000L, 5L), before.pages.map { it.savedAt })
        assertEquals("缓存", before.pages.last().data.title)
        assertEquals(setOf(2), before.loading)
        pager.viewport(2)
        pager.refresh()
        release.complete(Unit)
        runCurrent()
        val after = pager.state.value
        assertEquals(listOf(1, 2), calls)
        assertEquals(900_000, after.pages.last().savedAt)
        assertSame(before.pages.first(), after.pages.first())
        assertEquals(page(2), after.value)
        assertFalse(after.busy)
    }

    @Test fun edgeFailuresAreIndependentAndBusyDoesNotLoopOnScrollOrReconnect() = runTest {
        var busy = true
        var offline = true
        val calls = mutableListOf<Int>()
        val pager = pager {
            calls += it
            if (it == 4 && busy) throw ForumFailure(Problem.Busy)
            if (it == 2 && offline) throw ForumFailure(Problem.Offline)
            page(it)
        }
        pager.open(key(3))
        runCurrent()
        pager.next()
        pager.previous()
        runCurrent()
        assertEquals(mapOf(4 to Problem.Busy, 2 to Problem.Offline), pager.state.value.failures)
        assertNull(pager.state.value.problem)
        assertEquals(page(3), pager.state.value.value)
        repeat(4) { pager.prefetch(false); pager.recoverOffline(); runCurrent() }
        assertEquals(listOf(3, 4, 2), calls)
        busy = false
        pager.retry(4)
        runCurrent()
        assertEquals(mapOf(2 to Problem.Offline), pager.state.value.failures)
        offline = false
        pager.recoverOffline()
        pager.retry(2)
        runCurrent()
        assertEquals(listOf(3, 4, 2, 4, 2), calls)
        assertEquals(listOf(2, 3, 4), pager.state.value.pages.map { it.number })
        assertTrue(pager.state.value.failures.isEmpty())
    }

    @Test fun verificationOnOneEdgeBlocksPrefetchAndReconnectOnTheOtherUntilManualSuccess() = runTest {
        val calls = mutableListOf<Int>()
        var challenged = true
        val pager = pager { number ->
            calls += number
            if (number == 4 && challenged) throw ForumFailure(Problem.Verification)
            if (number == 2 && challenged) throw ForumFailure(Problem.Offline)
            page(number)
        }
        pager.open(key(3))
        runCurrent()
        pager.next()
        runCurrent()
        repeat(3) { pager.prefetch(true); runCurrent() }
        assertEquals(listOf(3, 4), calls)
        pager.previous()
        runCurrent()
        challenged = false
        repeat(3) { pager.recoverOffline(); runCurrent() }
        assertEquals(listOf(3, 4, 2), calls)
        assertEquals(page(3), pager.state.value.value)
        pager.retry(4)
        runCurrent()
        pager.recoverOffline()
        runCurrent()
        assertEquals(listOf(3, 4, 2, 4, 2), calls)
        assertTrue(pager.state.value.failures.isEmpty())
    }

    @Test fun overlapUsesReplyIdBeforeFloorAndRetainsUnknownIndependentRows() {
        val left = page(1).copy(posts = listOf(post(null), post(8), post(9, 70)))
        val right = page(2).copy(posts = listOf(post(10, 70), post(9, 71), post(8, 68), post(null), post(null)))
        val merged = listOf(LoadedPage(key(1), left, 1), LoadedPage(key(2), right, 2)).postRows()
        assertEquals(6, merged.rows.size)
        assertEquals(3, merged.rows.count { it.item.number == null })
        assertEquals(1, merged.rows.count { it.item.id == PostId.Reply(70) })
        assertEquals(10, merged.rows.single { it.item.id == PostId.Reply(70) }.item.number)
        assertEquals(1, merged.rows.count { it.item.id == PostId.Reply(71) })
        assertEquals(merged.rows.size, merged.rows.distinctBy { it.key }.size)
        assertEquals(setOf(2), merged.boundaries)
    }

    @Test fun scrollingTheLimitedEdgeOutOfViewDoesNotRestartPrefetch() = runTest {
        val calls = mutableListOf<Int>()
        val pager = pager { n ->
            calls += n
            if (n == 5) throw ForumFailure(Problem.Busy)
            page(n)
        }
        pager.open(key(1))
        runCurrent()
        for (n in 1..4) {
            pager.viewport(n)
            pager.next()
            runCurrent()
        }
        assertEquals(Problem.Busy, pager.state.value.failures[5])
        pager.previous()
        runCurrent()
        pager.viewport(1)
        assertTrue(pager.state.value.failures.isEmpty())
        pager.viewport(3)
        pager.prefetch(false)
        runCurrent()
        assertEquals(3, pager.state.value.pages.last().number)
        pager.refresh()
        runCurrent()
        pager.prefetch(false)
        runCurrent()
        assertEquals(4, pager.state.value.pages.last().number)
        assertEquals(listOf(1, 2, 3, 4, 5, 3), calls)
    }

    @Test fun connectivityWhileCoveredRetriesOnlyTheNearestFailureOnReturn() = runTest {
        val calls = mutableListOf<Int>()
        var offline = true
        val pager = pager { n ->
            calls += n
            if (offline && n != 2) throw ForumFailure(Problem.Offline)
            page(n)
        }
        pager.open(key(2))
        runCurrent()
        pager.previous()
        pager.next()
        runCurrent()
        pager.pause()
        offline = false
        repeat(2) { pager.recoverOffline() }
        runCurrent()
        assertEquals(listOf(2, 1, 3), calls)
        pager.resume()
        runCurrent()
        assertEquals(4, calls.size)
        assertEquals(1, pager.state.value.failures.size)
        assertEquals(2, pager.state.value.focus)
    }

    @Test fun replacingAnEdgeLinkDetachesTheObsoleteRequestAndUsesTheNewLocator() = runTest {
        val release = CompletableDeferred<Unit>()
        val fresh = key(2).copy(topic = topic.copy(locator = "updated"))
        val calls = mutableListOf<PageKey>()
        val repo = ForumRepository(backgroundScope, disk, { k ->
            calls += k
            when {
                k == key(2) -> {
                    withContext(NonCancellable) { release.await() }
                    page(2).copy(title = "旧地址")
                }
                k == key(1) && calls.size > 1 -> page(1).copy(next = fresh)
                else -> page(k.page)
            }
        })
        val pager = PageLoader(backgroundScope, repo, { fail() }) { it as Reading }
        pager.open(key(1))
        runCurrent()
        pager.next()
        runCurrent()
        pager.refresh()
        runCurrent()
        assertFalse(pager.state.value.busy)
        assertEquals(fresh, pager.state.value.next)
        pager.next()
        runCurrent()
        release.complete(Unit)
        runCurrent()
        assertEquals(listOf<PageKey>(key(1), key(2), key(1), fresh), calls)
        assertEquals(fresh, pager.state.value.pages.last().key)
        assertEquals(page(2), disk.entries[fresh.cacheKey]?.page)
    }

    @Test fun gapRequiresExplicitTwoPageReviewAndStopsAtTheFirstFailure() = runTest {
        val calls = mutableListOf<Int>()
        var reject = false
        var gap = true
        val pager = pager {
            calls += it
            if (reject) throw ForumFailure(Problem.Busy)
            if (gap && it == 2) page(2).copy(posts = listOf(post(7))) else page(it)
        }
        pager.open(key(1))
        runCurrent()
        pager.next()
        runCurrent()
        assertEquals(setOf(2), pager.state.value.pages.postRows().boundaries)
        assertEquals(listOf(1, 2), calls)
        reject = true
        pager.recheck(2)
        runCurrent()
        assertEquals(listOf(1, 2, 1), calls)
        assertEquals(Problem.Busy, pager.state.value.problem)
        reject = false
        gap = false
        pager.recheck(2)
        runCurrent()
        assertEquals(listOf(1, 2, 1, 1, 2), calls)
        assertTrue(pager.state.value.pages.postRows().boundaries.isEmpty())
    }

    @Test fun samePageAfterReopeningCannotBeOverwrittenByACancelledResponse() = runTest {
        val finish = CompletableDeferred<Unit>()
        var first = true
        val pager = pager {
            if (first) {
                first = false
                withContext(NonCancellable) { finish.await() }
                page(it).copy(title = "迟到")
            } else page(it)
        }
        pager.open(key(1))
        runCurrent()
        pager.reset()
        runCurrent()
        pager.open(key(1))
        runCurrent()
        assertEquals(page(1), pager.state.value.value)
        finish.complete(Unit)
        runCurrent()
        assertEquals(page(1), pager.state.value.value)
        assertEquals(page(1), disk.entries[key(1).cacheKey]?.page)
    }

    @Test fun changingDirectionCancelsADistantPageAndProtectsTheVisibleEnd() = runTest {
        val finish = CompletableDeferred<Unit>()
        val pager = pager { n ->
            if (n == 6) withContext(NonCancellable) { finish.await() }
            page(n)
        }
        pager.open(key(1))
        runCurrent()
        for (n in 1..3) {
            pager.viewport(n)
            repeat(2) { pager.prefetch(false); runCurrent() }
        }
        pager.viewport(3, 3..4)
        pager.prefetch(false)
        runCurrent()
        assertEquals(setOf(6), pager.state.value.loading)
        pager.viewport(1, 1..3)
        runCurrent()
        assertFalse(pager.state.value.busy)
        finish.complete(Unit)
        runCurrent()
        assertEquals((1..5).toList(), pager.state.value.pages.map { it.number })
        assertEquals(page(1), pager.state.value.value)
        assertNull(disk.entries[key(6).cacheKey])
    }

    @Test fun boardWindowAlsoMovesBackwardAndRefusesForeignOrSkippedPages() = runTest {
        val board = PageKey.Listing(4)
        val pinned = Topic(topic, "置顶", pinned = true)
        var calls = 0
        val repo = ForumRepository(backgroundScope, disk, { k ->
            calls++
            val n = k.page
            Threads(listOf(pinned, Topic(TopicRef(100L + n, "sample"), "$n")),
                when (n) {
                    8 -> board.copy(boardId = 9, page = 9)
                    10 -> board.copy(page = 12)
                    else -> board.copy(page = n + 1)
                })
        })
        val pager = PageLoader(backgroundScope, repo, { fail() }) { it as Threads }
        pager.open(board)
        runCurrent()
        for (n in 1..8) {
            pager.viewport(n)
            pager.next()
            runCurrent()
            val pages = pager.state.value.pages
            assertEquals(pages.size + 1, pages.topicRows().rows.size)
            assertTrue(pages.topicRows().boundaries.isEmpty())
        }
        assertNull(pager.state.value.next)
        for (n in 7 downTo 1) {
            pager.viewport(n)
            pager.previous()
            runCurrent()
        }
        assertEquals(1, pager.state.value.focus)
        assertEquals(8, calls)
        pager.open(board.copy(page = 10))
        runCurrent()
        assertNull(pager.state.value.next)
        assertNull(pager.state.value.previous)
    }
}
