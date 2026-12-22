package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.time.TimeSource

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
    private var lastRequest: TimeSource.Monotonic.ValueTimeMark? = null

    suspend fun login(user: String, password: String): ForumPage.Home = withContext(Dispatchers.Default) {
        access.withLock {
            val form = ForumParser.form(request(LOGIN), user, password)
            ForumParser.requireLoginResult(request(LOGIN, form))
            ForumParser.parse(PageKey.Home, request(INDEX)) as ForumPage.Home
        }
    }

    suspend fun fetch(key: PageKey): ForumPage = withContext(Dispatchers.Default) {
        val html = access.withLock {
            val body = request(key.address())
            persist(session.encode())
            body
        }
        currentCoroutineContext().ensureActive()
        ForumParser.parse(key, html)
    }

    private suspend fun request(address: String, fields: Parameters? = null): String {
        lastRequest?.let { delay(900L - it.elapsedNow().inWholeMilliseconds) }
        lastRequest = TimeSource.Monotonic.markNow()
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
        session.receive(response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        return response.bodyAsText()
    }

    override fun close() = http.close()
}
