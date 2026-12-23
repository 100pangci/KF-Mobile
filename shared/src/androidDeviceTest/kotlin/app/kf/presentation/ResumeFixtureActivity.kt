package app.kf.presentation

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import app.kf.data.AndroidFiles
import app.kf.site.ForumClient
import app.kf.site.Samples
import app.kf.ui.KfApp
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
        setContent { CompositionLocalProvider(LocalMediaClient provides holder.images.client) {
            KfApp(holder.model) { enabled, back -> BackHandler(enabled, back) }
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
    private val network = app.getSystemService(ConnectivityManager::class.java)!!
    private val files = AndroidFiles(app)
    private val returning = files.hasSessionData()
    val model = ForumModel(viewModelScope, files) { session, persist ->
        val engine = MockEngine { request ->
            if (network.activeNetwork == null) throw IOException("Offline fixture")
            when (request.url.encodedPath) {
                "/login.php" -> if (request.method == HttpMethod.Get) respond(Samples.Login) else respond(
                    "<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>",
                    headers = headersOf(HttpHeaders.SetCookie, "sample=fixture; Secure; Max-Age=3600; Path=/"))
                "/index.php" -> respond("<div class=topmenuo><a href='profile.php?action=show&amp;uid=71'>我的资料</a></div>" + Samples.Home + MEDIA_HOME)
                "/thread.php" -> respond(Samples.Listing.substringBefore("<ul class=\"pages\"").replace("顶", ""))
                "/read.php" -> respond(fixturePage(request.url.parameters["tid"]!!.toLong(),
                    request.url.parameters["page"]?.toInt() ?: 1, returning))
                else -> error("Unexpected test route")
            }
        }
        ForumClient(session, persist, HttpClient(engine) { followRedirects = false })
    }
    init {
        viewModelScope.launch {
            if (model.state.first { it !is AppState.Starting } is AppState.SignIn) model.login("示例", "虚构输入")
        }
    }
}

internal fun fixturePage(topicId: Long, page: Int, revised: Boolean) = buildString {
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
