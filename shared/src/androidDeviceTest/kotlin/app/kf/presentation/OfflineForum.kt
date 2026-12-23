package app.kf.presentation

import app.kf.data.TestFiles
import app.kf.domain.Board
import app.kf.domain.Topic
import app.kf.domain.TopicRef
import app.kf.site.ForumClient
import app.kf.site.Samples
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.assertIs

/** Runs the normal model, parser, repository and database against synthetic, in-process HTTP responses. */
internal class OfflineForum : AutoCloseable {
    private var scope = MainScope()
    val files = TestFiles()
    val topic = Topic(TopicRef(2, "abc"), "示例主题")
    val board = Board(1, "示例版", "讨论")
    @Volatile var expire = false
    @Volatile var uid: Long? = 71L
    @Volatile var homeStatus = HttpStatusCode.OK
    @Volatile var verifiedLegacyCookie = false
    @Volatile var revision = 1
    @Volatile var omitFirstReply = false
    @Volatile var onRead: suspend () -> Unit = {}
    var model = newModel()
        private set

    private fun newModel() = ForumModel(scope, files) { session, persist ->
        val engine = MockEngine { request ->
            when (request.url.encodedPath) {
                "/login.php" -> if (request.method == HttpMethod.Get) respond(Samples.Login) else respond(
                    "<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>",
                    headers = headersOf(HttpHeaders.SetCookie, "sample=example; Secure; Max-Age=3600; Path=/"),
                )
                "/index.php" -> {
                    if (request.headers[HttpHeaders.Cookie] == "sample=legacy") verifiedLegacyCookie = true
                    val menu = uid?.let { "<div class=topmenuo><a href='profile.php?action=show&amp;uid=$it'>我的资料</a></div>" }.orEmpty()
                    respond(menu + Samples.Home, homeStatus)
                }
                "/thread.php" -> respond(Samples.Listing.replace("顶", "").substringBefore("<ul class=\"pages\""))
                "/read.php" -> {
                    onRead()
                    if (expire) respond("", HttpStatusCode.Unauthorized)
                    else respond(reading(request.url.parameters["page"]?.toInt() ?: 1))
                }
                else -> error("Unexpected path in offline test")
            }
        }
        ForumClient(session, persist, HttpClient(engine) { followRedirects = false })
    }

    private fun reading(page: Int) = buildString {
        require(page in 1..3)
        append("<h1 class=k_head_title>版本 $revision</h1>")
        repeat(12) { index ->
            val number = (page - 1) * 12 + index
            if (omitFirstReply && number == 1) return@repeat
            append("<div class=k_flr><div class=k_flr_no data-no=$number></div>")
            append("<div class=k_flr_body>示例段落 $number<br>第二行<br>第三行</div></div>")
        }
        if (page < 3) append("<div class=pages><a href='read.php?tid=2&amp;sf=abc&amp;page=${page + 1}'>下一页</a></div>")
    }

    suspend fun signIn(name: String = "示例"): Reader = withContext(Dispatchers.Main) {
        model.state.first { it is AppState.SignIn }
        model.login(name, "虚构输入")
        val result = model.state.first { it !is AppState.SignIn || !it.busy }
        assertIs<AppState.Active>(result).reader
    }

    suspend fun recreate(): AppState {
        scope.coroutineContext.job.cancelAndJoin()
        scope = MainScope()
        model = newModel()
        return model.state.first { it !is AppState.Starting }
    }

    override fun close() {
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        files.close()
    }
}
