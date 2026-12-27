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
    @Volatile var readStatus = HttpStatusCode.OK
    val loginRequests = java.util.concurrent.atomic.AtomicInteger()
    val homeRequests = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var verifiedLegacyCookie = false
    @Volatile var revision = 1
    @Volatile var pageCount = 3
    val readRequests = java.util.concurrent.CopyOnWriteArrayList<Int>()
    val boardRequests = java.util.concurrent.CopyOnWriteArrayList<Int>()
    @Volatile var longBoard = false
    @Volatile var insertTopic = false
    @Volatile var overlapThird = false
    @Volatile var legacyFloors = false
    @Volatile var omitFloor: Int? = null
    @Volatile var onRead: suspend () -> Unit = {}
    @Volatile var customPage: ((Long, Int) -> String)? = null
    @Volatile var homeBody = Samples.Home
    @Volatile var community = false
    val submissions = java.util.concurrent.atomic.AtomicInteger()
    val resultPages = java.util.concurrent.atomic.AtomicInteger()
    val saved = java.util.concurrent.CopyOnWriteArraySet<Long>()
    val bookmarkWrites = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var delayBookmark = false
    val inventoryReads = java.util.concurrent.atomic.AtomicInteger()
    val copyChoices = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
    val purchases = java.util.concurrent.atomic.AtomicInteger()
    val claims = java.util.concurrent.atomic.AtomicInteger()
    private fun savedPage() = buildString {
        append(app.kf.site.viewerMenu)
        append("<div class=k_fav><div class=k_fav_sub>收藏主题 ${saved.size} 篇</div><form method=post action='profile.php?action=favor&'>")
        append("<input type=radio name=job value=clear><table class=k_fav_tbl>")
        for (id in saved) append("<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$id&sf=abc'>示例主题</a></td><td><input name='delid[]' value=$id></td></tr>")
        append("</table></form></div>")
    }
    val detailReads = java.util.concurrent.atomic.AtomicInteger()
    @Volatile var mailboxFixture: ((String?) -> String?)? = null
    @Volatile var favoriteFixture: ((String?) -> String)? = null
    @Volatile var loseFirstMove = false
    @Volatile var growthFixture: String? = null
    @Volatile var loseReply = false
    @Volatile var postReceipt: String? = null
    @Volatile var editForm: String? = null
    @Volatile var onMessage: suspend () -> Unit = {}
    var model = newModel()
        private set

    private fun newModel() = ForumModel(scope, files) { session, persist ->
        val engine = MockEngine { request ->
            if (request.url.encodedPath == "/login.php") loginRequests.incrementAndGet()
            if (community && request.url.encodedPath == "/kf_growup.php" && request.url.parameters["ok"] != null) {
                check(request.method == HttpMethod.Get && request.url.parameters["ok"] == "3")
                claims.incrementAndGet()
                return@MockEngine respond("""<head><meta http-equiv=refresh content='2;url=kf_growup.php'></head>
                    <body><center><div>提示信息<br><span style='color:red'>领取成功，请明天再来</span><br><a href='kf_growup.php'>如果您的浏览器没有自动跳转,请点击这里</a></div></center></body>""")
            }
            if (community && request.url.encodedPath == "/job.php") {
                check(request.url.parameters["action"] == "buytopic" && request.url.parameters["pid"] == "tpc")
                purchases.incrementAndGet()
                return@MockEngine respond("操作完成")
            }
            if (request.url.encodedPath == "/kf_tidfavor.php") {
                bookmarkWrites.incrementAndGet()
                if (!delayBookmark) saved.add(request.url.parameters["tid"]!!.toLong())
                return@MockEngine respond("收藏成功")
            }
            if (!community && request.url.encodedPath == "/profile.php" && request.url.parameters["action"] == "favor") {
                if (request.method == HttpMethod.Post) {
                    val fields = parseQueryString((request.body as io.ktor.client.request.forms.FormDataContent).bytes().decodeToString())
                    check(fields["job"] == "clear")
                    saved.remove(fields["delid[]"]!!.toLong())
                    bookmarkWrites.incrementAndGet()
                    return@MockEngine respond("操作完成")
                }
                inventoryReads.incrementAndGet()
                return@MockEngine respond(savedPage())
            }
            if (community && request.url.encodedPath != "/login.php" && request.method == HttpMethod.Post) {
                val number = submissions.incrementAndGet()
                if (loseFirstMove && request.url.encodedPath == "/profile.php" && number == 1) throw kotlinx.io.IOException("lost")
                if (loseReply && request.url.encodedPath == "/post.php") throw kotlinx.io.IOException("lost")
                if (request.url.encodedPath == "/post.php") postReceipt?.let { return@MockEngine respond(it) }
                if (request.url.encodedPath == "/kf_fw_ig_mybpdt.php") {
                    val fields = (request.body as io.ktor.client.request.forms.FormDataContent).formData
                    check(fields["do"] == "4" && fields["id"] == "105")
                    return@MockEngine respond("装备完毕<br>请刷新")
                }
                if (request.url.encodedPath == "/message.php") {
                    val fields = parseQueryString((request.body as io.ktor.client.request.forms.FormDataContent).bytes().decodeToString())
                    if (fields["action"] == "write") copyChoices += fields["ifsave"] != null
                    mailboxFixture?.invoke(null)?.let { return@MockEngine respond(it) }
                }
                if (request.url.encodedPath == "/search.php") return@MockEngine respond(fixtureResults(1))
                return@MockEngine respond("结果待核对")
            }
            when (request.url.encodedPath) {
                "/search.php" -> {
                    check(community && request.url.parameters["page"] == "2")
                    resultPages.incrementAndGet()
                    respond(fixtureResults(2))
                }
                "/login.php" -> if (request.method == HttpMethod.Get) respond(Samples.Login) else respond(
                    "<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>",
                    headers = headersOf(HttpHeaders.SetCookie, "sample=example; Secure; Max-Age=3600; Path=/"),
                )
                "/index.php" -> {
                    homeRequests.incrementAndGet()
                    if (request.headers[HttpHeaders.Cookie] == "sample=legacy") verifiedLegacyCookie = true
                    val menu = uid?.let { "<div class=topmenuo><a href='profile.php?action=show&amp;uid=$it'>我的资料</a></div>" }.orEmpty()
                    respond(menu + homeBody + if (community) fixtureSearch else "", homeStatus)
                }
                "/thread.php" -> {
                    val number = request.url.parameters["page"]?.toInt() ?: 1
                    boardRequests += number
                    respond(if (community) fixtureControls(1) + fixtureListing else if (longBoard) listing(number)
                        else Samples.Listing.replace("顶", "").substringBefore("<ul class=\"pages\""))
                }
                "/read.php" -> {
                    val number = request.url.parameters["page"]?.toInt() ?: 1
                    readRequests += number
                    onRead()
                    if (expire) respond("", HttpStatusCode.Unauthorized)
                    else respond(customPage?.invoke(request.url.parameters["tid"]!!.toLong(), number) ?: reading(number), readStatus)
                }
                else -> {
                    check(community)
                    if (request.url.encodedPath == "/post.php" && request.url.parameters["action"] == "modify") {
                        editForm?.let { return@MockEngine respond(it) }
                    }
                    if (request.url.encodedPath == "/profile.php" && request.url.parameters["action"] == "favor") {
                        favoriteFixture?.let { inventoryReads.incrementAndGet(); return@MockEngine respond(it(request.url.parameters["type"])) }
                    }
                    if (request.url.encodedPath == "/kf_growup.php") growthFixture?.let { return@MockEngine respond(it) }
                    if (request.url.encodedPath == "/message.php") mailboxFixture?.invoke(request.url.parameters["action"])?.let {
                        return@MockEngine respond(it)
                    }
                    if (request.url.parameters["action"] == "read") {
                        detailReads.incrementAndGet()
                        onMessage()
                    }
                    respond(communityFixture(request.url))
                }
            }
        }
        ForumClient(session, persist, HttpClient(engine) { followRedirects = false })
    }

    private fun listing(page: Int) = buildString {
        require(page in 1..3)
        append("<table class=k_thlist>")
        fun topicRow(id: Int, title: String, pinned: Boolean = false) {
            append("<tr><td><a class=k_tt href='read.php?tid=$id&amp;sf=abc'>$title</a></td>")
            if (pinned) append("<td><span class=k_statusmark>顶</span></td>")
            append("</tr>")
        }
        topicRow(500, "置顶示例", pinned = true)
        if (page == 2) topicRow(502, "第二页置顶", pinned = true)
        if (page == 3 && insertTopic) topicRow(501, "版块新主题")
        for (i in (page - 1) * 18 + 1..page * 18) topicRow(if (i == 40) 2 else 100 + i, "讨论 $i")
        append("</table><div class=pages>")
        if (page > 1) append("<a href='thread.php?fid=1&amp;page=${page - 1}'>上一页</a>")
        if (page < 3) append("<a href='thread.php?fid=1&amp;page=${page + 1}'>下一页</a>")
        append("</div>")
    }

    private fun reading(page: Int) = buildString {
        require(page in 1..pageCount)
        append("<h1 class=k_head_title>版本 $revision</h1>")
        val start = if (page == 3 && overlapThird) 23 else (page - 1) * 12
        for (number in start until page * 12) {
            if (number == omitFloor) continue
            val id = if (number == 0) "pidtpc" else "pid${number + 700}"
            append("<div class=k_flr")
            if (!legacyFloors) append(" id=$id")
            append("><div class=k_flr_no data-no=$number></div>")
            append("<div class=k_flr_body>示例段落 $number<br>第二行<br>第三行</div></div>")
        }
        if (page > 1) append("<div class=pages><a href='read.php?tid=2&amp;sf=abc&amp;page=${page - 1}'>上一页</a></div>")
        if (page < pageCount) append("<div class=pages><a href='read.php?tid=2&amp;sf=abc&amp;page=${page + 1}'>下一页</a></div>")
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
