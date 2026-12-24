package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Url

private val searchCharge = Regex("扣除|扣取|消耗|付费|收费|花费|支付|每次.{0,10}(?:积分|KFB|贡献)|[0-9]\\s*(?:积分|KFB|贡献)", RegexOption.IGNORE_CASE)
private val retryDelay = Regex("([0-9]{1,5})\\s*秒")

internal fun Element.requireFreeSearch() {
    val text = text() + " " + attr("title") + " " + attr("onsubmit") + " " + attr("onclick") +
        select("[title],[onclick],input[type=submit]").joinToString { it.attr("title") + it.attr("onclick") + it.attr("value") }
    if (hasAttr("data-cost") || hasAttr("data-price") || searchCharge.containsMatchIn(text.replace("不收费", "").replace("免费", "")) ||
        selectFirst("[data-price],[data-cost],input[name=price],input[name=cost],input[name=fee]") != null) throw ForumFailure(Problem.SearchFee)
}

private fun Url.resultKey(): List<String>? {
    if (only("searchid", "page")) return parameters["searchid"]?.takeIf { it.matches(locatorPattern) }?.let { listOf(it) }
    if (!only("step", "sid", "seekfid", "keyword", "page") || parameters["step"] != "2" || number("sid") == null) return null
    val area = parameters["seekfid"]?.takeIf { it == "all" || number("seekfid") != null } ?: return null
    val keyword = parameters["keyword"]?.takeIf { it.length <= 256 && it.none(Char::isISOControl) } ?: return null
    return listOf(parameters["sid"]!!, area, keyword)
}

/** No synthesized page requests. Only keep a server-issued same-origin result handle in the session. */
internal fun String.resultAddress(page: Int, previous: String? = null): String? {
    val link = route("search.php") ?: return null
    val key = link.resultKey() ?: return null
    if (page <= 0 || previous != null && previous.route("search.php")?.resultKey() != key) return null
    if ("page" in link.parameters) {
        if (link.number("page") != page.toLong()) return null
    } else if (page != 1) return null
    return link.toString()
}

internal fun searchResults(doc: Document, page: Int, previous: String?, issue: (Int, String) -> SearchCursor): CommunityPage? {
    val notices = doc.select(".k_msgbox .k_msgbox_txt").filter { it.closest(".k_flr,.rightboxa,.k_msg_read_body") == null }
    // Fee warnings can also mention the keyword, a cooldown or an empty result.
    notices.forEach { it.requireFreeSearch() }
    if (notices.size > 1) throw ForumFailure(Problem.Changed)
    val message = notices.singleOrNull()?.text()?.trim()?.trimEnd('。', '！', '!', '.')
    if (message != null) {
        when {
            message in setOf("没有符合条件的主题", "未找到相关主题") || "没有匹配的内容" in message -> return CommunityPage()
            "过期" in message || "失效" in message -> throw ForumFailure(Problem.SearchExpired)
            "频繁" in message || "秒" in message && ("间隔" in message || "等待" in message || "稍后" in message || "秒后" in message) ->
                throw ForumFailure(Problem.Busy, retryDelay.find(message)?.groupValues?.get(1)?.toIntOrNull())
            "关键字" in message || "关键词" in message -> throw ForumFailure(Problem.SearchInvalid)
            else -> ForumParser.fail(doc)
        }
    }
    fun visible(element: Element) = element.closest(".k_flr,.rightboxa,.k_msg_read_body,blockquote,.signature") == null &&
        !element.invisible() && element.parents().none { it.invisible() }
    val tables = doc.select("table.thread1,.k_thlist").filter(::visible)
    if (tables.isEmpty()) return null
    val rows = tables.flatMap { table ->
        if (table.hasClass("thread1")) table.select("tr").mapNotNull { row ->
            if (row.closest("table") !== table) return@mapNotNull null
            row.selectFirst("td")?.select("a[href]")?.singleOrNull { it.attr("href").route("read.php") != null }
        } else table.select("a.k_tt[href]")
    }.mapNotNull { link ->
        if (!visible(link)) return@mapNotNull null
        val url = link.attr("href").route("read.php") ?: return@mapNotNull null
        if (!url.only("tid", "sf", "fid", "spid", "keyword")) return@mapNotNull null
        val ref = url.topicRef() ?: return@mapNotNull null
        val name = link.text().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val row = link.closest("tr")
        // Only the three-column search table puts the forum in cell two. The compact list
        // can put the author there, with no forum or category at all.
        val cells = row?.takeIf { it.closest("table")?.hasClass("thread1") == true }?.select("td")
        val authorCell = cells?.getOrNull(2) ?: row?.selectFirst("td.bl")
        val author = row?.selectFirst("a.bl[href]") ?: authorCell?.selectFirst("a[href]")
        Entry(name, topic = Topic(ref, name, category = row?.selectFirst(".k_tt_box font")?.text() ?: cells?.getOrNull(1)?.text(),
            author = author?.text() ?: authorCell?.text(), member = author?.attr("href")?.memberRef()),
            reply = url.number("spid")?.let { PostId.Reply(it) })
    }.distinctBy { it.topic?.ref?.id to it.reply }
    if (rows.isEmpty() && tables.none { it.text().trim() in listOf("没有符合条件的主题", "未找到相关主题") }) return null
    val bars = doc.select(".pages").filter { visible(it) && it.closest(".k_tt_box") == null }
    bars.forEach { it.requireFreeSearch() }
    val next = bars.flatMap { it.select("a[href]") }.filter(::visible)
        .mapNotNull { it.attr("href").resultAddress(page + 1, previous) }.distinct().singleOrNull()
    return CommunityPage(rows = rows, searchNext = next?.let { issue(page + 1, it) })
}
