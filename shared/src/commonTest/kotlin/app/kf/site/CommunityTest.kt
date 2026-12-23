package app.kf.site

import app.kf.domain.*
import kotlin.test.*

internal const val viewerMenu = "<div class=topmenuo><a href='profile.php?action=show&uid=71'>我的资料</a></div>"
internal const val profileCard = """<div class=k_prf><div class=k_prf_name>小川<span class=k_prf_badge>新月</span></div>
    <div class=k_prf_ops><a href='message.php?action=write&touid=82'>私信</a><a href='search.php?authorid=82'>用户主题</a></div>
    <div class=k_prf_item><span>发帖数量</span><b>12</b></div><div class=k_prf_sign>等一场流星雨</div></div>"""

class CommunityTest {
    @Test fun profileChecksBothTheViewerAndTheSubjectAndIgnoresGlobalTopics() {
        val target = CommunityRoute(Section.Member, MemberRef(82, "sample"))
        val page = CommunityPages.parse(target, viewerMenu + profileCard + Samples.Home, 71)
        assertEquals("小川", page.title)
        assertEquals("12", page.rows.single().subtitle)
        assertEquals(82L, page.recipient?.uid)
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
        assertTrue(page.rows.single().confirmRead)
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
}
