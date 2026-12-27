package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.ForumFailure
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.LocalQuery
import app.kf.domain.Topic
import app.kf.domain.Target
import app.kf.domain.Operation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

/** A disk lookup never grants permission to construct a network address. */
internal data class CachedPages(private val keys: Set<String> = emptySet()) {
    fun includes(topic: Long, page: Int) = "r2:$topic:$page" in keys
    fun numbers(topic: Long) = keys.mapNotNull { key ->
        if (key.startsWith("r2:$topic:")) key.substringAfterLast(':').toIntOrNull()?.takeIf { it > 0 } else null
    }.sorted()
    fun without(key: String) = CachedPages(keys - key)
    fun without(topic: Long) = CachedPages(keys.filterNotTo(mutableSetOf()) { it.startsWith("r2:$topic:") })
}

/** Tag only the initial fetch of a shared request. A cache hit produces no handoff. */
internal object Prefetch : kotlin.coroutines.AbstractCoroutineContextElement(Key) {
    object Key : kotlin.coroutines.CoroutineContext.Key<Prefetch>
}

internal class ForumRepository(
    private val scope: CoroutineScope,
    private val disk: PageStore,
    private val fetch: suspend (PageKey) -> ForumPage,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private class Flight(val task: Deferred<Result<Snapshot>>, var listeners: Int = 0)
    private val pending = mutableMapOf<String, Flight>()
    private val memory = linkedMapOf<String, Snapshot>()
    private val mutex = Mutex()
    private val indexLock = Mutex()
    private val index = MutableStateFlow(CachedPages())
    val cached = index.asStateFlow()
    private val denied = mutableSetOf<Long>()

    suspend fun refreshIndex() = indexLock.withLock { rebuildIndex() }

    private suspend fun rebuildIndex() {
        index.value = CachedPages(disk.keys().filterNotTo(mutableSetOf()) { key ->
            key.substringAfter("r2:").substringBefore(':').toLongOrNull() in denied
        })
    }

    fun cachedNumbers(id: Long) = cached.value.numbers(id)

    suspend fun search(query: LocalQuery, data: AccountData): List<Topic> =
        searchLocal(query, data, disk) { id -> indexLock.withLock { id in denied } }

    suspend fun invalidate(target: Target, verified: ForumPage.Reading? = null) = indexLock.withLock {
        val all = target.operation == Operation.Profile
        val tid = target.topic?.id ?: verified?.source?.topic?.id
        val key = verified?.let { requireNotNull(it.source) }
        if (key != null) {
            require(tid == key.topic.id && key.page > 0 && (target.operation.post || target.operation == Operation.Buy))
            require(target.operation != Operation.Buy || key.page == target.page &&
                verified.posts.singleOrNull { it.id == target.post && it.number == target.floor } != null)
        }
        fun affected(id: String) = all || id == "home" || tid != null && id.startsWith("r2:$tid:") ||
            target.board != null && id.startsWith("b:${target.board}:")
        mutex.withLock {
            // Detach first so a refresh cannot join a pre-write read, even during cancellation.
            pending.keys.filter(::affected).forEach { pending.remove(it)?.task?.cancel() }
            memory.keys.removeAll(::affected)
        }
        disk.markStale(tid, target.board, all)
        if (key != null) storeLocked(key, Snapshot(verified, now()))
    }

    /** Cache keys are lookup indices, never network routes. Keep the original page's parameters. */
    suspend fun cachedReading(id: Long, page: Int): ForumPage.Reading? {
        val key = "r2:$id:$page"
        val value = indexLock.withLock {
            if (!index.value.includes(id, page)) return null
            (lookup(key)?.page as? ForumPage.Reading).also { if (it == null) index.value = index.value.without(key) }
        }
        return value?.takeIf { it.source == null || (it.source.topic.id == id && it.source.page == page) }
    }

    private suspend fun revoke(key: PageKey.Read) = withContext(NonCancellable) {
        val prefix = "r2:${key.topic.id}:"
        indexLock.withLock {
            mutex.withLock {
                pending.filterKeys { it != key.cacheKey && it.startsWith(prefix) }.values.forEach { it.task.cancel() }
                memory.keys.removeAll { it.startsWith(prefix) }
            }
            denied += key.topic.id
            index.value = index.value.without(key.topic.id)
            disk.removeTopic(key.topic.id)
        }
    }

    suspend fun store(key: PageKey, data: ForumPage): Snapshot {
        currentCoroutineContext().ensureActive()
        val snapshot = Snapshot(data, now())
        indexLock.withLock {
            currentCoroutineContext().ensureActive()
            storeLocked(key, snapshot)
        }
        return snapshot
    }

    private suspend fun storeLocked(key: PageKey, snapshot: Snapshot) {
        if (key is PageKey.Read && key.topic.id in denied) disk.removeTopic(key.topic.id)
        disk.put(key.cacheKey, snapshot)
        currentCoroutineContext().ensureActive()
        if (key is PageKey.Read) denied -= key.topic.id
        rebuildIndex()
        mutex.withLock { remember(key.cacheKey, snapshot) }
    }

    internal suspend fun memoryPageCount() = mutex.withLock { memory.size }

    private fun remember(id: String, value: Snapshot) {
        memory.remove(id)
        memory[id] = value
        if (memory.size > 24) memory.remove(memory.keys.first())
    }

    fun pages(key: PageKey, force: Boolean = false, includeCached: Boolean = true): Flow<ForumPage> =
        snapshots(key, force, includeCached).map { it.page }

    fun snapshots(key: PageKey, force: Boolean = false, includeCached: Boolean = true, prefetch: Boolean = false): Flow<Snapshot> = flow {
        val id = key.cacheKey
        val cached = when {
            force && !includeCached -> null
            key !is PageKey.Read -> indexLock.withLock { lookup(id) }
            else -> indexLock.withLock {
                if (key.topic.id in denied) null else lookup(id).also {
                    if (it == null && index.value.includes(key.topic.id, key.page)) index.value = index.value.without(id)
                }
            }
        }
        if (cached != null) {
            if (includeCached) emit(cached)
            val ttl = when (key) {
                PageKey.Home -> 120_000L
                is PageKey.Listing -> 180_000L
                is PageKey.Read -> 600_000L
            }
            if (!force && cached.savedAt != 0L && now() - cached.savedAt in 0L until ttl) return@flow
        }
        val flight = mutex.withLock {
            pending.getOrPut(id) {
                Flight(scope.async(if (prefetch) Prefetch else kotlin.coroutines.EmptyCoroutineContext, start = CoroutineStart.LAZY) {
                    try {
                        Result.success(store(key, fetch(key)))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        if (key is PageKey.Read && e is ForumFailure && e.problem == Problem.Denied) {
                            try { revoke(key) } catch (_: ForumFailure) {
                                // Even when storage fails, the in-memory block must hide the topic.
                            }
                        }
                        // Deliver failures to every collector without cancelling sibling pages.
                        Result.failure(e)
                    }
                })
            }.also { it.listeners++ }
        }
        try {
            emit(flight.task.await().getOrThrow())
        } finally {
            withContext(NonCancellable) {
                mutex.withLock {
                    if (--flight.listeners == 0) {
                        if (pending[id] === flight) pending.remove(id)
                        flight.task.cancel()
                    }
                }
            }
        }
    }

    private suspend fun lookup(id: String): Snapshot? {
        mutex.withLock { memory[id]?.let { return it } }
        val diskValue = disk.get(id)
        return mutex.withLock { memory[id] ?: diskValue?.also { remember(id, it) } }
    }
}
