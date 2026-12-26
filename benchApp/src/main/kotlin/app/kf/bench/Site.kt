package app.kf.bench

import android.os.Trace
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

internal val requests = AtomicInteger()
internal val favoriteReads = AtomicInteger()
internal lateinit var site: android.content.SharedPreferences
private const val ownerMenu = "<div class=topmenuo><a href='profile.php?action=show&amp;uid=71'>我的资料</a></div>"

// Both revisions parse exactly the same HTML, save their own encrypted session and read SQLite.
internal fun localClient() = HttpClient(MockEngine { request ->
    Trace.beginSection("KFRequest")
    try { requests.incrementAndGet() } finally { Trace.endSection() }
    if (request.url.encodedPath != "/login.php" && request.headers[HttpHeaders.Cookie] != "sample=fixture") {
        return@MockEngine respond("", HttpStatusCode.Unauthorized)
    }
    when (request.url.encodedPath) {
        "/profile.php" -> {
            check(request.method == HttpMethod.Get && request.url.parameters["action"] == "favor")
            favoriteReads.incrementAndGet()
            val saved = site.getBoolean("saved", false)
            val row = if (!saved) "" else """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=1&sf=abc'>山间游记 1</a></td>
                <td><input name='delid[]' value='1'></td></tr>"""
            respond(ownerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (saved) 1 else 0} 篇</div><table class=k_fav_tbl>$row</table></div>""")
        }
        "/kf_tidfavor.php" -> {
            check(request.url.parameters["tid"] == "1" && !site.getBoolean("saved", false))
            check(site.edit().putBoolean("saved", true).commit())
            respond("收藏成功")
        }
        "/login.php" -> if (request.method == HttpMethod.Get) respond(
            "<form name=login method=post action='login.php?'><input name=pwuser><input name=pwpwd type=password></form>"
        ) else respond("<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>首页</a>",
            headers = headersOf(HttpHeaders.SetCookie, "sample=fixture; Secure; Max-Age=86400; Path=/"))
        "/index.php" -> respond(buildString {
            append("<div class=topmenuo><a href='profile.php?action=show&amp;uid=71'>我的资料</a></div>")
            append("<li class=topmenuo3><a>讨论</a><ul class=topmenuo2><li><a href='thread.php?fid=1'>示例版</a></li></ul></li>")
            for (id in 1..30) {
                append("<div class=indexlbtc><a href='read.php?tid=$id&amp;sf=abc' title='《山间游记 $id》' uname='示例作者'>")
                append("<span class=indexlbtc_l>旅行</span><span class=indexlbtc_s>昨天</span></a></div>")
            }
        })
        "/thread.php" -> respond(buildString {
            append("<table class=k_thlist>")
            for (id in 1..30) {
                append("<tr><td><a class=k_tt href='read.php?tid=$id&amp;sf=abc'>山间游记 $id</a></td>")
                append("<td><ul><li><a>63</a></li></ul></td><td class=bl>示例作者</td><td>昨天</td></tr>")
            }
            append("</table>")
        })
        "/read.php" -> {
            val id = request.url.parameters["tid"]!!.toInt()
            require(id in 1..30)
            if (id % 10 == 7) delay(1_500) // Used only by the 30-topic navigation check.
            respond(buildString {
                append(ownerMenu)
                append("<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=$id&sf=abc'>收藏</a></div>")
                append("<h1 class=k_head_title>山间游记 $id</h1>")
                for (n in 0 until 64) {
                    val pid = if (n == 0) "pidtpc" else "pid${1000 + n}"
                    append("<div class=k_flr id=$pid><div class=k_flr_no data-no=$n></div>")
                    append("<a class=k_flr_name>示例作者 $n</a><span class=k_flr_time>昨天</span>")
                    append("<div class=k_flr_body>旅途记录 $id · 段落 $n<br>山谷渐渐安静下来，远处的小路还留着一点余晖。")
                    append("<br>绕过溪流再回头，山顶的云已经散了。</div></div>")
                }
            })
        }
        else -> error("Unknown fixture path")
    }
}) { followRedirects = false }
