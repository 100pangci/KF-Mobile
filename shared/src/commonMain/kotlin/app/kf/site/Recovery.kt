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

// The verified page is transient. Only the proof identifier goes in the account file.
internal data class Resolution(val row: Attempt, val state: ResultState, val reason: String, val proof: String? = null,
                              val reply: MatchedPost? = null)

internal fun MailCheck.newTrackingId(draft: Draft, after: CommunityPage): Long? {
    if (draft.saveCopy || draft.target.operation != Operation.Mail || draft.recipient.isBlank() || draft.body.isBlank() ||
        previous.any { it <= 0 } || previous.zipWithNext().any { it.first <= it.second }) return null
    val high = previous.maxOrNull() ?: 0L
    val entry = after.rows.singleOrNull { row ->
        row.target?.id != null && row.target.id > high && row.title == draft.title && row.correspondent == draft.recipient &&
            (draft.target.member == null || draft.target.member.uid == row.member?.uid)
    }?.target ?: return null
    if (entry.section != Section.Message || entry.selector != "readscout") return null
    if (!complete || !after.complete) {
        if (!after.trackingHead || previous.size < 2 || after.rows.size != previous.size || after.rows.first().target != entry ||
            after.rows.drop(1).map { it.target?.id } != previous.dropLast(1)) return null
    }
    return entry.id
}

internal fun matchTracking(rows: List<Attempt>, page: CommunityPage, uid: Long): List<Resolution> = rows.mapNotNull { row ->
    val check = row.mailCheck?.takeIf { it.viewer == uid && row.creation?.target == row.target } ?: return@mapNotNull null
    val id = check.newTrackingId(row.creation ?: return@mapNotNull null, page) ?: return@mapNotNull null
    Resolution(row, ResultState.Accepted, "新增跟踪记录，不能证明送达或已读", "tracking/$id")
}.groupBy { it.proof }.values.mapNotNull { it.singleOrNull() }

internal fun Attempt.faceMap(cache: Pair<String, Map<Int, String>>? = null): Map<Int, String> {
    val root = replyCheck?.smileRoot ?: faces?.root ?: return emptyMap()
    return faces?.validated(root) ?: cache?.takeIf { it.first == root }?.second.orEmpty()
}

internal fun matchReading(rows: List<Attempt>, page: ForumPage.Reading, uid: Long, html: String,
                          cache: Pair<String, Map<Int, String>>? = null): List<Resolution> {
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
            if (target.member?.uid != uid) return@mapNotNull null
            val post = target.post ?: return@mapNotNull null
            if (post == PostId.Original && page.title != draft.title) return@mapNotNull null
            if (listOf(page).uniquePost(draft, uid, post, null, row.faceMap(cache)) == null || draft.files > 0 || draft.originals.isNotEmpty()) return@mapNotNull null
            return@mapNotNull Resolution(row, ResultState.Satisfied, "本人原楼当前正文符合编辑内容")
        }
        matchReply(row, listOf(page), uid, cache)
    }
    val counts = candidates.groupingBy { it.proof }.eachCount()
    return candidates.filter { it.proof == null || counts[it.proof] == 1 }
}

internal fun matchReply(row: Attempt, pages: List<ForumPage.Reading>, uid: Long,
                        cache: Pair<String, Map<Int, String>>? = null): Resolution? {
    val check = row.replyCheck ?: return null
    val draft = row.creation?.takeIf { it.target == row.target } ?: return null
    val first = pages.firstOrNull() ?: return null
    val key = row.readKey() ?: return null
    if (row.target.operation !in setOf(Operation.Reply, Operation.Quote) || check.viewer != uid ||
        check.extensions.size != draft.files || row.target.board == null || first.source?.cacheKey != key.cacheKey ||
        pages.any { it.controls.replyBoard != row.target.board }) return null
    if (pages.size == 2) {
        val next = pages.last().source ?: return null
        if (first.next != next || next.topic.id != key.topic.id || next.page != key.page + 1 || check.expected != null) return null
    } else if (pages.size != 1 || check.requireNext) return null
    if (check.expected == null && (first.posts.count { it.id == check.last } != 1 || pages.last().next != null ||
            pages.any { page -> page.links.any { it.page > key.page + pages.lastIndex } })) return null
    val high = (check.last as? PostId.Reply)?.id ?: 0L
    val match = pages.uniquePost(draft, uid, check.expected, high, row.faceMap(cache), check.extensions, check.issued) ?: return null
    if (check.requireNext && match.page === first) return null
    val partial = match.partial(draft.files, row.packet)
    return Resolution(row, if (partial == null) ResultState.Completed else ResultState.Partial,
        partial ?: "原楼边界之后找到唯一匹配的本人回复", match.link.evidenceId(), match)
}
