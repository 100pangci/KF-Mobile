package app.kf.site

import app.kf.domain.Block
import app.kf.domain.BodyLink
import app.kf.domain.InlineSpan
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.TopicRef
import io.ktor.http.formUrlEncode
import io.ktor.http.parseQueryString
import kotlin.test.*

class ForumParserTest {
    private val read = PageKey.Read(TopicRef(2, "abc"))

    @Test fun formUsesEncodingAndHiddenInputs() {
        val fields = ForumParser.form(Samples.Login, "测 试+&", "<&+=$%")
        val sent = parseQueryString(fields.formUrlEncode())
        assertEquals("测 试+&", sent["pwuser"])
        assertEquals("<&+=$%", sent["pwpwd"])
        assertEquals("2", sent["step"])
        assertFailsWith<ForumFailure> {
            ForumParser.form(Samples.Login.replace("login.php?", "https://example.org/login.php"), "", "")
        }
    }

    @Test fun homeSeparatesListsAndRejectsCrossOrigin() {
        val fake = Samples.Home.replace("read.php", "https://example.org/read.php")
        val result = ForumParser.parse(PageKey.Home, Samples.Home + fake) as ForumPage.Home
        assertEquals(1, result.boards.single().id)
        assertEquals("示例主题", result.feed.single().title)
        assertEquals(3, result.fresh.single().ref.id)
        assertTrue(result.promoted.isEmpty())
    }

    @Test fun listingHandlesMissingMetadataAndDuplicateLinks() {
        val result = ForumParser.parse(PageKey.Listing(1), Samples.Listing.repeat(2)) as ForumPage.Threads
        assertEquals(15, result.topics.single().replies)
        assertTrue(result.topics.single().pinned)
        assertEquals(2, result.next?.page)
        val changed = Samples.Listing.replace("class=\"bl\"", "").replace(">15<", ">-<")
        val partial = ForumParser.parse(PageKey.Listing(1, 2), changed) as ForumPage.Threads
        assertNull(partial.topics.single().author)
        assertNull(partial.topics.single().replies)
        assertNull(partial.next)
    }

    @Test fun nativeBlocksAndPagination() {
        val page = ForumParser.parse(read, Samples.Reading) as ForumPage.Reading
        assertEquals(0, page.posts.single().number)
        val content = page.posts.single().content
        assertEquals(Block.Quote(content = listOf(Block.Text("引用示例"))), content[0])
        assertEquals(Block.Text("第一行\n第二行\uFFFC 参考", listOf("${ROOT}000/post/sample.gif"),
            listOf(InlineSpan(9, 11, link = BodyLink.External("https://example.org/")))), content[1])
        assertEquals(2, content.size)
        assertEquals("${ROOT}read.php?tid=2&sf=abc&fpage=0&page=2", page.next?.address())
        assertNull((ForumParser.parse(read.copy(page = 2), Samples.Reading) as ForumPage.Reading).next)
    }

    @Test fun malformedFloorDoesNotRemoveHealthyOnes() {
        val html = "<div class=k_flr></div>" + Samples.Reading.replace("第一行",
            "<script>alert()</script><section>保留</section><a href='javascript:run()'>安全</a>")
        val result = ForumParser.parse(read, html) as ForumPage.Reading
        assertEquals("保留安全\n第二行\uFFFC 参考", result.posts.single().content.filterIsInstance<Block.Text>().single().value)
    }

    @Test fun identifiesLossOfSessionOrSchema() {
        fun error(html: String) = assertFailsWith<ForumFailure> { ForumParser.parse(read, html) }.problem
        assertEquals(Problem.Expired, error(Samples.Login))
        assertEquals(Problem.Changed, error(Samples.Reading.replace("k_flr_body", "new_body")))
        assertEquals(Problem.Verification, error("<p>安全验证</p>"))
        assertEquals(Problem.Denied, error("<p>权限不足</p>"))
    }

    @Test fun badMediaCannotBreakTheWholePost() {
        val html = Samples.Reading.replace("第一行", """
            <img src="https://example.org:bad/media.jpg" alt="占位">
            <img src="login.php?action=other">
            <a href="javascript:void(0)">正文</a>
            <img src="https://example.org/media.png">
        """.trimIndent())
        val page = ForumParser.parse(read, html) as ForumPage.Reading
        val blocks = page.posts.single().content
        assertEquals("https://example.org/media.png", blocks.filterIsInstance<Block.Picture>().single().source)
        assertTrue(blocks.filterIsInstance<Block.Text>().any { "正文" in it.value && "占位" in it.value })
    }

    @Test fun foreignNextPageAndNonNumericLastPageAreIgnored() {
        val html = Samples.Reading.replace("tid=2", "tid=3") +
            "<ul class=pages><li><a href='read.php?tid=2&sf=abc&page=e'>末页</a></li></ul>"
        assertNull((ForumParser.parse(read, html) as ForumPage.Reading).next)
    }
}
