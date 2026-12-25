package app.kf.site

import app.kf.data.AccountData
import app.kf.data.LibraryStore
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.presentation.FavoriteSync
import app.kf.presentation.Library
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpMethod
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*
import kotlin.time.TimeSource

/** This file runs unchanged in both source exports. All requests terminate in MockEngine. */
class PairedLatencyTest {
    private val topic = TopicRef(2, "abc")
    private val reading = viewerMenu + """<h1 class=k_head_title>山顶</h1><div class=k_head_acts>
        <a href='post.php?action=reply&tid=2&fid=1'>回复</a><a href='kf_tidfavor.php?action=favor&tid=2&sf=abc'>收藏</a></div>
        <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>远山</div></div>"""
    private val reply = """<div class=k_flr id=pid43><div class=k_flr_no data-no=1></div>
        <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a><div class=k_flr_body>山间的日落</div></div>"""
    private val replyForm = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
    private val unlocked = buyExample.substringBefore("<input type=button") + "</legend>已解锁的示例</fieldset></div></div>"
    private fun collection(saved: Boolean): String {
        val row = if (!saved) "" else """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>山顶</a></td>
            <td><input type=checkbox name='delid[]' value=2></td></tr>"""
        return viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (saved) 1 else 0} 篇</div>
            <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$row</table>
            <input type=radio name=job value=clear></form></div>"""
    }

    private suspend fun sample(action: String, latency: Long, index: Int) = coroutineScope {
        val reads = mutableListOf<String>()
        var writes = 0
        var requests = 0
        var netNs = 0L
        var saves = 0
        val engine = MockEngine { request ->
            requests++
            val start = TimeSource.Monotonic.markNow()
            delay(latency)
            netNs += start.elapsedNow().inWholeNanoseconds
            val path = request.url.encodedPath
            if (path == "/search.php") {
                assertEquals(HttpMethod.Post, request.method)
                return@MockEngine respond(resultExample)
            }
            if (request.method == HttpMethod.Post || path in setOf("/kf_tidfavor.php", "/job.php")) {
                assertEquals(1, ++writes)
                return@MockEngine respond(when (action) {
                    "add" -> "收藏成功"
                    "remove" -> "取消收藏成功"
                    else -> "操作完成"
                })
            }
            reads += path
            respond(when (path) {
                "/index.php" -> searchExample + Samples.Home
                "/post.php" -> replyForm
                "/profile.php" -> collection((action == "remove") != (writes == 1))
                "/read.php" -> when {
                    action == "buy" -> if (writes == 1) unlocked else buyExample
                    writes == 0 -> reading
                    action == "image" -> reading + reply.replace("日落", "日落<img src='attachment/dusk.png' data-aid=73>")
                    else -> reading + reply
                }
                "/hack.php" -> bankExample
                else -> fail("Unplanned request")
            })
        }
        val http = HttpClient(engine) { followRedirects = false }
        ForumClient(Session(), { saves++; delay(4) }, http).use { api ->
            api.bindOwner(71)
            val store = object : LibraryStore {
                var data = AccountData(1)
                override suspend fun read() = data
                override suspend fun update(transform: (AccountData) -> AccountData): AccountData {
                    saves++; delay(4)
                    return transform(data).also { data = it }
                }
            }
            val library = Library(this, store) { fail() }
            library.awaitWrites()
            val sync = FavoriteSync(this, library, api, { fail() }, { fail() })
            api.fetch(if (action == "search") PageKey.Home else PageKey.Read(topic))
            delay(950)
            reads.clear(); requests = 0; saves = 0; netNs = 0L
            val start = TimeSource.Monotonic.markNow()
            val result = when (action) {
                "search" -> {
                    assertEquals(1, api.search(ForumQuery("星空")).rows.size)
                    "results"
                }
                "add", "remove" -> {
                    sync.change(listOf(Topic(topic, "山顶")), action == "add")
                    assertNull(sync.state.first { !it.busy }.problem)
                    assertEquals(action == "add", 2L in store.data.confirmedBookmarks)
                    "verified"
                }
                else -> {
                    val draft = if (action == "buy") Draft(Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0))
                        else Draft(Target(Operation.Reply, 1, topic), body = "山间的日落", category = "2", files = if (action == "image") 1 else 0)
                    val options = if (action == "image") Extras(uploads = listOf(Upload("png", byteArrayOf(1))))
                        else Extras(accepted = action == "buy")
                    val form = api.prepare(draft.target)
                    when (api.submit(form, draft, options)) {
                        Receipt.Confirmed -> "verified"
                        Receipt.Unknown -> "unknown"
                        else -> fail("Unexpected result")
                    }
                }
            }
            val totalNs = start.elapsedNow().inWholeNanoseconds
            assertEquals(if (action == "search") 0 else 1, writes)
            println("KFPair,$action,$latency,$index,$result,$requests,${reads.size - reads.distinct().size},$writes,$saves,$netNs,$totalNs")
        }
    }

    @Test fun compare() = runBlocking {
        for (latency in listOf(180L, 1200L)) {
            listOf("search", "add", "remove", "buy", "reply", "image").map { action ->
                async { repeat(10) { sample(action, latency, it) } }
            }.awaitAll()
        }
        Unit
    }
}
