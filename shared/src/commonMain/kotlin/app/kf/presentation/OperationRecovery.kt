package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.Signal
import app.kf.site.MatchedPost
import app.kf.site.readKey
import app.kf.site.matchTracking
import app.kf.site.matchReply
import app.kf.site.canContinueFrom
import app.kf.site.mayNeedNeighbor
import app.kf.site.Resolution
import app.kf.site.ReadPermit
import app.kf.site.verifyCategory
import app.kf.site.continuePartition
import app.kf.site.inventoryBinding
import app.kf.site.topicIds
import app.kf.site.matchesMoveBinding
import app.kf.site.moveProof
import app.kf.site.faceIds
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Owned by one authenticated Reader. No form, inbox, action link or saved URL is dispatched here. */
internal class OperationRecovery(
    private val scope: CoroutineScope, private val library: Library, private val api: ForumClient,
    private val repository: ForumRepository, private val busy: () -> Boolean,
    private val expired: () -> Unit, private val onReply: (Attempt, MatchedPost) -> Unit = { _, _ -> },
    private val onMove: (Long, Long, CommunityPage) -> Unit = { _, _, _ -> },
    private val onDailyReward: (CommunityPage) -> Unit = {},
    private val refresh: (ForumPage.Reading) -> Unit,
) {
    private val uid = api.viewer
    private val trace = api.trace
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private var storageBlocked = false
    private var storageRetries = 0
    private val window get() = library.data.value.recoveryWindow.current(api.now)
    private val remaining get() = window.remaining

    // A batch shares the original page, at most one neighbor and one face table.
    // The consumer is serial: planning does not spend GETs or start any records.
    private inner class Plan(val row: Attempt, val root: String?) {
        val cached = root?.let(api::cachedFaces)
        val neighbor = row.replyCheck?.mayNeedNeighbor == true
        val need = if (row.target.operation == Operation.Move) 4 else
            1 + (if (neighbor) 1 else 0) + (if (root != null && cached == null) 1 else 0)
    }

    private fun plans(rows: List<Attempt>): List<Plan> {
        // Do not split a two-page batch merely because only one of its members needs
        // the shared table. An explicit single-page lookup remains independently runnable.
        fun Attempt.requiredRoot() = replyCheck?.smileRoot?.takeIf { faces == null && creation?.faceIds()?.isNotEmpty() == true }
        val tables = rows.mapNotNull { row -> row.requiredRoot()?.let { row.readKey()?.cacheKey to it } }.toMap()
        return rows.map { row ->
            val shared = if (row.replyCheck?.mayNeedNeighbor == true) tables[row.readKey()?.cacheKey] else null
            Plan(row, row.requiredRoot() ?: shared)
        }
    }

    private inner class Round {
        private var unsent: RecoveryWindow? = null
        private val held = mutableListOf<Attempt>()
        private val dispatched = mutableSetOf<String>()
        val started = mutableListOf<Attempt>()

        fun permit(rows: List<Attempt>) = object : ReadPermit {
            override suspend fun reserve() {
                if (uid != api.viewer) throw ForumFailure(Problem.UnknownOwner)
                val now = api.now
                val before = library.data.value.recoveryWindow.current(now)
                if (before.remaining == 0) throw ForumFailure(Problem.Changed)
                val fresh = rows.filterNot { it.id in dispatched }
                val slots = library.reserveChecks(fresh, now)
                held.addAll(slots)
                if (fresh.isNotEmpty() && slots.isEmpty()) throw ForumFailure(Problem.Changed)
                started.addAll(library.startChecks(slots, now, before))
                unsent = before
            }

            override fun handedOff() {
                unsent = null
                trace.record(Signal.Balance, library.data.value.recoveryWindow.remaining)
                dispatched.addAll(started.map { it.id })
            }
        }

        suspend fun finish() = withContext(NonCancellable) {
            library.finishChecks(held, dispatched, unsent)
            if (unsent != null) trace.record(Signal.Refunded)
            if (trace.token != null) for (row in started) {
                val saved = library.data.value.operations.singleOrNull { it.id == row.id } ?: continue
                trace.record(Signal.Checks, saved.checks, saved.state)
                if (saved.checks >= 3 && (saved.checksStopped || saved.state == ResultState.Unverifiable || saved.awaitingFloor))
                    trace.record(Signal.Exhausted)
                else if (!saved.eligible()) trace.record(Signal.Stopped)
            }
        }
    }

    // Match salted intent against the authenticated full list. Only a category from that list can be read.
    private suspend fun resolveCategories(rows: List<Attempt>, all: CommunityPage, round: Round) {
        val moving = rows.filter { it.target.operation == Operation.Move }
        if (!all.complete) {
            if (moving.isNotEmpty()) library.resolve(moving.map { Resolution(it, ResultState.Unverifiable, "收藏总清单不完整，无法确认目标分类") })
            return
        }
        val folders = rows.filter { it.target.operation == Operation.Folder }.mapNotNull { row ->
            all.tabs.singleOrNull { (name, route) -> (route.id ?: 0) > 0 &&
                Draft(row.target, title = name).intentDigest(Extras(), row.id) == row.digest } ?: return@mapNotNull null
            Resolution(row, ResultState.Satisfied, "完整收藏清单中已有唯一匹配的分类")
        }
        if (folders.isNotEmpty()) library.resolve(folders)
        val moves = moving.mapNotNull { row ->
            if (all.rows.none { it.topic?.ref?.id == row.target.topic?.id }) return@mapNotNull null
            val category = all.tabs.singleOrNull { (label, route) -> route.id != null &&
                row.matchesCategory(route.id, label) }?.second?.id
            category?.let { it to row }
        }
        val unavailable = moving.filterNot { row -> moves.any { it.second == row } }
        if (unavailable.isNotEmpty()) library.resolve(unavailable.map { Resolution(it, ResultState.Unverifiable, "完整清单中缺少原主题或目标分类") })
        val groups = moves.groupBy({ it.first }, { it.second })
        val pages = mutableMapOf<Long, CommunityPage>()
        suspend fun read(category: Long): CommunityPage? {
            pages[category]?.let { return it }
            if (uid != api.viewer || busy() || remaining == 0 || api.automaticPaused) return null
            val page = api.community(CommunityRoute(Section.Favorites, id = category), automatic = true,
                reserve = round.permit(emptyList()))
            if (uid != api.viewer) return null
            pages[category] = page
            return page
        }
        for ((category, batch) in groups) {
            var row = batch.singleOrNull() ?: continue
            val topic = row.target.topic?.id ?: continue
            val inventory = all.inventoryBinding(uid ?: return, row.id, topic, category)
            suspend fun conflict() = library.resolve(listOf(Resolution(row, ResultState.Unverifiable,
                "收藏清单或分类证据不一致，无法确认移动结果")))
            if (row.moveInventory != null && inventory != row.moveInventory) { conflict(); continue }
            val page = read(category) ?: return
            val prior = row.moveBefore
            if (prior != null && !all.matchesMoveBinding(prior, uid, row.id, topic, category)) continue
            if (topic !in page.topicIds) {
                if (row.partition != null) conflict()
                continue
            }
            val verified = if (row.partition != null || all.categoryChoices.size > 3 && (page.activeCategory == null || prior != null)) {
                if (inventory == null || all.categoryChoices.size !in 4..7) { conflict(); continue }
                all.continuePartition(inventory, category, page, prior != null, row.partition,
                    { progress -> row = library.checkpointMove(row, progress) }, ::read)
            } else all.verifyCategory(category, page, prior != null, ::read)
            if (uid != api.viewer) return
            if (verified != true) {
                if (verified == false && row.partition != null) conflict()
                continue
            }
            library.resolve(listOf(Resolution(row, ResultState.Satisfied, "目标分类中已有该主题", move = all.moveProof(uid, category, page))))
            if (uid == api.viewer && library.data.value.currentMove(row.id)) onMove(topic, category, all)
        }
    }

    init {
        api.recoveryRows = { library.data.value.operations.filter { row ->
            when (row.state) {
                ResultState.Checking, ResultState.Refresh, ResultState.Unverifiable -> true
                ResultState.Partial -> row.replyCheck != null || row.awaitingEdit
                ResultState.Completed -> row.awaitingFloor
                else -> false
            }
        } }
        api.publicationRows = { library.data.value.operations }
        api.observedReading = { results ->
            if (scope.isActive && uid == api.viewer) resolveReading(results)
        }
        scope.launch {
            library.data.map { it.operations.filter { row -> row.eligible() } }.distinctUntilChanged().collect { wake() }
        }
        scope.launch { api.limits.collect { if (!it.challenge) wake() } }
        // Single consumer. A signal arriving while the previous batch exits stays queued.
        scope.launch {
            for (signal in wakeups) {
                delay(2_000)
                drain()
            }
        }
    }

    private suspend fun resolveReading(results: List<Resolution>) {
        if (trace.token != null) results.forEach { trace.record(Signal.Before, state = it.row.state) }
        try { library.resolve(results) } catch (e: Exception) {
            trace.record(Signal.Storage)
            throw e
        }
        for (result in results) {
            if (trace.token != null) {
                val actual = library.data.value.operations.singleOrNull { it.id == result.row.id }
                trace.record(if (actual?.state == result.state && actual.evidenceId == result.proof && !actual.superseded)
                    Signal.After else Signal.Stale, state = actual?.state)
            }
            val match = result.reply ?: continue
            val proof = result.proof ?: continue
            scope.launch {
                if (uid != api.viewer) return@launch
                val saved = library.data.value.historyOfActions.singleOrNull {
                    it.id == result.row.id && it.target == result.row.target && it.state == result.state && it.evidenceId == proof
                } ?: return@launch
                onReply(saved, match)
            }
        }
    }

    private fun Attempt.eligible() = !checkingNow && !checksStopped && checks < 3 &&
        (state == ResultState.Checking || state == ResultState.Refresh && canRead() || (awaitingFloor || awaitingEdit) && valid())

    private fun Attempt.valid() = canRead() && (replyCheck == null || replyCheck.viewer == uid) &&
        (target.operation != Operation.Move || moveOwner == null || moveOwner == uid) &&
        (target.operation != Operation.Allocate || allocationOwner == uid) &&
        (target.operation != Operation.Claim || dailyRewardOwner == uid && recentDailyOffer()) &&
        (mailCheck == null || mailCheck.viewer == uid) && (target.operation != Operation.Edit || target.member?.uid == uid) &&
        (target.operation.evidence !in setOf(Evidence.Unlock, Evidence.Publication) || readKey() != null)

    // A relative "today" label cannot settle arbitrarily old records. Age only expires a lookup,
    // it never establishes a cycle, confirms a payment or authorizes another claim.
    private fun Attempt.recentDailyOffer(): Boolean {
        val now = api.now
        return submittedAt != null && submittedAt in (now - 600_000)..now
    }

    fun connected() {
        if (uid != api.viewer) return
        api.disconnected.value = false
        api.transportRetryAt.value = 0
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
        storageRetries = 0
        wake()
    }

    private fun wake() {
        if (uid != null) wakeups.trySend(Unit)
    }

    private suspend fun drain() {
        if (uid != null) {
            while (currentCoroutineContext().isActive && uid == api.viewer) {
                if (storageBlocked) {
                    // Recover local reservations first. A failed read that reached the transport
                    // still counts, and a local retry never grants a new network budget.
                    if (storageRetries >= 2) return
                    delay(if (storageRetries++ == 0) 5_000 else 30_000)
                    if (uid != api.viewer) return
                    try {
                        library.resumeChecks()
                        storageBlocked = false
                    } catch (e: Exception) { e.problem() }
                    continue
                }
                val pending = library.data.value.operations.filter { it.eligible() }.sortedBy { it.nextAt }
                if (pending.isEmpty()) return
                if (api.limitsUnavailable || api.limits.value.challenge || api.disconnected.value) {
                    trace.record(when {
                        api.limitsUnavailable -> Signal.Storage
                        api.limits.value.challenge -> Signal.Challenge
                        else -> Signal.Offline
                    })
                    return
                }
                val cooldown = api.cooldown
                if (cooldown > 0) { trace.record(Signal.Paused); delay(cooldown); continue }
                val retryAt = api.transportRetryAt.value
                val transportDelay = retryAt - api.now
                if (transportDelay > 0) {
                    withTimeoutOrNull(transportDelay) { api.transportRetryAt.first { it != retryAt } }
                    continue
                }
                if (busy()) { trace.record(Signal.Busy); delay(2_000); continue }
                val invalid = pending.filterNot { it.valid() }
                if (invalid.isNotEmpty()) {
                    try {
                        library.resolve(invalid.map { Resolution(it, if (it.paid) ResultState.Refresh else ResultState.Unverifiable,
                            if (it.target.operation == Operation.Claim) "无法将当前奖励状态关联到原账号和领取时段，已保留记录"
                            else "原账号或页面标识不完整，已停止只读核验") })
                    } catch (e: Exception) { e.problem(); storageBlocked = true }
                    continue
                }
                val now = api.now
                val budget = library.data.value.recoveryWindow.current(now)
                val due = plans(pending.takeWhile { it.nextAt <= now })
                val plan = due.firstOrNull { it.need <= budget.remaining }
                // Do not discard a usable last GET or keep moving the refill deadline on wakeup.
                if (due.firstOrNull() !== plan && budget.refillAt == 0L) {
                    trace.record(Signal.Need, due.first().need)
                    trace.record(Signal.Balance, budget.remaining)
                    try { library.waitForRefill(now) } catch (e: Exception) { e.problem(); storageBlocked = true }
                    continue
                }
                if (plan == null) {
                    val next = pending.getOrNull(due.size)?.nextAt ?: Long.MAX_VALUE
                    val refill = budget.refillAt.takeIf { it > now } ?: Long.MAX_VALUE
                    trace.record(if (due.isEmpty()) Signal.Wait else Signal.Refill)
                    withTimeoutOrNull(minOf(next, refill) - now) { wakeups.receive() }
                    continue
                }
                val first = plan.row
                val key = first.readKey()
                // A plain explicit lookup can share a ready table + tail batch, but must never wait for it.
                val batchPlan = if (key != null && plan.root == null && !plan.neighbor) due.firstOrNull {
                    it.root != null && it.need <= budget.remaining && it.row.readKey()?.cacheKey == key.cacheKey
                } ?: plan else plan
                val favorite = first.target.operation.evidence == Evidence.Membership
                val tracking = first.target.operation == Operation.Mail
                val allocation = first.target.operation == Operation.Allocate
                val reward = first.target.operation == Operation.Claim
                val move = if (favorite && budget.remaining == 4) due.firstOrNull { it.row.target.operation == Operation.Move }?.row else null
                val batch = due.filter { other ->
                    val row = other.row
                    when {
                        favorite && row.target.operation == Operation.Move -> row == move
                        favorite -> row.target.operation.evidence == Evidence.Membership
                        tracking -> row.target.operation == Operation.Mail
                        allocation -> row.target.operation == Operation.Allocate
                        reward -> row == first
                        else -> key != null && row.readKey()?.cacheKey == key.cacheKey &&
                            (other.root == null || other.root == batchPlan.root) &&
                            batchPlan.need + (if (other.neighbor && !batchPlan.neighbor) 1 else 0) <= budget.remaining
                    }
                }.map { it.row }.ifEmpty { listOf(first) }
                if (trace.token != null) {
                    val need = when {
                        move != null -> 4
                        !batchPlan.neighbor && batch.any { it.replyCheck?.mayNeedNeighbor == true } -> batchPlan.need + 1
                        else -> batchPlan.need
                    }
                    trace.record(Signal.Checks, first.checks)
                    trace.record(Signal.Balance, budget.remaining)
                    trace.record(Signal.Need, need)
                }
                val round = Round()
                val reserved = round.started
                val permit = round.permit(batch)
                try {
                    if (reward) {
                        val page = api.community(CommunityRoute(Section.Growth), automatic = true, reserve = permit)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return
                        val row = reserved.singleOrNull() ?: continue
                        if (page.claimedToday && row.valid()) {
                            library.resolve(listOf(Resolution(row, ResultState.Satisfied,
                                "核验时论坛显示当日已领，无法确认本次发放金额")))
                            if (uid == api.viewer && library.data.value.historyOfActions.any {
                                    it.id == row.id && it.state == ResultState.Satisfied
                                }) onDailyReward(page)
                        }
                    } else if (allocation) {
                        val page = api.community(CommunityRoute(Section.Game), automatic = true, reserve = permit)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return
                        page.allocation?.let { points ->
                            val matching = reserved.filter { it.digest == allocationDigest(it.id, uid, points) }
                            if (matching.isNotEmpty()) library.resolve(matching.map { Resolution(it, ResultState.Satisfied,
                                "当前六项配点及两项只读属性全部符合，无法确认本次是否消耗次数") })
                        }
                    } else if (tracking) {
                        val page = api.community(CommunityRoute(Section.Tracking), automatic = true, reserve = permit)
                        if (uid == api.viewer) library.resolve(matchTracking(api.recoveryRows(), page, uid, api.publicationRows()))
                    } else if (favorite) {
                        val page = api.community(CommunityRoute(Section.Favorites), automatic = true, reserve = permit)
                        if (uid != api.viewer) return
                        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
                        resolveCategories(reserved, page, round)
                    } else if (key != null) {
                        val table = batchPlan.cached ?: batchPlan.root?.let { api.recoverFaces(it, uid, permit) }
                        if (remaining == 0 || api.automaticPaused) continue
                        val page = api.recoverReading(key, permit)
                        currentCoroutineContext().ensureActive()
                        if (uid != api.viewer) return
                        val resolved = library.data.value.historyOfActions.any { saved ->
                            saved.state != ResultState.Refresh && reserved.any { row ->
                                row.id == saved.id && !saved.superseded && (!row.awaitingFloor || saved.evidenceId != null) &&
                                    (!row.awaitingEdit || saved.state in setOf(ResultState.Completed, ResultState.Satisfied) ||
                                        saved.state == ResultState.Partial && row.editCheck?.awaitingBody == true && saved.editCheck?.awaitingBody == false)
                            }
                        }
                        if (resolved) {
                            repository.store(key, page)
                            refresh(page)
                        }
                        val next = page.next
                        if (remaining > 0 && next != null && next.topic.id == key.topic.id && next.page == key.page + 1 &&
                            !busy() && !api.automaticPaused && reserved.any { row -> row.replyCheck?.let { check ->
                                row.target.board == page.controls.replyBoard && check.canContinueFrom(page)
                            } == true }) {
                            val last = api.recoverReading(next, permit)
                            if (uid != api.viewer) return
                            val matches = api.recoveryRows().mapNotNull { matchReply(it, listOf(page, last), uid, table, api.publicationRows(), trace) }
                            if (matches.isNotEmpty()) {
                                resolveReading(matches)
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
                    if (e is CancellationException) trace.record(Signal.Cancelled)
                    when (e.problem()) {
                        Problem.Expired -> { expired(); return }
                        Problem.Offline -> continue // Retry only after the transport and per-record deadlines.
                        Problem.Storage, Problem.UserData -> { trace.record(Signal.Storage); storageBlocked = true }
                        Problem.Verification, Problem.Busy -> if (api.automaticPaused) continue
                        else -> Unit
                    }
                } finally {
                    try { round.finish() } catch (e: Exception) { e.problem(); trace.record(Signal.Storage); storageBlocked = true }
                }
                if (!storageBlocked) {
                    storageRetries = 0
                    delay(10_000)
                }
            }
        }
    }
}
