package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.parseQueryString
import kotlin.test.*

internal val gameMenu = viewerMenu + """<table><tr><td class=kf_fw_ig_title2>
    <a href=kf_fw_ig_index.php>争夺首页</a><a href=kf_fw_ig_mybp.php>我的物品</a>
    <a href=kf_fw_ig_halo.php>战力光环</a><a href=kf_fw_ig_shop.php>物品商店</a>
    <a href=kf_fw_ig_pklist.php>争夺排行</a><a href='kf_fw_ig_readme.php?safeid=example'>帮助说明</a></td></tr></table>"""
internal val pointsForm = gameMenu + buildString {
    append("<form action=kf_fw_ig_enter.php method=post><input name=lx type=hidden value=1><table class=kf_fw_ig1>")
    for ((key, name) in listOf("s1", "s2", "d1", "d2", "i1", "i2", "p", "l").zip(listOf("力量", "体质", "敏捷", "灵活", "智力", "意志", "耐力", "幸运"))) {
        append("<tr><td>$name</td><td><input type=text name=$key value=10 ${if (key.length == 1) "readonly" else ""}></td></tr>")
    }
    append("<tr><td><input type=submit name=prosubmit value=修改点数分配></td><td>(当前修改配点可用[2]次)</td></tr></table></form>")
    append("""<table class=kf_fw_ig1><tr><td><a onclick="jgjg('1')">战斗（前进一层楼）</a>
        <a onclick="jgjg('99')">战斗（前进至结束）</a></td></tr></table>
        <script>function jgjg(xzid){ajax({type:"POST",url:"kf_fw_ig_intel.php",data:"safeid=example"})}</script>""")
}
internal val inventoryExample = gameMenu + """<table class=kf_fw_ig1><tr><td>背包</td></tr>
    <tr><td>普通 盒子 [ 2 个 ]</td></tr><tr><td><a onclick="dkhz('1')">打开1个</a></td></tr></table>
    <table class=kf_fw_ig4><tr><td>晨光长剑</td><td><a onclick="cdzb('105')">装备</a></td><td><a onclick="rlzb_qr('105')">熔炼</a></td></tr></table>
    <script>function dkhz(hzlv){ajax({type:"POST",url:"kf_fw_ig_mybpdt.php",data:"do=3&id="+hzlv+"&safeid=example"})}
    function cdzb(zbid){ajax({type:"POST",url:"kf_fw_ig_mybpdt.php",data:"do=4&id="+zbid+"&safeid=example"})}
    function rlzb_qr(zbid){ajax({type:"POST",url:"kf_fw_ig_mybpdt.php",data:"do=5&id="+zbid+"&safeid=example"})}</script>"""
internal val shopExample = gameMenu + """<table class=kf_fw_ig1><tr><td>物品</td><td>标价</td><td>购买</td><td>说明</td></tr>
    <tr><td>星光盒子</td><td>2个普通盒子</td><td><a onclick="gmwp('9')">购买</a></td><td>获得一份随机礼物</td></tr></table>
    <script>function gmwp(wpid){ajax({type:"POST",url:"kf_fw_ig_shop.php",data:"buy="+wpid+"&safeid=example"})}</script>"""
internal val growthExample = viewerMenu + """<div class=dcol><div><div>当前神秘系数</div><div>升级进度</div><table><tr><td>
    <div class=gro_divlv>每日奖励</div><a href='kf_growup.php?ok=3&safeid=example'>你可以领取 1KFB + 1经验 + 1贡献 请点击这里</a>
    </td></tr></table></div><table><tr><td>等级颜色</td></tr><tr><td>
    <a href='kf_growup.php?ok=2&safeid=example&color=2' style='color:#1188cc;font-size:18px;'>选择该颜色</a></td></tr></table></div>"""

// R4-029 and R4-035. Keep the public labels and the shape of the last control only.
internal const val todayNotice = "今天的每日奖励已经领过了，请明天继续。"
internal const val dailyOffer = "<a href='kf_growup.php?ok=3&safeid=example'>你可以领取 1KFB + 1经验 + 0贡献 请点击这里</a>"
internal fun dailyPage(control: String = "<a href='javascript:;'>$todayNotice</a>") = viewerMenu + buildString {
    append("<div class=dcol><div><div>等级</div><div>进度</div><table><tr><td>每日奖励")
    for (label in listOf("登录", "贡献", "优秀帖", "贵宾", "管理")) {
        append("<div class=gro_divhui>${label}奖励(每日领取)<br>说明</div>")
    }
    append("<div>$control</div></td></tr></table></div></div>")
}
internal val auraExample = gameMenu + """<table class=kf_fw_ig1><tr><td>光环属性会随机变化</td></tr>
    <tr><td><a href='kf_fw_ig_halo.php?do=buy&id=11&safeid=example'>花费[0.1贡献]随机一次战力光环</a></td></tr></table>"""

class ActivityTest {
    @Test fun roundFourClaimedTodayRequiresTheVisibleStatusInTheDailyRewardCell() {
        fun page(html: String) = CommunityPages.parse(CommunityRoute(Section.Growth), html, 71)
        val claimed = dailyPage()
        assertEquals("今日奖励已领取", page(claimed).rows.first().title)
        assertTrue(page(claimed).rows.flatMap { it.actions }.none { it.operation == Operation.Claim })
        assertEquals(Operation.Claim, page(dailyPage(dailyOffer)).rows.first().actions.single().operation)
        assertFailsWith<ForumFailure> { prepare(Target(Operation.Claim), claimed) }
        assertFailsWith<ForumFailure> { page(claimed.replace("uid=71", "uid=72")) }
        for (html in listOf(dailyPage(""), claimed.replace("javascript:;", "kf_growup.php?ok=3&safeid=x"),
            claimed.replace("<div><a", "<div hidden><a"), claimed.replace("<a href='javascript", "<a onclick='run()' href='javascript"),
            claimed.replace("优秀帖奖励", "其他奖励"), claimed.replace(todayNotice, "$todayNotice 领取失败"),
            claimed.replace("今天的", "昨天的"), claimed.replace(todayNotice, "<b>$todayNotice</b>"),
            dailyPage("<a href='javascript:;'>$todayNotice</a>$dailyOffer"), claimed + "<div class=error>失败</div>",
            claimed + "<a href='kf_growup.php?ok=3&safeid=x'>领取</a>", claimed + "<a href='javascript:;'>$todayNotice</a>")) {
            val result = page(html)
            assertTrue(result.rows.none { it.title == "今日奖励已领取" })
            assertTrue(result.rows.none { row -> row.actions.any { it.operation == Operation.Claim } })
            assertFailsWith<ForumFailure> { prepare(Target(Operation.Claim), html) }
        }
    }

    @Test fun roundFourDailyAndHourlyRulesInTheSameCellDoNotDefineAClaimCycle() {
        val sample = growthExample.replace("<div class=gro_divlv>每日奖励</div>",
            "<div class=gro_divlv>登录奖励，每日领取</div><div class=gro_divlv>连续活动若干小时</div><p>")
            .replaceFirst("</a>", "</a></p>")
        val target = CommunityPages.parse(CommunityRoute(Section.Growth), sample, 71).rows.flatMap { it.actions }
            .single { it.operation == Operation.Claim }
        assertNull(target.rewardPeriod)
        assertEquals(target, prepare(target, sample).defaults.draft.target)
        assertFailsWith<ForumFailure> { prepare(target, sample.replace("你可以领取", "已领取")) }
        assertFailsWith<ForumFailure> { prepare(target, sample.replace("<p>", "<p hidden>")) }
    }

    @Test fun conflictingOrHiddenRewardControlsCannotEstablishNewEligibility() {
        val page = growthExample.replace("每日奖励", "每日奖励（领取周期：2026-12-27）")
        fun actions(html: String) = CommunityPages.parse(CommunityRoute(Section.Growth), html, 71).rows.flatMap { it.actions }
            .filter { it.operation == Operation.Claim }
        val claim = actions(page).single()
        assertEquals(RewardPeriod(71, "2026-12-27"), claim.rewardPeriod)
        val link = page.substringAfter("</div><a href=").substringBefore("</a>")
        for (bad in listOf(page.replaceFirst("<a href='kf_", "<a hidden href='kf_"),
            page.replace("请点击这里", "请点击这里<span hidden>无效</span>"),
            page.replace("请点击这里", "请点击这里，已领取"), page.replace("请点击这里</a>", "请点击这里</a><a href=$link</a>"),
            page.replace("<div class=dcol", "<div class=error>异常</div><div class=dcol"))) {
            assertTrue(actions(bad).isEmpty())
            assertFailsWith<ForumFailure> { prepare(claim, bad) }
        }
        assertFailsWith<ForumFailure> { prepare(claim, page.replace("uid=71", "uid=72")) }
        assertFailsWith<ForumFailure> { prepare(claim, page.replace("class=gro_divlv", "hidden class=gro_divlv")) }
    }

    @Test fun colorSelectionBindsTheCellBackgroundAndRejectsAmbiguousSwatches() {
        val option = Target(Operation.NameColor, item = 2)
        val html = growthExample.replace("等级颜色</td></tr><tr><td>", "等级颜色</td></tr><tr><td style='background-color:#009CFF;'>")
            .replace("#1188cc", "#FFFFFF")
        assertContains(html, "background-color:#009CFF")
        val page = CommunityPages.parse(CommunityRoute(Section.Growth), html, 71)
        assertEquals(0x009cff, page.rows.last().color)
        val form = prepare(option, html)
        assertContains(form.defaults.notice, "#009CFF")
        assertFailsWith<ForumFailure> { form.replaceWith(prepare(option, html.replace("009CFF", "9966CC"))) }
        for (bad in listOf("#009CFF;background-color:#9966CC", "#009CFF;background:red", "red", "#009CFF;display:none"))
            assertFailsWith<ForumFailure> { prepare(option, html.replace("#009CFF", bad)) }
    }
    private fun prepare(target: Target, html: String) = WriteForms.prepare(target, html, 71)

    @Test fun pointChangeKeepsReadOnlyFieldsAndRechecksLimits() {
        val input = Target(Operation.Allocate)
        val form = prepare(input, pointsForm)
        val original = form.defaults.extras.points
        assertEquals(6, original.size)
        assertFalse("p" in original || "l" in original)
        for (values in listOf(original, original + ("p" to "0"), original + ("s2" to "1"))) {
            assertFailsWith<ForumFailure> { prepare(input, pointsForm).consume(Draft(input), Extras(points = values, accepted = true)) }
        }
        val choices = original + mapOf("s1" to "11", "s2" to "9")
        val content = form.consume(Draft(input), Extras(points = choices, accepted = true)).body as FormDataContent
        val fields = parseQueryString(content.bytes().decodeToString())
        for ((k, v) in choices + mapOf("p" to "10", "l" to "10")) assertEquals(v, fields[k])
        assertFailsWith<ForumFailure> { prepare(input, pointsForm.replace("readonly", "")) }
        assertEquals(Problem.Denied, assertFailsWith<ForumFailure> { prepare(input, pointsForm.replace("[2]次", "[0]次")) }.problem)
    }

    @Test fun actionsAreExtractedOnlyFromRecognizedButtonsAndUseOneExchange() {
        val page = CommunityPages.parse(CommunityRoute(Section.Game), pointsForm, 71)
        assertEquals(6, page.tabs.size)
        assertEquals(listOf(Operation.Allocate, Operation.Battle), page.rows.flatMap { it.actions }.map { it.operation })
        val bag = CommunityPages.parse(CommunityRoute(Section.Inventory), inventoryExample, 71)
        assertEquals(listOf(Operation.OpenBox, Operation.Equip, Operation.Smelt), bag.rows.flatMap { it.actions }.map { it.operation })
        for (target in bag.rows.flatMap { it.actions } + Target(Operation.Battle, item = 1)) {
            val html = if (target.operation == Operation.Battle) pointsForm else inventoryExample
            assertFailsWith<ForumFailure> { prepare(target, html).consume(Draft(target), Extras()) }
            val form = prepare(target, html)
            val submission = form.consume(Draft(target), Extras(accepted = true))
            val fields = parseQueryString((submission.body as FormDataContent).bytes().decodeToString())
            assertEquals("example", fields["safeid"])
            if (target.operation == Operation.Battle) assertEquals(setOf("safeid"), fields.names())
            else assertEquals(target.item.toString(), fields["id"])
            assertFailsWith<ForumFailure> { form.consume(Draft(target), Extras(accepted = true)) }
            assertFailsWith<ForumFailure> { prepare(target, html.replace("url:\"", "url:\"https://example.org/")) }
        }
        assertFailsWith<ForumFailure> { prepare(Target(Operation.Battle, item = 99), pointsForm) }
        assertFailsWith<ForumFailure> { prepare(Target(Operation.OpenBox, item = 1), inventoryExample.replace("2 个", "0 个")) }
    }

    @Test fun rewardPriceAndColorControlsRejectInjectedOrChangedTerms() {
        val rewards = CommunityPages.parse(CommunityRoute(Section.Growth), growthExample, 71)
        assertEquals(listOf(Operation.Claim, Operation.NameColor), rewards.rows.flatMap { it.actions }.map { it.operation })
        assertEquals(0x1188cc, rewards.rows.last().color)
        for (op in rewards.rows.flatMap { it.actions }) {
            assertFailsWith<ForumFailure> { prepare(op, growthExample).consume(Draft(op), Extras()) }
            assertNull(prepare(op, growthExample).consume(Draft(op), Extras(accepted = true)).body)
            assertFailsWith<ForumFailure> { prepare(op, growthExample.replace("safeid=example", "safeid=example&other=1")) }
        }
        val buy = Target(Operation.BuyItem, item = 9)
        val aura = Target(Operation.Aura, item = 11)
        assertEquals(Cost("普通盒子", "2"), prepare(buy, shopExample).defaults.cost)
        assertEquals(Cost("贡献", "0.1"), prepare(aura, auraExample).defaults.cost)
        assertFailsWith<ForumFailure> { prepare(buy, shopExample).replaceWith(prepare(buy, shopExample.replace("2个", "3个"))) }
        assertFailsWith<ForumFailure> { prepare(aura, auraExample.replace("do=buy", "do=sell")) }
        assertFailsWith<ForumFailure> { prepare(buy, shopExample.replace("2个普通盒子", "未知费用")) }
    }

    @Test fun shopAuraRankAndHelpShowOnlyTheirOwnControls() {
        fun parse(section: Section, html: String) = CommunityPages.parse(CommunityRoute(section), html, 71)
        val shop = parse(Section.Shop, shopExample)
        assertEquals(listOf(Target(Operation.BuyItem, item = 9)), shop.rows.flatMap { it.actions })
        assertEquals("星光盒子", shop.rows.single().title)
        assertEquals("2个普通盒子", shop.rows.single().priceLabel)
        assertEquals("获得一份随机礼物", shop.rows.single().subtitle)
        val auras = parse(Section.Auras, auraExample)
        assertEquals(listOf(Target(Operation.Aura, item = 11)), auras.rows.flatMap { it.actions })
        assertTrue(parse(Section.GameRank, shopExample).rows.all { it.actions.isEmpty() })
        val help = gameMenu + "<table class=kf_fw_ig1><tr><td>帮助<br>战斗说明</td></tr></table>"
        assertEquals(listOf("帮助", "战斗说明"), parse(Section.GameHelp, help).rows.map { it.title })
        assertEquals("${ROOT}kf_fw_ig_readme.php?safeid=example", gameHelpLink(verifiedDocument(gameMenu, 71)))
        assertFailsWith<ForumFailure> { gameHelpLink(verifiedDocument(gameMenu.replace("?safeid", "?do=buy&safeid"), 71)) }
    }
}
