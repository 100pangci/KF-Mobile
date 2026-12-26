package app.kf.presentation

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kf.data.AndroidFiles
import app.kf.domain.Draft
import app.kf.domain.CommunityRoute
import app.kf.domain.ForumQuery
import app.kf.domain.Operation
import app.kf.domain.Section
import app.kf.domain.Target
import app.kf.domain.Topic
import app.kf.domain.TopicRef
import app.kf.site.ForumClient
import app.kf.site.Samples
import app.kf.site.viewerMenu
import app.kf.ui.AndroidReaderHost
import app.kf.ui.LocalMediaClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.io.IOException

/** Installed only in the device-test package. Every request stays in process, even online. */
class ResumeFixtureActivity : ComponentActivity() {
    private val holder by viewModels<FixtureModel>()
    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            runOnUiThread { if (!isDestroyed) holder.model.onConnected() }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        holder.offline = intent.getBooleanExtra("offlineExample", false)
        holder.gallery = intent.hasExtra("sampleScreen") || intent.getBooleanExtra("communityExamples", false)
        if (savedInstanceState == null && intent.getBooleanExtra("communityExamples", false)) holder.showExamples()
        if (savedInstanceState == null) intent.getStringExtra("sampleScreen")?.let { holder.showScreen(it) }
        setContent { CompositionLocalProvider(LocalMediaClient provides holder.images.client) {
            AndroidReaderHost(holder.model) { dark ->
                val bars = SystemBarStyle.auto(0, 0) { dark }
                enableEdgeToEdge(bars, bars)
            }
        } }
    }
    override fun onStart() {
        super.onStart()
        getSystemService(ConnectivityManager::class.java)!!.registerDefaultNetworkCallback(callback)
    }
    override fun onStop() {
        holder.model.onBackground()
        getSystemService(ConnectivityManager::class.java)!!.unregisterNetworkCallback(callback)
        super.onStop()
    }
}

class FixtureModel(app: Application) : AndroidViewModel(app) {
    internal val images = OfflineImages()
    @Volatile var offline = false
    @Volatile var gallery = false
    private val network = app.getSystemService(ConnectivityManager::class.java)!!
    private val files = AndroidFiles(app)
    private val returning = files.hasSessionData()
    val model = ForumModel(viewModelScope, files) { session, persist ->
        val engine = MockEngine { request ->
            if (offline || !gallery && network.activeNetwork == null) throw IOException("Offline fixture")
            if (request.url.encodedPath == "/search.php") return@MockEngine respond(fixtureResults(if (request.method == HttpMethod.Post) 1 else 2))
            if (request.method == HttpMethod.Post && request.url.encodedPath != "/login.php") return@MockEngine respond("结果待核对")
            when (request.url.encodedPath) {
                "/login.php" -> if (request.method == HttpMethod.Get) respond(Samples.Login) else respond(
                    "<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>",
                    headers = headersOf(HttpHeaders.SetCookie, "sample=fixture; Secure; Max-Age=3600; Path=/"))
                "/index.php" -> respond(viewerMenu + fixtureHome + fixtureSearch + accountSummary)
                "/thread.php" -> respond(fixtureControls(request.url.parameters["fid"]!!.toLong()) + fixtureListing)
                "/read.php" -> {
                    val tid = request.url.parameters["tid"]!!.toLong()
                    if (tid == 11L) return@MockEngine respond(sampleGate)
                    val original = fixturePage(tid, request.url.parameters["page"]?.toInt() ?: 1, returning)
                    respond(if (tid == 4L) dailyReading else original)
                }
                "/profile.php" -> respond(if (request.url.parameters["action"] == "favor") sampleLibrary else communityFixture(request.url))
                "/message.php" -> respond(communityFixture(request.url).replace("000/post/motion.gif", "000/post/one.png"))
                else -> respond(communityFixture(request.url))
            }
        }
        ForumClient(session, persist, HttpClient(engine) { followRedirects = false })
    }
    init {
        viewModelScope.launch {
            if (model.state.first { it !is AppState.Starting } is AppState.SignIn) model.login("示例", "虚构输入")
        }
    }

    /** Opt-in screenshot content in the offline test APK only. Do not replace existing edits. */
    fun showScreen(name: String) = viewModelScope.launch {
        val reader = (model.state.first { it is AppState.Active } as AppState.Active).reader
        reader.library.awaitWrites()
        when (name) {
            "search" -> {
                listOf("星图", "山间", "摄影").forEach(reader.library::rememberSearch)
                reader.show(Section.Local)
            }
            "results" -> reader.searchForum(ForumQuery("星"))
            "library" -> reader.openLibrary()
            "message" -> reader.show(CommunityRoute(Section.Message, selector = "read", id = 2))
            "gate" -> reader.open(Topic(TopicRef(11, "abc"), "北山日落机位与徒步路线"))
            "read" -> reader.open(Topic(TopicRef(4, "media"), "山间的傍晚"))
        }
    }

    fun showExamples() = viewModelScope.launch {
        val reader = (model.state.first { it is AppState.Active } as AppState.Active).reader
        reader.library.awaitWrites()
        val examples = listOf(
            Draft(Target(Operation.Mail), "周六一起去看星星吗？", "我带了三脚架和星图，下午五点在北站见。", recipient = "小川"),
            Draft(Target(Operation.New, board = 2), "山顶的第一场流星雨",
                "[b]凌晨两点，云散了。[/b]\n\n等到第一颗流星划过山脊，我才想起按快门。\n\n[quote]如果再去一次，你会带什么？[/quote]\n\n[list]\n[li]三脚架和快门线[/li]\n[li]保温杯和一副手套[/li]\n[/list]",
                keywords = "摄影,观星", category = "2"),
        )
        for (sample in examples) if (reader.library.data.value.drafts.none { it.target.key == sample.target.key }) reader.library.saveDraft(sample)
        reader.select(Tab.Account)
        reader.show(Section.Drafts)
    }
}

private val sampleGate = app.kf.site.buyExample.replace("示例游记", "北山日落机位与徒步路线")
    .replace("可读段落", "从山脚到观景台约四十分钟。下面整理了沿线拍摄点、日落时间和返程公交。")
    .replace("tid=2", "tid=11")

private val sampleLibrary = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 4 篇</div>
    <div class=k_fav_cate><a href='profile.php?action=favor&type=1'>摄影</a><a href='profile.php?action=favor&type=2'>旅行</a></div>
    <table class=k_fav_tbl>""" + listOf(4L to "山间的傍晚", 7L to "雨天的旧书店和一张手绘地图", 8L to "整理了一份适合周末出发的近郊徒步路线",
        9L to "分享几张秋天的城市速写").joinToString("") { (id, title) ->
        val locator = if (id == 4L) "media" else "abc"
        """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$id&sf=$locator'>$title</a></td>
            <td><input type=checkbox name='delid[]' value=$id></td></tr>"""
    } + "</table></div>"

private const val accountSummary = """<div class=topmenuo><a href='guanjianci.php?gjc=example'>被@记录</a></div>
    <div class=ind_smcard><div class=ind_sm_rank>月下旅人</div><div class=ind_sm_top>
    <div class=ind_sm_cell><small>贡献</small><span>2.5</span></div>
    <div class=ind_sm_cell><small>发帖</small><span>128</span></div></div></div>"""

internal val dailyReading = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=4&fid=1'>回复</a></div>""" +
    MEDIA_PAGE.replace("<a class=k_flr_name>远山", "<a class=k_flr_name href='profile.php?action=show&uid=82'>远山")
        .replace("<a class=k_flr_name>云岚", "<a class=k_flr_name href='profile.php?action=show&uid=83'>云岚")
        .replace("<div class=k_flr_body>沿着", """<div class=k_floormenu><a href='post.php?action=quote&fid=1&tid=4&pid=tpc&article=0'>引用</a></div><div class=k_flr_body>沿着""")
        .replace("不可执行", "拍摄地点").replace("inside.png", "panorama.png") + """
        <div class=k_flr id=pid46><div class=k_flr_no data-no=2></div><a class=k_flr_name>小川</a>
        <span class=k_flr_time>昨天 20:30</span><div class=k_flr_body>第一张的云层太美了。你用的是哪支镜头？</div></div>
        <div class=k_flr id=pid47><div class=k_flr_no data-no=3></div><a class=k_flr_name href='profile.php?action=show&uid=82'>远山</a>
        <span class=k_flr_time>昨天 21:16</span><div class=k_flr_body><fieldset><legend>Quote: <a href='#pid46'>小川</a></legend>你用的是哪支镜头？</fieldset>
        这次只带了一支 <b>35mm 定焦</b>，下面是我记下的参数。<pre>ISO 200    f/5.6<br>1/80 s     35 mm</pre>下山的时候天已经黑了，路边几户人家刚点起灯。回头看，山脊上还有最后一点橙色。</div></div>
        """

private data class SampleTopic(val title: String, val author: String, val board: String, val time: String)

private val discussions = listOf(
    SampleTopic("从入门到第一次拍到银河，分享这半年在不同季节和光线下选取机位、构图与后期调色的心得", "山野来信", "摄影交流", "12 分钟前"),
    SampleTopic("想听听大家最近在循环哪张专辑", "半夏", "音乐分享", "18 分钟前"),
    SampleTopic("雨天的旧书店和一张手绘地图", "小川", "日常闲谈", "26 分钟前"),
    SampleTopic("整理了一份适合周末出发的近郊徒步路线", "远山", "旅行手记", "昨天 22:15"),
    SampleTopic("分享几张秋天的城市速写", "橙子", "绘画交流", "昨天 20:30"),
    SampleTopic("大家习惯怎样整理自己的阅读笔记？", "青木", "读书会", "昨天 19:45"),
)

internal val fixtureHome = buildString {
    append(Samples.Home)
    append(MEDIA_HOME.replace("title=", "uname='远山' title=").replace("</a>", "<span class=indexlbtc_s>5 分钟前</span></a>"))
    for ((group, list) in discussions.withIndex().chunked(3).withIndex()) {
        append("<li class=topmenuo3><a>${if (group == 0) "兴趣" else "分享"}</a><ul class=topmenuo2>")
        for ((i, topic) in list) append("<li><a href='thread.php?fid=${i + 2}'>${topic.board}</a></li>")
        append("</ul></li>")
    }
    discussions.forEachIndexed { i, topic ->
        append("<div class=indexlbtc><a href='read.php?tid=${i + 5}&amp;sf=abc' title='《${topic.title}》' uname='${topic.author}'>")
        append("<span class=indexlbtc_l>${topic.board}</span><span class=indexlbtc_s>${topic.time}</span></a></div>")
    }
}

internal val fixtureListing = buildString {
    append("<table class=k_thlist>")
    discussions.forEachIndexed { i, topic ->
        append("<tr><td><a class=k_tt href='read.php?tid=${i + 5}&amp;sf=abc'>${topic.title}</a></td>")
        append("<td><ul><li><a>${15 + i * 7}</a></li></ul></td><td class=bl>${topic.author}</td><td>${topic.time}</td></tr>")
    }
    append("</table>")
    append(Samples.Listing.substringBefore("<ul class=\"pages\"").replace("顶", ""))
}

internal fun fixturePage(topicId: Long, page: Int, revised: Boolean) = buildString {
    if (topicId >= 5L) {
        val topic = discussions[(topicId - 5).toInt()]
        append("<h1 class=k_head_title>${topic.title}</h1>")
        if (topicId == 7L) {
            append("""<div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><a class=k_flr_name>小川</a>
                <div class=k_flr_body>下雨时在巷子里找到了一间旧书店。夹在书页里的地图上，老车站还在河边。</div></div>
                <div class=k_flr id=pid58><div class=k_flr_no data-no=1></div>
                <div class=k_flr_body>我记得那条街。以前从教室就能听见火车的汽笛声。</div></div>
                <div class=k_flr id=pid59><div class=k_flr_no data-no=2></div><a class=k_flr_name>半夏</a>
                <div class=k_flr_body><fieldset><legend>权限不足</legend>不可见</fieldset></div></div>""")
            return@buildString
        }
        append("<div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><a class=k_flr_name>${topic.author}</a>")
        append("<span class=k_flr_time>${topic.time}</span><div class=k_flr_body>")
        if (topicId == 5L) append("""<p>三月的时候，我第一次背着相机走到北山顶。天还没黑，山下的路灯已经亮了。我在观景台上等了三个小时，带回来的照片只有一片雾。</p>
            <p>后来才学会看云图和月相。比起设备，我更在意那天有没有风，回去的路好不好走。下面是几次出门的笔记。</p>
            <p><strong>先找前景，再等天黑</strong></p><p>把三脚架架在小路旁，留一点树影。天色还亮时拍一张地景，再把焦点移到远处最亮的星星上。记得放大检查一下画面的边缘。</p>
            <blockquote>山里没有信号，提前把回程路线存好。夜间不要单独去陌生的山路。</blockquote>
            <p><strong>参数和后期</strong></p><p>这张用的是 20mm 镜头，光圈 f/2.8，曝光 15 秒。降噪时保留了一些颗粒，把山脚下的暖光留在画面里。</p>
            <p>九月底的那次，刚收起相机就看见一颗流星划过头顶。虽然没有拍到，还是觉得那一趟很值得。</p>""")
        append("欢迎大家在这里分享自己的体验。</div></div>")
        return@buildString
    }
    if (topicId == 4L) {
        append(MEDIA_PAGE)
        return@buildString
    }
    if (topicId == 3L) {
        append("<h1 class=k_head_title>另一示例主题</h1>")
        append("<div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>跨主题目标</div></div>")
        return@buildString
    }
    require(topicId == 2L && page in 1..12)
    append("<h1 class=k_head_title>示例主题</h1>")
    val start = (page - 1) * 32
    for (n in start until start + 32) {
        if (revised && n == 325) append("<div class=k_flr id=pid9000><div class=k_flr_body>前插的示例回复</div></div>")
        val id = if (n == 0) "pidtpc" else "pid${n + 700}"
        append("<div class=k_flr id=$id><div class=k_flr_no data-no=$n></div>")
        append("<a class=k_flr_name href='profile.php?action=show&amp;uid=${71 + n % 2}&amp;sf=abc'>示例作者</a>")
        append("<div class=k_flr_body>示例段落 $n")
        if (n == 328) {
            repeat(12) { index ->
                append("<blockquote>阅读标记 ${index + 1}</blockquote>")
                append("第 ${index + 1} 段内容，检查宽度和字号变化后的阅读位置。")
                if (index == 6) {
                    append("<fieldset><legend>Quote: <a href='#pid1023'>原回复</a></legend>引用第 323 楼</fieldset>")
                    append("<a href='read.php?tid=3&amp;sf=def#pidtpc'>查看另一主题</a>")
                }
            }
        }
        append("</div></div>")
    }
    if (revised && page == 11) append("<div class=k_flr id=pid9001><div class=k_flr_body>新增的示例回复</div></div>")
    append("<div class=pages>")
    for (n in setOf(1, page - 1, page + 1, 11, 12).filter { it in 1..12 }) {
        append("<a href='read.php?tid=2&amp;sf=abc&amp;fpage=1&amp;toread=&amp;page=$n'>${if (n == 12) "末页" else n}</a>")
    }
    append("</div>")
}
