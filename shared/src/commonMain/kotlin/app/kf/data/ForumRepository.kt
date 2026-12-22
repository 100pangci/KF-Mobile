package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.Clock

internal class ForumRepository(
    private val scope: CoroutineScope,
    private val disk: PageStore,
    private val fetch: suspend (PageKey) -> ForumPage,
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private class Flight(val task: Deferred<Result<ForumPage>>, var listeners: Int = 0)
    private val pending = mutableMapOf<String, Flight>()
    private val memory = linkedMapOf<String, Snapshot>()
    private val mutex = Mutex()

    suspend fun store(key: PageKey, data: ForumPage) {
        val snapshot = Snapshot(data, now())
        disk.put(key.cacheKey, snapshot)
        mutex.withLock { remember(key.cacheKey, snapshot) }
    }

    private fun remember(id: String, value: Snapshot) {
        memory.remove(id)
        memory[id] = value
        if (memory.size > 24) memory.remove(memory.keys.first())
    }

    fun pages(key: PageKey, force: Boolean = false, includeCached: Boolean = true): Flow<ForumPage> = flow {
        val id = key.cacheKey
        val cached = if (force && !includeCached) null else lookup(id)
        if (cached != null) {
            if (includeCached) emit(cached.page)
            val ttl = when (key) {
                PageKey.Home -> 120_000L
                is PageKey.Listing -> 180_000L
                is PageKey.Read -> 600_000L
            }
            if (!force && now() - cached.savedAt in 0L until ttl) return@flow
        }
        val flight = mutex.withLock {
            pending.getOrPut(id) {
                Flight(scope.async(start = CoroutineStart.LAZY) {
                    try {
                        Result.success(fetch(key).also { store(key, it) })
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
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
                        pending.remove(id)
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
