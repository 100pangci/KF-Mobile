package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

internal const val completedScores = viewerMenu + """<div class=k_pf><div class=k_pf_tabs>
    <a class=k_pf_tab_on href='kf_fw_1wkfb.php?ping=4'>已完成的评分记录</a></div>
    <table class=k_pf_tbl><tr class=k_pf_pg><td><a href='kf_fw_1wkfb.php?ping=4&page=2'>下页</a></td></tr>
    <tr><td>今天</td><td><a href='read.php?tid=2&sf=abc'>星空</a></td><td>示例记录</td>
    <td><a class=k_pf_act_red href='kf_fw_1wkfb.php?do=2&safeid=sample&id=7'>查看详细</a></td></tr></table></div>"""
internal const val scoreOpinion = viewerMenu + """<div class=k_pf><form method=get action=kf_fw_1wkfb.php>
    <input type=hidden name=safeid value=example><input type=hidden name=pfid value=7><input type=hidden name=do value=3>
    <table class=k_pf_tbl><tr><td>帖子</td><td><a href='read.php?tid=2&sf=abc'>星空</a></td></tr>
    <tr><td>是否提出异议</td><td><select name=pohno><option value=1 selected></option>无<option value=2></option>我有异议</select>
    <span class=k_pf_hint>异议将进入人工审核</span></td></tr><tr><td>说明</td><td><textarea name=ptext></textarea></td></tr>
    <tr><td><input type=submit name=submit value=确认提交></td></tr></table></form></div>"""
internal const val searchExample = viewerMenu + """<form action=search.php method=post><input type=hidden name=step value=2>
    <input type=hidden name=f_fid value=all><input name=keyword><input name=pwuser></form>"""
internal const val resultExample = viewerMenu + """<table class=k_thlist><tr><td><a class=k_tt href='read.php?tid=2&sf=abc'>星空</a></td>
    <td><a class=bl href='profile.php?action=show&uid=82'>小川</a></td></tr></table>
    <div class=pages><a href='search.php?searchid=sample&page=2'>下一页</a></div>"""

class VerificationTest {
    @Test fun roundFiveSiteEditMayReadOnlyItsPreparedFloorAfterAGenericTopicRedirect() = runTest {
        val target = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val page = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>这些山景很漂亮<br><img src='attachment/a.png'><img src='attachment/b.png'></div></div>"""
        val allowed = listOf("read.php?tid=2#a", "read.php?tid=2#pid33", "read.php?tid=2&sf=abc&page=1#a",
            "read.php?tid=2&sf=abc&fpage=0&toread=&page=1#pid33")
        for (location in allowed + listOf("read.php?tid=2#pid34", "read.php?tid=2&sf=abc#pid34", "read.php?tid=2&page=2#a",
            "read.php?tid=3#a", "read.php?tid=2&action=delete#a", "read.php?tid=2&tid=2#a", "https://example.org/read.php?tid=2#a",
            "read.php?tid=2&fpage=-1#pid33", "read.php?tid=2&fpage=0&fpage=1#pid33")) {
            val engine = MockEngine { request -> when {
                request.method == HttpMethod.Post -> respond("", HttpStatusCode.SeeOther, headersOf(HttpHeaders.Location, location))
                request.url.encodedPath == "/post.php" -> respond(imageEditExample)
                else -> {
                    assertEquals(PageKey.Read(requireNotNull(target.topic)).address(), request.url.toString())
                    respond(page)
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine) { followRedirects = false }).use { api ->
                api.bindOwner(71)
                val form = api.prepare(target)
                val edited = form.defaults.draft.copy(body = "这些山景很漂亮 [attachment=6]", files = 1)
                val result = api.submit(form, edited, Extras(listOf(Upload("png", byteArrayOf(1)))))
                val valid = location in allowed
                assertEquals(if (valid) Receipt.Confirmed else Receipt.Unknown, result, location)
                assertEquals(if (valid) 4 else 3, engine.requestHistory.size)
                assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
                assertEquals(valid, form.partial != null)
                assertEquals(valid, form.editCheck != null)
                assertEquals(if (valid) target.post else null, form.verifiedPost?.post)
            }
        }
    }

    private fun client(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).apply { bindOwner(71) }
    private val topic = TopicRef(2, "abc")
    private val draft = Draft(Target(Operation.New, board = 1), "星空", "山顶的星星非常亮", category = "2")

    @Test fun onlyTheSameViewerBoardAndOriginalCanConfirmANewPostAfterRedirect() = runTest {
        val page = viewerMenu + """<h1 class=k_head_title>星空</h1><div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山顶的星星非常亮</div></div>"""
        for (body in listOf(page, page.replace("fid=1", "fid=3"), page.replace("非常亮", "一般"),
            page.replace("uid=71'>甲", "uid=87'>甲"), page.replace("pidtpc", "pid9"))) {
            val engine = MockEngine { request ->
                when {
                    request.method == HttpMethod.Post -> respond("", HttpStatusCode.SeeOther,
                        headersOf(HttpHeaders.Location, "read.php?tid=2&sf=abc"))
                    request.url.encodedPath == "/post.php" -> respond(newExample)
                    request.url.encodedPath == "/read.php" -> respond(body)
                    else -> fail()
                }
            }
            client(engine).use { api ->
                val result = api.submit(api.prepare(draft.target), draft, Extras())
                assertEquals(if (body == page) Receipt.Confirmed else Receipt.Unknown, result)
                assertEquals(listOf(HttpMethod.Get, HttpMethod.Post, HttpMethod.Get), engine.requestHistory.map { it.method })
            }
        }
    }

    @Test fun replyLocationsNeverFollowForeignAnchorsOrDifferentTopics() = runTest {
        val good = "read.php?tid=2&sf=abc&page=3#42"
        val reply = draft.copy(target = Target(Operation.Reply, 1, topic))
        assertEquals(PostId.Reply(42), good.writeDestination(reply)?.post)
        for (bad in listOf(good.replace("tid=2", "tid=8"), "https://example.org/$good", good + "#x",
            good.replace("page=3", "page=2&page=3"), good.replace("page=3", "action=delete"))) assertNull(bad.writeDestination(reply))
        for (dest in listOf(good, good.replace("#42", "#78"), good.replace("abc", "xyz"), "https://example.org/$good")) {
            val engine = MockEngine { respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, dest)) }
            client(engine).use { api ->
                if (dest == good) assertEquals(PageKey.Read(topic, 3), api.resolveReply(topic, PostId.Reply(42)))
                else assertFailsWith<ForumFailure> { api.resolveReply(topic, PostId.Reply(42)) }
                assertEquals(1, engine.requestHistory.size)
            }
        }
    }

    @Test fun capabilitiesAreBoundToTheIssuingSessionAndRefreshWithANewTicket() = runTest {
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) {
                val bytes = request.body.toByteArray().decodeToString()
                assertTrue("replacement" in bytes && "obsolete" !in bytes)
                respond("操作频繁")
            } else respond(newExample.replace("ephemeral", "replacement"))
        }
        client(engine).use { api ->
            val expired = Prepared(WriteForms.prepare(draft.target, newExample, 71).defaults, WriteForms.source(draft.target),
                ROOT + "post.php", mapOf("verify" to "obsolete"), multipart = true, issued = TimeSource.Monotonic.markNow() - 121.seconds).bind(api)
            client(MockEngine { fail() }).use { second ->
                assertFailsWith<ForumFailure> { second.submit(expired, draft, Extras()) }
            }
            api.bindOwner(77)
            assertFailsWith<ForumFailure> { api.submit(expired, draft, Extras()) }
            api.bindOwner(71)
            assertIs<Receipt.Rejected>(api.submit(expired, draft, Extras()))
            assertFailsWith<ForumFailure> { api.submit(expired, draft, Extras()) }
        }
        assertEquals(2, engine.requestHistory.size)
    }

    @Test fun searchRedirectAndContinuationUseOnlyServerLinksAndStayInTheSameSession() = runTest {
        val engine = MockEngine { request ->
            when {
                request.url.encodedPath == "/index.php" -> respond(searchExample)
                request.method == HttpMethod.Post -> {
                    assertEquals("星空", parseQueryString((request.body as FormDataContent).bytes().decodeToString())["keyword"])
                    respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "search.php?searchid=sample"))
                }
                else -> respond(resultExample)
            }
        }
        client(engine).use { api ->
            val query = ForumQuery("星空")
            val first = api.search(query)
            val cursor = assertNotNull(first.searchNext)
            assertEquals(82L, first.rows.single().topic?.member?.uid)
            assertEquals("小川", first.rows.single().topic?.author)
            assertNull(first.rows.single().topic?.category)
            assertEquals(2, cursor.page)
            assertFailsWith<ForumFailure> { api.search(query, SearchCursor(2)) }
            assertFailsWith<ForumFailure> { api.search(query.copy(board = 1), cursor) }
            assertEquals(3, engine.requestHistory.size)
            api.search(query, cursor)
            assertFailsWith<ForumFailure> { api.search(query, cursor) }
            val other = assertNotNull(api.search(query).searchNext)
            api.bindOwner(72)
            assertFailsWith<ForumFailure> { api.search(query, other) }
            assertEquals(7, engine.requestHistory.size)
        }
    }

    @Test fun aChangedQueryRedirectAndAFormCooldownStopBeforeAnotherRequest() = runTest {
        val wrong = MockEngine { request ->
            if (request.url.encodedPath == "/index.php") respond(searchExample)
            else respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location,
                "search.php?step=2&sid=43&seekfid=all&keyword=different&page=1"))
        }
        client(wrong).use { api ->
            assertEquals(Problem.Changed, assertFailsWith<ForumFailure> { api.search(ForumQuery("night")) }.problem)
            assertEquals(2, wrong.requestHistory.size)
        }
        val busy = MockEngine { respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30")) }
        client(busy).use { api ->
            for (query in listOf("night", "day")) {
                val problem = assertFailsWith<ForumFailure> { api.search(ForumQuery(query)) }
                assertEquals(Problem.Busy, problem.problem)
                assertTrue(assertNotNull(problem.waitSeconds) in 1..30)
            }
            assertEquals(1, busy.requestHistory.size)
        }
    }

    @Test fun searchRejectsMismatchedResultIdsAndIgnoresQuotedPagination() {
        val source = "search.php?searchid=sample"
        for (bad in listOf("$source&page=2&page=2", "$source&page=2&extra=1", "https://outside.invalid/$source&page=2",
            "search.php?searchid=other&page=2", "$source&page=3", "$source&page=2#x")) assertNull(bad.resultAddress(2, source))
        val hidden = resultExample.replace("<div class=pages>", "<div class=rightboxa><div class=pages>")
        fun parse(html: String) = searchResults(verifiedDocument(html, 71), 1, null) { n, _ -> SearchCursor(n) }
        assertNull(parse(hidden)?.searchNext)
        assertNull(parse(resultExample.replace("class=pages", "class=pages hidden"))?.searchNext)
        assertNull(parse("<blockquote>$resultExample</blockquote>"))
        assertFailsWith<ForumFailure> { parse(resultExample.removePrefix(viewerMenu)) }
        assertNull(parse(resultExample.replace("read.php", "job.php")))
    }

    @Test fun homeFormCanOnlyBeConsumedOnceByTheSameSessionAndScope() = runTest {
        val engine = MockEngine { req -> when (req.url.encodedPath) {
            "/index.php" -> respond(searchExample + Samples.Home)
            "/search.php" -> { assertEquals(HttpMethod.Post, req.method); respond(resultExample) }
            else -> fail()
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.fetch(PageKey.Home)
            api.search(ForumQuery("星空"))
            api.search(ForumQuery("摄影"))
            assertEquals(listOf("/index.php", "/search.php", "/index.php", "/search.php"), engine.requestHistory.map { it.url.encodedPath })
            api.fetch(PageKey.Home)
            api.bindOwner(72)
            assertEquals(Problem.Expired, assertFailsWith<ForumFailure> { api.search(ForumQuery("摄影")) }.problem)
            assertEquals(2, engine.requestHistory.count { it.method == HttpMethod.Post })
        }
    }

    @Test fun forumTableEmptyMessageCooldownAndChargeChangesAreDistinct() = runTest {
        val path = "search.php?step=2&sid=43&seekfid=all&keyword=night&page=2"
        val page = viewerMenu + """<table class=thread1><tr><td><div class=pages><a href='$path'>2</a></div></td></tr>
            <tr><td><a href='read.php?tid=2&sf=abc&keyword=night'>夜景</a></td><td>摄影</td><td><a href='profile.php?action=show&uid=82'>作者</a></td></tr></table>
            <div class=rightboxa>$resultExample</div>"""
        val engine = MockEngine { if (it.method == HttpMethod.Post) respond(page) else respond(searchExample) }
        client(engine).use { api ->
            val first = api.search(ForumQuery("night"))
            assertEquals("夜景", first.rows.single().title)
            assertEquals("摄影", first.rows.single().topic?.category)
            assertTrue(assertNotNull(first.searchNext).continuous)
        }
        for (bad in listOf("$path&sid=43",path.replace("all", "3"), path.replace("night", "day"),path.replace("43", "44"))) {
            assertNull(bad.resultAddress(2, path))
        }
        fun notice(message: String) = searchResults(verifiedDocument(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>$message</div></div>", 71), 1, null) { _, _ -> fail() }
        assertTrue(assertNotNull(notice("没有匹配的内容")).rows.isEmpty())
        assertEquals(9, assertFailsWith<ForumFailure> { notice("查询频繁，请等待9秒") }.waitSeconds)
        assertEquals(Problem.SearchExpired, assertFailsWith<ForumFailure> { notice("搜索已过期") }.problem)
        for (text in listOf("关键词搜索收费", "没有匹配的内容，继续搜索消耗 2 KFB", "请等待9秒，每次搜索扣除 3 KFB")) {
            assertEquals(Problem.SearchFee, assertFailsWith<ForumFailure> { notice(text) }.problem)
        }
        assertEquals(Problem.SearchInvalid, assertFailsWith<ForumFailure> { notice("搜索不收费，请检查关键词") }.problem)
        val paidNext = page.replace("<a href='$path'", "<a data-cost='2' href='$path'")
        assertEquals(Problem.SearchFee, assertFailsWith<ForumFailure> {
            searchResults(verifiedDocument(paidNext, 71), 1, null) { _, _ -> fail() }
        }.problem)
        val charged = MockEngine { respond(searchExample.replace("</form>", "每次搜索扣除 3 KFB</form>")) }
        for (html in listOf(searchExample.replace("<form ", "<form data-cost=1 "),
            searchExample + "<div class=k_search_tip>搜索消耗 1 KFB</div>")) {
            assertEquals(Problem.SearchFee, assertFailsWith<ForumFailure> { WriteForms.prepare(Target(Operation.Search), html, 71) }.problem)
        }
        client(charged).use { api -> assertEquals(Problem.SearchFee, assertFailsWith<ForumFailure> { api.search(ForumQuery("night")) }.problem) }
        assertEquals(1, charged.requestHistory.size)
    }

    @Test fun defaultScorePagesFollowOnlyAdjacentLinksWithoutASelector() {
        val first = CommunityRoute(Section.Scores)
        val base = "kf_fw_1wkfb.php"
        val html = completedScores.replace("?ping=4&page=2", "?page=2").replace("?ping=4", "")
        val page = CommunityPages.parse(first, html, 71)
        assertEquals(ROOT + base, first.address())
        val second = assertNotNull(page.next)
        assertEquals("$ROOT$base?page=2", second.address())
        assertNull(page.previous)
        assertTrue(page.rows.single().actions.isEmpty())
        assertEquals(first, CommunityPages.parse(second, html.replace("?page=2", "?page=1"), 71).previous)
        for (link in listOf("?ping=4&page=2", "?ping=&page=2", "?page=2&page=2", "?page=3", "?page=2&do=2", "?page=2#x")) {
            assertNull(CommunityPages.parse(first, html.replace("?page=2", link), 71).next)
        }
        for (other in listOf(completedScores, html.replace("k_pf_tab_on", "inactive"),
            html.replace("$base'", "$base?do=2'"), html.replace("$base'", "$base?ping=4&ping=4'"))) {
            val unverified = CommunityPages.parse(first, other, 71)
            assertNull(unverified.next)
            assertTrue(unverified.rows.single().actions.isEmpty())
        }
    }

    @Test fun disputeRequiresTheCompletedRecordItsOwnTopicAndTheCurrentForm() = runTest {
        val route = CommunityRoute(Section.Scores, selector = "4")
        val page = CommunityPages.parse(route, completedScores, 71)
        assertEquals("${ROOT}kf_fw_1wkfb.php?ping=4&page=2", page.next?.address())
        val target = page.rows.single().actions.single()
        assertEquals(Target(Operation.Dispute, topic = topic, item = 7), target)
        for (tab in listOf("ping=4&ping=4", "ping=4&do=2", "ping=4#other", "ping=5")) {
            val wrong = completedScores.replace("ping=4'", "$tab'")
            assertFailsWith<ForumFailure> { CommunityPages.parse(route, wrong, 71) }
            assertFailsWith<ForumFailure> { scoreDetailAddress(verifiedDocument(wrong, 71), target) }
        }
        for (bad in listOf(scoreOpinion.replace("value=7", "value=8"), scoreOpinion.replace("tid=2", "tid=3"),
            scoreOpinion.replace("我有异议", "别的操作"), scoreOpinion.replace("method=get", "method=post"))) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(target, bad, 71) }
        }
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            when (request.url.parameters["do"]) {
                null -> respond(completedScores)
                "2" -> respond(scoreOpinion)
                "3" -> {
                    assertEquals("2", request.url.parameters["pohno"])
                    assertEquals("核查 + &", request.url.parameters["ptext"])
                    assertEquals("7", request.url.parameters["pfid"])
                    respond("已收到")
                }
                else -> fail()
            }
        }
        client(engine).use { api ->
            val form = api.prepare(target)
            assertEquals(2, engine.requestHistory.size)
            assertEquals(Receipt.Unknown, api.submit(form, Draft(target, body = "核查 + &"), Extras(accepted = true)))
            assertEquals(listOf(null, "2", null, "2", "3"), engine.requestHistory.map { it.url.parameters["do"] })
        }
    }
}
