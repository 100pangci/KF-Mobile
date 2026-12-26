package app.kf.site

import app.kf.data.Attempt
import app.kf.data.ResultState
import app.kf.data.evidenceId
import app.kf.domain.*

/** Never take a request URL from a saved action or a redirect. Only ordinary read.php pages qualify. */
internal fun Attempt.readKey(): PageKey.Read? {
    val topic = target.topic ?: return null
    if (topic.id <= 0 || !topic.locator.matches(locatorPattern)) return null
    val number = when (target.operation) {
        Operation.Buy -> if (target.floor == null || target.post == null) return null else target.page
        Operation.Quote, Operation.Reply -> replyCheck?.page?.takeIf { it.topic.id == topic.id }?.page ?: return null
        Operation.Edit -> target.page
        else -> return null
    }
    return PageKey.Read(topic, number.takeIf { it > 0 } ?: return null)
}

internal data class Resolution(val row: Attempt, val state: ResultState, val reason: String, val proof: String? = null)

internal fun matchReading(rows: List<Attempt>, page: ForumPage.Reading, uid: Long, html: String): List<Resolution> {
    val key = page.source ?: return emptyList()
    val candidates = rows.mapNotNull { row ->
        if (row.readKey()?.cacheKey != key.cacheKey) return@mapNotNull null
        val target = row.target
        if (target.operation == Operation.Buy) {
            if (purchasedPage(html, uid, target, row.price) == null) return@mapNotNull null
            return@mapNotNull Resolution(row, if (row.paid) ResultState.Completed else ResultState.Satisfied,
                if (row.paid) "已付款，正文已恢复" else "本楼当前可读，无法据此推断历史扣款")
        }
        val draft = row.creation?.takeIf { it.target == target } ?: return@mapNotNull null
        if (target.board == null || page.controls.replyBoard != target.board) return@mapNotNull null
        if (target.operation == Operation.Edit) {
            val post = target.post ?: return@mapNotNull null
            if (post == PostId.Original && page.title != draft.title) return@mapNotNull null
            if (listOf(page).uniquePost(draft, uid, post, null) == null || draft.files > 0) return@mapNotNull null
            return@mapNotNull Resolution(row, ResultState.Satisfied, "本人原楼当前正文符合编辑内容")
        }
        val check = row.replyCheck ?: return@mapNotNull null
        if (check.viewer != uid || check.requireNext || check.extensions.size != draft.files) return@mapNotNull null
        if (check.expected == null && (page.posts.count { it.id == check.last } != 1 || page.next != null ||
                page.links.any { it.page > key.page })) return@mapNotNull null
        val high = (check.last as? PostId.Reply)?.id ?: 0L
        val match = listOf(page).uniquePost(draft, uid, check.expected, high, extensions = check.extensions, issued = check.issued)
            ?: return@mapNotNull null
        val partial = match.partial(draft.files, row.packet)
        Resolution(row, if (partial == null) ResultState.Completed else ResultState.Partial,
            partial ?: "原楼边界之后找到唯一匹配的本人回复", match.link.evidenceId())
    }
    val counts = candidates.groupingBy { it.proof }.eachCount()
    return candidates.filter { it.proof == null || counts[it.proof] == 1 }
}
