package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

internal const val emptySentBox = viewerMenu + """<a class=k_msg_tab_on href='message.php?action=sendbox'>发件箱</a>
    <table class=k_msg_tbl><tr><td colspan=6>暂无消息</td></tr></table>"""
internal const val sentBox = viewerMenu + """<a class=k_msg_tab_on href='message.php?action=sendbox'>发件箱</a>
    <form method=post action=message.php><input name=action value=del><input name=towhere value=sendbox>
    <table class=k_msg_tbl><tr><td><input name='delid[]' value=14></td><td class=tl><a href='message.php?action=readsnd&mid=14'>星空</a></td>
    <td>远山</td><td><a href='profile.php?action=show&uid=82'>小川</a></td><td>周六</td><td>否</td></tr></table></form>"""

internal val emptyTracking = emptySentBox.replace("sendbox", "scout").replace("发件箱", "消息跟踪")
internal val trackingRow = sentBox.replace("sendbox", "scout").replace("readsnd", "readscout").replace("发件箱", "消息跟踪")

class AccountActionsTest {
    @Test fun roundFourManagementLinkIsNeverAFilterAndEmptyZeroOptionUsesTheDefaultTab() = runTest {
        fun fixture(containsTopic: Boolean = true): String {
            val row = if (containsTopic) """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>山谷</a></td>
                <td><input type=checkbox name='delid[]' value=2></td></tr>""" else ""
            return viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (containsTopic) 1 else 0} 篇</div>
                <div class=k_fav_cate><a class=k_fav_catea href='profile.php?action=favor'>全部收藏</a>
                <a class=k_fav_catea href='profile.php?action=favor&type=0'>默认分类</a>
                <a class=k_fav_catea href='profile.php?action=favor&type=5'>摄影</a>
                <a class=k_fav_catedel onclick='return false' href='profile.php?action=favor&job=deltype&type=5'>删除</a></div>
                <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$row</table>
                <input type=radio name=job value=change><select name=type><option value=0></option><option value=5>摄影</option></select></form></div>"""
        }
        fun parse(html: String) = CommunityPages.parse(CommunityRoute(Section.Favorites), html, 71)
        val expected = mapOf(0L to "默认分类", 5L to "摄影")
        assertEquals(expected, parse(fixture()).categoryChoices)
        for (bad in listOf(fixture().replace("deltype", "unknown"), fixture().replace("catedel", "catea"),
            fixture().replace("deltype&type=5", "deltype&type=6"), fixture().replace("value=5>摄影", "value=5>"),
            fixture().replace("value=0>", "value=0>错误"), fixture().replace("默认分类", "其他"),
            fixture().replace("value=0>", "value=0 disabled>"), fixture().replace("value=0>", "value=0></option><option value=0>"))) {
            assertTrue(parse(bad).categoryChoices.isEmpty())
        }
        for (destination in listOf("5", "0")) {
            val target = Target(Operation.Move, topic = TopicRef(2, "abc"))
            var writes = 0
            val engine = MockEngine { req ->
                assertEquals("/profile.php", req.url.encodedPath)
                assertNull(req.url.parameters["job"])
                if (req.method == HttpMethod.Post) {
                    val fields = (req.body as FormDataContent).formData
                    assertEquals("change", fields["job"]); assertEquals(destination, fields["type"])
                    writes++; respond("操作完成")
                } else {
                    val type = req.url.parameters["type"]
                    respond(fixture(type == null || (type == destination) == (writes == 1)))
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val form = api.prepare(target)
                assertEquals(expected.mapKeys { it.key.toString() }, form.defaults.categories)
                assertEquals(Receipt.Confirmed, api.submit(form, Draft(target, category = destination), Extras()))
                assertTrue(form.currentOnly)
                assertEquals(1, writes)
                assertEquals(8, engine.requestHistory.size)
            }
        }
    }

    @Test fun standaloneMailCompletionRequiresBothInboxTargetsAndExactVisibleTemplate() {
        val response = """<head><meta http-equiv=refresh content="1;url=message.php?action=receivebox"></head>
            <body><center><div>提示信息<br><span>操作完成</span><br><a href="message.php?action=receivebox">如果您的浏览器没有自动跳转,请点击这里</a></div></center></body>"""
        for (op in Operation.entries) assertEquals(if (op == Operation.Mail) Receipt.Accepted else Receipt.Unknown,
            WriteForms.receipt(op, response, 71), op.name)
        for (html in listOf(response.replaceFirst("receivebox", "sendbox"), response.replace("receivebox", "scout"),
            response.replace("操作完成", "操作完成，发送失败"), response.replace("<span>", "<span hidden>"),
            response.replace("<center>", "<center class=ad>"), response + response, response + "余额不足",
            response.replace("操作完成", "操作完�"), "操作完成", response.replace("提示信息", "购买成功"))) {
            assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Mail, html, 71))
        }
        assertIs<Receipt.Rejected>(WriteForms.receipt(Operation.Mail, "收件人不存在", 71))
        assertEquals(Problem.Expired, assertFailsWith<ForumFailure> { WriteForms.receipt(Operation.Mail, viewerMenu + response, 72) }.problem)
    }
    @Test fun pagedTrackingRequiresOneNewHeadAndTheSameDescendingPrefixWithoutOpeningMessages() = runTest {
        val pager = "<div class=k_msg_pages><a href='message.php?action=scout&amp;page=2'>下一页</a></div>"
        fun page(vararg ids: Int): String {
            val rows = ids.joinToString("") { id -> """<tr><td><input type=checkbox></td>
                <td class=tl><a href='message.php?action=readscout&amp;mid=$id'>星空</a></td>
                <td><a href='profile.php?action=show&amp;uid=71'>小川</a></td>
                <td><a href='profile.php?action=show&amp;uid=71'>小川</a></td>
                <td>今天</td><td>否</td><td></td><td><a href='#'>操作</a></td></tr>""" }
            return emptyTracking.substringBefore("<tr>") + rows + "</table>" + pager
        }
        val before = page(14, 12, 10)
        val after = page(17, 14, 12)
        val cases = listOf(before to after, before to before, before to page(17, 16, 14), before to page(17, 14, 10),
            before to page(17, 14, 14), page(14, 10, 12) to after, before to page(17), before to page(17, 12, 14),
            before to after.replaceFirst("星空", "不同标题"), before to after.replace("小川", "别人"),
            before to after.replace(pager, "<div class=pages><a href='#'>2</a></div>"),
            before.replace("action=scout&amp;page", "action=receivebox&amp;page") to after,
            before to after.replace("</table>", "<tr><td>结构变化</td></tr></table>"))
        for ((index, pair) in cases.withIndex()) {
            var writes = 0
            val engine = MockEngine { req -> when (req.url.parameters["action"]) {
                "write" -> respond(mailExample)
                "scout" -> {
                    assertNull(req.url.parameters["page"])
                    respond(if (writes == 0) pair.first else pair.second)
                }
                null -> { assertEquals(HttpMethod.Post, req.method); writes++; respond("处理结束") }
                else -> fail("Unexpected inbox or detail request")
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { client ->
                client.bindOwner(71)
                val target = Target(Operation.Mail)
                val form = client.prepare(target)
                val outcome = client.submit(form, Draft(target, "星空", "下周出发", recipient = "小川"), Extras())
                assertEquals(if (index == 0) Receipt.Accepted else Receipt.Unknown, outcome, "case $index")
                assertEquals(1, writes)
                if (index == 0) {
                    assertEquals(4, engine.requestHistory.size)
                    val verified = assertNotNull(form.verifiedMailbox?.second)
                    assertFalse(verified.complete)
                    assertEquals(2, verified.next?.page)
                }
            }
        }
    }

    @Test fun trackingNeedsOneNewOutgoingRecordAndNeverRetrievesTheBody() = runTest {
        for (case in listOf("new", "old", "other", "duplicate", "partial", "lower", "missing")) {
            var writes = 0
            val before = when (case) {
                "old" -> trackingRow
                "lower" -> trackingRow.replace("14", "15")
                else -> emptyTracking
            }
            val row = trackingRow.substringAfter("<table class=k_msg_tbl>").substringBefore("</table>")
            val after = when (case) {
                "missing" -> emptyTracking
                "partial" -> trackingRow + "<div class=pages><a href='#'>2</a></div>"
                "duplicate" -> trackingRow.replace("</table>", row.replace("14", "16") + "</table>")
                "other" -> trackingRow.replace("小川", "其他人")
                else -> trackingRow
            }
            val engine = MockEngine { req -> when (req.url.parameters["action"]) {
                "write" -> respond(mailExample)
                "scout" -> respond(if (writes == 0) before else after)
                null -> {
                    val fields = parseQueryString((req.body as FormDataContent).bytes().decodeToString())
                    assertNull(fields["ifsave"])
                    writes++
                    respond("处理结束")
                }
                else -> fail("Unexpected detail or inbox request")
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { client ->
                client.bindOwner(71)
                val target = Target(Operation.Mail)
                val form = client.prepare(target)
                val draft = Draft(target, "星空", "周末一起出发", recipient = "小川")
                assertEquals(if (case == "new") Receipt.Accepted else Receipt.Unknown, client.submit(form, draft, Extras()))
                assertEquals(case == "new", form.verifiedMailbox?.first == Section.Tracking)
                assertEquals(1, writes)
            }
        }
    }
    @Test fun onlyOneVisibleAccountScopedMailNoticeProvesAcceptanceAndNeverDelivery() {
        val notice = "<div class=k_msgbox><div class=k_msgbox_txt>短消息发送成功！</div></div>"
        assertEquals(Receipt.Accepted, WriteForms.receipt(Operation.Mail, viewerMenu + notice, 71))
        for (html in listOf(notice, viewerMenu + notice + notice, viewerMenu + "<blockquote>$notice</blockquote>",
            viewerMenu + "<div hidden>$notice</div>", viewerMenu + notice.replace("成功", "成功但出错"),
            viewerMenu + "<div class=k_msg_read_body>$notice</div>")) {
            assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Mail, html, 71))
        }
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Transfer, viewerMenu + notice, 71))
        assertEquals(Receipt.Moderated, WriteForms.receipt(Operation.Reply, viewerMenu + notice.replace("短消息发送成功", "回复已提交，等待审核"), 71))
    }
    private fun api(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).apply { bindOwner(71) }

    @Test fun favoritesNeedTheIntendedTopicAndCategoryOrAnEntireListForRemoval() = runTest {
        val topic = TopicRef(2, "abc")
        val source = viewerMenu + """<h1 class=k_head_title>星空</h1><div class=k_head_acts>
            <a href='kf_tidfavor.php?action=favor&tid=2&sf=abc'>收藏</a></div>"""
        val row = """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>星空</a></td>
            <td><input type=checkbox name='delid[]' value=2></td></tr>"""
        val favorites = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 1 篇</div>
            <div class=k_fav_cate><a href='profile.php?action=favor&type=5'>摄影</a></div>
            <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$row</table>
            <input type=radio name=job value=change><input type=radio name=job value=clear>
            <select name=type><option value=5>摄影</option></select></form>
            <form method=post action='profile.php?action=favor'><input name=job value=addtype><input name=type></form></div>"""
        val empty = favorites.replace(row, "").replace("1 篇", "0 篇")
        for (op in listOf(Operation.Favorite, Operation.Move, Operation.Unfavorite, Operation.Folder)) {
            val target = Target(op, topic = topic.takeUnless { op == Operation.Folder })
            val draft = Draft(target, title = "长曝光", category = "5")
            for (verified in listOf(true, false)) {
                var sent = false
                val engine = MockEngine { request ->
                    val url = request.url
                    when {
                        url.encodedPath == "/read.php" -> respond(source)
                        url.encodedPath == "/kf_tidfavor.php" || request.method == HttpMethod.Post -> {
                            assertFalse(sent); sent = true
                            if (op == Operation.Favorite) assertEquals("2", url.parameters["tid"]) else {
                                val args = parseQueryString((request.body as FormDataContent).bytes().decodeToString())
                                if (op != Operation.Folder) assertEquals(listOf("2"), args.getAll("delid[]"))
                                if (op == Operation.Move) assertEquals("5", args["type"])
                                if (op == Operation.Folder) assertEquals("长曝光", args["type"])
                            }
                            respond("操作成功")
                        }
                        !sent -> respond(favorites)
                        op == Operation.Move -> {
                            if (url.parameters["type"] == null) respond(favorites) else {
                                assertEquals("5", url.parameters["type"])
                                respond(if (verified) favorites.replace("<a href='profile", "<a aria-current=page href='profile") else favorites)
                            }
                        }
                        op == Operation.Unfavorite -> respond(if (verified) empty else empty.replace("0 篇", "1 篇"))
                        op == Operation.Folder -> respond(if (verified) favorites.replace("摄影</a>", "长曝光</a>") else favorites)
                        else -> respond(if (verified) favorites else empty)
                    }
                }
                api(engine).use { client ->
                    assertEquals(if (verified) Receipt.Confirmed else Receipt.Unknown, client.submit(client.prepare(target), draft, Extras()))
                    assertTrue(sent)
                }
            }
        }
    }

    @Test fun aSingleBookmarkNeedsTheOppositeMembershipBeforeAndAfterTheMove() = runTest {
        for (destination in listOf("0", "5")) for (case in listOf("moved", "unchanged", "fallback", "renamed", "lost")) {
            val target = Target(Operation.Move, topic = TopicRef(2, "abc"))
            val calls = mutableListOf<String>()
            var sent = false
            val engine = MockEngine { request ->
                val type = request.url.parameters["type"]
                if (request.method == HttpMethod.Post) {
                    assertFalse(sent); sent = true; calls += "write"
                    return@MockEngine respond("操作完成")
                }
                calls += type ?: "all"
                val moved = sent && case != "unchanged"
                val present = type == null || (type == destination) == moved || case == "fallback"
                val row = if (present) """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>星空</a></td>
                    <td><input type=checkbox name='delid[]' value=2></td></tr>""" else ""
                val name = if (sent && case == "renamed") "改名" else "摄影"
                val html = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (present) 1 else 0} 篇</div><div class=k_fav_cate>
                    <a class=k_fav_catea href='profile.php?action=favor&type=0'>默认</a><a class=k_fav_catea href='profile.php?action=favor&type=5'>$name</a></div>
                    <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$row</table>
                    <input type=radio name=job value=change><select name=type><option value=0>默认</option><option value=5>$name</option></select></form></div>"""
                respond(if (sent && case == "lost" && type != null && type != destination) "" else html)
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { client ->
                client.bindOwner(71)
                val form = client.prepare(target)
                val result = client.submit(form, Draft(target, category = destination), Extras())
                if (case == "moved") {
                    assertEquals(Receipt.Confirmed, result)
                    assertTrue(form.currentOnly)
                    val source = if (destination == "0") "5" else "0"
                    assertEquals(listOf("all", "all", destination, source, "write", destination, "all", source), calls)
                } else assertNotEquals(Receipt.Confirmed, result, case)
            }
        }
    }

    @Test fun unmarkedCategoriesRejectIgnoredSelectorsMissingAndConflictingMembership() = runTest {
        fun page(type: Long?, vararg ids: Int, invalid: String = ""): CommunityPage {
            val rows = ids.joinToString("") { """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>星空</a></td>
                <td><input name='delid[]' value=$it></td></tr>""" }
            val html = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${ids.size} 篇</div><div class=k_fav_cate>
                <a class=k_fav_catea href='profile.php?action=favor&type=0'>默认</a><a class=k_fav_catea href='profile.php?action=favor&type=5'>摄影</a></div>
                <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$rows</table>
                <input type=radio name=job value=change><select name=type><option value=0>默认</option><option value=5>摄影</option></select></form></div>"""
            return CommunityPages.parse(CommunityRoute(Section.Favorites, id = type), when (invalid) {
                "duplicate" -> html.replace("摄影", "默认")
                "deleted" -> html.replace("type=5", "type=7")
                "option" -> html.replace("value=5", "value=7")
                "wrong" -> html.replaceFirst("class=k_fav_catea", "aria-current=page")
                "paging" -> html.replace("<form", "<div class=pages></div><form")
                else -> html
            }, 71)
        }
        val all = page(null, 2, 3)
        val target = page(5, 2)
        assertNull(target.activeCategory)
        assertTrue(all.verifyCategory(5, target) { page(0, 3) })
        for (bad in listOf("duplicate", "deleted", "option", "wrong", "paging")) {
            assertFalse(all.verifyCategory(5, page(5, 2, invalid = bad)) { page(0, 3) }, bad)
        }
        for (other in listOf(null, page(0), page(0, 2, 3), page(5, 3), page(0, 4))) {
            assertFalse(all.verifyCategory(5, target) { other })
        }
        assertFalse(all.verifyCategory(5, page(5, 2, 3)) { fail("fallback") })
        assertFalse(page(null, 2).verifyCategory(5, target) { page(0) })
    }

    @Test fun aSentCopyNeedsANewIdAndMatchingRecipientSubjectAndContent() = runTest {
        for (case in listOf("new", "old", "recipient", "content", "incomplete")) {
            var posted = false
            val engine = MockEngine { request ->
                when (request.url.parameters["action"]) {
                    "write" -> respond(mailExample)
                    "sendbox" -> respond(when {
                        case == "old" -> sentBox
                        !posted && case == "incomplete" -> emptySentBox + "<div class=k_msg_pages><a href='message.php?action=sendbox&page=2'>下页</a></div>"
                        !posted -> emptySentBox
                        case == "recipient" -> sentBox.replace("小川", "其他人")
                        else -> sentBox
                    })
                    "readsnd" -> {
                        assertEquals("14", request.url.parameters["mid"])
                        respond(viewerMenu + """<div class=k_msg_read><div class=k_msg_read_tit>星空</div>
                            <div class=k_msg_read_body>${if (case == "content") "其他内容" else "周末一起出发"}</div></div>""")
                    }
                    null -> { assertEquals(HttpMethod.Post, request.method); assertFalse(posted); posted = true; respond("已发送") }
                    else -> fail("Unexpected mailbox action")
                }
            }
            api(engine).use { client ->
                val target = Target(Operation.Mail, member = MemberRef(82))
                val form = client.prepare(target)
                val draft = Draft(target, "星空", "周末一起出发", recipient = "小川", saveCopy = true)
                assertEquals(if (case == "new") Receipt.Confirmed else Receipt.Unknown, client.submit(form, draft, Extras()))
                assertTrue(posted)
                assertEquals(if (case in setOf("new", "content")) 1 else 0,
                    engine.requestHistory.count { it.url.parameters["action"] == "readsnd" })
            }
        }
    }

    @Test fun deletionRequiresTheSameMailboxAndCompleteInventoryOnReadback() = runTest {
        val target = Target(Operation.DeleteMail, message = 14, box = Section.Outbox)
        for (bad in listOf(sentBox.replace("value=14", "value=12"), sentBox.replace("readsnd", "read"),
            sentBox.replace("name=towhere value=sendbox", "name=towhere value=receivebox"))) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(target, bad, 71) }
        }
        for (case in listOf("complete", "partial", "old")) {
            var posted = false
            val engine = MockEngine { request ->
                if (request.method == HttpMethod.Get) {
                    assertEquals("sendbox", request.url.parameters["action"])
                    respond(when {
                        !posted || case == "old" -> sentBox
                        case == "partial" -> emptySentBox + "<a href='message.php?action=sendbox&page=2'>下一页</a>"
                        else -> emptySentBox
                    })
                } else {
                    assertFalse(posted); posted = true
                    val form = parseQueryString((request.body as FormDataContent).bytes().decodeToString())
                    assertEquals(listOf("14"), form.getAll("delid[]"))
                    assertEquals("sendbox", form["towhere"])
                    respond("已处理")
                }
            }
            api(engine).use { client ->
                assertEquals(if (case == "complete") Receipt.Confirmed else Receipt.Unknown,
                    client.submit(client.prepare(target), Draft(target), Extras()))
                assertEquals(4, engine.requestHistory.size)
            }
        }
    }

    @Test fun authorPagesKeepTheirVerifiedTopicAndAuthorAndNeverBorrowAnOrdinaryNextLink() {
        val route = CommunityRoute(Section.Author, MemberRef(82), Topic(TopicRef(4, "abc"), "星空"), page = 2)
        val html = viewerMenu + """<div class=k_flr id=pid6><a class=k_flr_name href='profile.php?action=show&uid=82'>小川</a>
            <div class=k_flr_body>山间的星星</div></div><div class=pages>
            <a href='read.php?tid=4&sf=abc&uid=82&page=1'>上一页</a><a href='read.php?tid=4&sf=abc&uid=82&page=3'>下一页</a>
            <a href='read.php?tid=4&sf=abc&page=3'>原帖</a></div>"""
        val page = CommunityPages.parse(route, html, 71)
        assertEquals(1, page.previous?.page)
        assertEquals("${ROOT}read.php?tid=4&sf=abc&uid=82&page=3", page.next?.address())
        for (bad in listOf("uid=3", "uid=82&unrelated=1", "uid=82&uid=82")) {
            assertNull(CommunityPages.parse(route, html.replace("uid=82&page=3", "$bad&page=3"), 71).next)
        }
        assertFailsWith<ForumFailure> { CommunityPages.parse(route, html.replace("show&uid=82", "show&uid=83"), 71) }
    }
}
