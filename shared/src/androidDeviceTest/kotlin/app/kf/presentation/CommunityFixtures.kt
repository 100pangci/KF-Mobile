package app.kf.presentation

import app.kf.site.*
import io.ktor.http.Url

internal const val fixtureInbox = viewerMenu + """<a class=k_msg_tab_on href='message.php?action=receivebox'>收件箱</a>
    <table class=k_msg_tbl><tr><td></td><td class=tl><a href='message.php?action=read&mid=2'>周六观星的集合时间</a></td>
    <td><a href='profile.php?action=show&uid=82'>小川</a></td><td>远山</td><td>今天 09:30</td><td>否</td></tr>
    <tr><td></td><td class=tl><a href='message.php?action=read&mid=3'>回复你的摄影笔记</a></td>
    <td>山野来信</td><td>远山</td><td>昨天 22:10</td><td>是</td></tr></table>"""

internal fun fixtureControls(board: Long) = viewerMenu + """<div class=b_tit2><a href='post.php?fid=$board'>发表主题</a></div>
    <div class=pages><a href='thread.php?fid=$board&type=2'>摄影</a><a href='thread.php?fid=$board&type=3'>日常</a>
    <a href='thread.php?fid=$board&orderway=postdate'>最新发布</a><a href='thread.php?fid=$board&orderway=lastpost'>最新回复</a></div>"""

internal const val fixtureSearch = """<form action=search.php method=post><input type=hidden name=step value=2>
    <input type=hidden name=f_fid value=all><input name=keyword><input name=pwuser></form>"""

internal const val fixtureFavorites = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 2 篇</div>
    <table class=k_fav_tbl><tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>站内的新标题</a></td>
    <td><input type=checkbox name='delid[]' value=2></td></tr>
    <tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=5&sf=abc'>星空笔记</a></td>
    <td><input type=checkbox name='delid[]' value=5></td></tr></table></div>"""

internal fun fixtureResults(page: Int) = buildString {
    require(page in 1..2)
    append(viewerMenu)
    append("<table class=k_thlist>")
    val entries = listOf("北山观星手记与拍摄参数" to "小川", "入门星图怎么读？" to "山野来信",
        "用旧相机记录冬季星空" to "南山", "海边观星的防潮经验" to "夏树")
    for (i in if (page == 1) 0..2 else 2..3) {
        val (title, author) = entries[i]
        append("<tr><td><a class=k_tt href='read.php?tid=${i+5}&amp;sf=abc'>$title</a></td><td class=bl>$author</td></tr>")
    }
    append("</table>")
    if (page == 1) append("<div class=pages><a href='search.php?searchid=sample&amp;page=2'>下一页</a></div>")
}

internal fun communityFixture(url: Url): String = when (url.encodedPath) {
    "/post.php" -> if (url.parameters["action"] == "modify") editExample else newExample.replace("fid value=1", "fid value=${url.parameters["fid"]}")
        .let { form ->
            val action = url.parameters["action"]
            if (action != "reply" && action != "quote") form else {
                val reply = form.replace("value=new", "value=$action").replace("tid value=0", "tid value=${url.parameters["tid"]}")
                    .replace(Regex("<select name=p_type>.*?</select>"), "")
                if (action == "reply") reply else reply.replace("</textarea>", "[quote]沿着山脊走到日落，刚好赶上！[/quote]</textarea>")
                    .replace("</form>", "<input type=hidden name=pid value=tpc><input type=hidden name=article value=0></form>")
            }
        }
        .replace("</form>", "<div class=ped_facebox><div id=smiliebox></div></div></form>") +
        "<script src='data/bbscache/face.js'></script><script>var imgpath = '0000000000';</script>"
    "/data/bbscache/face.js" -> (1..12).joinToString("\n") { "face[${it + 9}]=['em/em${it.toString().padStart(2, '0')}.gif',''];" }
    "/profile.php" -> when (url.parameters["action"]) {
        "favor" -> fixtureFavorites
        "modify" -> settingsExample
        else -> viewerMenu + profileCard.replace("82", url.parameters["uid"] ?: "71")
    }
    "/message.php" -> when (url.parameters["action"]) {
        "receivebox" -> fixtureInbox
        "read" -> viewerMenu + """<div class=k_msg_read><div class=k_msg_read_tit>周六观星的集合时间</div>
            <div class=k_msg_read_meta>小川 · 今天 09:30</div><div class=k_msg_read_body>我们下午五点在北站碰头，记得带三脚架。</div>
            <div class=k_msg_read_ops><a href='message.php?action=write&touid=82'>回复</a></div></div>"""
        "write" -> mailExample
        else -> error("Unexpected mailbox")
    }
    "/hack.php" -> bankExample
    "/kf_fw_ig_index.php" -> pointsForm
    "/kf_fw_ig_mybp.php" -> inventoryExample
    "/kf_fw_ig_shop.php" -> shopExample
    "/kf_fw_ig_halo.php" -> auraExample
    "/kf_growup.php" -> growthExample
    else -> error("Unexpected fixture route")
}
