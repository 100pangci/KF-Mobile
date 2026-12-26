package app.kf.presentation

import app.kf.data.*
import kotlin.uuid.Uuid
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.ForumClient
import app.kf.site.MatchedPost
import app.kf.site.Prepared
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class Editing(
    val draft: Draft, val defaults: EditorDefaults? = null, val extras: Extras = Extras(),
    val loading: Boolean = false, val sending: Boolean = false, val issue: Problem? = null,
    val receipt: Receipt? = null, val saved: Boolean = false,
    val restored: Boolean = false, val closing: Boolean = false, val saveIssue: Boolean = false,
    val checkCurrent: Boolean = false,
    val attempt: Attempt? = null,
    val replyNotFound: Boolean = false,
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
    fun dismissMessage() { feedback.value = null }
    private var prepared: Prepared? = null
    private var loading: Job? = null
    private var saving: Job? = null
    private var changed = false
    private var generation = 0
    private val checked = mutableSetOf<String>()
    private data class Follow(val id: String, val session: ReadingSession, val movement: Long)
    private var follow: Follow? = null

    init {
        client?.publicationRows = { library.data.value.operations }
        scope.launch {
            library.data.collect { data ->
                val active = current.value ?: return@collect
                val pending = active.attempt ?: return@collect
                if (!active.draft.pending || active.loading || active.sending) return@collect
                val row = data.operations.singleOrNull { it.id == pending.id && it.target == pending.target } ?: return@collect
                if (row.state == ResultState.Unverifiable && pending.state != row.state) {
                    current.value = active.copy(attempt = row)
                }
                // The verified reply callback brings the already loaded page, including across a page boundary.
                if (pending.replyCheck != null && row.evidenceId != null) return@collect
                if (row.state in setOf(ResultState.Completed, ResultState.Satisfied, ResultState.Accepted, ResultState.Partial)) {
                    feedback.value = row.reason
                    changed = false
                    close()
                }
            }
        }
    }

    fun replyResolved(saved: Attempt, match: MatchedPost) {
        val waiting = follow
        if (waiting?.id == saved.id) {
            follow = null
            if (current.value != null || waiting.session !== readingSession() || waiting.session.movement != waiting.movement ||
                saved.replyCheck?.viewer != client?.viewer || saved.evidenceId == null || match.link.evidenceId() != saved.evidenceId) return
            if (saved.state == ResultState.Partial) feedback.value = saved.reason
            confirmed(saved.target, match.link, match.page, null)
            return
        }
        val active = current.value ?: return
        val pending = active.attempt ?: return
        if (!active.draft.pending || active.loading || active.sending || pending.id != saved.id || pending.target != saved.target ||
            pending.replyCheck == null || pending.replyCheck.viewer != client?.viewer ||
            saved.evidenceId == null || match.link.evidenceId() != saved.evidenceId) return
        changed = false
        close()
        if (saved.state == ResultState.Partial) feedback.value = saved.reason
        confirmed(saved.target, match.link, match.page, null)
    }

    suspend fun emoticons(): Map<Int, String> {
        val folder = current.value?.defaults?.smileRoot ?: throw ForumFailure(Problem.FormChanged)
        return client?.emoticons(folder) ?: throw ForumFailure(Problem.UnknownOwner)
    }

    fun open(target: Target) {
        if (current.value != null || target.operation.search) return
        if (client?.viewer == null) { warn(Problem.UnknownOwner); return }
        follow = null
        changed = false
        current.value = Editing(Draft(target))
        prepare()
    }

    fun recover(attempt: Attempt) {
        if (current.value != null || attempt !in library.data.value.operations ||
            attempt.state !in setOf(ResultState.Checking, ResultState.Refresh, ResultState.Unverifiable, ResultState.Unknown)) return
        changed = false
        val locked = (attempt.creation ?: Draft(attempt.target)).copy(pending = true)
        current.value = Editing(locked, receipt = if (attempt.paid) Receipt.Paid else Receipt.Unknown,
            saved = true, restored = true, attempt = attempt)
        if (attempt.target.operation == Operation.Buy && checked.add(attempt.id)) checkPurchase()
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
                val previous = if (target.operation == Operation.Buy) library.data.value.operations.firstOrNull {
                    it.covers(target) && (it.state == ResultState.Refresh || it in library.data.value.attempts)
                } else null
                if (previous != null) {
                    current.value = null
                    recover(previous)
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

    fun checkPurchase() = recheck(purchase = true)
    fun checkReply() = recheck(purchase = false)

    private fun recheck(purchase: Boolean) {
        val active = current.value ?: return
        val target = active.draft.target
        val attempt = active.attempt ?: return
        if (!active.draft.pending || active.sending || active.loading || client == null || attempt.target != target) return
        if (purchase && target.operation != Operation.Buy) return
        if (!purchase && (attempt.replyCheck == null || attempt.creation != active.draft.copy(pending = false) ||
                target.operation != Operation.Reply && target.operation != Operation.Quote)) return
        if (target.topic == null || purchase && (target.post == null || target.floor == null || target.page < 1)) {
            current.value = active.copy(issue = Problem.FormChanged)
            return
        }
        val idle = active.copy(issue = null, replyNotFound = false)
        current.value = idle.copy(loading = true)
        val token = ++generation
        loading = scope.launch {
            try {
                val reply = if (purchase) null else client.checkReply(requireNotNull(attempt.creation), requireNotNull(attempt.replyCheck), attempt.faces, attempt.id)
                val page = if (purchase) client.checkPurchase(target, attempt.price) else reply?.page
                if (token != generation) return@launch
                if (page == null) { current.value = idle.copy(replyNotFound = !purchase); return@launch }
                current.value = idle.copy(sending = true)
                val failures = mutableListOf<String>()
                try { repository.invalidate(target, page) } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    failures += "正文未缓存"
                }
                try { library.finish(attempt, partial = reply?.partial(active.draft.files), evidence = reply?.link?.evidenceId()) } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    failures += if (purchase) "付款记录未更新" else "操作记录未更新"
                }
                val partial = reply?.partial(active.draft.files)
                val local = failures.joinToString("、")
                feedback.value = when {
                    failures.isEmpty() -> partial
                    purchase -> "本楼已解锁，本机$local。请勿重复购买。"
                    partial != null -> "$partial。本机$local。"
                    else -> "已找到这条回复，本机$local。请勿重复发送。"
                }
                current.value = null
                confirmed(target, reply?.link, page, null)
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                if (issue == Problem.Expired) expired()
                current.value = idle.copy(issue = issue)
            }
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
            feedback.value = "这个周期已有领取记录，请勿重复领取"
            return
        }
        if (library.data.value.riskFor(active.draft, active.extras) && !newIntent) {
            feedback.value = "存在可能重复的操作，请确认这是另一笔新操作"
            return
        }
        val previous = library.data.value.duplicate(active.draft, active.extras)
        if (previous != null) {
            feedback.value = if (previous.awaitingFloor) "相同内容已发表" else "相同内容已保留，已阻止重复发送"
            return
        }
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
                val value = library.finish(attempt.copy(replyCheck = form.replyCheck ?: form.independentCheck), result,
                    active.draft.takeIf { result is Receipt.Rejected }, form.partial,
                    form.verifiedPost?.takeUnless { target.operation == Operation.Edit }?.evidenceId() ?: form.trackingProof, form.currentOnly)
                durable = result
                return value
            }
            val outcome = try {
                val extras = active.extras.copy(accepted = accepted)
                api.submit(form, active.draft, extras, received = { result ->
                    try { record(result) } catch (e: Exception) { currentCoroutineContext().ensureActive() }
                }) {
                    attempt = attempt.copy(submittedAt = nowMillis(), replyCheck = form.replyCheck, mailCheck = form.mailCheck, faces = form.faces)
                    if (target.operation == Operation.Allocate) {
                        val owner = api.viewer ?: throw ForumFailure(Problem.UnknownOwner)
                        attempt = attempt.copy(allocationOwner = owner, digest = allocationDigest(id, owner, form.points(extras.points)))
                    }
                    if (target.operation == Operation.Move) {
                        val category = active.draft.category
                        val label = form.defaults.categories[category] ?: throw ForumFailure(Problem.FormChanged)
                        attempt = attempt.copy(digest = moveDigest(id, category.toLong(), label), moveBefore = form.moveBefore)
                    }
                    library.begin(attempt, active.draft, extras, newIntent)
                }
            } catch (e: Exception) {
                val issue = e.problem()
                if (issue == Problem.Expired) { expired(); return@launch }
                if (!form.dispatched && issue == Problem.Storage) {
                    current.value = active.copy(issue = issue, defaults = null)
                    return@launch
                }
                if (form.dispatched) Receipt.Unknown else Receipt.Rejected(issue)
            }
            val complete = outcome == Receipt.Confirmed || outcome == Receipt.Accepted || outcome == Receipt.Moderated
            val pending = outcome == Receipt.Unknown || outcome == Receipt.Paid
            var outstanding = if (pending) attempt.copy(paid = outcome == Receipt.Paid) else null
            var saved = false
            try {
                if (form.dispatched && (durable != outcome || form.verifiedPost != null)) {
                    val row = record(outcome)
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
            }
            // begin() has already persisted the intent and removed the editable draft. Never
            // publish a locked editor for an uncertain result, even for a single UI frame.
            if (pending && form.dispatched) {
                changed = false
                current.value = null
                feedback.value = when {
                    localIssues.isNotEmpty() -> localIssues.joinToString("、")
                    outcome == Receipt.Paid -> "已付款，正在恢复正文，不会再次扣款"
                    target.operation.money || target.operation.needsConsent || attempt.packet -> "${target.operation.label}结果未核实，已保留记录"
                    else -> null
                }
                return@launch
            }
            current.value = active.copy(receipt = outcome,
                extras = if (target.operation == Operation.Profile) active.extras.copy(oldPassword = "", newPassword = "", confirmPassword = "") else active.extras,
                draft = active.draft.copy(pending = pending), saved = pending || saved,
                saveIssue = outcome is Receipt.Rejected && target.operation.writing && !saved,
                attempt = outstanding)
            if (complete) {
                changed = false
                if (target.operation == Operation.Move) form.verifiedFavorites?.let { all ->
                    try {
                        library.syncBookmarks(all.rows.mapNotNull { it.topic }, all.complete)
                        onMove(requireNotNull(target.topic).id, active.draft.category.toLong(), all)
                    } catch (e: Exception) { e.problem(); localIssues += "本机收藏未更新" }
                }
                if (outcome == Receipt.Moderated) feedback.value = "已提交，等待版主审核"
                if (target.operation == Operation.Mail) feedback.value = when {
                    outcome == Receipt.Confirmed -> "已发送，副本已保存到发件箱"
                    form.verifiedMailbox?.first == Section.Tracking -> "已找到新增的发送记录，暂时无法确认送达"
                    active.draft.saveCopy -> "论坛已受理私信，尚未确认发件副本"
                    else -> "论坛已受理私信，暂时无法确认送达"
                }
                if (target.operation == Operation.Claim) feedback.value = "领取成功，明天再来"
                if (target.operation == Operation.Equip) feedback.value = "装备完毕"
                if (form.currentOnly) feedback.value = library.data.value.operations.singleOrNull { it.id == id }?.reason
                if (target.operation in setOf(Operation.Buy, Operation.Claim, Operation.Equip, Operation.Move) || target.operation.writing || form.verifiedPost != null) close()
                val status = form.partial ?: when {
                    target.operation == Operation.Mail || outcome == Receipt.Moderated -> feedback.value
                    target.operation == Operation.Buy -> "本楼已解锁"
                    target.operation.post -> "正文已发表"
                    else -> "操作已完成"
                }
                if (localIssues.isNotEmpty()) feedback.value = "$status。${localIssues.joinToString("、")}，请勿重复提交。"
                else if (form.partial != null) feedback.value = form.partial
                if (publication == null) confirmed(target, form.verifiedPost, form.verifiedPage, form.verifiedMailbox)
            } else if (localIssues.isNotEmpty()) feedback.value = localIssues.joinToString("、")
        }
    }
}
