package app.kf.site

import app.kf.domain.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpMethod
import kotlinx.coroutines.test.runTest
import kotlin.test.*

internal const val viewerMenu = "<div class=topmenuo><a href='profile.php?action=show&uid=71'>我的资料</a></div>"
internal const val profileCard = """<div class=k_prf><div class=k_prf_name>小川<span class=k_prf_badge>新月</span></div>
    <div class=k_prf_ops><a href='message.php?action=write&touid=82'>私信</a><a href='search.php?authorid=82'>用户主题</a></div>
    <div class=k_prf_item><span>发帖数量</span><b>12</b></div><div class=k_prf_sign>等一场流星雨</div></div>"""

class CommunityTest {
    @Test fun partialOrAmbiguousFavoritesCannotProveTheAbsenceOfATopic() {
        val row = """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=4&sf=abc'>山路</a></td>
            <td><input name='delid[]' value=4></td></tr>"""
        val table = "<table class=k_fav_tbl>$row</table>"
        val tab = "<div class=k_fav_cate><a aria-current=page href='profile.php?action=favor&type=2'>旅途</a></div>"
        val sample = viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 1 篇</div>$table</div>"
        fun complete(html: String) = CommunityPages.parse(CommunityRoute(Section.Favorites), html, 71).complete
        assertTrue(complete(sample))
        for (bad in listOf(tab, tab + tab, "<div class=pages>2</div>", "<table class=k_fav_tbl></table>")) {
            assertFalse(complete(sample.replace(table, bad + table)))
        }
        assertFalse(complete(sample.replace("value=4", "value=5")))
        assertFalse(complete(sample.replace("1 篇", "2 篇").replace(row, row + row)))
        assertFailsWith<ForumFailure> { complete(sample + "<div class=k_fav></div>") }
    }

    @Test fun memberLinksInPostsAndRankingsOnlyAllowAnUnambiguousPublicProfile() {
        val path = "profile.php?action=show&uid=82"
        val expected = MemberRef(82)
        assertEquals(BodyLink.Member(expected), path.bodyLink())
        val html = viewerMenu + "<table class=kf_no11><tr><td>1</td><td><a href='$path'>小川</a></td></tr></table>"
        fun destination(page: String) = CommunityPages.parse(CommunityRoute(Section.Rank), page, 71).rows.single().target
        assertEquals(CommunityRoute(Section.Member, expected), destination(html))
        for (url in listOf("$path&uid=3", "$path&job=other", path.replace("show", "modify"))) {
            assertNull(url.bodyLink())
            assertNull(destination(html.replace(path, url)))
        }
    }

    @Test fun profileChecksBothTheViewerAndTheSubjectAndIgnoresGlobalTopics() {
        val target = CommunityRoute(Section.Member, MemberRef(82, "sample"))
        val page = CommunityPages.parse(target, viewerMenu + profileCard + Samples.Home, 71)
        assertEquals("小川", page.title)
        assertEquals("12", page.rows.single().subtitle)
        assertEquals(82L, page.recipient?.uid)
        assertEquals(target.member, page.searchableMember)
        val noMail = viewerMenu + profileCard.replace("message.php", "missing.php")
        val searchOnly = CommunityPages.parse(target, noMail, 71)
        assertNull(searchOnly.recipient)
        assertEquals(target.member, searchOnly.searchableMember)
        val search = app.kf.domain.Target(Operation.ByMember, member = target.member)
        assertEquals("查询用户 · 小川", WriteForms.prepare(search, noMail, 71).defaults.notice)
        val noSearch = viewerMenu + profileCard.replace("search.php", "missing.php")
        assertNull(CommunityPages.parse(target, noSearch, 71).searchableMember)
        assertFailsWith<ForumFailure> { WriteForms.prepare(search, noSearch, 71) }
        assertEquals(Problem.Expired, assertFailsWith<ForumFailure> { CommunityPages.parse(target, viewerMenu + profileCard, 82) }.problem)
        for (html in listOf(profileCard.replace("82", "81"), profileCard.replace("touid=82", "touid=81"), Samples.Home)) {
            assertFailsWith<ForumFailure> { CommunityPages.parse(target, viewerMenu + html, 71) }
        }
        assertFails { target.copy(member = MemberRef(82, "bad&action=edit")).address() }
    }

    @Test fun privateMessageFolderOnlyFollowsItsOwnReadAndPageActions() {
        val html = viewerMenu + """<a class=k_msg_tab_on href='message.php?action=receivebox'>收件箱</a>
            <table class=k_msg_tbl><tr><td>1</td><td class=tl><a href='message.php?action=read&mid=2'>示例</a></td>
            <td>甲</td><td>乙</td><td>昨天</td><td>否</td></tr></table>
            <div class=k_msg_pages><a href='message.php?action=receivebox&page=2'>下页</a></div>"""
        val route = CommunityRoute(Section.Inbox)
        val page = CommunityPages.parse(route, html, 71)
        assertTrue(page.rows.single().refreshOnReturn)
        assertTrue(page.rows.single().unread)
        for (status in listOf("是", "已读", "未读", "待确认", "", null)) {
            val body = html.replace("<td>否</td>", status?.let { "<td>$it</td>" }.orEmpty())
            val row = CommunityPages.parse(route, body, 71).rows.single()
            assertEquals(status == "未读", row.unread)
            assertEquals(status != "是" && status != "已读", row.refreshOnReturn)
        }
        assertEquals(2, page.next?.page)
        assertEquals("${ROOT}message.php?action=read&mid=2", page.rows.single().target?.address())
        assertNull(CommunityPages.parse(route, html.replace("receivebox&page", "sendbox&page"), 71).next)
        assertFailsWith<ForumFailure> { CommunityPages.parse(route, html.replace("read&mid", "del&mid"), 71) }
        assertFailsWith<ForumFailure> { CommunityPages.parse(route, "<form name=login></form>", 71) }
    }

    @Test fun shareCategoriesNewWorksAndFavoritesStayInsideTheirOwnTables() {
        val share = viewerMenu + """<div class=kshs_wrap><div class=kshs_nav>
            <a href='kf_share.php?ti=16&new=1'>只看新作</a><a href='kf_share.php?ti=1&pay=1'>未知</a></div>
            <table><tr class=kshs_row><td>今天</td><td>分享</td><td class=kshs_l><a href='read.php?tid=9&sf=abc'>样例</a></td><td>甲</td></tr></table></div>"""
        val page = CommunityPages.parse(CommunityRoute(Section.Shared), share + Samples.Home, 71)
        assertEquals("${ROOT}kf_share.php?ti=16&new=1", page.tabs.single().second.address())
        assertEquals(9, page.rows.single().topic?.ref?.id)
        val fav = share.replace("kshs_wrap", "k_fav").replace("kshs_row", "k_fav_r").replace("kshs_l", "k_fav_title")
        assertEquals(9, CommunityPages.parse(CommunityRoute(Section.Favorites), fav, 71).rows.single().topic?.ref?.id)
    }

    @Test fun trackingNeverUsesReceivedMessageLinksOrItsReadState() {
        val html = viewerMenu + """<a class=k_msg_tab_on href='message.php?action=scout'>跟踪</a>
            <table class=k_msg_tbl><tr><td></td><td class=tl><a href='message.php?action=readscout&mid=4'>看星星</a></td>
            <td>甲</td><td>乙</td><td>今天</td><td>否</td></tr></table>
            <div class=k_msg_pages><a href='message.php?action=scout&page=1'>上一页</a>
            <a href='message.php?action=receivebox&page=3'>收件箱</a></div>"""
        val route = CommunityRoute(Section.Tracking, page = 2)
        assertEquals("${ROOT}message.php?action=scout&page=2", route.address())
        val page = CommunityPages.parse(route, html, 71)
        val row = page.rows.single()
        assertEquals("乙", row.correspondent)
        assertFalse(row.refreshOnReturn)
        assertFalse(row.unread)
        assertTrue(row.actions.isEmpty())
        assertEquals("${ROOT}message.php?action=readscout&mid=4", row.target?.address())
        assertEquals(1, page.previous?.page)
        assertNull(page.next)
        for (other in listOf("read", "readsnd", "del")) {
            assertFailsWith<ForumFailure> { CommunityPages.parse(route, html.replace("readscout", other), 71) }
        }
    }

    @Test fun mentionsUseTheCurrentAccountMenuAndKeepReplyLocationsOutOfTheRequestQueue() = runTest {
        val menu = viewerMenu + """<div class=topmenuo><a href='guanjianci.php?gjc=example'>被@记录</a></div>"""
        val page = viewerMenu + """<div class=k_gjc_body><table><tr class=k_gjc_r><td>今天</td><td>摄影</td>
            <td class=k_gjc_title><a href='read.php?tid=6&sf=sample&spid=23'>星空</a></td><td>乙</td></tr></table></div>"""
        val route = CommunityRoute(Section.Mentions)
        for (source in listOf(menu, menu.replace("?gjc", "?do=clear&gjc"), menu.replace("guanjianci", "https://other.invalid/guanjianci"))) {
            val engine = MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                when (request.url.encodedPath) {
                    "/index.php" -> respond(source)
                    "/guanjianci.php" -> {
                        assertEquals("example", request.url.parameters["gjc"])
                        respond(page)
                    }
                    else -> fail("Resolving a reply needs a separate tap")
                }
            }
            ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).use { api ->
                api.bindOwner(71)
                if (source == menu) {
                    val row = api.community(route).rows.single()
                    assertEquals(TopicRef(6, "sample"), row.topic?.ref)
                    assertEquals(PostId.Reply(23), row.reply)
                    assertEquals(2, engine.requestHistory.size)
                } else {
                    assertFailsWith<ForumFailure> { api.community(route) }
                    assertEquals(1, engine.requestHistory.size)
                }
            }
        }
    }

    @Test fun forumHelpUsesOnlyVerifiedTabsAndVisibleInstructions() {
        val html = viewerMenu + """<div class=kfaq_nav><a href='faq.php?id=5'>发帖</a>
            <a href='faq.php?id=3&do=other'>忽略</a><a href='https://other.invalid/faq.php?id=8'>外部</a></div>
            <div class=kfaq_body>说明<br>注意事项<script>忽略</script></div><div>无关内容</div>"""
        val page = CommunityPages.parse(CommunityRoute(Section.Help), html, 71)
        assertEquals(listOf("说明", "注意事项"), page.rows.map { it.title })
        assertEquals("${ROOT}faq.php?id=5", page.tabs.single().second.address())
        assertTrue(page.rows.all { it.actions.isEmpty() })
    }
}
