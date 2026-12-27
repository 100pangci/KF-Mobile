package app.kf.presentation

import app.kf.data.*
import kotlin.uuid.Uuid
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.ForumClient
import app.kf.site.MatchedPost
import app.kf.site.Prepared
import app.kf.site.Signal
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first

internal data class Editing(
    val draft: Draft, val defaults: EditorDefaults? = null, val extras: Extras = Extras(),
    val loading: Boolean = false, val sending: Boolean = false, val issue: Problem? = null,
    val receipt: Receipt? = null, val saved: Boolean = false,
    val restored: Boolean = false, val closing: Boolean = false, val saveIssue: Boolean = false,
    val checkCurrent: Boolean = false,
)

/** One editor per account. The operation record outlives the editor. */
internal class Composer(
    private val scope: CoroutineScope, private val library: Library, private val repository: ForumRepository,
    private val client: ForumClient?, private val expired: () -> Unit, private val warn: (Problem) -> Unit,
    private val onMove: (Long, Long, CommunityPage) -> Unit = { _, _, _ -> },
    private val readingSession: () -> ReadingSession? = { null },
    private val confirmed: (Target, PostLink?, ForumPage.Reading?, Pair<Section, CommunityPage>?) -> Unit = { _, _, _, _ -> },
) {
    private val current = MutableStateFlow<Editing?>(null)
    val state = current.asStateFlow()
    private val feedback = MutableStateFlow<String?>(null)
    val message = feedback.asStateFlow()
    private val queued = ArrayDeque<String>()
    private fun announce(text: String) {
        if (feedback.value == null) feedback.value = text else queued.addLast(text)
    }
    fun dismissMessage() { feedback.value = queued.removeFirstOrNull() }
    suspend fun nextMessage(): String = message.first { it != null }!!.also { dismissMessage() }
    private var prepared: Prepared? = null
    private var loading: Job? = null
    private var saving: Job? = null
    private var changed = false
    private var generation = 0
    private data class Follow(val id: String, val session: ReadingSession, val movement: Long)
    private var follow: Follow? = null
    private val watching = mutableSetOf<String>()

    init {
        client?.publicationRows = { library.data.value.operations }
        scope.launch {
            library.awaitWrites()
            // Reattach only to unfinished work. A cold start never replays past notifications.
            library.data.value.operations.filter { it.submittedAt != null && it.waitingForResult() }
                .forEach { watch(it, progress = false) }
        }
    }

    private fun Attempt.waitingForResult() = !checksStopped && (checks < 3 || checkingNow) && canRead() &&
        (state == ResultState.Checking || state == ResultState.Refresh || awaitingEdit)

    private fun Attempt.unconfirmed(): String {
        val action = when (target.operation) {
            Operation.Mail -> "私信是否受理"
            Operation.Edit -> "编辑是否生效"
            Operation.New, Operation.Reply, Operation.Quote -> "是否发表"
            Operation.Buy -> "是否付款"
            else -> "${target.operation.label}结果"
        }
        return "暂时无法确认$action，" + if (creation != null) "内容已保留" else "操作记录已保留"
    }

    private fun watch(row: Attempt, progress: Boolean) {
        if (!watching.add(row.id)) return
        val owner = client?.viewer
        scope.launch {
            try {
                fun AccountData.record() = operations.singleOrNull { it.id == row.id && it.target == row.target }
                if (progress) {
                    delay(2_000)
                    if (owner != client?.viewer) return@launch
                    if (library.data.value.record()?.waitingForResult() == true) announce("正在确认${row.target.operation.label}结果")
                }
                val final = library.data.first { it.record()?.waitingForResult() != true }.record() ?: return@launch
                if (owner != client?.viewer || final.superseded) return@launch
                when (final.state) {
                    ResultState.Unverifiable -> announce(final.unconfirmed())
                    ResultState.Refresh -> announce("已付款，正文暂未恢复，不会再次扣款")
                    ResultState.Partial -> if (row.state != ResultState.Partial) announce(final.reason)
                    ResultState.Completed -> if (final.target.operation == Operation.Edit) announce(final.reason)
                    ResultState.Accepted, ResultState.Satisfied -> announce(final.reason)
                    else -> Unit
                }
            } finally { watching.remove(row.id) }
        }
    }

    fun replyResolved(saved: Attempt, match: MatchedPost) {
        val waiting = follow?.takeIf { it.id == saved.id } ?: return
        follow = null
        val suppress = when {
            current.value != null -> Signal.Writing
            waiting.session !== readingSession() -> Signal.Left
            waiting.session.movement != waiting.movement -> Signal.Moved
            saved.replyCheck?.viewer != client?.viewer -> Signal.WrongOwner
            saved.evidenceId == null || match.link.evidenceId() != saved.evidenceId -> Signal.Competing
            else -> null
        }
        client?.trace?.record(suppress ?: Signal.Session)
        if (suppress != null) return
        confirmed(saved.target, match.link, match.page, null)
    }

    suspend fun emoticons(): Map<Int, String> {
        val folder = current.value?.defaults?.smileRoot ?: throw ForumFailure(Problem.FormChanged)
        return client?.emoticons(folder) ?: throw ForumFailure(Problem.UnknownOwner)
    }

    fun open(target: Target) {
        if (current.value != null || target.operation.search) return
        if (client?.viewer == null) { warn(Problem.UnknownOwner); return }
        if (library.data.value.purchaseFor(target) != null || library.data.value.claimBlocked(target)) return
        if (follow != null) client.trace.record(Signal.Writing)
        follow = null
        changed = false
        current.value = Editing(Draft(target))
        prepare()
    }

    fun prepare() {
        val active = current.value ?: return
        if (active.sending || active.closing || active.loading || active.draft.pending || active.receipt == Receipt.Confirmed) return
        val token = ++generation
        val target = active.draft.target
        current.value = active.copy(loading = true, issue = null, receipt = null)
        prepared = null
        loading = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                library.awaitWrites()
                if (token != generation) return@launch
                if (!active.restored && library.problem.value != null) {
                    library.reload()
                    library.awaitWrites()
                    if (token != generation) return@launch
                    library.problem.value?.let { throw ForumFailure(it) }
                }
                val stored = library.data.value.drafts.firstOrNull { it.target.key == target.key }
                if (library.data.value.purchaseFor(target) != null || library.data.value.claimBlocked(target)) {
                    current.value = null
                    return@launch
                }
                if (!active.restored) {
                    changed = stored != null
                    current.value = Editing(stored?.copy(target = target) ?: active.draft, restored = true, loading = true, saved = stored != null)
                }
                val form = client?.prepare(target) ?: throw ForumFailure(Problem.UnknownOwner)
                if (token != generation) return@launch
                val now = current.value ?: return@launch
                val draft = when {
                    changed -> now.draft.copy(resource = now.draft.resource ?: form.defaults.draft.resource,
                        originals = form.defaults.draft.originals,
                        removed = if (now.draft.originals == form.defaults.draft.originals) now.draft.removed.intersect(form.defaults.removable) else emptySet(),
                        recipient = now.draft.recipient.ifEmpty {
                            if (target.operation == Operation.Mail && now.defaults == null && stored == null) form.defaults.draft.recipient else ""
                        })
                    else -> form.defaults.draft
                }
                prepared = form
                val merged = changed && draft != now.draft
                // No second copy of a private page in the draft store. After restoration we
                // cannot know whether another client has edited it, so show the current version.
                val checkCurrent = changed && target.operation in setOf(Operation.Edit, Operation.Profile, Operation.Block) &&
                    (now.checkCurrent || now.defaults == null || now.defaults.draft != form.defaults.draft ||
                        now.defaults.extras != form.defaults.extras)
                current.value = now.copy(draft = draft, defaults = form.defaults, loading = false, saved = now.saved && !merged,
                    checkCurrent = checkCurrent,
                    extras = if (now.defaults == null && now.extras == Extras() && target.operation in listOf(Operation.Profile, Operation.Allocate)) form.defaults.extras else now.extras)
                if (merged && target.operation.writing) flush()
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                if (issue == Problem.Expired) expired()
                current.value = current.value?.copy(loading = false, issue = issue)
            }
        }
    }

    fun edit(draft: Draft, extras: Extras? = null) {
        val old = current.value ?: return
        if (old.draft.target != draft.target || old.sending || old.closing || !old.restored || old.draft.pending || draft.pending || old.receipt == Receipt.Confirmed) return
        changed = true
        current.value = old.copy(draft = draft, extras = extras ?: old.extras, saved = false)
        saving?.cancel()
        if (draft.target.operation.writing) saving = scope.launch { delay(550); save(draft) }
    }

    private suspend fun save(draft: Draft, remove: Boolean = false): Boolean = try {
        library.saveDraft(draft, remove)
        current.value?.takeIf { it.draft === draft }?.let { current.value = it.copy(saved = !remove, saveIssue = false) }
        true
    } catch (e: Exception) {
        warn(e.problem())
        current.value?.takeIf { it.draft === draft }?.let { current.value = it.copy(saveIssue = true) }
        false
    }

    fun unsaved(): Draft? = current.value?.takeIf { changed && !it.sending && !it.draft.pending && !it.saved &&
        it.draft.target.operation.writing && it.receipt != Receipt.Confirmed }?.draft

    fun flush() {
        val draft = unsaved() ?: return
        saving?.cancel()
        saving = scope.launch(start = CoroutineStart.UNDISPATCHED) { save(draft) }
    }

    fun close() {
        val active = current.value ?: return
        if (active.sending || active.closing) return
        generation++
        loading?.cancel()
        val draft = unsaved()
        if (draft == null) {
            current.value = null
            prepared = null
            return
        }
        saving?.cancel()
        current.value = active.copy(closing = true, loading = false)
        saving = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            if (save(draft)) {
                current.value = null
                prepared = null
            } else current.value = active.copy(saveIssue = true, loading = false, issue = active.issue ?: Problem.Storage)
        }
    }

    fun remove(draft: Draft) {
        if (current.value != null || draft.pending) return
        scope.launch(start = CoroutineStart.UNDISPATCHED) { save(draft, remove = true) }
    }

    fun compared(defaults: EditorDefaults) {
        val active = current.value ?: return
        if (active.defaults === defaults && !active.loading && active.issue == null && active.checkCurrent) {
            current.value = active.copy(checkCurrent = false)
        }
    }

    fun send(accepted: Boolean = false, newIntent: Boolean = false) {
        val active = current.value ?: return
        val form = prepared ?: return
        if (active.sending || active.closing || active.loading || active.checkCurrent || !active.restored || active.receipt != null || active.draft.pending) return
        val api = client ?: return
        val target = active.draft.target
        if (active.draft.requiresConfirmation(active.extras) && !accepted) return
        if (library.data.value.claimBlocked(target)) {
            close()
            return
        }
        if (library.data.value.riskFor(active.draft, active.extras) && !newIntent) {
            announce("存在可能重复的操作，请确认这是另一笔新操作")
            return
        }
        val moveLabel = form.defaults.categories[active.draft.category].takeIf { target.operation == Operation.Move }
        val previous = library.data.value.duplicate(active.draft, active.extras, moveLabel)
        if (previous != null) {
            announce(when {
                target.operation == Operation.Move -> "同一分类的移动结果尚未核实，已阻止重复提交"
                previous.awaitingFloor -> "相同内容已发表"
                else -> "相同内容已保留，已阻止重复发送"
            })
            return
        }
        val trace = api.trace.takeIf { target.operation in setOf(Operation.Reply, Operation.Quote, Operation.Edit) }
        trace?.record(Signal.Gesture)
        trace?.record(Signal.Originals, active.draft.originals.size - active.draft.removed.size)
        trace?.record(Signal.Uploads, active.extras.uploads.size)
        prepared = null
        saving?.cancel()
        current.value = active.copy(sending = true, issue = null)
        scope.launch {
            val id = Uuid.random().toString()
            form.attemptId = id
            var attempt = Attempt(id, target, active.draft.takeIf { target.operation.writing },
                price = form.defaults.price, packet = active.extras.packet.isNotBlank(), origin = "1.2.1",
                createdAt = nowMillis(), digest = active.draft.intentDigest(active.extras, id))
            val localIssues = mutableListOf<String>()
            var durable: Receipt? = null
            suspend fun record(result: Receipt): Attempt {
                trace?.record(Signal.Before, state = library.data.value.operations.singleOrNull { it.id == id }?.state)
                val value = try {
                    library.finish(attempt.copy(replyCheck = form.replyCheck ?: form.independentCheck, editCheck = form.editCheck), result,
                        active.draft.takeIf { result is Receipt.Rejected }, form.partial,
                        form.verifiedPost?.takeUnless { target.operation == Operation.Edit }?.evidenceId() ?: form.trackingProof,
                        form.currentOnly, form.verifiedMove)
                } catch (e: Exception) {
                    trace?.record(if ((e as? ForumFailure)?.problem == Problem.Changed) Signal.Stale else Signal.Storage)
                    throw e
                }
                trace?.record(Signal.After, state = value.state)
                if (value.editCheck?.awaitingBody == true) trace?.record(Signal.AwaitBody)
                if (value.checksStopped) trace?.record(Signal.Stopped)
                durable = result
                return value
            }
            var outcome = try {
                val extras = active.extras.copy(accepted = accepted)
                api.submit(form, active.draft, extras, received = { result ->
                    try { record(result) } catch (e: Exception) { currentCoroutineContext().ensureActive() }
                }) {
                    attempt = attempt.copy(submittedAt = nowMillis(), replyCheck = form.replyCheck, editCheck = form.editCheck,
                        mailCheck = form.mailCheck, faces = form.faces)
                    if (form.dailyReward) attempt = attempt.copy(dailyRewardOwner = api.viewer ?: throw ForumFailure(Problem.UnknownOwner))
                    if (target.operation == Operation.Allocate) {
                        val owner = api.viewer ?: throw ForumFailure(Problem.UnknownOwner)
                        attempt = attempt.copy(allocationOwner = owner, digest = allocationDigest(id, owner, form.points(extras.points)))
                    }
                    if (target.operation == Operation.Move) {
                        val category = active.draft.category
                        val label = moveLabel ?: throw ForumFailure(Problem.FormChanged)
                        attempt = attempt.copy(digest = moveDigest(id, category.toLong(), label), moveBefore = form.moveBefore,
                            moveInventory = form.moveBinding, moveOwner = api.viewer)
                    }
                    trace?.record(Signal.Before, state = ResultState.Prepared)
                    library.begin(attempt, active.draft, extras, newIntent, moveLabel)
                    trace?.record(Signal.After, state = attempt.state)
                }
            } catch (e: Exception) {
                val issue = e.problem()
                if (issue == Problem.Expired) { expired(); return@launch }
                if (!form.dispatched && issue == Problem.Storage) {
                    trace?.record(Signal.Storage)
                    current.value = active.copy(issue = issue, defaults = null)
                    return@launch
                }
                if (form.dispatched) Receipt.Unknown else Receipt.Rejected(issue)
            }
            var pending = outcome == Receipt.Unknown || outcome == Receipt.Paid
            var outstanding = if (pending) attempt.copy(paid = outcome == Receipt.Paid) else null
            var saved = false
            try {
                if (form.dispatched && (durable != outcome || form.verifiedPost != null)) {
                    val row = record(outcome)
                    if (form.trackingProof != null && row.evidenceId != form.trackingProof) {
                        form.verifiedMailbox = null
                        outcome = if (row.state == ResultState.Accepted) Receipt.Accepted else Receipt.Unknown
                        pending = outcome == Receipt.Unknown
                    }
                    if (pending) outstanding = row
                } else if (pending) {
                    outstanding = library.data.value.operations.firstOrNull { it.id == id }
                }
                if (outcome is Receipt.Rejected && target.operation.writing) {
                    if (!form.dispatched) library.saveDraft(active.draft)
                    saved = true
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                localIssues += if (outcome is Receipt.Rejected && target.operation.writing) "本机草稿未恢复" else "本机操作记录未更新"
                if (form.trackingProof != null) {
                    form.verifiedMailbox = null
                    outcome = durable ?: Receipt.Unknown
                    pending = outcome == Receipt.Unknown
                    outstanding = library.data.value.operations.singleOrNull { it.id == id }
                }
                if (form.dispatched && (e as? ForumFailure)?.problem != Problem.Changed) scope.launch {
                    delay(5_000)
                    try { record(outcome) } catch (e: Exception) { currentCoroutineContext().ensureActive() }
                }
            }
            if (outcome !is Receipt.Rejected && (target.operation.post || target.operation in setOf(Operation.Profile, Operation.Buy))) {
                try { repository.invalidate(target, form.verifiedPage) } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    localIssues += "本机缓存未更新"
                }
            }
            val publication = if (outcome == Receipt.Confirmed && form.verifiedPost == null && form.replyCheck != null)
                library.data.value.historyOfActions.singleOrNull { it.id == id && it.awaitingFloor } else null
            val session = readingSession()
            if ((publication != null || outstanding?.state == ResultState.Checking && outstanding.replyCheck != null) &&
                session != null && session.destination.topic.ref.id == target.topic?.id) {
                follow = Follow(id, session, session.movement)
                trace?.record(Signal.Session)
            }
            // begin() has already persisted the intent and removed the editable draft. Never
            // publish a locked editor for an uncertain result, even for a single UI frame.
            if (pending && form.dispatched) {
                changed = false
                current.value = null
                trace?.record(Signal.Closed)
                val row = library.data.value.operations.singleOrNull { it.id == id }
                val immediate = when {
                    outcome == Receipt.Paid -> "已付款，正在恢复正文，不会再次扣款"
                    row == null -> "暂时无法确认${target.operation.label}结果"
                    row.dailyRewardOwner != null && row.waitingForResult() -> "正在核验今日奖励"
                    target.operation.money || target.operation.needsConsent || attempt.packet -> "${target.operation.label}结果未核实，已保留记录"
                    !row.waitingForResult() -> row.unconfirmed()
                    else -> null
                }
                (listOfNotNull(immediate) + localIssues).takeIf { it.isNotEmpty() }?.let { announce(it.joinToString("。")) }
                if (row != null && row.waitingForResult()) watch(row, progress = immediate == null)
                return@launch
            }
            current.value = active.copy(receipt = outcome,
                extras = if (target.operation == Operation.Profile) active.extras.copy(oldPassword = "", newPassword = "", confirmPassword = "") else active.extras,
                saved = saved, saveIssue = outcome is Receipt.Rejected && target.operation.writing && !saved)
            if (outcome == Receipt.Confirmed || outcome == Receipt.Accepted || outcome == Receipt.Moderated) {
                changed = false
                if (target.operation == Operation.Move && library.data.value.currentMove(id)) form.verifiedFavorites?.let { all ->
                    try {
                        library.syncBookmarks(all.rows.mapNotNull { it.topic }, all.complete)
                        if (library.data.value.currentMove(id)) onMove(requireNotNull(target.topic).id, active.draft.category.toLong(), all)
                    } catch (e: Exception) { e.problem(); localIssues += "本机收藏未更新" }
                }
                val notice = when {
                    outcome == Receipt.Moderated -> "已提交，等待版主审核"
                    target.operation == Operation.Mail -> when {
                        outcome == Receipt.Confirmed -> "已发送，副本已保存到发件箱"
                        form.verifiedMailbox?.first == Section.Tracking -> "已找到新增的发送记录，暂时无法确认送达"
                        active.draft.saveCopy -> "论坛已受理私信，尚未确认发件副本"
                        else -> "论坛已受理私信，暂时无法确认送达"
                    }
                    target.operation == Operation.Claim -> "领取成功"
                    target.operation == Operation.Equip -> "装备完毕"
                    form.currentOnly -> library.data.value.operations.singleOrNull { it.id == id }?.reason
                    else -> null
                }
                close()
                if (current.value == null) trace?.record(Signal.Closed)
                val status = form.partial ?: notice ?: when {
                    target.operation == Operation.Buy -> "本楼已解锁"
                    target.operation.post -> "正文已发表"
                    else -> "操作已完成"
                }
                if (localIssues.isNotEmpty()) announce("$status。${localIssues.joinToString("、")}。")
                else (form.partial ?: notice)?.let(::announce)
                val edit = library.data.value.operations.singleOrNull { it.id == id && it.awaitingEdit }
                if (edit != null) watch(edit, progress = false)
                if (publication == null && (edit == null || form.verifiedPage != null))
                    confirmed(target, form.verifiedPost, form.verifiedPage, form.verifiedMailbox)
            } else if (localIssues.isNotEmpty()) announce(localIssues.joinToString("、"))
        }
    }
}
