package app.kf.presentation

import android.graphics.*
import app.kf.site.mediaDefaults
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList

/** All bytes are drawn locally. Recording paths alone is sufficient to detect speculative loads. */
internal class OfflineImages {
    val paths = CopyOnWriteArrayList<String>()
    @Volatile var receivedCredentials = false
    val client: () -> HttpClient = {
        HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            if (listOf(HttpHeaders.Cookie, HttpHeaders.Authorization, HttpHeaders.Referrer).any { it in request.headers }) {
                receivedCredentials = true
            }
            paths.add(path)
            when {
                path.endsWith("/motion.gif") || path.endsWith("/em01.gif") -> respond(motionGif(), headers = headersOf(HttpHeaders.ContentType, "image/gif"))
                path == "/retry.png" && paths.count { it == path } == 1 -> respond("", HttpStatusCode.ServiceUnavailable)
                path == "/redirect.png" -> respond("", HttpStatusCode.Found,
                    headersOf(HttpHeaders.Location, "https://example.org/unrequested.png"))
                else -> respond(fixturePng(path), headers = headersOf(HttpHeaders.ContentType, "image/png"))
            }
        }) { mediaDefaults() }
    }
}

// Two uniform 16 x 16 frames, 220 ms each, infinite loop. No production resources.
internal fun motionGif() = android.util.Base64.decode(
    "R0lGODlhEAAQAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQAFgAAACwAAAAAEAAQAAAIHQABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFgQEBACH5BAEWAAEALAAAAAAQABAAgQAA/wAAAAAAAAAAAAgdAAEIHEiwoMGDCBMqXMiwocOHECNKnEixosWBAQEAOw==",
    android.util.Base64.DEFAULT)

internal fun fixturePng(path: String): ByteArray {
    val icon = path.startsWith("/000/post/") || path.startsWith("/0000000000/post/smile/")
    val dusk = path.endsWith("dusk.png")
    val tall = path == "/panorama.png"
    val bitmap = Bitmap.createBitmap(if (icon) 80 else if (tall) 360 else 1200, if (icon) 80 else if (tall) 3200 else 800, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    if (icon) {
        val variation = path.substringAfterLast("em").substringBefore('.').toIntOrNull()
        paint.color = if (variation != null) Color.HSVToColor(floatArrayOf(variation * 30f, .46f, 1f))
            else if (path.endsWith("one.png")) 0xffffcc72.toInt() else 0xffff9e92.toInt()
        canvas.drawCircle(40f, 40f, 37f, paint)
        paint.color = 0xff52293d.toInt()
        for (x in listOf(26f, 54f)) canvas.drawCircle(x, 32f, 4f, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 4f
        when (variation?.rem(3)) {
            1 -> canvas.drawCircle(40f, 52f, 6f, paint)
            2 -> canvas.drawLine(30f, 51f, 50f, 51f, paint)
            else -> canvas.drawArc(26f, 34f, 54f, 58f, 15f, 150f, false, paint)
        }
    } else if (tall) {
        paint.textSize = 36f
        for (i in 0 until 16) {
            paint.color = Color.HSVToColor(floatArrayOf(254f - 10f * i, .38f, .45f + i * .02f))
            canvas.drawRect(0f, i * 200f, 360f, (i + 1) * 200f, paint)
            paint.color = Color.WHITE
            canvas.drawText("${i + 1} / 16", 32f, 110f + i * 200f, paint)
        }
    } else {
        val palette = if (dusk) listOf("#242449", "#9b6483", "#feac84", "#9d617b", "#603857", "#32253e", "#18182e")
            else listOf("#183d58", "#60a5b3", "#ffd7a5", "#66868e", "#345c72", "#12364f", "#082034")
        val colors = palette.map(Color::parseColor)
        paint.shader = LinearGradient(0f, 0f, 0f, 540f, colors.take(3).toIntArray(), null, Shader.TileMode.CLAMP)
        canvas.drawPaint(paint)
        paint.shader = null
        paint.color = 0xffffedcd.toInt()
        canvas.drawCircle(if (dusk) 822f else 378f, 305f, 112f, paint)
        for (layer in 0..3) {
            paint.color = colors[3 + layer]
            val hills = Path().apply {
                moveTo(0f, 800f)
                for (x in 0..1200 step 3) {
                    val wave = kotlin.math.sin(x / 153.0 + 1.7 * layer) * 76 + kotlin.math.sin(x / 41.0 + layer) * 15
                    lineTo(x.toFloat(), 398f + layer * 95f + wave.toFloat())
                }
                lineTo(1200f, 800f)
                close()
            }
            canvas.drawPath(hills, paint)
        }
    }
    return ByteArrayOutputStream().use {
        check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
        bitmap.recycle()
        it.toByteArray()
    }
}

internal const val MEDIA_HOME = """<div class=indexlbtc><a href='read.php?tid=4&amp;sf=media' title='《山间的傍晚》'>
    <span class=indexlbtc_t><span class=indexlbtc_l>摄影</span>山间的傍晚</span></a></div>"""

internal const val MEDIA_PAGE = """<h1 class=k_head_title>山间的傍晚</h1>
    <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><a class=k_flr_name>远山</a>
    <span class=k_flr_time>昨天 18:45</span><div class=k_flr_body>沿着山脊走到日落，<s>差点错过</s>刚好赶上！<img src='000/post/one.png'><img src='000/post/two.png'><br>也欢迎去<a href='thread.php?fid=1'>示例版</a>看看。<fieldset><legend>Quote:</legend>光线变化得真快。<blockquote>日落后再等一会儿。</blockquote>山谷里还留着一点暖色。</fieldset>第一张 · 暮色<img src='https://images.example.org/dusk.png'>第二张 · 天光<img src='https://images.example.org/retry.png'>
    <details><summary>拍摄笔记</summary>慢快门，使用三脚架。<img src='https://images.example.org/inside.png'></details>
    <fieldset><legend>权限不足</legend>不可见<img src='https://images.example.org/locked.png'></fieldset>
    <a href='https://example.org/notes'>外部参考</a> · <a href='profile.php?action=edit'>不可执行</a></div></div>
    <div class=k_flr id=pid45><div class=k_flr_no data-no=1></div><a class=k_flr_name>云岚</a>
    <div class=k_flr_body>喜欢第一张。<img src='https://images.example.org/redirect.png'></div></div>"""
