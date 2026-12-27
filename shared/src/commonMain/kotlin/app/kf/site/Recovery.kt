package app.kf.site

import app.kf.data.Attempt
import app.kf.data.canRead
import app.kf.data.ResultState
import app.kf.data.evidenceId
import app.kf.data.intentDigest
import app.kf.data.ownsProof
import app.kf.data.provenEditText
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
                              val reply: MatchedPost? = null, val move: app.kf.data.VerifiedMove? = null)

internal fun MailCheck.newTrackingId(draft: Draft, after: CommunityPage): Long? {
    if (draft.saveCopy || draft.target.operation != Operation.Mail || draft.recipient.isBlank() || draft.body.isBlank() ||
        previous.any { it <= 0 } || previous.zipWithNext().any { it.first <= it.second }) return null
    val ids = after.rows.mapNotNull { it.target?.id }
    if (ids.size != after.rows.size || ids.any { it <= 0 } || ids.zipWithNext().any { it.first <= it.second }) return null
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

// Unlike a sent copy, tracking has no body. Even an archived or directly accepted message
// can still explain a new row. A missing baseline cannot exclude a competing intent.
internal fun Attempt.canOwnTracking(proof: String, contenders: List<Attempt>): Boolean {
    val draft = creation ?: return false
    val check = mailCheck ?: return false
    val id = proof.removePrefix("tracking/").toLongOrNull() ?: return false
    if (proof != "tracking/$id" || id <= (check.previous.maxOrNull() ?: 0) || draft.saveCopy ||
        target.operation != Operation.Mail || draft.target != target || evidenceId != null) return false
    return contenders.none { other ->
        if (other.id == this.id || other.target.operation != Operation.Mail ||
            other.state in setOf(ResultState.NotSent, ResultState.Prepared, ResultState.Rejected)) return@none false
        val prior = other.mailCheck
        if (prior != null && prior.viewer != check.viewer) return@none false
        if (other.evidenceId?.startsWith("tracking/") == true) return@none other.evidenceId == proof
        if (other.target.member != null && target.member != null && other.target.member.uid != target.member.uid) return@none false
        if (prior != null && prior.previous.all { it > 0 } && prior.previous.zipWithNext().all { it.first > it.second } &&
            (prior.previous.firstOrNull() ?: 0) >= id) return@none false
        val scope = other.creation?.intentDigest(Extras(), other.id) ?: other.digest
        scope == null || scope == draft.intentDigest(Extras(), other.id)
    }
}

internal fun matchTracking(rows: List<Attempt>, page: CommunityPage, uid: Long, contenders: List<Attempt> = rows): List<Resolution> = rows.mapNotNull { row ->
    if (row.state !in setOf(ResultState.Checking, ResultState.Unverifiable, ResultState.Unknown)) return@mapNotNull null
    val check = row.mailCheck?.takeIf { it.viewer == uid && row.creation?.target == row.target } ?: return@mapNotNull null
    val id = check.newTrackingId(row.creation ?: return@mapNotNull null, page) ?: return@mapNotNull null
    if (!row.canOwnTracking("tracking/$id", contenders)) return@mapNotNull null
    Resolution(row, ResultState.Accepted, "新增跟踪记录，不能证明送达或已读", "tracking/$id")
}.groupBy { it.proof }.values.mapNotNull { it.singleOrNull() }

internal fun Attempt.faceMap(cache: Pair<String, Map<Int, String>>? = null): Map<Int, String> {
    val root = replyCheck?.smileRoot ?: faces?.root ?: return emptyMap()
    return faces?.validated(root) ?: cache?.takeIf { it.first == root }?.second.orEmpty()
}

internal fun matchReading(rows: List<Attempt>, page: ForumPage.Reading, uid: Long, html: String,
                          cache: Pair<String, Map<Int, String>>? = null, contenders: List<Attempt> = rows,
                          trace: ReceiptTrace? = null): List<Resolution> {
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
            if (row.checksStopped || row.superseded || !row.canRead()) return@mapNotNull null
            val check = row.editCheck
            if (check == null && draft.files > 0) {
                val text = row.provenEditText(contenders) ?: return@mapNotNull null
                val post = page.posts.singleOrNull { it.id == target.post } ?: return@mapNotNull null
                val blocks = post.editedImageContent
                if (target.member?.uid != uid || post.authorId != uid || post.number != target.floor ||
                    post.sales.isNotEmpty() || blocks.firstOrNull() != Block.Text(text)) return@mapNotNull null
                val images = blocks.drop(1)
                if (images.size != draft.originals.size + draft.files || images.distinct().size != images.size || images.any {
                    it !is Block.Picture || it.invalidAttachmentId || it.attachmentId != null || it.source.imageSource()?.local() != true
                }) return@mapNotNull null
                return@mapNotNull Resolution(row, ResultState.Partial, "原楼正文已核实，原附件和标题未核实，缺少本次上传的对应编号。")
            }
            val match = page.matchEdit(draft, uid, row.faceMap(cache), check?.extensions.orEmpty(), check?.issued.orEmpty(), trace)
                ?: return@mapNotNull null
            val partial = match.partial(draft.files, edit = true)
            if (partial != null) return@mapNotNull if (row.state == ResultState.Partial && check?.awaitingBody != true) null
                else Resolution(row, ResultState.Partial, partial)
            return@mapNotNull if (check?.receipt == true) Resolution(row, ResultState.Completed, "编辑已完成，原楼正文和附件已核实")
                else Resolution(row, ResultState.Satisfied, "本人原楼当前内容符合编辑，未取得独立编辑回执")
        }
        matchReply(row, listOf(page), uid, cache, contenders, trace)
    }
    val counts = candidates.groupingBy { it.proof }.eachCount()
    return candidates.filter { it.proof == null || counts[it.proof] == 1 }
}

// A saved byte digest can tell two local intents apart, but says nothing about a remote thumbnail.
// Exclude competing claims per candidate, before counting unique posts, even for archived rows.
private fun MatchedPost.belongsTo(row: Attempt, check: ReplyCheck, contenders: List<Attempt>,
                                  cache: Pair<String, Map<Int, String>>?): Boolean {
    val pid = post.id as? PostId.Reply ?: return false
    val proof = link.evidenceId() ?: return false
    if (row.evidenceId != null && row.evidenceId != proof) return false
    val bound = check.expected == pid || check.issued.isNotEmpty() && body.bound
    for (other in contenders) {
        if (other.id == row.id || other.target.operation !in setOf(Operation.Reply, Operation.Quote) ||
            other.target.topic?.id != check.page.topic.id || other.state in setOf(ResultState.NotSent, ResultState.Rejected, ResultState.Prepared)) continue
        if (other.ownsProof(proof)) return false
        if (other.evidenceId != null) continue
        val prior = other.replyCheck
        if (prior != null && (prior.viewer != check.viewer || prior.expected != null && prior.expected != pid ||
                ((prior.last as? PostId.Reply)?.id ?: 0) >= pid.id)) continue
        if (prior?.expected == pid) return false
        val draft = other.creation
        val comparable = if (draft != null && prior != null) post.matchBody(draft, other.faceMap(cache), prior.extensions, prior.issued) else null
        if (comparable?.bound == true && !prior?.issued.isNullOrEmpty()) return false
        if (!bound && (comparable != null || draft != null && (prior == null || other.faces == null) &&
                draft.submittedBody().trim() == row.creation?.submittedBody()?.trim())) return false
    }
    return true
}

internal val ReplyCheck.mayNeedNeighbor get() = expected == null || unpagedPost

/** Only the authenticated old tail can introduce one adjacent page. Never bypass an explicit page or a conflicting ID. */
internal fun ReplyCheck.canContinueFrom(first: ForumPage.Reading) =
    mayNeedNeighbor && first.source?.cacheKey == page.cacheKey && first.posts.count { it.id == last } == 1 &&
        (expected == null || first.posts.none { it.id == expected })

internal fun matchReply(row: Attempt, pages: List<ForumPage.Reading>, uid: Long,
                        cache: Pair<String, Map<Int, String>>? = null, contenders: List<Attempt> = emptyList(),
                        trace: ReceiptTrace? = null): Resolution? {
    val check = row.replyCheck ?: return null
    val draft = row.creation?.takeIf { it.target == row.target } ?: return null
    val first = pages.firstOrNull() ?: return null
    val key = row.readKey() ?: return null
    if (row.target.operation !in setOf(Operation.Reply, Operation.Quote) || check.viewer != uid ||
        check.extensions.size != draft.files || row.target.board == null || first.source?.cacheKey != key.cacheKey ||
        pages.any { it.controls.replyBoard != row.target.board }) return trace.refuse(Signal.WrongTarget)
    trace?.record(Signal.Target)
    trace?.record(if (check.mayNeedNeighbor) Signal.Tail else Signal.Explicit)
    if (pages.size == 2) {
        trace?.record(Signal.Adjacent)
        val next = pages.last().source ?: return trace.refuse(Signal.WrongTarget)
        if (first.next != next || next.topic.id != key.topic.id || next.page != key.page + 1 || !check.canContinueFrom(first)) return trace.refuse(Signal.Edge)
    } else if (pages.size != 1 || check.requireNext) return trace.refuse(Signal.Edge)
    if (check.expected != null && pages.sumOf { page -> page.posts.count { it.id == check.expected } } != 1) return trace.refuse(Signal.WrongFloor)
    if ((check.expected == null || check.unpagedPost && pages.size == 2) && (first.posts.count { it.id == check.last } != 1 || pages.last().next != null ||
            pages.any { page -> page.links.any { it.page > key.page + pages.lastIndex } })) return trace.refuse(Signal.Edge)
    val high = (check.last as? PostId.Reply)?.id ?: 0L
    val match = pages.uniquePost(draft, uid, check.expected, high, row.faceMap(cache), check.extensions, check.issued, trace) {
        it.belongsTo(row, check, contenders, cache)
    } ?: return null
    if (check.requireNext && match.page === first) return trace.refuse(Signal.WrongFloor)
    match.observed(draft, trace)
    val partial = match.partial(draft.files, row.packet)
    if (row.state == ResultState.Partial && partial != null && row.evidenceId != null) return null
    return Resolution(row, if (partial == null) ResultState.Completed else ResultState.Partial,
        partial ?: "原楼边界之后找到唯一匹配的本人回复", match.link.evidenceId(), match)
}
