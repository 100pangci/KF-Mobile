package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.nodes.Document

/** No synthesized page requests. Only keep a server-issued same-origin result handle in the session. */
internal fun String.resultAddress(page: Int, previous: String? = null): String? {
    val link = route("search.php") ?: return null
    if (!link.only("searchid", "page") || page <= 0) return null
    val id = link.parameters["searchid"]?.takeIf { it.matches(locatorPattern) } ?: return null
    if (previous != null && previous.route("search.php")?.parameters?.get("searchid") != id) return null
    if ("page" in link.parameters) {
        if (link.number("page") != page.toLong()) return null
    } else if (page != 1) return null
    return link.toString()
}

internal fun searchResults(doc: Document, page: Int, previous: String?, issue: (Int, String) -> SearchCursor): Receipt? {
    val tables = doc.select(".k_thlist").filter { it.closest(".k_flr,.rightboxa,.k_msg_read_body") == null }
    if (tables.isEmpty()) return null
    val rows = tables.flatMap { it.select("a.k_tt[href]") }.mapNotNull { link ->
        val url = link.attr("href").route("read.php") ?: return@mapNotNull null
        if (!url.only("tid", "sf", "fid", "spid")) return@mapNotNull null
        val ref = url.topicRef() ?: return@mapNotNull null
        val name = link.text().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val row = link.closest("tr")
        val author = row?.selectFirst("a.bl[href]")
        Entry(name, topic = Topic(ref, name, category = row?.selectFirst(".k_tt_box font")?.text(),
            author = author?.text() ?: row?.selectFirst("td.bl")?.text(), member = author?.attr("href")?.memberRef()),
            reply = url.number("spid")?.let { PostId.Reply(it) })
    }.distinctBy { it.topic?.ref?.id to it.reply }
    if (rows.isEmpty() && tables.none { it.text().trim() in listOf("没有符合条件的主题", "未找到相关主题") }) return Receipt.Unknown
    val next = doc.select(".pages a[href]").filter { it.closest(".k_flr,.rightboxa,.k_msg_read_body,.k_tt_box") == null }
        .mapNotNull { it.attr("href").resultAddress(page + 1, previous) }.distinct().singleOrNull()
    return Receipt.Results(CommunityPage(rows = rows, searchNext = next?.let { issue(page + 1, it) }))
}
