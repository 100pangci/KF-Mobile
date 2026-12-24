package app.kf.site

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.ui.applyTag
import app.kf.ui.excerpt
import app.kf.ui.insertAddress
import app.kf.ui.previewText
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class ToolsTest {
    @Test fun draftExcerptsRespectLiteralTitlesAndKeepTheOriginalForumText() {
        val body = "[quote][b]山谷[/b][/quote]\n\n [s:10]  谢谢"
        val draft = Draft(Target(Operation.Quote), body = body)
        assertEquals("引用 山谷 [表情] 谢谢", draft.excerpt())
        assertEquals(body, draft.body)
        assertEquals("[b]原题[/b]", draft.copy(title = "[b]原题[/b]").excerpt())
        assertEquals("[s:10]", Draft(Target(Operation.Mail), body = "[s:10]").excerpt())
        val start = "月".repeat(65)
        assertEquals("$start…", draft.copy(body = start + "🌙还有下文").excerpt())
    }

    @Test fun linksPreserveTheSelectedLabelAndImagesUseTheSuppliedAddress() {
        val paragraph = TextFieldValue("点击这里", TextRange(4, 2))
        val url = "https://example.org/day.png"
        assertEquals("点击[url=$url]这里[/url]", paragraph.insertAddress("url", url)?.text)
        assertEquals("点击[img]$url[/img]", paragraph.insertAddress("img", url)?.text)
        assertEquals("[url=$url]$url[/url]", TextFieldValue("").insertAddress("url", url)?.text)
        for (bad in listOf("javascript:run()", "//example.org/", "$url][/url]", "$url\n", "https://a@b/x")) {
            assertNull(paragraph.insertAddress("url", bad))
        }
    }

    @Test fun listsNestedStylesAndCodeKeepTheSelectionAndLiteralContent() {
        val field = TextFieldValue("初夏\n秋天", TextRange(5, 0)).applyTag("list")
        assertEquals("[list]\n[li]初夏[/li]\n[li]秋天[/li]\n[/list]", field.text)
        assertEquals(field.text.length, field.selection.start)
        assertEquals("\n• 初夏\n• 秋天\n", previewText(field.text).text)
        assertEquals("[b]字[/b]", previewText("[code][b]字[/b][/code]").text)
        val preview = previewText("[b]开头[color=#FF0000]红字[/color][/b][hr][size=7]尾声[/size]")
        assertEquals("开头红字────────尾声", preview.text)
        assertEquals(3, preview.spanStyles.size)
        assertEquals(3, TextFieldValue("").applyTag("b").selection.start)
        assertEquals(" [s:10] ", TextFieldValue("").applyTag("s:10").text)
    }

    @Test fun facesRequireAnAdvertisedStaticTableAndOnlyItsNumericImageRoot() {
        val icons = "face[11]=['em/em02.gif',''];\nface[10]=['em/em01.gif',''];"
        val html = newExample.replace("</form>", "<div class=ped_facebox><fieldset id=smiliebox></fieldset></div></form>") +
            "<script src='data/bbscache/face.js'></script><script>var imgpath = '0000000000';</script>"
        val folder = WriteForms.prepare(Target(Operation.New, board = 1), html, 71).defaults.smileRoot
        val map = parseEmoticons(assertNotNull(folder), icons)
        assertEquals(listOf(10, 11), map.keys.toList())
        assertTrue(map.getValue(10).imageSource()!!.emoticon())
        assertFalse("https://example.org/0000000000/post/smile/em/em01.gif".imageSource()!!.emoticon())
        assertNull(WriteForms.prepare(Target(Operation.New, board = 1), html.replace("face.js", "face.js?action=1"), 71).defaults.smileRoot)
        for (bad in listOf(icons + "\n" + icons, icons.replace("em/", "../"), icons.replace("gif", "php"))) {
            assertFailsWith<ForumFailure> { parseEmoticons(folder, bad) }
        }
    }

    @Test fun staticFilesNeverFollowRedirectsAcceptHtmlOrForwardCredentials() = runTest {
        for (bad in listOf("job.php?action=download", "a.exe", "upload/a.png?price=1", "m.php/a.jpg", "https://example.org/a.jpg#f",
            "http://example.org/a.png", "//wrong.invalid/path/%2f.png", "000/post/smile.png")) assertNull(DirectFile.from(bad))
        assertIs<BodyLink.File>("files/one.torrent".bodyLink())
        val bytes = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10, 1, 2)
        for (kind in listOf("ok", "redirect", "large", "type", "login")) {
            val engine = MockEngine { request ->
                for (name in listOf(HttpHeaders.Cookie, HttpHeaders.Referrer, HttpHeaders.Authorization)) assertNull(request.headers[name])
                respond(if (kind == "login") "<html>登录</html>".encodeToByteArray() else bytes,
                    if (kind == "redirect") HttpStatusCode.Found else HttpStatusCode.OK, Headers.build {
                        append(HttpHeaders.ContentType, if (kind == "type") "text/html" else "image/png")
                        if (kind == "redirect") append(HttpHeaders.Location, "https://example.org/other.png")
                        if (kind == "large") append(HttpHeaders.ContentLength, "17000000")
                    })
            }
            HttpClient(engine) { mediaDefaults() }.use { http ->
                val file = assertNotNull(DirectFile.from("https://example.org/dusk.png"))
                if (kind == "ok") assertContentEquals(bytes, file.download(http))
                else assertFailsWith<ForumFailure> { file.download(http) }
                assertEquals(1, engine.requestHistory.size)
            }
        }
    }

    @Test fun onlyAnEntireInventoryWithMatchingIdsCanConfirmRemoval() {
        val html = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 1 篇</div><table class=k_fav_tbl>
            <tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>星空</a></td>
            <td><input name='delid[]' value=2></td></tr></table></div>"""
        fun page(data: String) = CommunityPages.parse(CommunityRoute(Section.Favorites), data, 71)
        assertTrue(page(html).complete)
        assertFalse(page(html.replace("1 篇", "2 篇")).complete)
        assertFalse(page(html.replace("value=2", "value=3")).complete)
        assertFalse(page(html.replace("<table", "<div class=pages></div><table")).complete)
        assertFalse(CommunityPages.parse(CommunityRoute(Section.Favorites, id = 0L), html, 71).complete)
    }

    @Test fun onlyAnUnmodifiedFloorActionForThatExactPostProvidesARecommendation() {
        val target = Target(Operation.Recommend, topic = TopicRef(2, "abc"), post = PostId.Reply(4), floor = 1)
        val html = viewerMenu + """<h1 class=k_head_title>星空</h1><div class=k_flr id=pid4>
            <div class=k_floormenu><a onclick="cztzyx('2','4')">提交优秀</a></div></div>
            <script>function cztzyx(tid,pid){ajax({type:"POST",url:"diy_read_cztz.php",data:"tid="+tid+"&pid="+pid+"&safeid=example"})}</script>"""
        assertEquals(target, WriteForms.prepare(target, html, 71).defaults.draft.target)
        for (bad in listOf(html.replace("'4'", "'8'"), html.replace("'2'", "'7'"), html.replace("POST", "GET"),
            html.replace("diy_read_cztz.php", "https://example.org/diy_read_cztz.php"), html.replace("'4')", "'4');other()"))) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(target, bad, 71) }
        }
    }
}
