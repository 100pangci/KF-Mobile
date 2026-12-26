package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.readKey
import app.kf.site.matchTracking
import app.kf.site.matchReply
import app.kf.site.Resolution
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Owned by one authenticated Reader. No form, inbox, action link or saved URL is dispatched here. */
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

    private fun Attempt.eligible() = !checksStopped && checks < 3 && (state == ResultState.Checking || state == ResultState.Refresh && canRead())

    private fun Attempt.valid() = canRead() && (replyCheck == null || replyCheck.viewer == uid) &&
        (mailCheck == null || mailCheck.viewer == uid) && (target.operation != Operation.Edit || target.member?.uid == uid) &&
        (target.operation.evidence !in setOf(Evidence.Unlock, Evidence.Publication) || readKey() != null)

    fun connected() {
        suspended = false
        wake()
    }

    private fun wake() {
        if (uid == null || suspended || task?.isActive == true) return
        task = scope.launch {
            delay(2_000)
            var remaining = 4
            while (isActive && uid == api.viewer && !api.automaticPaused && !suspended) {
                val pending = library.data.value.operations.filter { it.eligible() }.sortedBy { it.nextAt }
                if (pending.isEmpty()) return@launch
                if (busy()) { delay(2_000); continue }
                val invalid = pending.filterNot { it.valid() }
                if (invalid.isNotEmpty()) {
                    try {
                        library.resolve(invalid.map { Resolution(it, if (it.paid) ResultState.Refresh else ResultState.Unverifiable,
                            "原账号或页面标识不完整，已停止只读核验") })
                    } catch (e: Exception) { e.problem(); suspended = true }
                    continue
                }
                if (remaining == 0) { delay(300_000); remaining = 4; continue }
                val wait = pending.first().nextAt - nowMillis()
                if (wait > 0) { delay(minOf(wait, 5_000)); continue }
                // One page per turn. Re-evaluate after yielding to foreground work.
                val first = pending.first()
                val key = first.readKey()
                val favorite = first.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                val tracking = first.target.operation == Operation.Mail
                val batch = pending.filter { row -> when {
                    favorite -> row.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                    tracking -> row.target.operation == Operation.Mail
                    else -> key != null && row.readKey()?.cacheKey == key.cacheKey
                } }.ifEmpty { listOf(first) }
                try {
                    val reserved = library.reserveChecks(batch)
                    if (reserved.isEmpty()) continue
                    currentCoroutineContext().ensureActive()
                    if (uid != api.viewer || api.automaticPaused) return@launch
                    remaining--
                    if (tracking) {
                        val page = api.community(CommunityRoute(Section.Tracking), automatic = true)
                        if (uid == api.viewer) library.resolve(matchTracking(api.recoveryRows(), page, uid))
                    } else if (favorite) {
                        val page = api.community(CommunityRoute(Section.Favorites), automatic = true)
                        if (uid != api.viewer) return@launch
                        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
                    } else if (key != null) {
                        val page = api.recoverReading(key)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return@launch
                        if (reserved.any { row -> library.data.value.attempts.none { it.id == row.id } }) {
                            repository.store(key, page)
                            refresh(page)
                        }
                        val next = page.next
                        if (remaining > 0 && next != null && next.topic.id == key.topic.id && next.page == key.page + 1 &&
                            !busy() && !api.automaticPaused && reserved.any { row -> row.replyCheck?.let { check ->
                                check.expected == null && row.target.board == page.controls.replyBoard && page.posts.count { it.id == check.last } == 1
                            } == true }) {
                            remaining--
                            val last = api.recoverReading(next)
                            if (uid != api.viewer) return@launch
                            val matches = api.recoveryRows().mapNotNull { matchReply(it, listOf(page, last), uid) }
                            if (matches.isNotEmpty()) library.resolve(matches)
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
