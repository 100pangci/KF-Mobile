package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import com.fleeksoft.ksoup.Ksoup
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpMethod
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class RichReplyTest {
    private val topic = TopicRef(2, "abc")
    private val target = Target(Operation.Reply, 1, topic)
    private fun render(html: String) = Post(1, null, null, bodyBlocks(Ksoup.parse("<div class=k_flr_body>$html</div>").selectFirst(".k_flr_body")!!))

    @Test fun visibleTextAndImagesMustMatchInOrderOutsideSignaturesAndQuotes() {
        val draft = Draft(target, body = "[b]山 & 海[/b][img]https://example.org/sea.png[/img]晚风")
        val actual = "<b>山&nbsp;&amp; 海</b><img src='https://example.org/sea.png'>晚风"
        assertTrue(render(actual).matchesBody(draft, emptyMap()))
        assertTrue(render("<img src='https://example.org/sea.png'>").matchesBody(draft.copy(body = "[img]https://example.org/sea.png[/img]"), emptyMap()))
        for (bad in listOf("<blockquote>$actual</blockquote>", "<div class=signature>$actual</div>", actual.replace("sea", "wind"),
            actual.replace("晚风", ""), "晚风" + actual.substringBefore("晚风"))) assertFalse(render(bad).matchesBody(draft, emptyMap()))
    }

    @Test fun nestedQuoteCodeListLinkAndFoldKeepTheirStructure() {
        val body = "[quote]海[quote]山[/quote][/quote][list][li]云[/li][li]风[/li][/list][code]x  = 1[/code]" +
            "[fold=更多][url=https://example.org/path]照片[/url][/fold]"
        val html = "<blockquote>海<blockquote>山</blockquote></blockquote><ul><li>云</li><li>风</li></ul><pre>x  = 1</pre>" +
            "<details><summary>更多</summary><a href='https://example.org/path'>照片</a></details>"
        val draft = Draft(target, body = body)
        assertTrue(render(html).matchesBody(draft, emptyMap()))
        for (bad in listOf(html.replace("path", "other"), html.replace("x  =", "x ="), html.replace("更多", "收起"), html.replace("风", "雷")))
            assertFalse(render(bad).matchesBody(draft, emptyMap()))
        val sale = Draft(target, body = "[sell=7]海与山[/sell]")
        assertTrue(render("海与山").copy(salePrices = listOf(7)).matchesBody(sale, emptyMap()))
        assertFalse(render("海与山").copy(salePrices = listOf(8)).matchesBody(sale, emptyMap()))
    }

    @Test fun issuedAttachmentIdsAndPartialResultsAreSeparateFromBodyEvidence() {
        val files = listOf(Upload("png", byteArrayOf(1)), Upload("gif", byteArrayOf(2)))
        val image = "<img data-aid=5 src='attachment/a.png'>"
        val draft = Draft(target, body = "海与山的照片", files = 2)
        val pair = image + "<img data-aid=6 src='attachment/b.gif'>"
        assertEquals(2, render(draft.body + pair).matchBody(draft, emptyMap(), files, listOf(5, 6))?.attachments)
        assertEquals(1, render(draft.body + image).matchBody(draft, emptyMap(), files)?.attachments)
        assertEquals(0, render(draft.body).matchBody(draft, emptyMap(), files)?.attachments)
        assertNull(render(draft.body + pair).matchBody(draft, emptyMap(), files, listOf(6, 5)))
        assertNull(render("<blockquote>${draft.body}</blockquote>" + pair).matchBody(draft, emptyMap(), files))
        assertEquals(2, render(pair).matchBody(draft.copy(body = ""), emptyMap(), files, listOf(5, 6))?.attachments)
        assertNull(render(pair).matchBody(draft.copy(body = ""), emptyMap(), files))
    }

    @Test fun aTorrentNeedsTheIssuedNumberAndAVisibleLocalStaticFile() {
        val draft = Draft(target, files = 1)
        val files = listOf(Upload("torrent", byteArrayOf(1)))
        val link = "<a data-aid=12 href='attachment/example.torrent'>文件</a>"
        assertEquals(1, render(link).matchBody(draft, emptyMap(), files, listOf(12))?.attachments)
        assertNull(render(link).matchBody(draft, emptyMap(), files))
        for (bad in listOf(link.replace("12", "13"), link.replace("attachment/", "https://example.org/"),
            link.replace("torrent", "png"), link.replace("data-aid", "hidden data-aid"), link.replace("example.torrent", "download.php?id=12"))) {
            assertNull(render(bad).matchBody(draft, emptyMap(), files, listOf(12)))
        }
    }

    @Test fun lostReplyResponseFollowsOneAdjacentPageAndRequiresUniqueCandidateAcrossBoth() = runTest {
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val header = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>"
        fun row(id: Int, uid: Int) = "<div class=k_flr id=pid$id><a class=k_flr_name href='profile.php?action=show&uid=$uid'>甲</a><div class=k_flr_body>晚风和星星</div></div>"
        for (rival in listOf(71, 72)) {
            var sent = 0
            val engine = MockEngine { request -> when {
                request.method == HttpMethod.Post -> { sent++; throw kotlinx.io.IOException("lost") }
                request.url.encodedPath == "/post.php" -> respond(form)
                request.url.parameters["page"] == "2" -> respond(header + row(45, 71))
                sent == 0 -> respond(header + row(40, 71))
                else -> respond(header + row(40, 71) + row(41, rival) + "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>")
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val ready = api.prepare(target)
                val result = api.submit(ready, Draft(target, body = "晚风和星星", category = "2"), Extras())
                assertEquals(if (rival == 71) Receipt.Unknown else Receipt.Confirmed, result)
                assertEquals(if (rival == 71) null else 2, ready.verifiedPage?.source?.page)
                assertEquals(1, sent)
            }
        }
    }
}
