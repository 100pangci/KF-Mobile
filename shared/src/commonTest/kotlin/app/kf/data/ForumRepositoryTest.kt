package app.kf.data

import app.kf.domain.*
import app.kf.domain.Target
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ForumRepositoryTest {
    private class Disk : PageStore {
        val rows = mutableMapOf<String, Snapshot>()
        var writable = true
        override suspend fun get(key: String) = rows[key]
        override suspend fun keys() = rows.keys.toSet()
        override suspend fun markStale(topicId: Long?, boardId: Long?, all: Boolean) {
            rows.keys.filter { it.startsWith("b:$boardId:") }.forEach { rows[it] = rows.getValue(it).copy(savedAt = 0) }
        }
        override suspend fun removeTopic(topicId: Long) { rows.keys.removeAll { it.startsWith("r2:$topicId:") } }
        override suspend fun put(key: String, value: Snapshot) {
            if (!writable) throw ForumFailure(Problem.Storage)
            rows[key] = value
        }
    }
    private val key = PageKey.Listing(1)
    private val first = ForumPage.Threads(emptyList(), PageKey.Listing(1, 2))
    private val second = ForumPage.Threads(emptyList(), null)

    @Test fun verifiedWriteReplacesMemoryAndDiskAndLateReadsCannotRevertIt() = runTest {
        val read = PageKey.Read(TopicRef(2, "abc"), 3)
        val page = ForumPage.Reading("已发表", null, emptyList(), null, source = read)
        val disk = Disk()
        val gate = CompletableDeferred<Unit>()
        val entered = CompletableDeferred<Unit>()
        var calls = 0
        val repository = ForumRepository(backgroundScope, disk, {
            calls++
            entered.complete(Unit)
            withContext(NonCancellable) { gate.await() }
            page.copy(title = "旧版本")
        }) { 123L }
        val late = async { repository.pages(read).single() }
        entered.await()
        val target = Target(Operation.Reply, 1, read.topic)
        assertFailsWith<IllegalArgumentException> { repository.invalidate(target.copy(topic = TopicRef(5, "abc")), page) }
        repository.invalidate(target, page)
        gate.complete(Unit)
        late.join()
        assertTrue(late.isCancelled)
        assertEquals(page, repository.pages(read).single())
        assertEquals(page, disk.get(read.cacheKey)?.page)
        assertEquals(1, calls)
    }

    @Test fun invalidationDetachesOldFlightsWithoutCancellingAnotherBoardOrLosingTheSuccessor() = runTest {
        val disk = Disk()
        val started = CompletableDeferred<Unit>()
        val gate = CompletableDeferred<Unit>()
        var reads = 0
        val repo = ForumRepository(backgroundScope, disk, { request ->
            if (request == key && ++reads == 1) { started.complete(Unit); awaitCancellation() }
            gate.await()
            second
        }, { 9L })
        repo.store(key, first)
        val old = async { repo.pages(key, force = true, includeCached = false).single() }
        val other = async { repo.pages(PageKey.Listing(11)).single() }
        started.await()
        repo.invalidate(Target(Operation.New, board = 1))
        val successor = async(start = CoroutineStart.UNDISPATCHED) { repo.snapshots(key).toList() }
        old.join()
        assertTrue(old.isCancelled)
        val duplicate = async(start = CoroutineStart.UNDISPATCHED) { repo.pages(key, true, false).single() }
        gate.complete(Unit)
        assertEquals(listOf(Snapshot(first, 0), Snapshot(second, 9)), successor.await())
        assertEquals(second, other.await())
        assertEquals(second, duplicate.await())
        assertEquals(2, reads)
    }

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

    @Test fun rejectedWriteDoesNotPublishNewPageOrDiscardThePreviousSnapshot() = runTest {
        val disk = Disk()
        val repo = ForumRepository(backgroundScope, disk, { second })
        repo.store(key, first)
        disk.writable = false
        val events = mutableListOf<ForumPage>()
        val error = assertFailsWith<ForumFailure> { repo.pages(key, force = true).toList(events) }
        assertEquals(Problem.Storage, error.problem)
        assertEquals(listOf<ForumPage>(first), events)
        assertEquals(first, disk.get(key.cacheKey)?.page)
        assertEquals(first, repo.pages(key).single())
        disk.writable = true
        assertEquals(second, repo.pages(key, force = true, includeCached = false).single())
    }

    @Test fun memoryRetainsTheLast24WritesEvenWhenOlderPagesAreReadAgain() = runTest {
        val disk = Disk()
        val repo = ForumRepository(backgroundScope, disk, { second })
        fun listing(page: Int) = PageKey.Listing(1, page)
        for (page in 1..24) repo.store(listing(page), first)
        assertEquals(first, repo.pages(listing(1)).single())
        repo.store(listing(25), first)
        disk.rows.clear()
        for (page in 2..25) assertEquals(first, repo.pages(listing(page)).single())
        assertEquals(second, repo.pages(listing(1)).single())
    }
}
