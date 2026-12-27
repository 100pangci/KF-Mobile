package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.*

class ReceiptTraceTest {
    private val secret = "SYNTHETIC_HIDDEN_86421"

    @Test fun roundSixTraceCannotReceiveSiteStringsOrAlterRequests() = runTest {
        val target = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val form = imageEditExample.replace("ephemeral", secret).replace("山顶原来的文字", "旧文字$secret")
        val page = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>新文字$secret<img src='attachment/$secret.png'></div></div>"""
        fun box(label: String, more: String = "") = viewerMenu + "<div class=k_msgbox title='$secret'><div class=k_msgbox_txt>$label</div>$more</div>"
        for (scenario in listOf("ok", "unknown", "http", "redirect", "malformed", "lost", "denied", "review")) {
            var baseline: Pair<List<String>, Receipt>? = null
            for (enabled in listOf(false, true)) {
                val requests = mutableListOf<String>()
                val engine = MockEngine { request ->
                    requests += request.method.value + request.url.encodedPath
                    when {
                        request.url.encodedPath == "/read.php" -> respond(page)
                        request.method == HttpMethod.Get -> respond(form)
                        else -> when (scenario) {
                            "ok" -> respond(box("编辑成功"), headers = headersOf(HttpHeaders.SetCookie, "fiction=$secret; Secure"))
                            "denied" -> respond(box("无权操作"))
                            "review" -> respond(box("帖子已提交，等待审核"))
                            "unknown" -> respond(box("$secret 未知独立提示"))
                            "malformed" -> respond(box("编辑成功", "<i data-aid='$secret'></i>"))
                            "redirect" -> respond(secret, HttpStatusCode.Found, headersOf(HttpHeaders.Location, "read.php?tid=2&secret=$secret#pid7821439"))
                            "lost" -> throw IOException("$secret /private/fiction.png")
                            else -> respond(secret, HttpStatusCode.InternalServerError)
                        }
                    }
                }
                ForumClient(Session(pause = {}), {}, HttpClient(engine) { followRedirects = false }).use { api ->
                    api.bindOwner(71)
                    val trace = api.trace
                    assertNull(trace.summary())
                    if (enabled) trace.start()
                    val prepared = api.prepare(target)
                    val draft = prepared.defaults.draft.copy(body = "新文字$secret [attachment=6]")
                    val result = api.submit(prepared, draft, Extras())
                    assertEquals(1, requests.count { it.startsWith("POST") })
                    val call = requests.toList() to result
                    if (!enabled) {
                        baseline = call
                        assertNull(trace.summary())
                        return@use
                    }
                    assertEquals(baseline, call, scenario)
                    val summary = assertNotNull(trace.summary())
                    for (needle in listOf(secret, "86421", "7821439", "pid33", "uid=", "read.php", "post.php", "attachment/",
                        "k_msgbox", "[attachment", "新文字", "旧文字", "无权操作", "fiction", "Cookie", "png", "http://", "https://")) {
                        assertFalse(needle in summary, scenario)
                    }
                    assertContains(summary, "编辑提交")
                    assertContains(summary, when (scenario) {
                        "ok" -> "成功回执"
                        "unknown" -> "未识别独立提示"
                        "http" -> "HTTP 5xx"
                        "redirect" -> "跳转冲突"
                        "malformed" -> "编号损坏"
                        "lost" -> "传输失败"
                        "denied" -> "明确拒绝"
                        else -> "待审核"
                    })
                    if (scenario == "ok") assertNotNull(prepared.verifiedPage)
                    prepared.verifiedPage?.let {
                        assertFalse("进入视口" in summary)
                        val cache = Json.encodeToString(it)
                        assertFalse(trace.token.toString() in cache)
                        assertFalse("visibility" in cache)
                        assertFalse("Signal" in cache)
                        assertContains(summary, "原附件或标题未核实")
                    }
                    api.bindOwner(72)
                    assertNull(trace.summary())
                }
            }
        }
    }

    @Test fun roundSixTraceExpiresClearsBoundsAndIgnoresClockFailure() {
        var time = 5L
        var broken = false
        val trace = ReceiptTrace { if (broken) error(secret) else time }
        trace.record(Signal.Form)
        assertNull(trace.summary())
        trace.start()
        val initial = assertNotNull(trace.summary())
        repeat(500) { time++; trace.record(Signal.Form) }
        val summary = assertNotNull(trace.summary())
        assertTrue(summary.lines().size < 300)
        assertContains(summary, "未测")
        broken = true
        trace.record(Signal.SubmitEdit)
        broken = false
        assertEquals(summary, trace.summary())
        time += 30 * 60_000
        assertNull(trace.summary())
        trace.start()
        assertNotEquals(initial, trace.summary())
        trace.clear()
        assertNull(trace.summary())
    }
}
