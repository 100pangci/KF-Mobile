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
    @Test fun locateReplyRespectingThePostIdOnALastPageHintAndRejectConflicts() = runTest {
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val old = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val addition = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山顶的落日<img src='attachment/a.png'></div></div>"""
        val hint = "read.php?tid=2&amp;sf=abc&amp;fpage=0&amp;page=e"
        val accepted = listOf("$hint#pid82", "$hint#82", "$hint#a", "$hint#pid83")
        val bad = listOf("$hint&amp;page=1#a", "$hint&amp;action=delete#a", "$hint&amp;toread=1#a", "$hint#pidtpc",
            hint.replace("tid=2", "tid=4"), hint.replace("sf=abc", "sf=def"), "https://example.org/$hint", "conflict")
        for (path in accepted + bad) {
            var sent = false
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> {
                    sent = true
                    val destinations = if (path == "conflict") listOf("$hint#a", "read.php?tid=4#a") else listOf(path)
                    respond(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>回复成功</div></div>" +
                        destinations.joinToString("") { "<meta http-equiv=refresh content='0;url=$it'>" })
                }
                req.url.encodedPath == "/post.php" -> respond(form)
                else -> {
                    assertEquals(PageKey.Read(topic).address(), req.url.toString())
                    respond(old + if (sent) addition else "")
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val ready = api.prepare(target)
                val result = api.submit(ready, Draft(target, body = "山顶的落日", category = "2", files = 1),
                    Extras(listOf(Upload("png", byteArrayOf(1)))))
                assertEquals(if (path in accepted) Receipt.Confirmed else Receipt.Unknown, result, path)
                assertEquals(if (path in accepted && path != "$hint#pid83") PostId.Reply(82) else null, ready.verifiedPost?.post, path)
                if (path == "$hint#pid83") assertEquals(PostId.Reply(83), ready.replyCheck?.expected)
                if (path in bad) { assertNull(ready.replyCheck); assertNull(ready.independentCheck) }
                assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
                assertEquals(if (path in accepted) 2 else 1, engine.requestHistory.count { it.url.encodedPath == "/read.php" })
            }
        }
    }

    @Test fun locateReplyWithOnlyAPostIdFromTheOriginalTailAndItsNewNeighbor() = runTest {
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val header = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>"
        fun next(n: Int) = "<div class=pages><a href='read.php?tid=2&sf=abc&page=$n'>下一页</a></div>"
        val first = header + "<div class=k_flr id=pidtpc><div class=k_flr_body>游记</div></div>" + next(3)
        val tail = header + "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val added = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山间的落日<img src='attachment/sunset.png'></div></div>"""
        for (case in listOf("tail", "neighbor", "wrongId", "wrongOwner", "explicit", "duplicate")) {
            val reads = mutableListOf<Int>()
            var writes = 0
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> {
                    writes++
                    val page = if (case == "explicit") "&amp;page=1" else ""
                    respond("<meta http-equiv=refresh content='0;url=read.php?tid=2$page#pid82'>")
                }
                req.url.encodedPath == "/post.php" -> respond(form)
                else -> {
                    assertEquals(HttpMethod.Get, req.method)
                    assertEquals("/read.php", req.url.encodedPath)
                    assertEquals("abc", req.url.parameters["sf"])
                    val n = req.url.parameters["page"]?.toInt() ?: 1
                    reads += n
                    respond(when (n) {
                        1 -> first
                        3 -> tail + when {
                            writes == 0 -> ""
                            case == "tail" -> added
                            else -> next(4)
                        }
                        4 -> header + when (case) {
                            "wrongId" -> added.replace("pid82", "pid83")
                            "wrongOwner" -> added.replace("uid=71", "uid=72")
                            "duplicate" -> added + added
                            else -> added
                        }
                        else -> fail("unexpected page $n")
                    })
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val prepared = api.prepare(target)
                val draft = Draft(target, body = "山间的落日", category = "2", files = 1)
                val receipt = api.submit(prepared, draft, Extras(listOf(Upload("png", byteArrayOf(1)))))
                assertEquals(1, writes)
                assertEquals(when (case) {
                    "tail" -> listOf(1, 3, 3)
                    "explicit" -> listOf(1, 3, 1)
                    else -> listOf(1, 3, 3, 4)
                }, reads, case)
                val found = case == "tail" || case == "neighbor"
                assertEquals(if (found) Receipt.Confirmed else Receipt.Unknown, receipt, case)
                assertEquals(if (found) PostId.Reply(82) else null, prepared.verifiedPost?.post)
                if (found) assertContains(assertNotNull(prepared.partial), "缺少本次上传的对应编号")
            }
        }
    }

    @Test fun sameTopicAnchorWithoutLocatorUsesOnlyTheAuthenticatedOriginalRoute() = runTest {
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val old = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val addition = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山间的雾散了</div></div>"""
        for (path in listOf("read.php?tid=2#a", "read.php?tid=2&amp;page=1#pid82", "read.php?tid=2&amp;action=delete#a",
            "read.php?tid=2&amp;tid=2#a", "read.php?tid=2&amp;sf=#a", "read.php?tid=4#a", "https://example.org/read.php?tid=2#a")) {
            val valid = path in setOf("read.php?tid=2#a", "read.php?tid=2&amp;page=1#pid82")
            var sent = 0
            var reads = 0
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> { sent++; respond("<meta http-equiv=refresh content='0;url=$path'>") }
                req.url.encodedPath == "/post.php" -> respond(form)
                else -> {
                    assertEquals("/read.php", req.url.encodedPath)
                    assertEquals("abc", req.url.parameters["sf"])
                    assertEquals("2", req.url.parameters["tid"])
                    reads++; respond(old + if (sent == 1) addition else "")
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val ready = api.prepare(target)
                val result = api.submit(ready, Draft(target, body = "山间的雾散了", category = "2"), Extras())
                assertEquals(if (valid) Receipt.Confirmed else Receipt.Unknown, result, path)
                assertEquals(if (valid) PostId.Reply(82) else null, ready.verifiedPost?.post)
                assertEquals(if (valid) 2 else 1, reads)
                assertEquals(1, sent)
            }
        }
    }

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

    @Test fun anUnpagedGenericAnchorChecksTheOriginalTailForTheNewImageReply() = runTest {
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val header = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>"
        val first = header + "<div class=k_flr id=pidtpc><div class=k_flr_body>旅途</div></div>" +
            "<div class=pages><a href='read.php?tid=2&sf=abc&page=3'>末页</a></div>"
        val image = "https://example.org/demo/2026/landscapes/forest.png"
        val old = header + "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val addition = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山路边的小树林。<br><img src='$image'></div></div>"""
        val draft = Draft(target, body = "山路边的小树林。\n[img]$image[/img]", category = "2")
        for (suffix in listOf("#a", "&amp;page=3#a", "&amp;page=1#a", "&amp;page=2#a", "&amp;page=e#a")) {
            val reads = mutableListOf<Int>()
            var sent = 0
            val engine = MockEngine { request -> when {
                request.method == HttpMethod.Post -> {
                    sent++
                    respond("<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc$suffix'>")
                }
                request.url.encodedPath == "/post.php" -> respond(form)
                else -> {
                    val page = request.url.parameters["page"]?.toInt() ?: 1
                    reads += page
                    respond(if (page == 3) old + if (sent == 1) addition else "" else first)
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val ready = api.prepare(target)
                val result = api.submit(ready, draft, Extras())
                if (suffix == "#a" || suffix == "&amp;page=3#a") {
                    assertEquals(Receipt.Confirmed, result, suffix)
                    assertEquals(PostId.Reply(82), ready.verifiedPost?.post)
                    assertEquals(listOf(1, 3, 3), reads)
                } else {
                    assertEquals(Receipt.Unknown, result)
                    assertNull(ready.verifiedPost)
                    assertNull(ready.replyCheck)
                    if (suffix != "&amp;page=e#a") assertNull(ready.independentCheck)
                    assertEquals(listOf(1, 3), reads)
                }
                assertEquals(1, sent)
            }
        }
    }

    @Test fun delayedCheckKeepsTheOriginalTopicAuthorBaselineAndReceiptConstraints() = runTest {
        val draft = Draft(target, body = "海与山的照片", files = 1)
        val header = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>"
        val first = header + "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val new = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>海与山的照片<img data-aid=7 src='attachment/a.png'></div></div>"""
        val next = "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
        val baseline = ReplyCheck(71, PageKey.Read(topic), PostId.Reply(81), extensions = listOf("png"), issued = listOf(7))
        var page = first
        var second = header + new
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/read.php", request.url.encodedPath)
            assertEquals("2", request.url.parameters["tid"])
            respond(if (request.url.parameters["page"] == "2") second else page)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            assertNull(api.checkReply(draft, baseline.copy(page = PageKey.Read(TopicRef(3, "abc")))))
            assertNull(api.checkReply(draft, baseline.copy(expected = PostId.Reply(81))))
            assertTrue(engine.requestHistory.isEmpty())
            for (bad in listOf(first, first + new.replace("uid=71", "uid=72"), first + new.replace("aid=7", "aid=8"),
                first + new.replace("pid82", "pid80"), first + new + new.replace("pid82", "pid83"),
                first.replace("fid=1", "fid=2") + new, header + new, first + new + next)) {
                page = bad
                assertNull(api.checkReply(draft, baseline))
            }
            page = first + new
            assertNull(api.checkReply(draft, baseline.copy(expected = PostId.Reply(83))))
            assertNull(api.checkReply(draft, baseline.copy(requireNext = true)))
            assertEquals(PostId.Reply(82), api.checkReply(draft, baseline.copy(expected = PostId.Reply(82)))?.post?.id)
            page = first + new + next
            second = header + new.replace("pid82", "pid83").replace("uid=71", "uid=72")
            assertNull(api.checkReply(draft, baseline.copy(requireNext = true)))
            page = first + next
            second = header + new
            val matched = assertNotNull(api.checkReply(draft, baseline.copy(requireNext = true)))
            assertEquals(2, matched.link.page?.page)
            assertNull(matched.partial(draft.files))
            second = second.replace("<img data-aid=7 src='attachment/a.png'>", "")
            assertContains(assertNotNull(api.checkReply(draft, baseline)?.partial(draft.files)), "0 / 1")
            second += next.replace("page=2", "page=3")
            assertNull(api.checkReply(draft, baseline))
        }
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
    }

    @Test fun saleRequiresTheExactPaidSectionBetweenPublicParagraphs() {
        val draft = Draft(target, body = "公开摘要[sell=7]海与山[/sell]文末补充")
        val sale = "<fieldset><legend>此帖售价 7 KFB<select><option>名单</option></select></legend>海与山</fieldset>"
        fun matches(html: String): Boolean {
            val doc = "<div class=k_flr id=pid52><div class=k_flr_body>$html</div></div>"
            return (ForumParser.parse(PageKey.Read(topic), doc) as ForumPage.Reading).posts.single().matchesBody(draft, emptyMap())
        }
        val expected = "公开摘要${sale}文末补充"
        assertTrue(matches(expected))
        assertFalse(matches(expected.replace("7 KFB", "8 KFB")))
        assertFalse(matches(sale.replace("海与山", "公开摘要") + "海与山<br>文末补充"))
        assertFalse(matches("公开摘要海与山文末补充"))
    }

    @Test fun confirmedBodySeparatelyReportsMissingFileAndUnprovenPacketWithoutAnotherWrite() = runTest {
        val new = Target(Operation.New, board = 1)
        val draft = Draft(new, "夏夜的山峰", "留一份观星记录", category = "2", files = 1)
        val extras = Extras(listOf(Upload("png", byteArrayOf(1))), packet = "1", count = "2", packetEnabled = true, accepted = true)
        val html = viewerMenu + """<h1 class=k_head_title>夏夜的山峰</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>留一份观星记录</div></div>"""
        var posts = 0
        val engine = MockEngine { request -> when {
            request.method == HttpMethod.Post -> {
                posts++
                respond("<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc'>发帖成功，红包结果未知")
            }
            request.url.encodedPath == "/post.php" -> respond(newExample)
            request.url.encodedPath == "/hack.php" -> respond(bankExample)
            request.url.encodedPath == "/read.php" -> respond(html)
            else -> fail()
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val form = api.prepare(new)
            assertEquals(Receipt.Confirmed, api.submit(form, draft, extras))
            assertEquals(PostId.Original, form.verifiedPost?.post)
            val partial = assertNotNull(form.partial)
            for (text in listOf("正文已发表", "0 / 1", "红包是否发放尚不确定")) assertContains(partial, text)
            assertFailsWith<ForumFailure> { api.submit(form, draft, extras) }
            assertEquals(1, posts)
        }
    }

    @Test fun issuedAttachmentIdsAndPartialResultsAreSeparateFromBodyEvidence() {
        val files = listOf("png", "gif")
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
        val files = listOf("torrent")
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
