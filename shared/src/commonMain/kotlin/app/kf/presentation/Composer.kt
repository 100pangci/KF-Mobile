package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.ForumClient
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
)

/** One editor per account. No callback from network recovery enters this controller. */
internal class Composer(
    private val scope: CoroutineScope, private val library: Library, private val repository: ForumRepository,
    private val client: ForumClient?, private val expired: () -> Unit, private val warn: (Problem) -> Unit,
    private val confirmed: (Target, PostLink?, ForumPage.Reading?) -> Unit = { _, _, _ -> },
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

    suspend fun emoticons(): Map<Int, String> {
        val folder = current.value?.defaults?.smileRoot ?: throw ForumFailure(Problem.FormChanged)
        return client?.emoticons(folder) ?: throw ForumFailure(Problem.UnknownOwner)
    }

    fun open(target: Target) {
        if (current.value != null || target.operation.search) return
        if (client?.viewer == null) { warn(Problem.UnknownOwner); return }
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
                if (stored?.pending == true) {
                    current.value = Editing(stored, receipt = Receipt.Unknown, saved = true, restored = true)
                    if (target.operation == Operation.Buy) checkPurchase()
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

    private suspend fun save(draft: Draft, remove: Boolean = false, resolve: Boolean = false): Boolean = try {
        library.saveDraft(draft, remove, resolve)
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

    fun checkPurchase() {
        val active = current.value ?: return
        val target = active.draft.target
        if (target.operation != Operation.Buy || !active.draft.pending || active.sending || active.loading || client == null) return
        current.value = active.copy(loading = true, issue = null)
        val token = ++generation
        loading = scope.launch {
            try {
                val unlocked = client.checkPurchase(target)
                if (token != generation) return@launch
                if (unlocked == null) { current.value = active.copy(loading = false); return@launch }
                current.value = active.copy(sending = true)
                try { repository.invalidate(target, unlocked) } catch (e: Exception) { warn(e.problem()) }
                if (save(active.draft, remove = true, resolve = true)) {
                    current.value = null
                    confirmed(target, null, unlocked)
                } else current.value = active.copy(issue = Problem.Storage)
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                if (issue == Problem.Expired) expired()
                current.value = active.copy(issue = issue)
            }
        }
    }

    /** An uncertain submission can only be unlocked after a separate manual review. */
    fun reviewed() {
        val active = current.value ?: return
        if (active.sending || active.loading || !active.draft.pending) return
        current.value = active.copy(sending = true)
        scope.launch {
            val draft = active.draft.copy(pending = false)
            if (save(draft, remove = !draft.target.operation.writing, resolve = true)) {
                current.value = Editing(if (draft.target.operation.writing) draft else Draft(draft.target),
                    restored = true, saved = draft.target.operation.writing)
                changed = draft.target.operation.writing
                prepare()
            } else current.value = active.copy(issue = Problem.Storage)
        }
    }

    fun send(accepted: Boolean = false) {
        val active = current.value ?: return
        val form = prepared ?: return
        if (active.sending || active.closing || active.loading || active.checkCurrent || !active.restored || active.receipt != null || active.draft.pending) return
        val api = client ?: return
        val target = active.draft.target
        if (active.draft.requiresConfirmation(active.extras) && !accepted) return
        prepared = null
        saving?.cancel()
        current.value = active.copy(sending = true, issue = null)
        scope.launch {
            // Persist the intent before the network boundary. On process death the account sees a review prompt.
            val marker = (if (target.operation.writing) active.draft else Draft(target)).copy(pending = true)
            if (!save(marker)) {
                current.value = active.copy(issue = Problem.Storage, defaults = null)
                return@launch
            }
            val outcome = try {
                val extras = active.extras.copy(accepted = accepted)
                api.submit(form, active.draft, extras)
            } catch (e: Exception) {
                when (val issue = e.problem()) {
                    Problem.Expired -> { expired(); return@launch }
                    Problem.FormChanged -> Receipt.Rejected(issue)
                    else -> Receipt.Unknown
                }
            }
            if (outcome !is Receipt.Rejected) {
                try { repository.invalidate(target, form.verifiedPage) } catch (e: Exception) { warn(e.problem()) }
            }
            val complete = outcome == Receipt.Confirmed || outcome == Receipt.Accepted || outcome == Receipt.Moderated
            val pending = outcome == Receipt.Unknown || !save(active.draft,
                remove = complete || !target.operation.writing, resolve = true)
            current.value = active.copy(receipt = if (pending) Receipt.Unknown else outcome,
                extras = if (target.operation == Operation.Profile) active.extras.copy(oldPassword = "", newPassword = "", confirmPassword = "") else active.extras,
                draft = active.draft.copy(pending = pending), saved = pending || target.operation.writing && outcome != Receipt.Confirmed, saveIssue = false)
            if (!pending && complete) {
                changed = false
                if (outcome == Receipt.Moderated) feedback.value = "已提交，等待版主审核"
                if (target.operation == Operation.Mail) feedback.value = if (outcome == Receipt.Accepted)
                    "论坛已受理私信，暂时无法确认送达" else "已发送，副本已保存到发件箱"
                if (target.operation == Operation.Buy || target.operation.writing || form.verifiedPost != null) close()
                form.partial?.let { feedback.value = it }
                confirmed(target, form.verifiedPost, form.verifiedPage)
            }
        }
    }
}
