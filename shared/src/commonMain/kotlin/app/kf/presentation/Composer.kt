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
)

/** One editor per account. No callback from network recovery enters this controller. */
internal class Composer(
    private val scope: CoroutineScope, private val library: Library, private val repository: ForumRepository,
    private val client: ForumClient?, private val expired: () -> Unit, private val warn: (Problem) -> Unit,
) {
    private val current = MutableStateFlow<Editing?>(null)
    val state = current.asStateFlow()
    private var prepared: Prepared? = null
    private var loading: Job? = null
    private var saving: Job? = null
    private var changed = false
    private var generation = 0

    fun open(target: Target) {
        if (current.value != null) return
        if (client?.viewer == null) { warn(Problem.UnknownOwner); return }
        val stored = library.data.value.drafts.firstOrNull { it.target.key == target.key }
        val draft = stored?.copy(target = target) ?: Draft(target)
        changed = stored != null
        current.value = Editing(draft, receipt = if (draft.pending) Receipt.Unknown else null, saved = stored != null)
        if (!draft.pending) prepare()
    }

    fun prepare() {
        val active = current.value ?: return
        if (active.sending || active.loading || active.draft.pending) return
        val token = ++generation
        val target = active.draft.target
        current.value = active.copy(loading = true, issue = null, receipt = null)
        prepared = null
        loading = scope.launch {
            try {
                library.awaitWrites()
                val stored = library.data.value.drafts.firstOrNull { it.target.key == target.key }
                if (stored?.pending == true) {
                    current.value = Editing(stored, receipt = Receipt.Unknown, saved = true)
                    return@launch
                }
                val form = client?.prepare(target) ?: throw ForumFailure(Problem.UnknownOwner)
                if (token != generation) return@launch
                val now = current.value ?: return@launch
                val draft = when {
                    changed -> now.draft.copy(resource = now.draft.resource ?: form.defaults.draft.resource)
                    stored != null -> stored.copy(target = target)
                    else -> form.defaults.draft
                }
                prepared = form
                current.value = now.copy(draft = draft, defaults = form.defaults, loading = false,
                    extras = if (now.defaults != null) now.extras else form.defaults.extras)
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
        if (old.draft.target != draft.target || old.sending || old.draft.pending || old.receipt == Receipt.Confirmed) return
        changed = true
        current.value = old.copy(draft = draft, extras = extras ?: old.extras, saved = false)
        saving?.cancel()
        if (draft.target.operation.writing) saving = scope.launch { delay(550); save(draft) }
    }

    private suspend fun save(draft: Draft, remove: Boolean = false): Boolean = try {
        library.saveDraft(draft, remove)
        current.value?.takeIf { it.draft === draft }?.let { current.value = it.copy(saved = !remove) }
        true
    } catch (e: Exception) {
        warn(e.problem())
        false
    }

    fun flush() {
        val active = current.value ?: return
        if (!changed || active.sending || active.draft.pending || active.saved || !active.draft.target.operation.writing || active.receipt == Receipt.Confirmed) return
        saving?.cancel()
        saving = scope.launch(start = CoroutineStart.UNDISPATCHED) { save(active.draft) }
    }

    fun close() {
        if (current.value?.sending == true) return
        generation++
        loading?.cancel()
        flush()
        current.value = null
        prepared = null
    }

    fun remove(draft: Draft) {
        if (current.value != null) return
        scope.launch { save(draft, remove = true) }
    }

    /** An uncertain submission can only be unlocked after a separate manual review. */
    fun reviewed() {
        val active = current.value ?: return
        if (active.sending || !active.draft.pending) return
        current.value = active.copy(sending = true)
        scope.launch {
            val draft = active.draft.copy(pending = false)
            if (save(draft, remove = !draft.target.operation.writing)) {
                current.value = active.copy(draft = draft, receipt = null)
                changed = draft.target.operation.writing
                prepare()
            } else current.value = active.copy(issue = Problem.Storage)
        }
    }

    fun send(accepted: Boolean = false) {
        val active = current.value ?: return
        val form = prepared ?: return
        if (active.sending || active.loading || active.receipt != null || active.draft.pending) return
        val api = client ?: return
        val target = active.draft.target
        if ((target.operation.needsConsent || active.extras.packet.isNotBlank()) && !accepted) return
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
                api.submit(form, active.draft, active.extras.copy(accepted = accepted))
            } catch (e: Exception) {
                when (val issue = e.problem()) {
                    Problem.Expired -> { expired(); return@launch }
                    Problem.FormChanged -> Receipt.Rejected(issue)
                    else -> Receipt.Unknown
                }
            }
            if (outcome !is Receipt.Rejected && !target.operation.search) {
                try { repository.invalidate(target) } catch (e: Exception) { warn(e.problem()) }
            }
            val pending = outcome == Receipt.Unknown || !save(active.draft,
                remove = outcome == Receipt.Confirmed || !target.operation.writing)
            current.value = active.copy(receipt = if (pending) Receipt.Unknown else outcome,
                extras = if (target.operation == Operation.Profile) active.extras.copy(oldPassword = "", newPassword = "", confirmPassword = "") else active.extras,
                draft = active.draft.copy(pending = pending), saved = pending || target.operation.writing && outcome != Receipt.Confirmed)
        }
    }
}
