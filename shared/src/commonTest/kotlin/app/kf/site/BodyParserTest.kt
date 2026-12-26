package app.kf.site

import app.kf.data.AccountData
import app.kf.data.ImagePolicy
import app.kf.domain.*
import com.fleeksoft.ksoup.Ksoup
import kotlinx.serialization.json.Json
import kotlin.test.*

class BodyParserTest {
    @Test fun preformattedAndNestedEmphasisRespectVisibilityAndOldRecords() {
        val blocks = parse("<b>粗<i>斜</i></b><code>id</code><pre>  x<br>    y<span hidden>secret</span></pre>")
        val emphasis = assertIs<Block.Text>(blocks.first())
        assertTrue(emphasis.spans[1].italic && emphasis.spans[1].bold && emphasis.spans[2].code)
        assertEquals(Block.Text("  x\n    y", preformatted = true), blocks.last())
        assertEquals(Block.Text("旧帖"), Json.decodeFromString<Block.Text>("""{"value":"旧帖"}"""))
    }
    private fun parse(html: String) = bodyBlocks(Ksoup.parse("<main>$html</main>").selectFirst("main")!!)

    @Test fun mixedParagraphHasStableOffsetsAndCopyOrder() {
        val long = "a".repeat(400)
        val content = parse("<p>中 English<img src='000/post/one.gif'><img src='000/post/two.gif'>！" +
            "<del>旧<a href='https://example.org/x'>链接</a></del>，<a href='https://example.org/'>$long</a>。" +
            "<br><br><br>末尾</p><p><span style='text-decoration: line-through'>删</span>除</p>")
        val text = assertIs<Block.Text>(content.single())
        assertEquals(listOf("${ROOT}000/post/one.gif", "${ROOT}000/post/two.gif"), text.emoticons)
        assertEquals(listOf("旧", "链接", long, "删"), text.spans.map { text.value.substring(it.start, it.end) })
        assertEquals(listOf(true, true, false, true), text.spans.map { it.strike })
        assertEquals(BodyLink.External("https://example.org/x"), text.spans[1].link)
        assertEquals("中 English[表情][表情]！旧链接，$long。\n\n末尾\n删除", content.plainText())
    }

    @Test fun pastedTopicRequiresOneCompleteAuthenticatedReadingRoute() {
        val link = "${ROOT}read.php?tid=73&sf=aBc"
        assertEquals(TopicRef(73, "aBc"), " $link ".pastedTopic())
        assertEquals(TopicRef(73, "aBc"), "${ROOT}read.php?sf=aBc&tid=73".pastedTopic())
        for (invalid in listOf(link.replace("https:", "http:"), link.replace(".com/", ".com.example/"),
            link.replace("read.php", "post.php"), link.replace("73", "0"), link.replace("73", "9".repeat(24)),
            link.substringBefore("&sf"), "$link&tid=42", "$link&sf=abc", "$link&action=buy", "$link#pid2",
            "$link&page=2", "$link&tid", "$link&", "$link\n注释", link + "a".repeat(64))) {
            assertNull(invalid.pastedTopic(), invalid)
        }
    }

    @Test fun supportedRoutesRoundTripOnlyObservedParameters() {
        val link = "read.php?tid=2&sf=z&fpage=0&toread=&page=1#pid98"
        val text = assertIs<Block.Text>(parse("<a href='thread.php?fid=3&page=2'>版块</a>、" +
            "<a href='$link'>主题</a>、<a href='#pidtpc'>楼主</a>。").single())
        assertEquals("版块、主题、楼主。", text.value)
        assertEquals(BodyLink.Forum(PageKey.Listing(3, 2)), text.spans[0].link)
        assertEquals(BodyLink.Discussion(PostLink(null, PostId.Original)), text.spans[2].link)
        val target = assertIs<BodyLink.Discussion>(text.spans[1].link).target
        assertEquals(PostId.Reply(98), target.post)
        assertEquals(ROOT + link.substringBefore('#'), target.page?.address())
        val board = assertIs<BodyLink.Forum>("/thread.php?fid=1&page=1".bodyLink())
        assertEquals("${ROOT}thread.php?fid=1&page=1", board.target.address())
    }

    @Test fun actionsBrokenAndDeceptiveDestinationsKeepOnlyTheLabel() {
        for (url in listOf("profile.php?action=edit", "login.php", "pay.php?buy=1", "post.php?tid=1", "#42",
            "thread.php?fid=3&fid=3", "thread.php?fid=3&page=0", "thread.php?fid=0", "thread.php?fid=3&type=1",
            "thread.php?fid=3#action", "read.php?tid=1&sf=x&action=buy", "read.php?tid=1&sf=x#unknown",
            "read.php?tid=1&sf=x&page=e", "https://bbs.99gal.com.evil.example/", "//bbs.99gal.com./read.php",
            "https://bbs.99gal.com@other.example/", "https://example.org:80/", "https://host name/", "http://example.org/",
            "https://example.org/%xx", "https:///example.org", "data:text/plain,example", "javascript:run()")) {
            assertEquals(Block.Text("保留"), parse("<a href='$url'>保留</a>").single(), url)
        }
    }

    @Test fun onlyStaticLocalEmoticonsBecomeAutomaticAndOtherImagesRetainOrder() {
        val content = parse("前<img src='000/post/example.gif'>后<img src='outside/post/example.gif'>" +
            "<img src='000/post/x.png?do=action' alt='缺图'><img src='login.php?x=x.png'>" +
            "<a href='https://example.org/full'><img src='//example.org/file.webp'></a>结尾")
        assertEquals("前[表情]后\n[图片]\n缺图[图片]\n[图片]\n结尾", content.plainText())
        assertEquals(listOf("${ROOT}outside/post/example.gif", "https://example.org/file.webp"),
            content.filterIsInstance<Block.Picture>().map { it.source })
    }

    @Test fun foldRetainsVisibleContentsAndAccessNoticeNeverIncludesProtectedPayload() {
        val content = parse("前<details><summary>补充<span hidden>不可见</span></summary>段落" +
            "<img src='https://example.org/x.png'></details><fieldset><legend>权限不足</legend>不可见" +
            "<a href='pay.php'>购买</a><img src='https://example.org/private.png'></fieldset>后")
        assertIs<Block.Fold>(content[1])
        assertIs<Block.Notice>(content[2])
        assertEquals("前\n补充\n权限不足\n后", content.plainText())
        assertEquals("前\n补充\n段落\n[图片]\n权限不足\n后", content.plainText { true })
        val json = Json.encodeToString(content)
        for (removed in listOf("不可见", "private", "购买", "pay.php")) assertFalse(removed in json)
        assertEquals(content, Json.decodeFromString<List<Block>>(json))
        assertEquals("标题\n已展开", parse("<details open><summary>标题</summary>已展开</details>").plainText())
    }

    @Test fun nestedQuotesAndDeepUnknownMarkupNeverBypassVisibilityRules() {
        val hidden = "<span style='display: none !important'>隐藏</span><span aria-hidden=true>隐藏</span>" +
            "<div style='color:red;visibility:hidden'>隐藏</div><i hidden>隐藏</i><button>隐藏</button>" +
            "<form><label>隐藏</label></form><style>隐藏</style><script>隐藏</script><div class=k_flr_foot>隐藏</div>"
        val content = parse("<blockquote>".repeat(9) + "<unknown>可读$hidden</unknown>" +
            "<span>".repeat(70) + "深处$hidden" + "</span>".repeat(70) + "</blockquote>".repeat(9) + "正文")
        var inside = content
        repeat(3) { inside = assertIs<Block.Quote>(inside.first()).blocks }
        assertIs<Block.Text>(inside.single())
        assertEquals("可读深处\n正文", content.plainText())
        assertFalse("隐藏" in Json.encodeToString(content))
    }

    @Test fun brokenOrEmptyPostDoesNotAffectTheNextFloorOrEndTheSession() {
        val html = "<div class=k_flr><div class=k_flr_body><form name=login>隐藏</form>" +
            "<div hidden><div class=k_flr><div class=k_flr_body>隐藏</div></div></div></div></div>" + Samples.Reading
        val page = ForumParser.parse(PageKey.Read(TopicRef(2, "abc")), html) as ForumPage.Reading
        assertEquals(2, page.posts.size)
        assertTrue(page.posts.first().content.isEmpty())
        assertTrue("引用示例" in page.posts.last().content.plainText())
    }

    @Test fun aNoticeInsideDamagedMarkupCannotRevokeAPreviouslyCachedTopic() {
        val key = PageKey.Read(TopicRef(2, "abc"))
        val bad = Samples.Reading.replace("k_flr_body", "changed_body").replace("第一行", "权限不足")
        assertEquals(Problem.Changed, assertFailsWith<ForumFailure> { ForumParser.parse(key, bad) }.problem)
        assertEquals(Problem.Denied, assertFailsWith<ForumFailure> { ForumParser.parse(key, "<p>权限不足</p>") }.problem)
        val deep = parse("<span>".repeat(50) + "可见<details><summary>折叠</summary>不可见</details>" +
            "<fieldset><legend>需购买</legend>不可见</fieldset>" + "</span>".repeat(50))
        assertEquals("可见折叠需购买", deep.plainText())
    }

    @Test fun legacyReadingAndPreferenceSnapshotsStillDecode() {
        val raw = """{"type":"app.kf.domain.ForumPage.Reading","title":null,"board":null,"next":null,
            "posts":[{"number":1,"author":null,"time":null,"content":[
            {"type":"app.kf.domain.Block.Quote","value":"旧引用"},
            {"type":"app.kf.domain.Block.Text","value":"甲\uFFFC乙","emoticons":["${ROOT}000/post/one.gif"]},
            {"type":"app.kf.domain.Block.Link","label":"外链","destination":"https://example.org/"},
            {"type":"app.kf.domain.Block.TopicLink","label":"首楼","target":{"page":null,"post":{"type":"app.kf.domain.PostId.Original"}}}
            ]}]}"""
        val page = assertIs<ForumPage.Reading>(Json.decodeFromString<ForumPage>(raw))
        assertEquals("旧引用\n甲[表情]乙\n外链\n首楼", page.posts.single().content.plainText())
        val data = Json.decodeFromString<AccountData>("""{"version":1,"preferences":{"recordHistory":false}}""")
        assertFalse(data.preferences.recordHistory)
        assertEquals(ImagePolicy.OnDemand, data.preferences.images)
    }
}
