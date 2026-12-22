package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.PageKey
import app.kf.domain.Problem
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ForumClientTest {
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
        client(engine).use { assertEquals(1, it.login("输入&示例", " +&%").boards.size) }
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
}
