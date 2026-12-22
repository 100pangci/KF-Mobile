package app.kf.data

import app.kf.domain.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ForumRepositoryTest {
    private class Disk : PageStore {
        val rows = mutableMapOf<String, Snapshot>()
        override suspend fun get(key: String) = rows[key]
        override suspend fun put(key: String, value: Snapshot) { rows[key] = value }
    }
    private val key = PageKey.Listing(1)
    private val first = ForumPage.Threads(emptyList(), PageKey.Listing(1, 2))
    private val second = ForumPage.Threads(emptyList(), null)

    @Test fun diskThenMemoryThenRevalidation() = runTest {
        val disk = Disk()
        var requests = 0
        var time = 1L
        val repo = ForumRepository(backgroundScope, disk, { requests++; second }, { time })
        disk.put(key.cacheKey, Snapshot(first, time))
        assertEquals(first, repo.pages(key).single())
        disk.rows.clear()
        assertEquals(first, repo.pages(key).single())
        assertEquals(0, requests)
        time += 200_000
        assertEquals(listOf(first, second), repo.pages(key).toList())
        assertEquals(1, requests)
        assertEquals(second, disk.get(key.cacheKey)?.page)
    }

    @Test fun oneCancellationKeepsSharedRequestAlive() = runTest {
        var calls = 0
        val gate = CompletableDeferred<Unit>()
        val repo = ForumRepository(backgroundScope, Disk(), { calls++; gate.await(); first })
        val a = async(start = CoroutineStart.UNDISPATCHED) { repo.pages(key).single() }
        val b = async(start = CoroutineStart.UNDISPATCHED) { repo.pages(key).single() }
        a.cancelAndJoin()
        gate.complete(Unit)
        assertEquals(first, b.await())
        assertEquals(1, calls)
    }

    @Test fun lastCancellationStopsNetwork() = runTest {
        val started = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        val repo = ForumRepository(backgroundScope, Disk(), {
            started.complete(Unit)
            try { awaitCancellation() } finally { ended.complete(Unit) }
        })
        val work = launch { repo.pages(key).collect() }
        started.await()
        work.cancelAndJoin()
        ended.await()
    }

    @Test fun failureLeavesGoodDataOnDisk() = runTest {
        val disk = Disk()
        val repo = ForumRepository(backgroundScope, disk, { throw ForumFailure(Problem.Offline) })
        repo.store(key, first)
        val events = mutableListOf<ForumPage>()
        assertFailsWith<ForumFailure> { repo.pages(key, true).toList(events) }
        assertEquals(listOf<ForumPage>(first), events)
        assertEquals(first, repo.pages(key).single())
    }
}
