package app.kf.site

import app.kf.domain.*
import kotlinx.serialization.json.Json
import kotlin.test.*

class DiscoveryTest {
    private val normal = PageKey.Listing(1)
    private val mixed = normal.copy(filter = BoardFilter(4, BoardOrder.Published))
    private val menu = """<ul class=pages>
        <li><a href='thread.php?fid=1&type=4'>经验</a></li>
        <li><a href='thread.php?fid=1&orderway=postdate'>发表时间排列</a></li>
        <li><a href='thread.php?fid=1&orderway=lastpost'>回复时间排列</a></li>
        <li><a href='thread.php?fid=2&type=8'>别处</a></li>
        <li><a href='thread.php?fid=1&type=8&action=clear'>操作</a></li>
        </ul>"""

    @Test fun realTableLayoutHasSeparateControlAndTopicRowsInsideOneTable() {
        val html = """<table class=k_thlist><tr><td>$menu<ul class=b_tit2><li><a href='post.php?fid=1'>发帖</a></li></ul></td></tr>
            <tr><td><a class=k_tt href='read.php?tid=8&sf=demo'>样本</a><ul class=pages><li><a href='thread.php?fid=1&type=8'>错误</a></li></ul></td></tr>
            <tr><td><ul class=pages><li><a href='thread.php?fid=1&type=4&page=2'>2</a></li></ul></td></tr></table>"""
        val result = ForumParser.parse(normal.copy(filter = BoardFilter(4)), html) as ForumPage.Threads
        assertEquals(3, result.options.size)
        assertTrue(result.canPost)
        assertEquals(BoardFilter(4), result.next?.filter)
    }

    @Test fun categoryAndOrderUseReplacementLinksAndStrictAdjacentIdentity() {
        val next = mixed.copy(page = 2)
        val link = next.address()
        val page = ForumParser.parse(mixed, menu + Samples.Listing + "<div class=pages><a href='$link'>2</a></div>") as ForumPage.Threads
        assertEquals(listOf(BoardFilter(4), BoardFilter(order = BoardOrder.Published), BoardFilter(order = BoardOrder.Replied)),
            page.options.map { it.filter })
        assertEquals(mixed, page.topics.single().source)
        assertEquals(next, page.next)
        assertEquals("${ROOT}thread.php?fid=1&type=4&orderway=postdate&page=2", link)
        for (bad in listOf("&type=4", "&fid=1", "&action=clear", "#move", "&orderway=postdate")) {
            assertNull((link + bad).route("thread.php")?.neighbor(mixed))
        }
        assertNull(link.route("thread.php")?.neighbor(normal))
        assertNull(link.replace("postdate", "lastpost").route("thread.php")?.neighbor(mixed))
        assertNull(link.replace("type=4", "type=0").route("thread.php")?.neighbor(mixed))
        assertNull(link.bodyLink())
    }

    @Test fun legacyAndFilteredKeysNeverCollideAndOnlyExplicitEmptyMarkupIsEmpty() {
        assertEquals(normal, Json.decodeFromString<PageKey.Listing>("""{"boardId":1}"""))
        assertEquals("b:1:1", normal.cacheKey)
        val keys = listOf(normal, mixed, mixed.copy(page = 2), normal.copy(filter = BoardFilter(4)),
            normal.copy(filter = BoardFilter(order = BoardOrder.Replied)), mixed.copy(boardId = 2))
        assertEquals(keys.size, keys.map { it.cacheKey }.toSet().size)
        val empty = "<table class=k_thlist><tr><td>暂无主题</td></tr></table>"
        assertTrue((ForumParser.parse(mixed, empty) as ForumPage.Threads).topics.isEmpty())
        for (bad in listOf(menu, "暂无主题", empty.replace("暂无主题", "布局变化"), empty.replace("暂无主题", "<a class=k_tt>暂无主题</a>"))) {
            assertEquals(Problem.Changed, assertFailsWith<ForumFailure> { ForumParser.parse(mixed, bad) }.problem)
        }
    }
}
