package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.readKey
import app.kf.site.matchTracking
import app.kf.site.matchReply
import app.kf.site.Resolution
import app.kf.site.faceIds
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
    private var offline = false
    private var storageBlocked = false
    private var remaining = 4
    private var refillAt = 0L

    init {
        api.recoveryRows = { library.data.value.operations.filter { it.state in setOf(ResultState.Checking,
            ResultState.Refresh, ResultState.Unverifiable) } }
        api.observedReading = { results ->
            if (scope.isActive && uid == api.viewer) library.resolve(results)
        }
        scope.launch {
            library.data.map { it.operations.filter { row -> row.eligible() } }.distinctUntilChanged().collect { wake() }
        }
        scope.launch { api.limits.collect { if (!it.challenge) wake() } }
    }

    private fun Attempt.eligible() = !checksStopped && checks < 3 && (state == ResultState.Checking || state == ResultState.Refresh && canRead())

    private fun Attempt.valid() = canRead() && (replyCheck == null || replyCheck.viewer == uid) &&
        (target.operation != Operation.Allocate || allocationOwner == uid) &&
        (mailCheck == null || mailCheck.viewer == uid) && (target.operation != Operation.Edit || target.member?.uid == uid) &&
        (target.operation.evidence !in setOf(Evidence.Unlock, Evidence.Publication) || readKey() != null)

    fun connected() {
        offline = false
        wake()
    }

    fun storageRestored() {
        if (api.limitsUnavailable) {
            val saved = library.data.value.readLimits
            val live = api.limits.value
            api.limits.value = live.copy(until = maxOf(live.until, saved.until), challenge = live.challenge || saved.challenge,
                failures = maxOf(live.failures, saved.failures))
            api.limitsUnavailable = false
        }
        storageBlocked = false
        wake()
    }

    private fun wake() {
        if (uid == null || offline || storageBlocked || task?.isActive == true) return
        task = scope.launch {
            delay(2_000)
            while (isActive && uid == api.viewer && !offline && !storageBlocked) {
                val pending = library.data.value.operations.filter { it.eligible() }.sortedBy { it.nextAt }
                if (pending.isEmpty() || api.limitsUnavailable || api.limits.value.challenge) return@launch
                val cooldown = api.cooldown
                if (cooldown > 0) { delay(cooldown); continue }
                if (busy()) { delay(2_000); continue }
                val invalid = pending.filterNot { it.valid() }
                if (invalid.isNotEmpty()) {
                    try {
                        library.resolve(invalid.map { Resolution(it, if (it.paid) ResultState.Refresh else ResultState.Unverifiable,
                            "原账号或页面标识不完整，已停止只读核验") })
                    } catch (e: Exception) { e.problem(); storageBlocked = true }
                    continue
                }
                if (remaining == 0) {
                    if (refillAt > api.now) { delay(refillAt - api.now); continue }
                    remaining = 4
                }
                val wait = pending.first().nextAt - api.now
                if (wait > 0) { delay(minOf(wait, 5_000)); continue }
                // One page per turn. Re-evaluate after yielding to foreground work.
                val first = pending.first()
                val key = first.readKey()
                val favorite = first.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                val tracking = first.target.operation == Operation.Mail
                val allocation = first.target.operation == Operation.Allocate
                val batch = pending.filter { row -> row.nextAt <= api.now && when {
                    favorite -> row.target.operation in setOf(Operation.Favorite, Operation.Unfavorite)
                    tracking -> row.target.operation == Operation.Mail
                    allocation -> row.target.operation == Operation.Allocate
                    else -> key != null && row.readKey()?.cacheKey == key.cacheKey &&
                        (row.faces != null || row.replyCheck?.smileRoot == first.replyCheck?.smileRoot)
                } }.ifEmpty { listOf(first) }
                try {
                    var reserved = emptyList<Attempt>()
                    suspend fun reserve() {
                        if (uid != api.viewer) throw ForumFailure(Problem.UnknownOwner)
                        if (reserved.isEmpty()) reserved = library.reserveChecks(batch, api.now)
                        if (reserved.isEmpty() || remaining == 0) throw ForumFailure(Problem.Changed)
                        if (--remaining == 0) refillAt = api.now + 300_000
                    }
                    if (allocation) {
                        val page = api.community(CommunityRoute(Section.Game), automatic = true, reserve = ::reserve)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return@launch
                        page.allocation?.let { points ->
                            val matching = reserved.filter { it.digest == allocationDigest(it.id, uid, points) }
                            if (matching.isNotEmpty()) library.resolve(matching.map { Resolution(it, ResultState.Satisfied,
                                "当前六项配点及两项只读属性全部符合，无法确认本次是否消耗次数") })
                        }
                    } else if (tracking) {
                        val page = api.community(CommunityRoute(Section.Tracking), automatic = true, reserve = ::reserve)
                        if (uid == api.viewer) library.resolve(matchTracking(api.recoveryRows(), page, uid))
                    } else if (favorite) {
                        val page = api.community(CommunityRoute(Section.Favorites), automatic = true, reserve = ::reserve)
                        if (uid != api.viewer) return@launch
                        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
                    } else if (key != null) {
                        val root = batch.firstNotNullOfOrNull { row ->
                            row.replyCheck?.smileRoot?.takeIf { row.faces == null && row.creation?.faceIds()?.isNotEmpty() == true }
                        }
                        if (root != null && remaining < 2) { remaining = 0; refillAt = api.now + 300_000; continue }
                        val table = root?.let { api.recoverFaces(it, uid, ::reserve) }
                        if (remaining == 0 || api.automaticPaused) continue
                        val page = api.recoverReading(key, ::reserve)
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
                            val last = api.recoverReading(next, ::reserve)
                            if (uid != api.viewer) return@launch
                            val matches = api.recoveryRows().mapNotNull { matchReply(it, listOf(page, last), uid, table) }
                            if (matches.isNotEmpty()) {
                                library.resolve(matches)
                                if (matches.any { result -> library.data.value.historyOfActions.any { it.id == result.row.id } }) {
                                    repository.store(key, page)
                                    repository.store(next, last)
                                    refresh(page)
                                    refresh(last)
                                }
                            }
                        }
                    }
                } catch (e: Exception) {
                    when (e.problem()) {
                        Problem.Expired -> { expired(); return@launch }
                        Problem.Offline -> offline = true
                        Problem.Storage, Problem.UserData -> storageBlocked = true
                        Problem.Verification, Problem.Busy -> if (api.automaticPaused) continue
                        else -> Unit
                    }
                }
                delay(10_000)
            }
        }
    }
}
