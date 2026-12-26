package app.kf.site

import app.kf.domain.*
import app.kf.domain.Operation.*
import app.kf.domain.Section.*
import app.kf.domain.Target
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Url

internal val gamePaths = mapOf(Game to "kf_fw_ig_index.php", Inventory to "kf_fw_ig_mybp.php",
    Auras to "kf_fw_ig_halo.php", GameRank to "kf_fw_ig_pklist.php", Shop to "kf_fw_ig_shop.php")
private val safe = Regex("[A-Za-z0-9_-]{1,128}")
private val colorStyle = Regex("""color:#([0-9a-fA-F]{6});font-size:18px;""")
private val swatch = Regex("""background-color\s*:\s*#([0-9a-fA-F]{6})""", RegexOption.IGNORE_CASE)

private fun Element.rewardColor(): String? {
    val ink = colorStyle.matchEntire(attr("style"))?.groupValues?.get(1) ?: return null
    val cell = parent()?.takeIf { it.tagName() == "td" && !it.invisible() } ?: return null
    val style = cell.attr("style").trim()
    // The current site prints all twenty link labels in white on colored cells.
    if (style.isEmpty()) return ink.takeUnless { it.equals("ffffff", true) }
    val declarations = style.split(';').map(String::trim).filter(String::isNotEmpty)
    val background = declarations.singleOrNull { it.startsWith("background", true) } ?: return null
    return swatch.matchEntire(background)?.groupValues?.get(1)
}
private val pointNames = mapOf("s1" to "力量", "s2" to "体质", "d1" to "敏捷", "d2" to "灵活",
    "i1" to "智力", "i2" to "意志", "p" to "耐力", "l" to "幸运")
private val pointChanges = Regex("""当前修改配点可用\[([0-9]+)]次""")
private val call = Regex("""(jgjg|gmwp|dkhz|cdzb|rlzb_qr)\('([1-9][0-9]*)'\)""")
private val auraPrice = Regex("""花费\[([0-9]+(?:\.[0-9]+)?)(KFB|贡献)]随机一次战力光环""")
private val boxAmount = Regex("""([^\s]+)\s*盒子\s*\[\s*([0-9]+)\s*个\s*]""")
private fun malformed(): Nothing = throw ForumFailure(Problem.FormChanged)

private fun Element.ticket(path: String): Url? = attr("href").route(path)?.takeIf {
    it.parameters["safeid"]?.matches(safe) == true && !hasAttr("onclick") && closest(".rightboxa,.k_flr,.k_msg_read_body,[hidden]") == null
}

// Only a synthetic fixture supplies this explicit field so far. Neither HTTP Date, a new
// ticket nor an enabled link alone binds a different daily entitlement.
private fun Element.rewardPeriod(owner: Long): RewardPeriod? {
    val label = closest("td")?.select(".gro_divlv")?.singleOrNull() ?: return null
    if (label.invisible() || label.parents().any { it.invisible() } || label.children().isNotEmpty() || label.parent() !== parent()) return null
    val day = Regex("""每日奖励（领取周期：([0-9]{4}-[0-9]{2}-[0-9]{2})）""").matchEntire(label.text())?.groupValues?.get(1) ?: return null
    val (year, month, date) = day.split('-').map(String::toInt)
    if (year < 2000 || month !in 1..12) return null
    val leap = year % 4 == 0 && (year % 100 != 0 || year % 400 == 0)
    val days = when (month) { 2 -> if (leap) 29 else 28; 4,6,9,11 -> 30; else -> 31 }
    return RewardPeriod(owner, day).takeIf { date in 1..days }
}

// R4-035. The site replaces the action with an inert, explicit state in the same reward cell.
// The five daily rules also mention hours and other rewards. None identifies a calendar day.
private const val claimedNotice = "今天的每日奖励已经领过了，请明天继续。"
private val dailyRules = listOf("登录奖励", "贡献奖励", "优秀帖奖励", "贵宾奖励", "管理奖励")
private val dailyAmount = Regex("""你可以领取\s*[0-9]+(?:\.[0-9]+)?\s*KFB\s*\+\s*[0-9]+\s*经验\s*\+\s*[0-9]+(?:\.[0-9]+)?\s*贡献\s*请点击这里""")

private fun Element.inDailyCell(): Boolean {
    val cell = closest("td") ?: return false
    val rows = cell.select(".gro_divlv,.gro_divhui")
    if (rows.size != dailyRules.size || cell.select("a").singleOrNull() !== this ||
        closest(".k_flr,.k_msg_read_body,.rightboxa,blockquote,aside,form,template,.signature") != null ||
        parents().any { it.invisible() || it.hasAttr("onclick") } || invisible() || hasAttr("onclick")) return false
    return dailyRules.indices.all { index ->
        val row = rows[index]
        row.tagName() == "div" && row.parent() === cell && !row.invisible() &&
            row.text().startsWith(dailyRules[index]) && "每日领取" in row.text()
    }
}

private fun Document.claimedToday(): Boolean {
    if (selectFirst(".error,.k_error,.k_msgbox,[role=alert]") != null ||
        select("meta[http-equiv]").any { it.attr("http-equiv").equals("refresh", true) }) return false
    val links = select("a")
    val status = links.singleOrNull { it.text() == claimedNotice } ?: return false
    val slot = status.parent() ?: return false
    val cell = slot.parent() ?: return false
    if (status.attr("href") != "javascript:;" || status.children().isNotEmpty() ||
        slot.tagName() != "div" || slot.ownText().isNotBlank() || slot.children().singleOrNull() !== status ||
        cell.tagName() != "td" || cell.children().size != dailyRules.size + 1 || cell.children()[dailyRules.size] !== slot ||
        cell.closest(".dcol table") == null || !status.inDailyCell()) return false
    return links.none { link -> link.text().startsWith("你可以领取") ||
        link.attr("href").route("kf_growup.php")?.parameters?.getAll("ok")?.contains("3") == true }
}

private fun Document.rewardLinks() = select(".dcol table a[href]").mapNotNull { link ->
    if (link.invisible() || link.parents().any { it.invisible() } || link.hasAttr("disabled") || link.attr("aria-disabled") == "true") return@mapNotNull null
    val url = link.ticket("kf_growup.php") ?: return@mapNotNull null
    val target = when (url.parameters["ok"]) {
        "3" -> Target(Claim, rewardPeriod = ForumParser.owner(this)?.let { link.rewardPeriod(it) }).takeIf {
            url.only("ok", "safeid") && link.text().startsWith("你可以领取") && "KFB" in link.text() &&
                link.select("*").none { child -> child.invisible() } &&
                claimedNotice !in text() && link.closest("td")?.text()?.let { text ->
                    !Regex("已领取|已领过|已经领过|不可领取|尚未|不能领取|领取失败|明天再|冷却|已过期").containsMatchIn(text)
                } == true &&
                link.closest(".k_flr,blockquote,aside,.k_msg_read_body") == null && selectFirst(".error,.k_error,.k_msgbox,[role=alert]") == null
        }
        "2" -> Target(NameColor, item = url.number("color")).takeIf {
            url.only("ok", "safeid", "color") && it.item in 1L..20L && link.text() == "选择该颜色" && link.rewardColor() != null
        }
        else -> null
    } ?: return@mapNotNull null
    Triple(target, link, url)
}

internal fun growthPage(doc: Document): CommunityPage {
    val root = doc.select(".dcol").singleOrNull { it.selectFirst(".gro_divlv,.gro_divhui") != null } ?: ForumParser.fail(doc)
    val stats = root.children().firstOrNull { it.tagName() == "div" }?.children() ?: ForumParser.fail(doc)
    val rows = root.select(".gro_divlv,.gro_divhui").map { Entry(it.text()) }.toMutableList()
    val rewards = doc.rewardLinks()
    val claimed = doc.claimedToday()
    if (claimed) rows.add(0, Entry("今日奖励已领取"))
    for ((target, link) in rewards) {
        if (target.operation == Claim && rewards.count { it.first.operation == Claim } != 1) continue
        if (target.operation == Claim) rows.add(0, Entry(link.text().removeSuffix("请点击这里").trimEnd(), actions = listOf(target)))
        else {
            val color = link.rewardColor() ?: continue
            rows.add(Entry("颜色 ${target.item} · #$color", actions = listOf(target), color = color.toInt(16)))
        }
    }
    val restrictions = root.select("table").lastOrNull()?.selectFirst("tr")?.text()?.takeIf { "颜色" in it }
    return CommunityPage(stats.firstOrNull()?.text().orEmpty(), listOfNotNull(stats.getOrNull(1)?.text(), restrictions).joinToString("\n"), rows,
        claimedToday = claimed)
}

internal fun gameHelpLink(doc: Document): String = doc.select(".kf_fw_ig_title2 a[href]").singleOrNull { it.text() == "帮助说明" }
    ?.ticket("kf_fw_ig_readme.php")?.takeIf { it.only("safeid") }?.toString() ?: malformed()

private fun gameTabs(doc: Document) = doc.select(".kf_fw_ig_title2 a[href]").mapNotNull { a ->
    val section = gamePaths.entries.singleOrNull { a.attr("href").route(it.value)?.only() == true }?.key
        ?: GameHelp.takeIf { a.text() == "帮助说明" && a.ticket("kf_fw_ig_readme.php")?.only("safeid") == true } ?: return@mapNotNull null
    a.text() to CommunityRoute(section)
}.distinctBy { it.second }

internal fun gameHelp(doc: Document): CommunityPage {
    val table = doc.select("table.kf_fw_ig1").singleOrNull() ?: ForumParser.fail(doc)
    val body = table.select("td").singleOrNull() ?: ForumParser.fail(doc)
    val rows = bodyBlocks(body).plainText().lines().filter(String::isNotBlank).map { Entry(it) }
    if (rows.isEmpty()) ForumParser.fail(doc)
    return CommunityPage(rows = rows, tabs = gameTabs(doc))
}

private fun Element.cells() = children().filter { it.tagName() == "td" || it.tagName() == "th" }
private fun Element.info() = cells().map { it.text() }.filter(String::isNotBlank).joinToString(" · ")
private fun Element.command(): Target? {
    if (closest(".rightboxa,.k_flr,[hidden]") != null || hasAttr("disabled")) return null
    val match = call.matchEntire(attr("onclick")) ?: return null
    val id = match.groupValues[2].toLongOrNull() ?: return null
    val op = when (match.groupValues[1] to text()) {
        "jgjg" to "战斗（前进一层楼）" -> if (id == 1L) Battle else return null
        "dkhz" to "打开1个" -> if (id in 1L..4L) OpenBox else return null
        "gmwp" to "购买" -> BuyItem
        "cdzb" to "装备" -> Equip
        "rlzb_qr" to "熔炼" -> Smelt
        else -> return null
    }
    return Target(op, item = id)
}

private fun Document.boxes() = select("table.kf_fw_ig1").firstOrNull()?.select("tr")?.getOrNull(1)?.cells().orEmpty()
internal fun boxCount(doc: Document, index: Int): Long {
    val name = doc.boxes().getOrNull(index - 1)?.text() ?: malformed()
    val match = boxAmount.matchEntire(name) ?: malformed()
    if (index == 1 && match.groupValues[1] != "普通") malformed()
    return match.groupValues[2].toLongOrNull() ?: malformed()
}

private fun Document.auraOptions() = select("table.kf_fw_ig1").firstOrNull()?.select("a[href]").orEmpty().mapNotNull { a ->
    val link = a.ticket("kf_fw_ig_halo.php") ?: return@mapNotNull null
    val item = link.number("id") ?: return@mapNotNull null
    if (item !in setOf(1L, 2L, 11L, 12L) || !link.only("do", "id", "safeid") || link.parameters["do"] != "buy" ||
        !auraPrice.matches(a.text())) return@mapNotNull null
    Triple(Target(Aura, item = item), a, link)
}

internal fun gamePage(doc: Document, section: Section): CommunityPage {
    val tabs = gameTabs(doc)
    if (tabs.none { it.second.section == section }) ForumParser.fail(doc)
    val tables = doc.select("table.kf_fw_ig1,table.kf_fw_ig4,table.kf_fw_ig3")
    val auras = if (section == Auras) doc.auraOptions() else emptyList()
    val boxes = if (section == Inventory) doc.boxes() else emptyList()
    val openable = if (boxes.isEmpty()) emptySet() else doc.select("table.kf_fw_ig1 a[onclick]").mapNotNull { a ->
        a.command()?.takeIf { it.operation == OpenBox }?.item?.toInt()?.minus(1)
    }.toSet()
    val rows = buildList {
        for (table in tables) {
            if (table.hasClass("kf_fw_ig3") && section != Game) continue
            for (row in table.select("tr")) {
                val cells = row.cells()
                if (cells.isEmpty()) continue
                val actions = row.select("a[onclick]").mapNotNull { it.command() }.filter { it.operation.activity == section }
                if (section == Shop && cells.map { it.text() } == listOf("物品", "标价", "购买", "说明")) continue
                if (section == Shop && cells.size == 4 && actions.singleOrNull()?.operation == BuyItem &&
                    cells[2].selectFirst("a[onclick]")?.command() == actions.single() && cells[0].text().isNotBlank()) {
                    add(Entry(cells[0].text(), cells[3].text(), actions = actions, priceLabel = cells[1].text().ifBlank { null }))
                } else if (boxes.isNotEmpty() && boxes.first().parent() === row && openable.isNotEmpty()) {
                    boxes.forEachIndexed { index, box -> if (index !in openable && box.text().isNotBlank()) add(Entry(box.text())) }
                } else if (actions.isNotEmpty() && actions.all { it.operation == OpenBox }) {
                    for (action in actions) {
                        val box = doc.boxes().getOrNull(requireNotNull(action.item).toInt() - 1) ?: continue
                        val available = boxAmount.matchEntire(box.text())?.groupValues?.get(2)?.toLongOrNull()?.let { it > 0 } == true
                        add(Entry(box.text(), actions = if (available) listOf(action) else emptyList()))
                    }
                } else if (section == Game && row.selectFirst("input[name=prosubmit]") != null) {
                    add(Entry(row.text(), actions = listOf(Target(Allocate))))
                } else if (section == Auras && auras.any { it.second.closest("tr") === row }) {
                    auras.filter { it.second.closest("tr") === row }.forEach { (op, link) -> add(Entry(link.text(), actions = listOf(op))) }
                } else if (section == Game && row.selectFirst("input[type=text]") != null) {
                    val values = row.select("input[type=text]").filter { it.hasAttr("readonly") || it.attr("name") in pointNames }
                    add(Entry(row.text(), values.joinToString(" · ") { it.attr("value") }))
                } else {
                    val info = if (actions.isEmpty()) row.info() else cells.filter { it.selectFirst("a[onclick]") == null }
                        .joinToString(" · ") { it.text() }.ifBlank { if (section == Game) "单次战斗 · 前进一步" else row.info() }
                    if (info.isNotEmpty()) add(Entry(info, actions = actions))
                }
            }
        }
    }
    if (rows.isEmpty()) ForumParser.fail(doc)
    val current = if (section == Game && doc.selectFirst(".error,.k_error,.k_msgbox,[role=alert]") == null) {
        try { allocation(doc, Target(Allocate), "", reading = true).points() }
        catch (_: ForumFailure) { null }
    } else null
    return CommunityPage(rows = rows, tabs = tabs, allocation = current)
}

private fun allocation(doc: Document, target: Target, source: String, reading: Boolean = false): Prepared {
    val form = doc.select("form[action]").singleOrNull { it.attr("action").route("kf_fw_ig_enter.php")?.only() == true &&
        it.attr("method").equals("post", true) && it.closest(".k_flr,.rightboxa,blockquote,aside,.k_msg_read_body") == null } ?: malformed()
    val inputs = form.select("input[name]")
    if (inputs.size != pointNames.size + 2 || inputs.any { it.hasAttr("disabled") || it.parents().any { p -> p.invisible() } } ||
        form.select("input[type=hidden][name=lx]").singleOrNull()?.attr("value") != "1" ||
        form.select("input[type=submit][name=prosubmit]").singleOrNull()?.attr("value") != "修改点数分配") malformed()
    val notice = form.selectFirst("input[name=prosubmit]")?.closest("tr")?.text() ?: malformed()
    val remaining = pointChanges.find(notice)?.groupValues?.get(1)?.toIntOrNull() ?: malformed()
    if (!reading && remaining == 0) throw ForumFailure(Problem.Denied)
    val fixed = mutableMapOf<String, String>()
    val editable = pointNames.filterKeys { it != "l" && it != "p" }
    val points = pointNames.mapValues { (key, label) ->
        val input = inputs.singleOrNull { it.attr("name") == key && it.attr("type") == "text" } ?: malformed()
        if (input.invisible() || input.closest("tr")?.text()?.startsWith(label) != true || input.hasAttr("readonly") != (key !in editable)) malformed()
        val value = input.attr("value").takeIf { it.matches(Regex("[0-9]{1,3}")) } ?: malformed()
        if (key !in editable) fixed[key] = value
        value
    }
    val unchanged = fixed.entries.joinToString(" · ") { (k, v) -> "${pointNames[k]} $v" }
    return Prepared(EditorDefaults(Draft(target), extras = Extras(points = points.filterKeys { it in editable }),
        notice = "$notice\n站点只读属性 · $unchanged", pointLabels = editable), source, ROOT + "kf_fw_ig_enter.php",
        mapOf("lx" to "1", "prosubmit" to "修改点数分配") + fixed)
}

/** Match the site's known form or button and its own literal request template. Never evaluate JavaScript. */
internal fun prepareActivity(doc: Document, target: Target, source: String): Prepared {
    val op = target.operation
    if (op.activity == Growth) {
        val (_, link, address) = doc.rewardLinks().singleOrNull { if (op == Claim) it.first.operation == Claim else it.first == target }
            ?.takeIf { it.first == target } ?: malformed()
        val notice = if (op == Claim) link.text() else {
            val color = link.rewardColor() ?: malformed()
            "等级颜色 ${target.item} · #$color\n" + (link.closest("table")?.selectFirst("tr")?.text() ?: malformed())
        }
        val daily = target == Target(Claim) && dailyAmount.matches(notice) && link.inDailyCell()
        return Prepared(EditorDefaults(Draft(target), notice = notice), source, address.toString(), emptyMap(), getAction = true,
            dailyReward = daily)
    }
    if (gameTabs(doc).none { it.second.section == op.activity }) malformed()
    if (op == Allocate) return allocation(doc, target, source)
    if (op == Aura) {
        val (_, link, address) = doc.auraOptions().singleOrNull { it.first == target } ?: malformed()
        val (_, amount, unit) = auraPrice.matchEntire(link.text())!!.groupValues
        if (!amount.isPositiveAmount()) malformed()
        val notice = link.text() + "\n" + (link.closest("table")?.selectFirst("tr")?.text() ?: malformed())
        return Prepared(EditorDefaults(Draft(target), notice = notice, cost = Cost(unit, amount)), source, address.toString(), emptyMap(), getAction = true)
    }
    val button = doc.select("table.kf_fw_ig1 a[onclick],table.kf_fw_ig4 a[onclick]").singleOrNull { it.command() == target } ?: malformed()
    val method = button.attr("onclick").substringBefore('(')
    val row = button.closest("tr") ?: malformed()
    val id = target.item ?: malformed()
    val path = when (op) {
        Battle -> "kf_fw_ig_intel.php"
        BuyItem -> "kf_fw_ig_shop.php"
        else -> "kf_fw_ig_mybpdt.php"
    }
    val code = doc.select("script:not([src])").filter { it.closest(".k_flr,.rightboxa") == null }
        .map { it.data().substringAfter("function $method(", "").substringBefore("function ") }.singleOrNull { it.isNotEmpty() } ?: malformed()
    if (!Regex("""type\s*:\s*"POST"""").containsMatchIn(code) || !Regex("""url\s*:\s*"${Regex.escape(path)}"""").containsMatchIn(code)) malformed()
    val fields = mutableMapOf<String, String>()
    val prefix = when (op) {
        Battle -> ""
        BuyItem -> { fields["buy"] = id.toString(); "buy=\"+wpid+\"&" }
        else -> {
            val job = when (op) { OpenBox -> "3"; Equip -> "4"; Smelt -> "5"; else -> malformed() }
            fields["do"] = job
            fields["id"] = id.toString()
            "do=$job&id=\"+${if (op == OpenBox) "hzlv" else "zbid"}+\"&"
        }
    }
    fields["safeid"] = Regex("""data\s*:\s*"${Regex.escape(prefix)}safeid=([A-Za-z0-9_-]{1,128})"\s*[,}]""")
        .findAll(code).singleOrNull()?.groupValues?.get(1) ?: malformed()
    var cost: Cost? = null
    val notice = when (op) {
        Battle -> button.text() + "\n仅前进一步，可能消耗机会或产生奖励。"
        OpenBox -> {
            if (boxCount(doc, id.toInt()) < 1) throw ForumFailure(Problem.Denied)
            doc.boxes()[id.toInt() - 1].text() + " · 打开 1 个"
        }
        BuyItem -> {
            val cells = row.cells()
            if (cells.size != 4 || cells[2] !== button.closest("td")) malformed()
            val price = Regex("([1-9][0-9]{0,8})(点贡献|个普通盒子)").matchEntire(cells[1].text()) ?: malformed()
            cost = Cost(price.groupValues[2].drop(1), price.groupValues[1])
            row.info()
        }
        else -> row.info() + if (op == Smelt) "\n熔炼将消耗这件装备，可能无法恢复。" else "\n可能替换已装备的物品。"
    }
    return Prepared(EditorDefaults(Draft(target), notice = notice, cost = cost), source, ROOT + path, fields)
}
