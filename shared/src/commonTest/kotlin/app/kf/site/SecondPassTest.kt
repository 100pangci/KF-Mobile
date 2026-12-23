package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.Ksoup
import kotlin.test.*

/** Reduced structures from the second observation. Text, targets and identifiers are synthetic. */
class SecondPassTest {
    private val read = PageKey.Read(TopicRef(2, "abc"))
    private val menu = """
        <div class=topmenuo>
          <div><a href="#">示例账号</a></div>
          <div><ul><li><a href="profile.php?action=show&amp;uid=71">我的资料</a></li>
            <li><a href="message.php">消息</a></li></ul></div>
        </div>
    """
    private val reply = """
        <div class="readtext k_flr" id="pid123">
          <div class=k_flr_rail><div class=k_flr_no data-no="30"></div>
            <a class=k_flr_name href="profile.php?action=show&amp;uid=82&amp;sf=xyz">示例作者</a>
          </div>
          <div class=k_flr_main>
            <div class=k_flr_head><span class=k_flr_time>昨天</span></div>
            <div class=k_floormenu>楼层操作</div>
            <fieldset class="read_fds k_selftip">提示区域</fieldset>
            <div class=k_flr_body><fieldset><legend>Quote:</legend>示例引用<br>第二行</fieldset>示例正文</div>
            <div class=k_flr_foot>示例签名</div>
          </div>
        </div>
    """

    @Test fun profileInTheTopMenuIsDistinctFromThePostAuthor() {
        val doc = Ksoup.parse(menu + reply)
        val links = doc.select(".topmenuo a[href]").mapNotNull { it.attr("href").route("profile.php") }
        assertEquals("show", links.single().parameters["action"])
        assertEquals(71L, links.single().number("uid"))
        val author = doc.select(".k_flr_name").single().attr("href").route("profile.php")
        assertEquals(82L, author?.number("uid"))
        assertNull("profile.php?action=show&uid=0".route("profile.php")?.number("uid"))
        assertNull("https://example.org/profile.php?action=show&uid=71".route("profile.php"))
        val page = ForumParser.parse(read, menu + reply) as ForumPage.Reading
        assertEquals("示例作者", page.posts.single().author)
    }

    @Test fun viewerRequiresOneUnambiguousSameSiteProfileInTheAccountMenu() {
        fun viewer(header: String): Long? {
            var uid: Long? = null
            ForumParser.parse(PageKey.Home, header + Samples.Home + reply) { uid = it }
            return uid
        }
        assertEquals(71L, viewer(menu))
        for (ambiguous in listOf(
            "", menu + menu, menu + menu.replace("71", "82"), menu.replace("topmenuo", "user"),
            menu.replace("我的资料", "个人资料"), menu.replace("show", "edit"),
            menu.replace("profile.php", "https://example.org/profile.php"),
            menu.replace("71", "0"), menu.replace("71", "-1"),
            menu.replace("71", "9223372036854775808"), menu.replace("71", "71#extra"),
            menu.replace("show", "show&amp;action=show"), menu.replace("71", "71&amp;uid=71"),
            "<div class=k_flr_body>$menu</div>", "<div class=indexlbtc>$menu</div>",
            menu.replace("71", "71&amp;uid=82"), menu.replace("71", "71&amp;sf=xyz"),
        )) assertNull(viewer(ambiguous))
    }

    @Test fun duplicatePaginationBarsKeepBothNeighborsAndTheObservedBlankField() {
        val bar = """<ul class=pages>
            <li><a href="read.php?tid=2&amp;sf=abc&amp;fpage=1&amp;toread=&amp;page=1">上一页</a></li>
            <li><a href="read.php?tid=2&amp;sf=abc&amp;fpage=1&amp;toread=&amp;page=4">末页</a></li>
            <li><a href="read.php?tid=2&amp;sf=abc&amp;fpage=1&amp;toread=&amp;page=3">下一页</a></li>
        </ul>"""
        val page = ForumParser.parse(read.copy(page = 2), bar + reply + bar) as ForumPage.Reading
        assertEquals(30, page.posts.single().number)
        assertEquals(PostId.Reply(123), page.posts.single().id)
        assertEquals(read.copy(page = 3, origin = 1, blankToRead = true), page.next)
        assertEquals(4, page.last?.page)
        assertEquals(setOf(1, 3, 4), page.links.map { it.page }.toSet())
        assertEquals(read.copy(page = 2), page.source)
        assertEquals("${ROOT}read.php?tid=2&sf=abc&fpage=1&toread=&page=1", assertNotNull(page.previous).address())
        assertEquals("${ROOT}read.php?tid=2&sf=abc&fpage=1&toread=&page=3", assertNotNull(page.next).address())
    }

    @Test fun onlyUnambiguousUnfilteredLinksOutsidePostsCanExtendTheWindow() {
        val key = read.copy(page = 2)
        fun bar(link: String) = "<div class=pages><a href='$link'>翻页</a></div>"
        val link = "read.php?tid=2&amp;sf=fresh&amp;page=3"
        fun parse(html: String) = ForumParser.parse(key, html) as ForumPage.Reading
        val valid = bar(link)
        assertEquals(TopicRef(2, "fresh"), parse(reply + valid).next?.topic)
        for (bad in listOf("&amp;page=3", "&amp;tid=2", "&amp;sf=other", "&amp;action=edit", "&amp;toread=1",
            "&amp;authorid=2", "&amp;fpage=-1")) assertNull(parse(reply + bar(link + bad)).next)
        assertNull(parse(reply + valid + valid.replace("fresh", "other")).next)
        assertNull(parse(reply.replace("示例正文", valid)).next)
        assertNull(parse(reply + valid.replace("page=3", "page=0")).previous)
        assertNull(parse(reply + valid.replace("read.php", "https://example.org/read.php")).next)
        val board = PageKey.Listing(1, 3)
        val links = bar("thread.php?fid=1&amp;page=4") + bar("thread.php?fid=1&amp;page=2")
        val listing = ForumParser.parse(board, Samples.Listing + links + links) as ForumPage.Threads
        assertEquals(board.copy(page = 2), listing.previous)
        assertEquals(board.copy(page = 4), listing.next)
    }

    @Test fun onlyRecognizedFloorContainerIdsBecomeIdentities() {
        fun id(raw: String) = (ForumParser.parse(read, reply.replace("pid123", raw)) as ForumPage.Reading).posts.single().id
        assertEquals(PostId.Original, id("pidtpc"))
        for (raw in listOf("", "123", "pid", "pid0", "pid-3", "pid123x", "pid9223372036854775808")) assertNull(id(raw))
    }

    @Test fun quoteNavigationRequiresAnExplicitTargetAndNeverUsesAnActionUrl() {
        fun parse(html: String) = (ForumParser.parse(read, html) as ForumPage.Reading).posts.single()
        val author = parse(reply)
        assertEquals(82L, author.authorId)
        assertNull(parse(reply.replace("action=show", "action=edit")).authorId)
        assertNull(parse(reply.replace("uid=82", "uid=0")).authorId)
        fun quote(href: String) = (parse(reply.replace("Quote:", "Quote: <a href='$href'>原回复</a>"))
            .content.first() as Block.Quote).target
        val url = "read.php?tid=3&amp;sf=def&amp;toread=&amp;page=7#pid91"
        assertEquals(PostLink(null, PostId.Reply(91)), quote("#pid91"))
        assertEquals(PostLink(PageKey.Read(TopicRef(3, "def"), 7, blankToRead = true), PostId.Reply(91)), quote(url))
        for (bad in listOf(url.substringBefore('#'), "https://wrong.example/$url", "#pid0", "#4", "login.php#pid91",
            url.replace("page=7", "page=e"), url.replace("sf=def", "sf=def&amp;action=buy"),
            url.replace("toread=", "toread=1"), url.replace("page=7", "page=2&amp;page=3"))) assertNull(quote(bad))
        assertNull((author.content.first() as Block.Quote).target)
        val nested = reply.replace("<fieldset><legend>Quote:", "<blockquote><fieldset><legend>Quote: <a href='#pid91'>目标</a>")
            .replace("</fieldset>示例正文", "</fieldset></blockquote>示例正文")
        assertNull(assertIs<Block.Quote>(parse(nested).content.first()).target)
        val link = parse(reply.replace("示例正文", "<a href='$url'>另一主题</a>")).content.last()
        assertEquals(BodyLink.Discussion(quote(url)!!), assertIs<Block.Text>(link).spans.single().link)
    }

    @Test fun menuSearchAndFiltersCannotBecomeTopicsOrTheNextUnfilteredPage() {
        val extra = """
            <form action="search.php" method="post"><input name="keyword"><input name="pwuser"></form>
            <a href="thread.php?fid=1&amp;type=2">分类</a>
            <a href="thread.php?fid=1&amp;orderway=example">排序</a>
        """
        val base = ForumParser.parse(PageKey.Listing(1), Samples.Listing)
        assertEquals(base, ForumParser.parse(PageKey.Listing(1), menu + extra + Samples.Listing))
        // Mutation: a filtered page must not be mistaken for the next page of the default listing.
        val filtered = Samples.Listing.replace("page=2", "page=2&amp;type=2")
        assertNull((ForumParser.parse(PageKey.Listing(1), filtered) as ForumPage.Threads).next)
    }

    @Test fun onlyBodySurvivesAndMissingFloorNumbersAreNotInvented() {
        val noNumber = reply.replace("data-no=\"30\"", "").replace("pid123", "pid456")
        for (tip in listOf("k_selftip", "k_remindip")) {
            val result = ForumParser.parse(read, (reply + noNumber).replace("k_selftip", tip)) as ForumPage.Reading
            assertEquals(listOf(30, null), result.posts.map { it.number })
            for (post in result.posts) {
                assertEquals(listOf<Block>(Block.Quote(content = listOf(Block.Text("示例引用\n第二行"))), Block.Text("示例正文")), post.content)
            }
        }
    }

    @Test fun nonQuoteFieldsetKeepsTextAndDestination() {
        val html = reply.replace("Quote:", "普通说明").replace("示例引用<br>第二行", "<a href='https://example.org/'>链接</a>")
        val content = (ForumParser.parse(read, html) as ForumPage.Reading).posts.single().content
        val text = assertIs<Block.Text>(content.single())
        assertEquals("普通说明\n链接\n示例正文", text.value)
        assertEquals(BodyLink.External("https://example.org/"), text.spans.single().link)
    }

    @Test fun nestedQuoteKeepsItsOwnInlineMedia() {
        // Synthetic nested quote around an observed type of inline image.
        val nested = "<blockquote>内层<img src='000/post/example.gif'></blockquote>"
        val html = reply.replace("示例引用", "外层$nested")
        val content = (ForumParser.parse(read, html) as ForumPage.Reading).posts.single().content
        val quote = assertIs<Block.Quote>(content.first())
        assertEquals(Block.Text("外层"), quote.blocks.first())
        val inner = assertIs<Block.Quote>(quote.blocks[1])
        assertEquals(Block.Text("内层\uFFFC", listOf("${ROOT}000/post/example.gif")), inner.blocks.single())
        assertEquals(Block.Text("第二行"), quote.blocks.last())
        assertEquals(Block.Text("示例正文"), content.last())
        assertEquals(2, content.size)
    }

    @Test fun missingSchemaAndRateLimitAreNotExpiredSessions() {
        for ((html, issue) in listOf(
            reply.replace("k_flr_body", "changed_body") to Problem.Changed,
            "<p>访问过于频繁</p>" to Problem.Busy,
            "<p>无权访问</p>" to Problem.Denied,
            "<p>安全验证</p>" to Problem.Verification,
            Samples.Login to Problem.Expired,
        )) {
            assertEquals(issue, assertFailsWith<ForumFailure> { ForumParser.parse(read, html) }.problem)
        }
    }
}
