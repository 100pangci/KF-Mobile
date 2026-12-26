package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.readKey
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Owned by one authenticated Reader. Only ordinary reading and the complete favorites list are eligible. */
internal class OperationRecovery(
    private val scope: CoroutineScope, private val library: Library, private val api: ForumClient,
    private val repository: ForumRepository, private val busy: () -> Boolean,
    private val expired: () -> Unit, private val refresh: (ForumPage.Reading) -> Unit,
) {
    private val uid = api.viewer
    private var task: Job? = null
    private var suspended = false

    init {
        api.recoveryRows = { library.data.value.operations.filter { it.state in setOf(ResultState.Checking,
            ResultState.Refresh, ResultState.Unverifiable) } }
        api.observedReading = { results ->
            if (scope.isActive && uid == api.viewer) library.resolve(results)
        }
        scope.launch {
            library.data.map { it.operations.filter { row -> row.eligible() } }.distinctUntilChanged().collect { wake() }
        }
    }

    private fun Attempt.eligible() = (state == ResultState.Checking || state == ResultState.Refresh) &&
        checks < 3 && canRead() && (replyCheck == null || replyCheck.viewer == uid)

    fun connected() {
        suspended = false
        wake()
    }

    private fun wake() {
        if (uid == null || suspended || task?.isActive == true) return
        task = scope.launch {
            delay(2_000)
            while (isActive && uid == api.viewer && !api.automaticPaused && !suspended) {
                val pending = library.data.value.operations.filter { it.eligible() }.sortedBy { it.nextAt }
                if (pending.isEmpty()) return@launch
                val wait = pending.first().nextAt - nowMillis()
                if (wait > 0 || busy()) { delay(if (wait > 0) minOf(wait, 5_000) else 2_000); continue }
                // One page per turn. Re-evaluate after yielding to foreground work.
                val first = pending.first()
                val key = first.readKey()
                val favorite = first.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                val batch = pending.filter { row -> if (favorite) row.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                    else key != null && row.readKey()?.cacheKey == key.cacheKey }.ifEmpty { listOf(first) }
                try {
                    val reserved = library.reserveChecks(batch)
                    if (reserved.isEmpty()) continue
                    currentCoroutineContext().ensureActive()
                    if (favorite) {
                        val page = api.inventory().page
                        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
                    } else if (key != null) {
                        val page = api.recoverReading(key)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return@launch
                        if (reserved.any { row -> library.data.value.attempts.none { it.id == row.id } }) {
                            repository.store(key, page)
                            refresh(page)
                        }
                    }
                } catch (e: Exception) {
                    when (e.problem()) {
                        Problem.Expired -> { expired(); return@launch }
                        Problem.Offline, Problem.Storage, Problem.UserData, Problem.Verification, Problem.Busy -> suspended = true
                        else -> Unit
                    }
                }
                delay(10_000)
            }
        }
    }
}
