package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.CommunityRoute
import app.kf.domain.CommunityPage
import app.kf.domain.Section
import app.kf.domain.Draft
import app.kf.domain.Extras
import app.kf.domain.Operation
import app.kf.domain.Target
import app.kf.domain.Receipt
import io.ktor.http.content.OutgoingContent
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import kotlinx.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ForumClient(
    private val session: Session,
    private val persist: suspend (ByteArray) -> Unit,
    private val http: HttpClient = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 12_000
            requestTimeoutMillis = 25_000
        }
    },
) : AutoCloseable {
    private val access = Mutex()
    private var owner: Long? = null

    internal class Login(val home: ForumPage.Home, val uid: Long?)

    fun bindOwner(uid: Long?) { owner = uid }
    val viewer get() = owner

    suspend fun community(route: CommunityRoute): CommunityPage = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            val address = if (route.section == Section.Mentions) {
                // The menu target contains the current name. Keep it out of routes and snapshots.
                request(INDEX) { html ->
                    val doc = verifiedDocument(html, uid)
                    doc.select(".topmenuo a[href]").singleOrNull { it.text().contains("被@记录") }
                        ?.attr("href")?.route("guanjianci.php")?.takeIf { it.only("gjc") && !it.parameters["gjc"].isNullOrBlank() }
                        ?.toString() ?: ForumParser.fail(doc)
                }
            } else route.address()
            val result = request(address) { CommunityPages.parse(route, it, uid) }
            persist(session.encode())
            result
        }
    }

    suspend fun login(user: String, password: String): Login = withContext(Dispatchers.Default) {
        access.withLock {
            val form = request(LOGIN) { ForumParser.form(it, user, password) }
            request(LOGIN, FormDataContent(form), LOGIN, parse = ForumParser::requireLoginResult)
            authenticatedHome()
        }
    }

    suspend fun verifyLegacySession(): Login = withContext(Dispatchers.Default) {
        access.withLock { authenticatedHome() }
    }

    private suspend fun authenticatedHome(): Login = request(INDEX) { html ->
        val page = ForumParser.parse(PageKey.Home, html) { owner = it }
        Login(page as ForumPage.Home, owner)
    }

    suspend fun fetch(key: PageKey): ForumPage = withContext(Dispatchers.Default) {
        access.withLock {
            val page = request(key.address()) { html ->
                ForumParser.parse(key, html) { observed ->
                    if (owner != null && observed != null && observed != owner) throw ForumFailure(Problem.Expired)
                    if (owner != null && observed == null && key == PageKey.Home) throw ForumFailure(Problem.Changed)
                }
            }
            persist(session.encode())
            page
        }
    }

    suspend fun prepare(target: Target): Prepared = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (target.operation == Operation.Edit && target.member?.uid != uid) throw ForumFailure(Problem.Denied)
            val ready = request(WriteForms.source(target)) { WriteForms.prepare(target, it, uid) }
            persist(session.encode())
            ready.bind(this@ForumClient)
        }
    }

    suspend fun submit(prepared: Prepared, draft: Draft, extras: Extras): Receipt = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            prepared.checkIssuer(this@ForumClient)
            val op = draft.target.operation
            val form = if (prepared.refreshNeeded() || op.money || op == Operation.Buy || op == Operation.Profile || op == Operation.Edit ||
                draft.resource != null || extras.packet.isNotBlank()) {
                try {
                    if (op == Operation.Buy || extras.packet.isNotBlank()) {
                        val balances = request(CommunityRoute(Section.Bank).address()) { verifiedDocument(it, uid).bankBalances() }
                        val cost = prepared.defaults.price?.toDouble() ?: extras.packet.toDoubleOrNull() ?: return@withLock Receipt.Rejected(Problem.FormChanged)
                        val amount = balances[if (op == Operation.Buy) "KFB" else "贡献"]?.toDoubleOrNull()
                        if (amount == null || cost > amount) return@withLock Receipt.Rejected(Problem.Denied, "可用余额不足，未提交。")
                    }
                    val fresh = request(prepared.source) { WriteForms.prepare(draft.target, it, uid) }
                    prepared.replaceWith(fresh)
                } catch (e: ForumFailure) {
                    if (e.problem == Problem.Expired) throw e
                    return@withLock Receipt.Rejected(e.problem, "提交前复核失败，未发出操作。请重新读取表单。")
                }
            } else prepared
            val send = form.consume(draft, extras)
            val result = try {
                request(send.address, send.body, prepared.source, mutation = true) { html -> WriteForms.receipt(op, html, uid) }
            } catch (e: ForumFailure) {
                return@withLock when (e.problem) {
                    Problem.Expired -> throw e
                    Problem.Denied, Problem.Busy -> Receipt.Rejected(e.problem)
                    else -> Receipt.Unknown
                }
            }
            if (result is Receipt.Results) persist(session.encode())
            if (result != Receipt.Unknown) return@withLock result
            // An independent read can confirm the desired state without replaying the action.
            if (op == Operation.Favorite || op == Operation.Unfavorite) {
                val route = CommunityRoute(Section.Favorites)
                val favorites = request(route.address()) { CommunityPages.parse(route, it, uid) }
                val present = favorites.rows.any { it.topic?.ref?.id == draft.target.topic?.id }
                if (present && op == Operation.Favorite) return@withLock Receipt.Confirmed
            }
            if (op == Operation.Block || op == Operation.Profile && extras.uploads.isEmpty() && extras.newPassword.isEmpty()) {
                val after = request(prepared.source) { WriteForms.prepare(draft.target, it, uid).defaults }
                if (after.draft.body == draft.body && (op == Operation.Block || after.extras.let {
                        it.email == extras.email && it.topics == extras.topics && it.posts == extras.posts &&
                            it.width == extras.width && it.height == extras.height
                    })) return@withLock Receipt.Confirmed
            }
            Receipt.Unknown
        }
    }

    private suspend fun <T> request(address: String, body: OutgoingContent? = null, referer: String = ROOT,
                                    mutation: Boolean = false, parse: (String) -> T): T {
        session.awaitRequestSlot()
        val response = try {
            http.request(address) {
                header(HttpHeaders.Accept, "text/html")
                // Keep the site representation consistent across native targets.
                header(HttpHeaders.UserAgent, "KFReader/0.1 (Kotlin Multiplatform)")
                header(HttpHeaders.Referrer, referer)
                session.header().takeIf { it.isNotEmpty() }?.let { header(HttpHeaders.Cookie, it) }
                if (body != null) {
                    method = HttpMethod.Post
                    header(HttpHeaders.Origin, ROOT.dropLast(1))
                    setBody(body)
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw ForumFailure(Problem.Offline)
        }
        when (response.status.value) {
            200 -> Unit
            401 -> throw ForumFailure(Problem.Expired)
            403 -> throw ForumFailure(Problem.Denied)
            429 -> throw ForumFailure(Problem.Busy)
            in 500..599 -> throw ForumFailure(if (mutation) Problem.Unexpected else Problem.Busy)
            in 300..399 -> throw ForumFailure(
                if (response.headers[HttpHeaders.Location]?.route("login.php") != null) Problem.Expired else Problem.Changed
            )
            else -> throw ForumFailure(Problem.Changed)
        }
        // A rejected page must not mutate even the in-memory credentials used by the next request.
        val result = parse(response.bodyAsText())
        currentCoroutineContext().ensureActive()
        if (!mutation || result is Receipt.Results || result == Receipt.Confirmed) {
            session.receive(response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        }
        return result
    }

    override fun close() = http.close()
}
