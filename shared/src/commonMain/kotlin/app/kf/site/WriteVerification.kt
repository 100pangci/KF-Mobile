package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import com.fleeksoft.ksoup.nodes.Element

internal fun Element.matchesPurchase(target: Target): Boolean {
    if (closest(".k_flr_body,.rightboxa,.k_msg_read_body,[hidden]") != null || attr("id").postId() != target.post) return false
    val number = selectFirst(".k_flr_no")?.attr("data-no")?.toIntOrNull() ?: return false
    if (number != target.floor || (number == 0) != (target.post == PostId.Original)) return false
    val member = select("a.k_flr_name[href]").singleOrNull { it.closest(".k_flr_body") == null }?.attr("href")?.memberRef()
    return target.member == null || target.member.uid == member?.uid
}

internal fun unlocked(html: String, uid: Long, target: Target, price: Int?): Boolean {
    val doc = verifiedDocument(html, uid)
    val floor = doc.select(".k_flr").singleOrNull { it.attr("id").postId() == target.post } ?: return false
    val topic = target.topic ?: return false
    if (!floor.matchesPurchase(target)) return false
    val replyLinks = doc.select(".k_head_acts a[href]").filter { it.closest(".k_flr") == null }
        .mapNotNull { it.attr("href").route("post.php") }.filter { it.parameters["action"] == "reply" }
    if (replyLinks.any { it.number("tid") != topic.id } ||
        target.board != null && doc.topicControls(topic).replyBoard != target.board) return false
    val area = floor.select(".k_flr_body > fieldset").singleOrNull { it.selectFirst("legend")?.priceLabel() != null } ?: return false
    val observed = area.unlockedPrice() ?: return false
    return price == null || price == observed
}

internal fun purchasedPage(html: String, uid: Long, target: Target, price: Int?): ForumPage.Reading? {
    if (!unlocked(html, uid, target, price)) return null
    val key = PageKey.Read(target.topic ?: return null, target.page)
    val page = ForumParser.parse(key, html) as ForumPage.Reading
    val floor = page.posts.singleOrNull { it.id == target.post && it.number == target.floor } ?: return null
    return page.takeIf { floor.controls.price == null && floor.content.isNotEmpty() }
}

private val formatting = Regex("""\[/?(?:b|i|u|s|strike|font|color|backcolor|size|url|align|center|code|quote)(?:=[^]\r\n]*)?]""", RegexOption.IGNORE_CASE)
private val spaces = Regex("[\\s\\u00a0]+")
private val smile = Regex("""\[s:([1-9][0-9]{0,2})]""", RegexOption.IGNORE_CASE)
private fun String.normal() = replace(spaces, " ").trim()

/** Compare the full rendered text, including ordered emoticons. A substring or quoted text alone is insufficient. */
internal fun Post.matchesBody(draft: Draft, faces: Map<Int, String>): Boolean {
    if (draft.files != 0 || content.isEmpty()) return false
    val quoted = draft.target.operation == Operation.Quote
    if (quoted) {
        val quote = content.firstOrNull() as? Block.Quote ?: return false
        val link = quote.target ?: return false
        if (link.post == null || link.post != draft.target.post) return false
        if (link.page != null && link.page.topic.id != draft.target.topic?.id) return false
    }
    val raw = if (quoted) draft.body.substringAfterLast("[/quote]", "") else draft.body
    val parts = if (quoted) content.drop(1) else content
    if (parts.any { it !is Block.Text }) return false
    val actual = parts.filterIsInstance<Block.Text>().joinToString("\n") { it.value }.normal()
    if (actual.isBlank()) return false
    val expected = mutableListOf<String?>()
    val text = smile.replace(raw.replace(formatting, "")) {
        expected += faces[it.groupValues[1].toInt()]
        "\uFFFC"
    }.normal()
    return actual == text && expected == parts.filterIsInstance<Block.Text>().flatMap { it.emoticons }
}
