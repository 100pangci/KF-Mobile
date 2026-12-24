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
            .replace("<div class=k_prf_sign>", "<div class=k_prf_item><span>神秘等级</span><b>7</b></div>" +
                "<div class=k_prf_item><span>日均发帖</span><b>1.6</b></div><div class=k_prf_sign><img src='000/post/motion.gif'>")
    }
    "/message.php" -> when (url.parameters["action"]) {
        "receivebox" -> fixtureInbox
        "sendbox" -> emptySentBox
        "scout" -> viewerMenu + """<a class=k_msg_tab_on href='message.php?action=scout'>跟踪</a>
            <table class=k_msg_tbl><tr><td></td><td class=tl><a href='message.php?action=readscout&mid=4'>周末山顶见</a></td>
            <td>远山</td><td>半夏</td><td>昨天 15:36</td><td>否</td></tr></table>"""
        "read", "readscout" -> viewerMenu + """<div class=k_msg_read><div class=k_msg_read_tit>周六观星的集合时间</div>
            <div class=k_msg_read_meta>小川 · 今天 09:30</div><div class=k_msg_read_body>我们下午五点在北站碰头，记得带三脚架。<img src='000/post/motion.gif'></div>
            <div class=k_msg_read_ops><a href='message.php?action=write&touid=82'>回复</a></div></div>"""
        "write" -> mailExample
        else -> error("Unexpected mailbox")
    }
    "/guanjianci.php" -> viewerMenu + """<div class=k_gjc_body><table><tr class=k_gjc_r><td>今天</td><td>摄影</td>
        <td class=k_gjc_title><a href='read.php?tid=4&sf=media&spid=46'>山间的傍晚</a></td><td>小川</td></tr></table></div>"""
    "/hack.php" -> if (url.parameters["action"] == "log") viewerMenu + """<div class=k_bank><table class=k_bank_table><thead><tr>
        <th>ID</th><th>类型</th><th>描述</th><th>操作日期</th><th>IP</th></tr></thead><tbody>
        <tr><td>42</td><td>存入</td><td>活期存款 5 KFB</td><td>今天 10:23</td><td></td></tr>
        <tr><td>40</td><td>存入</td><td>定期存款 300 KFB</td><td>12 月 5 日</td><td></td></tr></tbody></table></div>""" else bankExample
    "/kf_lv200.php" -> viewerMenu + """<div class=k_lv2_wrap><div class=k_lv2_score>进度 10</div>
        <div class=k_lv2_rec><a href='read.php?tid=4&sf=media'>山间的傍晚</a></div></div>"""
    "/kf_fw_1wkfb.php" -> completedScores
    "/kf_share.php" -> viewerMenu + """<div class=kshs_wrap><div class=kshs_nav></div><table>
        <tr class=kshs_row><td>昨天</td><td>摄影</td><td class=kshs_l><a href='read.php?tid=4&sf=media'>山间的傍晚</a></td><td>远山</td></tr>
        <tr class=kshs_row><td>周六</td><td>日常</td><td class=kshs_l><a href='read.php?tid=7&sf=abc'>雨天的旧书店和一张手绘地图</a></td><td>小川</td></tr>
        </table></div>"""
    "/kf_no1.php" -> viewerMenu + """<table class=kf_no11><tr><td>1</td><td><a href='profile.php?action=show&uid=82'>小川</a></td></tr>
        <tr><td>2</td><td>远山</td></tr><tr><td>3</td><td>半夏</td></tr></table>"""
    "/faq.php" -> viewerMenu + """<div class=kfaq_body><p>摄影交流版规</p><p>分享自己的作品时，欢迎附上拍摄参数。转载前请征得作者同意。</p></div>"""
    "/kf_fw_ig_index.php" -> pointsForm
    "/kf_fw_ig_mybp.php" -> inventoryExample
    "/kf_fw_ig_shop.php" -> shopExample
    "/kf_fw_ig_halo.php" -> auraExample
    "/kf_growup.php" -> growthExample
    else -> error("Unexpected fixture route")
}
