package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.nodes.Document

internal fun bankPage(doc: Document): CommunityPage {
    val bank = doc.select(".k_bank").singleOrNull() ?: ForumParser.fail(doc)
    val rules = bank.selectFirst(".k_bank_tip")?.text() ?: ForumParser.fail(doc)
    val contribution = bank.selectFirst(".k_bank_mine b")?.text() ?: ForumParser.fail(doc)
    val terms = bank.selectFirst(".k_bank_note")?.text() ?: ForumParser.fail(doc)
    val rows = bank.select(".k_bank_stats li").map { item ->
        val label = item.selectFirst("span")?.text() ?: ForumParser.fail(doc)
        Entry(label, item.selectFirst("b")?.text() ?: ForumParser.fail(doc))
    }
    if (rows.isEmpty()) ForumParser.fail(doc)
    return CommunityPage("可用贡献 · $contribution", "$rules\n$terms", rows)
}

internal fun Document.bankBalances(): Map<String, String> {
    val page = bankPage(this)
    fun amount(raw: String): String {
        val value = raw.removeSuffix("KFB").trim()
        if (!value.matches(Regex("(?:[0-9]+|[0-9]{1,3}(?:,[0-9]{3})+)(?:\\.[0-9]+)?"))) ForumParser.fail(this, Problem.FormChanged)
        return value.replace(",", "")
    }
    fun balance(label: String) = amount(page.rows.singleOrNull { it.title == label }?.subtitle ?: ForumParser.fail(this))
    return mapOf("贡献" to amount(page.title.substringAfter(" · ")), "KFB" to balance("当前所持"),
        "1" to balance("活期存款"), "2" to balance("定期存款"))
}

internal fun ledgerPage(doc: Document, route: CommunityRoute): CommunityPage {
    val root = doc.select(".k_bank").singleOrNull() ?: ForumParser.fail(doc)
    val table = root.selectFirst(".k_bank_table") ?: ForumParser.fail(doc)
    if (table.select("thead th").map { it.text() } != listOf("ID", "类型", "描述", "操作日期", "IP")) ForumParser.fail(doc)
    val rows = table.select("tbody tr").mapNotNull { row ->
        val fields = row.select("td")
        if (fields.size == 1 && fields[0].hasAttr("colspan")) return@mapNotNull null
        if (fields.size != 5) ForumParser.fail(doc)
        Entry(fields[1].text() + " · " + fields[3].text(), fields[2].text())
    }
    val pages = root.select(".k_bank_pager a[href]").mapNotNull { link ->
        val u = link.attr("href").route("hack.php") ?: return@mapNotNull null
        if (!u.only("H_name", "action", "type", "to", "page") || u.parameters["H_name"] != "bank" ||
            u.parameters["action"] != "log" || !u.parameters["type"].isNullOrEmpty() ||
            u.parameters["to"].orEmpty() != route.selector) return@mapNotNull null
        u.number("page")?.takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
    fun neighbor(n: Int) = route.copy(page = n).takeIf { n in pages }
    return CommunityPage(rows = rows, previous = neighbor(route.page - 1), next = neighbor(route.page + 1),
        tabs = listOf("我的操作" to CommunityRoute(Section.Ledger), "对我的操作" to CommunityRoute(Section.Ledger, selector = "1")))
}
