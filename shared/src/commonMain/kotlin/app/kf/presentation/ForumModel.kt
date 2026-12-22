package app.kf.presentation

import app.kf.data.ForumDatabase
import app.kf.data.ForumRepository
import app.kf.data.SecureFiles
import app.kf.data.storage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.site.ForumClient
import app.kf.site.Session
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.uuid.Uuid

internal sealed interface AppState {
    data object Starting : AppState
    data class SignIn(val busy: Boolean = false, val problem: Problem? = null) : AppState
    class Active(val reader: Reader) : AppState
}

@Serializable
private class Ticket(val namespace: String, val session: ByteArray)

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

    init {
        // The host owns this scope. Rotation retains it, finishing the host releases open handles.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                account?.close()
            }
        }
        scope.launch {
            try {
                val ticket = storage { files.readSession()?.let { Json.decodeFromString<Ticket>(it.decodeToString()) } }
                if (ticket == null) current.value = AppState.SignIn()
                else {
                    val session = Session().apply { restore(ticket.session) }
                    activate(Account(ticket.namespace, session))
                }
            } catch (e: Exception) {
                current.value = AppState.SignIn(problem = e.problem())
            }
        }
    }

    internal fun login(name: String, password: String) {
        val form = current.value as? AppState.SignIn ?: return
        if (form.busy || name.isBlank() || password.isEmpty()) return
        current.value = AppState.SignIn(busy = true)
        scope.launch {
            val session = Session()
            val next = Account(Uuid.random().toString(), session)
            try {
                val page = next.client.login(name, password)
                storage { files.clear() }
                next.repository.store(PageKey.Home, page)
                next.persist(session.encode())
                activate(next)
            } catch (e: Exception) {
                next.close()
                current.value = AppState.SignIn(problem = e.problem())
            }
        }
    }

    private fun activate(next: Account) {
        account = next
        current.value = AppState.Active(Reader(next.active, next.repository, next.db) { logout(Problem.Expired) })
    }

    fun onConnected() {
        (current.value as? AppState.Active)?.reader?.recoverOfflinePages()
    }

    internal fun logout(reason: Problem? = null) {
        val previous = account ?: return
        account = null
        current.value = AppState.Starting
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                withContext(NonCancellable) {
                    previous.close()
                    storage { files.clear() }
                }
                current.value = AppState.SignIn(problem = reason)
            } catch (e: Exception) {
                current.value = AppState.SignIn(problem = e.problem())
            }
        }
    }

    private inner class Account(val namespace: String, session: Session) {
        val job = SupervisorJob(scope.coroutineContext[Job])
        val active = CoroutineScope(scope.coroutineContext + job)
        val db = ForumDatabase(files, namespace)
        val client = createClient(session, ::persist)
        val repository = ForumRepository(active, db, client::fetch)

        suspend fun persist(bytes: ByteArray) = storage {
            files.writeSession(Json.encodeToString(Ticket(namespace, bytes)).encodeToByteArray())
        }

        suspend fun close() = withContext(NonCancellable) {
            job.cancelAndJoin()
            client.close()
            db.close()
        }
    }
}
