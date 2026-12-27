package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.PageKey
import app.kf.domain.Problem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.TimeSource

class ForumClientTest {
    @Test fun successfulLoginPagesWithRetryAfterStopBeforeTheNextExchange() = runTest {
        for (stop in 1..2) {
            var requests = 0
            val engine = MockEngine { req ->
                val html = if (req.method == HttpMethod.Get) Samples.Login else
                    "<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>"
                respond(html, headers = if (++requests == stop) headersOf(HttpHeaders.RetryAfter, "60") else Headers.Empty)
            }
            client(engine).use { api ->
                assertEquals(Problem.Busy, assertFailsWith<ForumFailure> { api.login("例", "示例") }.problem)
                assertEquals(stop, requests)
            }
        }
    }

    private fun client(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false })

    @Test fun loginRequiresAuthenticatedHomeAndSubmitsOnlyOnce() = runTest {
        val engine = MockEngine { request ->
            assertEquals("bbs.99gal.com", request.url.host)
            assertEquals(URLProtocol.HTTPS, request.url.protocol)
            when (request.method to request.url.encodedPath) {
                HttpMethod.Get to "/login.php" -> respond(Samples.Login, headers = headersOf(HttpHeaders.SetCookie, "example=one; Path=/"))
                HttpMethod.Post to "/login.php" -> {
                    assertEquals("example=one", request.headers[HttpHeaders.Cookie])
                    val fields = parseQueryString((request.body as FormDataContent).bytes().decodeToString())
                    assertEquals("输入&示例", fields["pwuser"])
                    assertEquals(" +&%", fields["pwpwd"])
                    respond("<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>")
                }
                HttpMethod.Get to "/index.php" -> respond(Samples.Home)
                else -> fail("Unexpected route")
            }
        }
        client(engine).use { assertEquals(1, it.login("输入&示例", " +&%").home.boards.size) }
        assertEquals(3, engine.requestHistory.size)
    }

    @Test fun redirectsCannotForwardCookiesOrCredentials() = runTest {
        val engine = MockEngine { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "https://example.org/")) }
        client(engine).use { api ->
            assertEquals(Problem.Changed, assertFailsWith<ForumFailure> { api.login("例", "=") }.problem)
        }
        assertEquals(1, engine.requestHistory.size)
    }

    @Test fun statusIsRecognizedBeforeParsing() = runTest {
        listOf(401 to Problem.Expired, 403 to Problem.Denied, 429 to Problem.Busy, 503 to Problem.Busy).forEach { (code, issue) ->
            client(MockEngine { respond("", HttpStatusCode.fromValue(code)) }).use { api ->
                assertEquals(issue, assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }.problem)
            }
        }
    }

    @Test fun concurrentPageLoadsUseOneSerialRequestSlotPerInterval() = runTest {
        val start = TimeSource.Monotonic.markNow()
        var running = false
        val engine = MockEngine {
            assertFalse(running)
            running = true
            delay(10)
            running = false
            respond(Samples.Home)
        }
        client(engine).use { api ->
            List(3) { async { api.fetch(PageKey.Home) } }.awaitAll()
        }
        assertEquals(3, engine.requestHistory.size)
        assertTrue(start.elapsedNow().inWholeMilliseconds >= 1800L)
    }

    @Test fun invalidOrConflictingPagesCannotRotateTheTrustedSession() = runTest {
        val menu = "<div class=topmenuo><a href='profile.php?action=show&amp;uid=82'>我的资料</a></div>"
        for ((html, issue) in listOf(
            "<h1>未知页面</h1>" to Problem.Changed,
            Samples.Home to Problem.Changed,
            menu + Samples.Home to Problem.Expired,
        )) {
            val session = Session().apply { receive(listOf("example=original; Path=/")) }
            val engine = MockEngine {
                respond(html, headers = headersOf(HttpHeaders.SetCookie, "example=replacement; Path=/"))
            }
            ForumClient(session, { fail("Invalid page persisted") }, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                assertEquals(issue, assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }.problem)
                assertEquals("example=original", session.header())
            }
        }
    }
}
