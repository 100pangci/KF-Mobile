package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.CommunityRoute
import app.kf.domain.CommunityPage
import app.kf.domain.Section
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
            request(LOGIN, form, ForumParser::requireLoginResult)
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

    private suspend fun <T> request(address: String, fields: Parameters? = null, parse: (String) -> T): T {
        session.awaitRequestSlot()
        val response = try {
            http.request(address) {
                header(HttpHeaders.Accept, "text/html")
                // Keep the site representation consistent across native targets.
                header(HttpHeaders.UserAgent, "KFReader/0.1 (Kotlin Multiplatform)")
                header(HttpHeaders.Referrer, if (fields != null) LOGIN else ROOT)
                session.header().takeIf { it.isNotEmpty() }?.let { header(HttpHeaders.Cookie, it) }
                if (fields != null) {
                    method = HttpMethod.Post
                    header(HttpHeaders.Origin, ROOT.dropLast(1))
                    setBody(FormDataContent(fields))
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
            429, in 500..599 -> throw ForumFailure(Problem.Busy)
            in 300..399 -> throw ForumFailure(
                if (response.headers[HttpHeaders.Location]?.route("login.php") != null) Problem.Expired else Problem.Changed
            )
            else -> throw ForumFailure(Problem.Changed)
        }
        // A rejected page must not mutate even the in-memory credentials used by the next request.
        val result = parse(response.bodyAsText())
        currentCoroutineContext().ensureActive()
        session.receive(response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        return result
    }

    override fun close() = http.close()
}
