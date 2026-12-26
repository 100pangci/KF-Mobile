package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import kotlinx.coroutines.*
import kotlin.test.*
import kotlin.time.TimeSource

/** A separate MockEngine and session per sample. No URL, request body or response enters the report. */
class RequestTimingTest {
    private val topic = TopicRef(2, "abc")
    private val reading = viewerMenu + """<h1 class=k_head_title>山顶</h1><div class=k_head_acts>
        <a href='post.php?action=reply&tid=2&fid=1'>回复</a><a href='kf_tidfavor.php?action=favor&tid=2&sf=abc'>收藏</a></div>
        <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>远山</div></div>"""
    private val reply = """<div class=k_flr id=pid43><div class=k_flr_no data-no=1></div>
        <a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a><div class=k_flr_body>山间的日落</div></div>"""
    private val replyForm = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
    private val unlocked = buyExample.substringBefore("<input type=button") + "</legend>已解锁的示例</fieldset></div></div>"
    private fun collection(saved: Boolean): String {
        val row = if (!saved) "" else """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>山顶</a></td>
            <td><input type=checkbox name='delid[]' value=2></td></tr>"""
        return viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (saved) 1 else 0} 篇</div>
            <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$row</table>
            <input type=radio name=job value=clear></form></div>"""
    }

    private suspend fun sample(action: String, latency: Long): List<Double> {
        val phases = LongArray(RequestPhase.entries.size)
        val reads = mutableListOf<String>()
        var writes = 0
        var sent = false
        val engine = MockEngine { request ->
            delay(latency)
            val path = request.url.encodedPath
            val box = request.url.parameters["action"]
            if (request.method == HttpMethod.Post || path == "/kf_tidfavor.php" || path == "/job.php") {
                if (path == "/search.php") return@MockEngine respond(resultExample)
                writes++
                sent = true
                return@MockEngine respond("操作完成")
            }
            reads += path + box
            respond(when (path) {
                "/index.php" -> searchExample
                "/post.php" -> replyForm
                "/profile.php" -> collection((action == "remove") != sent)
                "/read.php" -> when {
                    action == "buy" -> if (sent) unlocked else buyExample
                    !sent -> reading
                    action == "image" -> reading + reply.replace("日落", "日落<img src='attachment/dusk.png' data-aid=73>")
                    else -> reading + reply
                }
                "/hack.php" -> bankExample
                "/message.php" -> when (box) {
                    "write" -> mailExample
                    "scout" -> if (sent) trackingRow else emptyTracking
                    "sendbox" -> if (sent) sentBox else emptySentBox
                    "readsnd" -> viewerMenu + """<div class=k_msg_read><div class=k_msg_read_tit>星空</div>
                        <div class=k_msg_read_body>周末一起出发</div></div>"""
                    else -> fail("Unexpected mailbox request")
                }
                else -> fail("Unexpected read")
            })
        }
        val session = if (latency == 0L) Session(pause = {}) else Session()
        suspend fun save() { if (latency > 0) delay(4) }
        val http = HttpClient(engine) { followRedirects = false }
        ForumClient(session, { save() }, http) { phase, nanos -> phases[phase.ordinal] += nanos }.use { api ->
            api.bindOwner(71)
            // Initial reading is outside the measured gesture. Model the user reading before tapping.
            if (action in setOf("add", "buy", "reply", "image")) {
                api.fetch(PageKey.Read(topic))
                if (latency > 0) delay(950)
                phases.fill(0)
                reads.clear()
            }
            val start = TimeSource.Monotonic.markNow()
            when (action) {
                "search" -> assertEquals(1, api.search(ForumQuery("星空")).rows.size)
                "add", "remove" -> {
                    val add = action == "add"
                    val inventory = api.inventory(if (add) emptyList() else listOf(topic))
                    api.changeBookmark(topic, add, inventory.removals[topic.id]) { false }
                    assertEquals(add, api.inventory().page.rows.any { it.topic?.ref == topic })
                }
                else -> {
                    val draft = when (action) {
                        "mail", "copy" -> Draft(Target(Operation.Mail), "星空", "周末一起出发", recipient = "小川", saveCopy = action == "copy")
                        "buy" -> Draft(Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0))
                        else -> Draft(Target(Operation.Reply, 1, topic), body = "山间的日落", category = "2", files = if (action == "image") 1 else 0)
                    }
                    val extras = if (action == "image") Extras(uploads = listOf(Upload("png", byteArrayOf(1)))) else Extras(accepted = action == "buy")
                    val form = api.prepare(draft.target)
                    val receipt = api.submit(form, draft, extras) { save() }
                    assertEquals(if (action == "mail") Receipt.Accepted else Receipt.Confirmed, receipt, action)
                    if (action == "image") assertTrue(form.partial?.contains("缺少本次上传的对应编号") == true)
                    else assertNull(form.partial)
                }
            }
            val elapsed = start.elapsedNow().inWholeNanoseconds
            val requests = reads.size + writes + if (action == "search") 1 else 0
            assertEquals(when (action) { "search" -> 2; "add", "remove" -> 3; "copy" -> 5; else -> 4 }, requests, action)
            assertEquals(if (action == "search") 0 else 1, writes)
            assertTrue(phases.all { it >= 0 })
            return listOf(requests.toDouble(), (reads.size - reads.distinct().size).toDouble(), writes.toDouble()) +
                (phases.toList() + elapsed).map { it / 1e6 }
        }
    }

    @Test fun syntheticRequestBudget() = runBlocking {
        val profile = System.getenv("KF_PHASE_PROFILE") == "1"
        val actions = listOf("search", "add", "remove", "reply", "image", "mail", "copy", "buy")
        for (action in actions) sample(action, 0)
        if (profile) for (latency in listOf(180L, 1200L)) {
            actions.map { action -> async {
                val rows = List(10) { sample(action, latency) }
                val columns = listOf("requests", "repeatedReads", "mutations") + RequestPhase.entries.map { it.name } + "total"
                val summary = columns.mapIndexed { index, column ->
                    val sorted = rows.map { it[index] }.sorted()
                    fun percentile(q: Double): Double {
                        val x = q * sorted.lastIndex
                        val i = x.toInt()
                        return sorted[i] + (sorted[i + 1] - sorted[i]) * (x - i)
                    }
                    "$column=" + "%.2f/%.2f".format(java.util.Locale.ROOT, percentile(.5), percentile(.95))
                }
                println("KFPhase $latency $action " + summary.joinToString(" "))
            } }.awaitAll()
        }
        Unit
    }
}
