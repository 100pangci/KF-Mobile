package app.kf.presentation

import app.kf.data.*
import app.kf.domain.ForumFailure
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.site.ForumClient
import app.kf.site.Session
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

internal sealed interface AppState {
    data object Starting : AppState
    class SignIn(
        val busy: Boolean = false,
        val problem: Problem? = null,
        val accounts: List<String> = emptyList(),
        val isolated: Boolean = false,
    ) : AppState
    class Active(val reader: Reader, val slot: String?) : AppState
    class Migration(val problem: Problem) : AppState
    data object CleanupFailed : AppState
}

@Serializable
private class Ticket(val namespace: String, val session: ByteArray, val owner: Long? = null) {
    fun restore() = Session().also {
        it.restore(session)
        if (it.header().isEmpty()) throw ForumFailure(Problem.Expired)
    }
}

class ForumModel internal constructor(
    private val scope: CoroutineScope,
    private val files: SecureFiles,
    private val createClient: (Session, suspend (ByteArray) -> Unit) -> ForumClient,
) {
    constructor(scope: CoroutineScope, files: SecureFiles) : this(scope, files, { session, persist ->
        ForumClient(session, persist)
    })

    private val current = MutableStateFlow<AppState>(AppState.Starting)
    internal val state = current.asStateFlow()
    private var account: Account? = null
    private var disconnected = false
    private var interrupted: SessionCleanup? = null

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try { awaitCancellation() } finally { account?.close() }
        }
        start()
    }

    private fun start() {
        current.value = AppState.Starting
        scope.launch {
            try {
                val pending = storage { files.pendingCleanup() }
                when {
                    pending != null -> finishLogout(null, null, pending)
                    storage { files.hasLegacySession() } -> migrate()
                    else -> restore()
                }
            } catch (e: Exception) {
                e.problem()
                current.value = AppState.CleanupFailed
            }
        }
    }

    private suspend fun restore() {
        try {
            val ticket = storage { files.readSession()?.let { Json.decodeFromString<Ticket>(it.decodeToString()) } }
            when {
                ticket != null -> activate(newAccount(ticket.restore(), ticket.owner, ticket.namespace))
                // An interrupted write may leave unverified bookmarks or pages without a ticket.
                storage { files.hasSessionData() } -> finishLogout(null, null)
                else -> showLogin()
            }
        } catch (e: Exception) {
            finishLogout(null, e.problem())
        }
    }

    private suspend fun showLogin(problem: Problem? = null) {
        current.value = try {
            storage { AppState.SignIn(problem = problem, accounts = files.listAccounts(), isolated = files.hasLegacyData()) }
        } catch (e: Exception) {
            AppState.SignIn(problem = e.problem())
        }
    }

    private suspend fun migrate() {
        try {
            val old = storage { Json.decodeFromString<Ticket>(files.readLegacySession().decodeToString()) }
            val session = old.restore()
            val verified = createClient(session) {}.use { it.verifyLegacySession() }
            if (verified.uid == null) throw ForumFailure(Problem.UnknownOwner)
            connect(session, verified, old.namespace)
        } catch (e: Exception) {
            val problem = e.problem()
            when {
                problem == Problem.Expired -> isolateLegacy(problem)
                storage { files.hasLegacySession() } -> current.value = AppState.Migration(problem)
                else -> showLogin(problem)
            }
        }
    }

    internal fun retryMigration() {
        if (current.value is AppState.Migration) start()
    }

    internal fun isolateLegacy() {
        if (current.value !is AppState.Migration) return
        current.value = AppState.Starting
        scope.launch { isolateLegacy(null) }
    }

    private suspend fun isolateLegacy(reason: Problem?) = withContext(NonCancellable) {
        try {
            storage {
                // A previous import may have staged a v2 ticket before failing to retire v1.
                files.clearSession()
                files.discardLegacySession()
            }
            showLogin(reason)
        } catch (e: Exception) {
            current.value = AppState.Migration(e.problem())
        }
    }

    internal fun login(name: String, password: String) {
        val form = current.value as? AppState.SignIn ?: return
        if (form.busy || name.isBlank() || password.isEmpty()) return
        current.value = AppState.SignIn(busy = true, accounts = form.accounts, isolated = form.isolated)
        scope.launch {
            try {
                val session = Session()
                val verified = createClient(session) {}.use { it.login(name, password) }
                connect(session, verified)
            } catch (e: Exception) {
                showLogin(e.problem())
            }
        }
    }

    private suspend fun newAccount(session: Session, owner: Long?, namespace: String, signedIn: Boolean = false): Account {
        val slot = owner?.let { storage { files.accountSlot(it) } }
        val account = Account(namespace, owner, slot, session)
        if (slot != null) try {
            val saved = account.records.read().readLimits
            val live = session.limits.value
            val merged = live.copy(until = maxOf(live.until, saved.until), failures = maxOf(live.failures, saved.failures),
                challenge = live.challenge || saved.challenge && !signedIn)
            session.limits.value = merged
            if (saved != merged) account.records.update { it.copy(readLimits = merged) }
        } catch (e: Exception) {
            // A damaged profile must not revoke the ticket. Library reports the storage error.
            e.problem()
            account.client.limitsUnavailable = true
        }
        return account
    }

    private suspend fun connect(session: Session, verified: ForumClient.Login, legacy: String? = null) {
        val next = newAccount(session, verified.uid, Uuid.random().toString(), signedIn = legacy == null && verified.uid != null)
        try {
            if (legacy != null) {
                val slot = checkNotNull(next.slot)
                if (!storage { files.bindLegacyOwner(slot) }) throw ForumFailure(Problem.UnknownOwner)
                next.records.migrate(legacy)
            }
            // A failed login or interrupted import can leave a partially created session.
            storage { if (legacy != null || files.hasSessionData()) files.clearSession() }
            next.repository.store(PageKey.Home, verified.home)
            next.persist(session.encode(includeLimits = false))
            // The original ticket takes precedence at startup until the new copy is durable.
            if (legacy != null) storage { files.deleteLegacyData() }
            activate(next)
        } catch (e: Exception) {
            next.close()
            withContext(NonCancellable) { storage { if (files.hasSessionData()) files.clearSession() } }
            throw e
        }
    }

    private fun activate(next: Account, warning: Problem? = null) {
        account = next
        next.client.disconnected.value = disconnected
        val reader = Reader(next.active, next.repository, next.records, next.namespace, next.client) {
            if (account === next) logout(Problem.Expired)
        }
        if (warning != null) reader.warn(warning)
        current.value = AppState.Active(reader, next.slot)
    }

    fun onConnected() {
        disconnected = false
        (current.value as? AppState.Active)?.reader?.recoverOfflinePages()
    }

    fun onDisconnected() {
        disconnected = true
        account?.client?.disconnected?.value = true
    }

    fun onBackground() {
        (current.value as? AppState.Active)?.reader?.let { it.library.flush(); it.composer.flush() }
    }

    private fun detach(): Account? {
        val previous = account ?: return null
        account = null
        current.value = AppState.Starting
        previous.job.cancel()
        return previous
    }

    internal suspend fun cacheUsage() = storage { files.cacheUsage() }

    internal fun clearCache(target: CacheTarget = CacheTarget.All): Job? {
        val reader = (current.value as? AppState.Active)?.reader ?: return null
        val previous = account ?: return null
        if (target == CacheTarget.Images) {
            return previous.active.launch {
                try { storage { files.clearImages() } } catch (e: Exception) { reader.warn(e.problem()) }
            }
        }
        current.value = AppState.Starting
        reader.library.flush()
        reader.composer.flush()
        return scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Let an immediately preceding preference or bookmark edit finish before cancelling this reader.
            reader.library.awaitWrites()
            if (account !== previous) return@launch
            detach()
            val warning = try {
                withContext(NonCancellable) {
                    previous.close()
                    storage {
                        files.clearPages()
                        if (target == CacheTarget.All) files.clearImages()
                    }
                }
                null
            } catch (e: Exception) {
                e.problem()
            }
            currentCoroutineContext().ensureActive()
            activate(previous.reopen(), warning)
        }
    }

    internal fun logout(reason: Problem? = null, deleteRecords: Boolean = false) {
        val reader = (current.value as? AppState.Active)?.reader
        val draft = if (deleteRecords) null else reader?.composer?.unsaved()
        val previous = detach() ?: return
        val cleanup = SessionCleanup(if (deleteRecords) previous.slot else null)
        scope.launch(start = CoroutineStart.UNDISPATCHED) { finishLogout(previous, reason, cleanup) {
            if (draft != null && reader != null) reader.library.saveDraft(draft)
        } }
    }

    private suspend fun finishLogout(previous: Account?, reason: Problem?, cleanup: SessionCleanup = SessionCleanup(),
                                     saveDraft: suspend () -> Unit = {}) =
        withContext(NonCancellable) {
            interrupted = cleanup
            var warning = reason
            try {
                // Revoke before waiting for outstanding jobs. If writing the marker fails, still
                // try to remove the actual ticket. No new login starts while cleanup is incomplete.
                try {
                    storage { files.revokeSession(cleanup) }
                } finally {
                    try {
                        previous?.close()
                        try { saveDraft() } catch (e: Exception) { warning = e.problem() }
                    } finally {
                        storage {
                            files.clearSession()
                            cleanup.deleteSlot?.let(files::deleteAccount)
                        }
                    }
                }
                storage { files.completeCleanup(cleanup) }
                interrupted = null
                showLogin(warning)
            } catch (e: Exception) {
                e.problem()
                current.value = AppState.CleanupFailed
            }
        }

    internal fun retryCleanup() {
        if (current.value !is AppState.CleanupFailed) return
        val pending = interrupted ?: return start()
        current.value = AppState.Starting
        scope.launch { finishLogout(null, null, pending) }
    }

    internal fun deleteLocal(slot: String?) {
        val form = current.value as? AppState.SignIn ?: return
        if (form.busy || (if (slot == null) !form.isolated else slot !in form.accounts)) return
        current.value = AppState.Starting
        scope.launch {
            try {
                storage { if (slot == null) files.deleteLegacyData() else files.deleteAccount(slot) }
                showLogin()
            } catch (e: Exception) {
                showLogin(e.problem())
            }
        }
    }

    private inner class Account(
        val namespace: String, private val owner: Long?, val slot: String?, private val session: Session,
    ) {
        val job = SupervisorJob(scope.coroutineContext[Job])
        val active = CoroutineScope(scope.coroutineContext + job)
        val records = AccountRecords(files, slot)
        val db = ForumDatabase(files, namespace, records::preferredPages)
        val client = createClient(session, ::persist).apply {
            bindOwner(owner)
            if (slot != null) persistLimits = { limits -> records.update { it.copy(readLimits = limits) } }
        }
        val repository = ForumRepository(active, db, client::fetch)

        fun reopen() = Account(namespace, owner, slot, session)

        suspend fun persist(bytes: ByteArray) = storage {
            files.writeSession(Json.encodeToString(Ticket(namespace, bytes, owner)).encodeToByteArray())
        }

        suspend fun close() = withContext(NonCancellable) {
            job.cancelAndJoin()
            try { client.close() } finally { db.close() }
        }
    }
}
