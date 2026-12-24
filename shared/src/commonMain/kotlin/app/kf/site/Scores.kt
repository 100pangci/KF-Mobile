package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Url

private const val path = "kf_fw_1wkfb.php"
private fun Element.detailLink(): Url? = select("a.k_pf_act_red[href]").singleOrNull {
    it.text() == "查看详细" && !it.hasAttr("onclick") && it.closest(".k_flr,.rightboxa") == null
}?.attr("href")?.route(path)?.takeIf {
    it.only("do", "id", "safeid") && it.parameters["do"] == "2" && it.number("id") != null &&
        it.parameters["safeid"]?.matches(Regex("[A-Za-z0-9_-]{1,128}")) == true
}

private fun Element.topic(): Topic? = select("a[href]").mapNotNull { a ->
    val url = a.attr("href").route("read.php")?.takeIf { it.only("tid", "sf") } ?: return@mapNotNull null
    Topic(url.topicRef() ?: return@mapNotNull null, a.text())
}.singleOrNull()

private fun Element.activeScoreTab(): Url? = select(".k_pf_tab_on").singleOrNull()?.attr("href")
    ?.route(path)?.takeIf { it.only("ping", "page") }

internal fun scoreRecords(doc: Document, root: Element, route: CommunityRoute, tabs: List<Pair<String, CommunityRoute>>): CommunityPage {
    val active = root.activeScoreTab()
    val current = active?.parameters?.get("ping")
    // The default tab omits ping entirely. An empty, repeated or unrelated query is not its next page.
    val expected = route.selector.takeIf { it.isNotEmpty() }
    if (expected != null && current != expected) ForumParser.fail(doc)
    val pages = root.select(".k_pf_pg a[href]").mapNotNull { a ->
        a.attr("href").route(path)?.takeIf {
            active != null && current == expected && it.only("ping", "page") && it.parameters["ping"] == expected
        }
            ?.number("page")?.takeIf { it <= Int.MAX_VALUE }?.toInt()
    }
    val rows = root.select("tr").filterNot { it.hasClass("k_pf_pg") }.mapNotNull { row ->
        val cells = row.select("td")
        if (cells.isEmpty()) return@mapNotNull null
        val topic = row.topic()
        val id = row.detailLink()?.number("id")
        val actions = if (expected == "4" && current == "4" && topic != null && id != null)
            listOf(Target(Operation.Dispute, topic = topic.ref, item = id, page = route.page)) else emptyList()
        val label = cells.filter { it.selectFirst("a.k_pf_act_red") == null }.joinToString(" · ") { it.text() }
        Entry(label, topic = topic, actions = actions)
    }
    fun neighbor(n: Int) = route.copy(page = n).takeIf { n in pages }
    return CommunityPage(rows = rows, tabs = tabs, previous = neighbor(route.page - 1), next = neighbor(route.page + 1))
}

internal fun scoreDetailAddress(doc: Document, target: Target): String {
    val active = doc.select(".k_pf").singleOrNull()?.activeScoreTab()
    if (active?.parameters?.get("ping") != "4" || target.item == null || target.topic == null) ForumParser.fail(doc)
    return doc.select(".k_pf .k_pf_tbl tr").filter { it.topic()?.ref == target.topic }
        .mapNotNull { it.detailLink() }.singleOrNull { it.number("id") == target.item }?.toString() ?: ForumParser.fail(doc)
}

internal fun prepareDispute(doc: Document, target: Target, source: String): Prepared {
    fun invalid(): Nothing = ForumParser.fail(doc, Problem.FormChanged)
    val form = doc.select(".k_pf form[action]").singleOrNull { it.attr("action").route(path)?.only() == true &&
        it.attr("method").equals("get", true) && !it.hasAttr("onsubmit") } ?: invalid()
    if (target.item == null || target.topic == null || form.topic()?.ref != target.topic) invalid()
    val inputs = form.select("input[name],textarea[name],select[name]")
    if (inputs.size != 6 || inputs.any { it.hasAttr("disabled") }) invalid()
    val fields = listOf("safeid", "do", "pfid", "submit").associateWith { name ->
        val input = inputs.singleOrNull { it.attr("name") == name } ?: invalid()
        if (input.attr("type") != (if (name == "submit") "submit" else "hidden")) invalid()
        input.attr("value")
    }
    val select = form.select("select[name=pohno]").singleOrNull() ?: invalid()
    if (fields["do"] != "3" || fields["submit"] != "确认提交" || fields["pfid"] != target.item.toString() ||
        fields.getValue("safeid").matches(Regex("[A-Za-z0-9_-]{1,128}" )).not() ||
        form.select("textarea[name=ptext]").singleOrNull()?.hasAttr("readonly") != false ||
        select.select("option").filterNot { it.hasAttr("disabled") }.map { it.attr("value") } != listOf("1", "2") ||
        "有异议" !in select.text() || "人工审核" !in form.text()) invalid()
    val rows = form.select(".k_pf_tbl tr").takeWhile { it.selectFirst("input,select,textarea") == null }
    val info = rows.joinToString("\n") { it.select("td").joinToString(" · ") { cell -> cell.text() } }
    if (info.isBlank()) invalid()
    return Prepared(EditorDefaults(Draft(target), notice = info + "\n\n" + form.select(".k_pf_hint").joinToString("\n") { it.text() }),
        source, ROOT + path, fields)
}
