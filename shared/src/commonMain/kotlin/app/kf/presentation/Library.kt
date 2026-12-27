package app.kf.presentation

import app.kf.data.*
import app.kf.domain.Extras
import app.kf.domain.Operation
import app.kf.domain.Receipt
import app.kf.domain.Board
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.domain.Draft
import app.kf.domain.keepsOriginalsOnly
import app.kf.site.canOwnTracking
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/** One writer per account. A page arriving in the background never creates a visit. */
internal class Library(
    private val scope: CoroutineScope,
    private val store: LibraryStore,
    private val warn: (Problem) -> Unit,
) {
    private val lock = Mutex()
    private val profile = MutableStateFlow(AccountData(1))
    val data = profile.asStateFlow()
    private val images = MutableStateFlow(ImagePolicy.TextOnly)
    val imagePolicy = images.asStateFlow()
    private val saved = MutableStateFlow<List<Topic>>(emptyList())
    val favorites = saved.asStateFlow()
    private val failure = MutableStateFlow<Problem?>(null)
    val problem = failure.asStateFlow()
    private data class Stop(val topic: Topic, val position: ReadingPosition, val recording: Recording)
    private var pending: Stop? = null
    private var timer: Job? = null

    init { write {
        val data = store.read().migrateDrafts()
        if (data.operations.any { it.checkingNow } || data.attempts.any { it.state == ResultState.Prepared || it.state == ResultState.Unknown })
            store.update { it.migrateDrafts().recoverInterrupted() } else data
    } }

    fun reload() = write {
        if (unsettled.isNotEmpty() || refund != null) settleChecks()
        store.read().migrateDrafts()
    }

    fun toggle(topic: Topic) = write {
        store.set(topic, saved.value.none { it.ref.id == topic.ref.id })
    }

    fun setRecording(enabled: Boolean) {
        if (!enabled) discard()
        write { store.update { it.copy(preferences = it.preferences.copy(recordHistory = enabled)) } }
    }

    fun setImages(policy: ImagePolicy) = write {
        store.update { it.copy(preferences = it.preferences.copy(images = policy)) }
    }

    fun rememberSearch(term: String) {
        if (term.isBlank()) return
        write { store.update { data ->
            if (!data.preferences.recordHistory) data else data.copy(searches = (listOf(term) + data.searches).distinct().take(12))
        } }
    }

    fun clearSearches() = write { store.update { it.copy(searches = emptyList()) } }

    fun visit(board: Board) = write { store.update { it.visit(board) } }
    fun pin(board: Board, pinned: Boolean) = write { store.update { it.pin(board, pinned) } }
    fun moveBoard(id: Long, direction: Int) = write { store.update { it.moveBoard(id, direction) } }
    fun removeRecent(id: Long) = write {
        store.update { data -> data.copy(recentBoards = data.recentBoards.filterNot { it.id == id }) }
    }

    fun removeBookmarks(ids: Set<Long>) = write {
        store.update { data -> data.withBookmarks(data.bookmarks.filterNot { it.ref.id in ids }) }
    }

    fun importTopics(topics: List<Topic>) = write {
        store.update { data -> data.withBookmarks((data.bookmarks + topics).distinctBy { it.ref.id }) }
    }

    suspend fun syncBookmarks(topics: List<Topic>, complete: Boolean) = lock.withLock {
        val updated = store.update { original ->
            var data = original.syncBookmarks(topics, complete)
            if (complete) for (row in data.attempts) {
                val id = row.target.topic?.id ?: continue
                if (row.state == ResultState.Prepared || row.target.operation !in setOf(Operation.Favorite, Operation.Unfavorite)) continue
                if ((id in data.confirmedBookmarks) == (row.target.operation == Operation.Favorite)) {
                    data = data.replaceRecord(row, row.copy(state = ResultState.Satisfied, checkingNow = false, checkedAt = nowMillis(), reason = "完整收藏清单已符合目标"))
                }
            }
            data
        }
        profile.value = updated
        saved.value = updated.bookmarks
    }

    fun forget(id: Long?) = forgetTopics(id?.let { setOf(it) })

    fun forgetTopics(ids: Set<Long>?) {
        if (ids == null || pending?.topic?.ref?.id in ids) discard()
        write { store.update { it.forgetTopics(ids) } }
    }

    fun observed(topic: Topic, position: ReadingPosition, recording: Recording = Recording.Normal, onSettledPreview: () -> Unit = {}) {
        if (!profile.value.preferences.recordHistory || recording == Recording.AfterScroll) return
        if (pending?.topic?.ref?.id != topic.ref.id) flush()
        pending = Stop(topic, position, recording)
        timer?.cancel()
        timer = scope.launch {
            // A brief detour should not replace the source, but a long stop is a real visit.
            delay(if (recording == Recording.Preview) 5_000 else 750)
            if (recording == Recording.Preview) onSettledPreview()
            commit()
        }
    }

    private fun discard() {
        timer?.cancel()
        timer = null
        pending = null
    }

    fun flush() {
        if (pending?.recording == Recording.Preview) discard() else commit()
    }

    suspend fun awaitWrites() = lock.withLock { }

    suspend fun saveDraft(draft: Draft, remove: Boolean = false) = lock.withLock {
        require(draft.target.operation.writing && !draft.pending)
        val updated = store.update { data ->
            val rest = data.drafts.filterNot { it.target.key == draft.target.key }
            data.copy(drafts = if (remove) rest else listOf(draft) + rest)
        }
        profile.value = updated
    }

    suspend fun begin(attempt: Attempt, draft: Draft, extras: Extras = Extras(), acknowledged: Boolean = false,
                      moveLabel: String? = null) = lock.withLock {
        val prepared = attempt.copy(state = ResultState.Prepared, submittedAt = null)
        profile.value = store.update { original ->
            val data = original.migrateDrafts()
            if (data.claimBlocked(draft.target) || data.duplicate(draft, extras, moveLabel) != null ||
                !acknowledged && data.riskFor(draft, extras)) throw app.kf.domain.ForumFailure(Problem.UserData)
            val drafts = if (draft.target.operation.writing) listOf(draft) + data.drafts.filterNot { it.target.key == draft.target.key } else data.drafts
            data.copy(attempts = data.attempts + prepared, drafts = drafts)
        }
        try {
            profile.value = store.update { data ->
                check(data.attempts.single { it.id == attempt.id } == prepared)
                val sending = if (attempt.target.operation == Operation.Edit) {
                    val last = data.operations.filter { it.covers(attempt.target) }.maxOf { it.editOrder }
                    attempt.copy(editOrder = last + 1)
                } else if (attempt.target.operation == Operation.Move) {
                    val prior = data.operations.filter { it.covers(attempt.target) && it.state != ResultState.Prepared }
                    val last = prior.maxOfOrNull { it.moveOrder } ?: 0L
                    check(last in 0 until Long.MAX_VALUE)
                    // An old row already on disk preceded this dispatch. Never order two legacy rows.
                    attempt.copy(moveOrder = last + 1, priorMoves = prior.filter {
                        it.moveOrder == 0L && !it.superseded && it.state in setOf(ResultState.Unknown, ResultState.Checking, ResultState.Unverifiable)
                    }.mapTo(mutableSetOf()) { it.id })
                } else attempt
                data.replaceRecord(prepared, sending).copy(drafts = data.drafts.filterNot { it == draft })
            }
        } catch (e: Exception) {
            // The caller cannot dispatch until begin returns. Only retire the exact preparation,
            // never an ambiguous write, a later edit or another operation on the same target.
            if (e.problem() == Problem.Storage && !retirePreparation(prepared)) scope.launch {
                for (wait in listOf(5_000L, 30_000L)) {
                    delay(wait)
                    if (lock.withLock { retirePreparation(prepared) }) break
                }
            }
            throw e
        }
    }

    private suspend fun retirePreparation(prepared: Attempt): Boolean = try {
        profile.value = store.update { data ->
            data.replaceRecord(prepared, prepared.copy(state = ResultState.NotSent, reason = "发送前保存失败，未提交"))
        }
        true
    } catch (e: Exception) {
        e.problem()
        false
    }

    suspend fun resumeChecks() = lock.withLock {
        if (unsettled.isNotEmpty() || refund != null) settleChecks()
        profile.value = store.read().migrateDrafts()
    }

    // A reservation belongs to this Reader only. It expires automatically on process death.
    private val held = mutableSetOf<String>()
    private val unsettled = mutableMapOf<String, Pair<Attempt, Boolean>>()
    suspend fun reserveChecks(rows: List<Attempt>, now: Long = nowMillis()): List<Attempt> = lock.withLock {
        val current = profile.value.operations.associateBy { it.id }
        rows.filter { row -> current[row.id] == row && !row.checkingNow && !row.checksStopped && row.checks < 3 &&
            row.nextAt <= now && (row.state in setOf(ResultState.Checking, ResultState.Refresh) || row.awaitingFloor || row.awaitingEdit) && held.add(row.id) }
    }

    suspend fun waitForRefill(now: Long) = lock.withLock {
        profile.value = store.update { it.copy(recoveryWindow = it.recoveryWindow.current(now).waiting(now)) }
    }

    suspend fun startChecks(rows: List<Attempt>, now: Long, window: RecoveryWindow? = null): List<Attempt> = lock.withLock {
        val started = rows.associate { row ->
            check(row.id in held)
            row.id to row.copy(checkingNow = true, checks = row.checks + 1, checkedAt = now,
                nextAt = now + if (row.checks == 0) 30_000 else 300_000)
        }
        profile.value = store.update { data ->
            if (!data.operations.containsAll(rows)) throw app.kf.domain.ForumFailure(Problem.Changed)
            // Persist one provisional GET with its records, never the maximum cost of a plan.
            if (window != null && data.recoveryWindow.current(now) != window) throw app.kf.domain.ForumFailure(Problem.Changed)
            data.copy(attempts = data.attempts.map { started[it.id] ?: it }, historyOfActions = data.historyOfActions.map { started[it.id] ?: it },
                recoveryWindow = window?.charge(now) ?: data.recoveryWindow)
        }
        started.values.toList()
    }

    private var refund: RecoveryWindow? = null
    suspend fun finishChecks(rows: List<Attempt>, handedOff: Set<String>, unsent: RecoveryWindow? = null) = lock.withLock {
        if (unsent != null) refund = unsent
        for (row in rows) {
            held.remove(row.id)
            if (profile.value.operations.any { it.id == row.id && it.checkingNow }) unsettled[row.id] = row to (row.id in handedOff)
        }
        if (unsettled.isNotEmpty() || refund != null) settleChecks()
    }

    // Keep the dispatch decision until the store acknowledges it, even after a transient failure.
    private suspend fun settleChecks() {
        profile.value = store.update { data ->
            fun settle(row: Attempt): Attempt {
                val (previous, sent) = unsettled[row.id] ?: return row
                if (!row.checkingNow || previous.checks + 1 != row.checks) return row
                return if (sent) row.afterCheck() else previous.copy(archived = row.archived)
            }
            data.copy(attempts = data.attempts.map(::settle), historyOfActions = data.historyOfActions.map(::settle),
                recoveryWindow = refund ?: data.recoveryWindow)
        }
        refund = null
        unsettled.clear()
    }

    suspend fun checkpointMove(row: Attempt, progress: CategoryProgress): Attempt = lock.withLock {
        require(row.target.operation == Operation.Move && row.checkingNow)
        val saved = row.copy(partition = progress)
        profile.value = store.update { data ->
            if (row !in data.attempts) throw app.kf.domain.ForumFailure(Problem.Changed)
            data.replaceRecord(row, saved)
        }
        saved
    }

    suspend fun resolve(results: List<app.kf.site.Resolution>) = lock.withLock {
        profile.value = store.update { original ->
            var data = original.migrateDrafts()
            for ((row, state, reason, proof, reply, move) in results) {
                if (proof != null && (results.count { it.proof == proof } != 1 || data.historyOfActions.any { it.id != row.id && it.ownsProof(proof) })) continue
                val current = data.operations.singleOrNull { it.id == row.id } ?: continue
                if (current.target.operation == Operation.Mail && state == ResultState.Accepted &&
                    (proof == null || !current.canOwnTracking(proof, data.operations))) continue
                if (current.target.operation == Operation.Claim && state == ResultState.Satisfied &&
                    (!current.checkingNow || !current.canRead() || data.attempts.any { other ->
                        other.id != current.id && other.dailyRewardOwner == current.dailyRewardOwner &&
                            other.state in setOf(ResultState.Unknown, ResultState.Checking)
                    })) continue
                if (current.superseded) continue
                // A read started before a subsequent edit cannot establish the current version.
                if (current.target.operation == Operation.Edit && data.operations.any {
                    it.covers(current.target) && it.editOrder > current.editOrder &&
                        it.state !in setOf(ResultState.Prepared, ResultState.NotSent, ResultState.Rejected)
                }) continue
                val supplement = current.awaitingEdit && proof == null && (state in setOf(ResultState.Completed, ResultState.Satisfied) ||
                    state == ResultState.Partial && current.editCheck?.awaitingBody == true) ||
                    proof != null && (current.state == ResultState.Partial && (current.evidenceId == null || current.evidenceId == proof) ||
                    current.awaitingFloor && state == ResultState.Completed && proof == reply?.link?.evidenceId())
                if (current.copy(archived = row.archived) != row || !supplement && current.state !in setOf(ResultState.Checking, ResultState.Refresh, ResultState.Unverifiable)) continue
                val stopped = state == ResultState.Unverifiable || state == ResultState.Refresh ||
                    state == ResultState.Partial && current.target.operation == Operation.Edit && current.editCheck?.issued.isNullOrEmpty()
                data = data.replaceRecord(current, current.copy(state = state, reason = reason, checkedAt = nowMillis(), evidenceId = proof,
                    archived = current.archived || stopped, checksStopped = stopped, checkingNow = false, partition = null,
                    editCheck = current.editCheck?.copy(awaitingBody = false),
                    creation = row.creation.takeIf { stopped || row.origin != "1.2.1" || state == ResultState.Partial }), move)
            }
            data
        }
    }

    fun archive(rows: List<Attempt>) = write {
        val selected = rows.associateBy { it.id }
        store.update { data ->
            fun archive(row: Attempt) = if (row.target == selected[row.id]?.target && row.state != ResultState.Prepared) row.copy(archived = true) else row
            data.copy(attempts = data.attempts.map(::archive), historyOfActions = data.historyOfActions.map(::archive))
        }
    }

    /** A result is durable before any cache or navigation work. A stale callback cannot recreate an ID. */
    suspend fun finish(attempt: Attempt, outcome: Receipt = Receipt.Confirmed, rejected: Draft? = null,
                       partial: String? = null, evidence: String? = null, currentOnly: Boolean = false,
                       move: VerifiedMove? = null) = lock.withLock {
        val proof = evidence.takeUnless { attempt.target.operation == Operation.Edit }
        // New image edits always checkpoint a check before dispatch. Losing it while
        // classifying the receipt denotes a conflict, not an old record without this field.
        val invalidEdit = attempt.target.operation == Operation.Edit && attempt.editCheck == null &&
            attempt.creation?.let { it.files > 0 || it.keepsOriginalsOnly } == true
        val state = when (outcome) {
            Receipt.Confirmed -> when {
                partial != null -> ResultState.Partial
                currentOnly || attempt.target.operation == Operation.Buy && !attempt.paid -> ResultState.Satisfied
                else -> ResultState.Completed
            }
            Receipt.Accepted -> ResultState.Accepted
            Receipt.Moderated -> ResultState.Moderated
            Receipt.Paid -> ResultState.Refresh
            is Receipt.Rejected -> ResultState.Rejected
            Receipt.Unknown -> if (!invalidEdit && attempt.canRead()) ResultState.Checking else ResultState.Unverifiable
        }
        val resolved = attempt.copy(state = state, checkedAt = nowMillis(), paid = attempt.paid || outcome == Receipt.Paid,
            archived = attempt.archived || state == ResultState.Unverifiable, evidenceId = proof,
            checksStopped = attempt.checksStopped || state == ResultState.Unverifiable && invalidEdit ||
                state == ResultState.Partial && attempt.editCheck?.let { !it.awaitingBody && it.issued.isEmpty() } == true,
            nextAt = nowMillis() + if (attempt.dailyRewardOwner != null) 0 else 15_000,
            creation = attempt.creation.takeIf { outcome == Receipt.Unknown || attempt.origin != "1.2.1" || partial != null ||
                outcome == Receipt.Confirmed && attempt.replyCheck != null && proof == null },
            reason = partial ?: when (outcome) {
                Receipt.Paid -> "已收到付款回执，尚未加载正文，不会再次付款"
                Receipt.Accepted -> "已收到受理证据，不代表送达或已读"
                Receipt.Moderated -> "已提交，等待版主审核"
                is Receipt.Rejected -> outcome.reason ?: "本次操作被拒绝"
                Receipt.Unknown -> if (state == ResultState.Checking) "等待只读复查" else attempt.missingReason()
                Receipt.Confirmed -> when {
                    attempt.target.operation == Operation.Claim -> "论坛确认本次领取成功"
                    attempt.target.operation == Operation.Equip -> "装备完毕"
                    state == ResultState.Satisfied && attempt.target.operation == Operation.Edit -> "本人原楼当前内容符合编辑，未取得独立编辑回执"
                    state == ResultState.Satisfied && attempt.target.operation == Operation.Move -> "指定分类中已有该主题"
                    state == ResultState.Satisfied -> "本楼已可读，不能据此推断扣款"
                    else -> "已取得业务回执或唯一匹配结果"
                }
            })
        profile.value = store.update { original ->
            val data = original.migrateDrafts()
            val current = data.operations.singleOrNull { it.id == attempt.id } ?: return@update data
            if (current.superseded) return@update data
            val upgrade = outcome == Receipt.Confirmed && when (current.state) {
                ResultState.Accepted -> attempt.target.operation == Operation.Mail
                ResultState.Partial -> attempt.target.operation.post
                ResultState.Refresh -> attempt.target.operation == Operation.Buy
                ResultState.Completed -> attempt.target.operation.post && current.evidenceId == null && proof != null
                else -> false
            }
            if (current.target != attempt.target || !upgrade && current.state != ResultState.Unknown &&
                !(outcome == Receipt.Confirmed && current.state in setOf(ResultState.Checking, ResultState.Unverifiable))) return@update data
            if (proof != null && current.target.operation == Operation.Mail &&
                (proof.startsWith("tracking/") && !current.canOwnTracking(proof, data.operations) ||
                    data.operations.any { it.id != current.id && it.ownsProof(proof) })) {
                if (current.state == ResultState.Accepted) return@update data
                return@update data.replaceRecord(current, current.copy(
                    state = if (current.canRead()) ResultState.Checking else ResultState.Unverifiable,
                    archived = !current.canRead(), nextAt = resolved.nextAt, reason = "同名发送记录无法唯一归属"))
            }
            if (proof != null && data.historyOfActions.any { it.ownsProof(proof) && it.id != current.id })
                throw app.kf.domain.ForumFailure(Problem.Changed)
            val paid = current.paid || resolved.paid
            val updated = data.replaceRecord(current, resolved.copy(archived = resolved.archived || current.archived, paid = paid,
                checks = current.checks, editOrder = current.editOrder, moveOrder = current.moveOrder,
                moveOwner = current.moveOwner, priorMoves = current.priorMoves,
                state = if (paid && outcome == Receipt.Confirmed) ResultState.Completed else state,
                reason = if (paid && outcome == Receipt.Confirmed) "已付款，正文已恢复" else resolved.reason), move)
            if (rejected == null || !rejected.target.operation.writing) updated
            else updated.copy(drafts = listOf(rejected) + updated.drafts.filterNot { it == rejected })
        }
        profile.value.operations.singleOrNull { it.id == attempt.id } ?: resolved
    }

    private fun commit() {
        val checkpoint = pending
        discard()
        val (topic, anchor, recording) = checkpoint ?: return
        val position = anchor.copy(updatedAt = Clock.System.now().toEpochMilliseconds())
        write {
            store.update { data ->
                // A detour may have become a visit while the original page was off screen.
                // Compare inside the writer, after any outstanding save has completed.
                val id = topic.ref.id
                if (recording == Recording.Returning && data.history.firstOrNull()?.topic?.ref?.id == id &&
                    data.positions[id]?.copy(updatedAt = anchor.updatedAt) == anchor) data
                else data.record(topic, position)
            }
        }
    }

    private fun write(operation: suspend () -> AccountData) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                try {
                    val updated = operation()
                    profile.value = updated
                    images.value = updated.preferences.images
                    saved.value = updated.bookmarks
                    failure.value = null
                } catch (e: Exception) {
                    val issue = e.problem()
                    failure.value = issue
                    warn(issue)
                }
            }
        }
    }
}
