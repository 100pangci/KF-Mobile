package app.kf.data

import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.independentEditBody
import kotlinx.serialization.Serializable
import okio.ByteString.Companion.encodeUtf8
import kotlin.time.Clock

internal enum class Evidence { Publication, Mailbox, Membership, Settings, Unlock, Query, DirectOnly }

internal val Operation.evidence: Evidence get() = when (this) {
    Operation.New, Operation.Reply, Operation.Quote, Operation.Edit -> Evidence.Publication
    Operation.Mail, Operation.DeleteMail -> Evidence.Mailbox
    Operation.Favorite, Operation.Unfavorite, Operation.Folder, Operation.Move -> Evidence.Membership
    Operation.Profile, Operation.Block -> Evidence.Settings
    Operation.Buy -> Evidence.Unlock
    Operation.Search, Operation.ByMember, Operation.MoreSearch -> Evidence.Query
    Operation.Transfer, Operation.Withdraw, Operation.Promote, Operation.Recommend, Operation.Rate, Operation.Dispute,
    Operation.Claim, Operation.NameColor, Operation.Allocate, Operation.Battle, Operation.OpenBox, Operation.Equip,
    Operation.Smelt, Operation.BuyItem, Operation.Aura -> Evidence.DirectOnly
}

@Serializable
internal enum class ResultState(val label: String) {
    Prepared("尚未提交"), Checking("正在核验"), Unverifiable("结果未能核实"),
    Completed("已完成"), Accepted("已受理"), Moderated("审核中"), Partial("部分成功"),
    Rejected("明确拒绝"), Satisfied("当前状态已满足"), Refresh("已付款，仅需加载正文"),
    NotSent("未提交"), Query("查询已结束"), Unknown("结果未知")
}

internal fun nowMillis() = Clock.System.now().toEpochMilliseconds()

internal val Attempt.resultLabel get() = if (state == ResultState.Unverifiable && submittedAt == null && origin != "1.2.1")
    "历史结果无法核实" else state.label

internal fun PostLink.evidenceId(): String? = (post as? PostId.Reply)?.let { "${page?.topic?.id}/${it.id}" }

// Before round three an edit could store its navigation anchor as a publication proof.
internal fun Attempt.ownsProof(proof: String) = target.operation != Operation.Edit && evidenceId == proof

/** Encrypted with the account. Do not store the payee, memo, amount or account type. */
internal fun Draft.intentDigest(extras: Extras, salt: String): String? {
    if (target.operation.post) {
        if (files != extras.uploads.size) return null
        val fields = buildList {
            add(target.key); add(submittedBody().trim()); add(title.trim()); add(recipient.trim().lowercase())
            resource?.let { add(it.title("", title, true)) }
            originals.forEach { add(if (it in removed) "remove/$it" else "keep/$it") }
            extras.uploads.forEachIndexed { index, file -> add("new/${index + 1}/${file.contentHash}") }
        }
        return "post-v1:" + (salt + fields.joinToString { "${it.length}:$it" }).encodeUtf8().sha256().hex()
    }
    val amount = extras.amount.trimEnd('0').trimEnd('.').takeIf { '.' in extras.amount } ?: extras.amount
    val fields = when (target.operation) {
        // A direct acceptance can precede its tracking row. Retain the comparison key without the message.
        Operation.Mail -> listOf(recipient.trim().lowercase(), title.trim())
        Operation.Transfer -> listOf(recipient.trim().lowercase(), amount)
        Operation.Withdraw -> listOf(extras.accountType, amount)
        Operation.Folder -> listOf(title.trim())
        Operation.Move -> listOf(category)
        Operation.Block -> listOf(body.trim())
        else -> return null
    }
    return (salt + fields.joinToString { "${it.length}:$it" }).encodeUtf8().sha256().hex()
}

internal fun allocationDigest(salt: String, owner: Long, points: Map<String, String>): String {
    val keys = listOf("s1", "s2", "d1", "d2", "i1", "i2", "p", "l")
    require(points.keys == keys.toSet() && points.values.all { it.matches(Regex("[0-9]{1,3}")) })
    return "points-v1:" + ("$salt/$owner/" + keys.joinToString("/") { points.getValue(it) }).encodeUtf8().sha256().hex()
}

internal fun moveDigest(salt: String, category: Long, label: String) =
    "move-v2:" + ("$salt/$category/${label.length}:$label").encodeUtf8().sha256().hex()

internal fun Attempt.matchesCategory(category: Long, label: String?) = target.operation == Operation.Move &&
    (digest == Draft(target, category = category.toString()).intentDigest(Extras(), id) ||
        label != null && digest == moveDigest(id, category, label))

internal fun Attempt.followsMove(old: Attempt) = target.operation == Operation.Move && target.topic != null && covers(old.target) &&
    id != old.id && moveOrder > 0 && (old.moveOrder in 1 until moveOrder || old.moveOrder == 0L && old.id in priorMoves)

internal fun AccountData.currentMove(id: String): Boolean {
    val saved = historyOfActions.singleOrNull { it.id == id && it.state == ResultState.Satisfied } ?: return false
    return historyOfActions.none { it.state == ResultState.Satisfied && it.followsMove(saved) }
}

// Only passed from a successful category verification. Names are never persisted.
internal class VerifiedMove(val owner: Long, val category: Long, val choices: Map<Long, String>) {
    fun replaces(old: Attempt, newer: Attempt): Boolean {
        if (newer.state != ResultState.Satisfied || !newer.followsMove(old) || owner <= 0 ||
            newer.moveOwner != owner || old.moveOwner?.let { it != owner } == true ||
            0L !in choices || category !in choices || choices.values.distinct().size != choices.size ||
            !newer.matchesCategory(category, choices[category])) return false
        return choices.entries.singleOrNull { old.matchesCategory(it.key, it.value) }?.key?.let { it != category } == true
    }
}

internal fun Attempt.missingFaces() = target.operation.post && creation?.body?.contains("[s:", true) == true &&
    faces == null && replyCheck?.smileRoot?.matches(Regex("[0-9]{10}")) != true

// Some earlier 1.2.1 builds erased the upload context on a malformed redirect.
// Only plain text followed by the complete, unchanged list of original tags can
// be separated from the unknown images without reconstructing any upload data.
internal fun Attempt.legacyEditText(): String? {
    val draft = creation ?: return null
    if (target.operation != Operation.Edit || target.post !is PostId.Reply || target.member == null ||
        target.topic == null || target.board == null || target.floor == null || target.page < 1 ||
        editCheck != null || editOrder <= 0 || origin != "1.2.1" || !archived || checksStopped || superseded ||
        submittedAt == null || checkedAt == null || submittedAt > checkedAt || evidenceId != null ||
        digest?.matches(Regex("post-v1:[a-f0-9]{64}")) != true || draft.target != target || draft.pending ||
        draft.files !in 1..5 || draft.originals.isEmpty() || draft.originals.any { it <= 0 } ||
        draft.originals.distinct() != draft.originals || draft.removed.isNotEmpty() || draft.title.isNotBlank()) return null
    var text = draft.body.trimEnd()
    for (id in draft.originals.asReversed()) {
        val tag = "[attachment=$id]"
        if (!text.endsWith(tag)) return null
        text = text.dropLast(tag.length).trimEnd()
    }
    return text.trim().takeIf { it.isNotEmpty() && '[' !in it && ']' !in it }
}

internal fun Attempt.provenEditText(rows: List<Attempt>): String? {
    val text = legacyEditText() ?: return null
    val topic = target.topic ?: return null
    val sent = submittedAt ?: return null
    val proof = PostLink(PageKey.Read(topic, target.page), target.post).evidenceId() ?: return null
    val prior = rows.singleOrNull { it.ownsProof(proof) } ?: return null
    val old = prior.creation ?: return null
    if (prior.state != ResultState.Partial || prior.target.operation != Operation.Reply || prior.target != old.target ||
        prior.target.board != target.board || prior.target.topic?.id != topic.id || prior.replyCheck?.viewer != target.member?.uid ||
        prior.submittedAt == null || prior.submittedAt >= sent || old.files != creation?.originals?.size ||
        old.body.trim() == text || rows.any { it.id != id && it.covers(target) && it.state !in setOf(ResultState.Rejected, ResultState.NotSent) }) return null
    return text
}

internal fun Attempt.canRead() = !missingFaces() && when (target.operation) {
    Operation.Mail -> mailCheck != null && creation?.target == target && !creation.saveCopy
    Operation.Reply, Operation.Quote -> replyCheck != null && creation?.target == target && target.topic?.id == replyCheck.page.topic.id &&
        replyCheck.page.page > 0 && target.board != null
    Operation.Edit -> target.topic != null && target.post != null && target.member != null && target.board != null &&
        target.page > 0 && creation?.target == target && when {
            creation.files == 0 && !creation.keepsOriginalsOnly -> editCheck == null
            target.floor == null -> false
            editCheck == null && creation.keepsOriginalsOnly -> !checksStopped && state != ResultState.Partial &&
                creation.independentEditBody(faces?.used.orEmpty()) // Pre-F6 pending edit, no receipt inferred.
            editCheck == null -> state == ResultState.Checking && legacyEditText() != null
            else -> editCheck.validFor(creation) && (editCheck.issued.isNotEmpty() ||
                (state != ResultState.Partial || editCheck.awaitingBody) && creation.independentEditBody(faces?.used.orEmpty()))
        }
    Operation.Buy -> target.topic != null && target.post != null && target.floor != null && target.page > 0
    Operation.Favorite, Operation.Unfavorite -> target.topic != null
    Operation.Folder -> origin == "1.2.1" && digest?.matches(Regex("[0-9a-f]{64}")) == true
    Operation.Move -> origin == "1.2.1" && target.topic != null && digest?.matches(Regex("(?:move-v2:)?[0-9a-f]{64}")) == true
    Operation.Allocate -> target == Target(Operation.Allocate) && allocationOwner != null && allocationOwner > 0 &&
        digest?.matches(Regex("points-v1:[a-f0-9]{64}")) == true
    Operation.Claim -> target == Target(Operation.Claim) && dailyRewardOwner != null && dailyRewardOwner > 0 &&
        submittedAt != null && origin == "1.2.1"
    else -> false
}

internal fun Attempt.missingReason() = when {
    missingFaces() -> "缺少原表情包映射，无法比较图文。创作和重复发送保护已保留"
    target.operation.money -> "没有可唯一关联的流水凭据，不能判断是否扣款"
    target.operation == Operation.Mail -> "缺少唯一发送凭据，同名消息不能证明送达"
    target.operation == Operation.Buy && !canRead() -> "原主题或楼层不完整，不能判断是否付款"
    target.operation == Operation.Claim -> if (submittedAt == null) "缺少当时的领取周期和发放凭据" else "未收到明确领取回执，无法确认奖励是否发放"
    target.operation == Operation.Edit -> "缺少原楼或新增附件的对应依据，已保留编辑内容和防重保护"
    target.operation.post && replyCheck == null -> "缺少可信的新楼编号或提交前边界，保留创作内容"
    else -> "缺少唯一业务凭据，不能根据当前余额或次数推断结果"
}

internal fun Attempt.risk(draft: Draft, extras: Extras): Boolean {
    val other = draft.target
    if (target.operation != other.operation) return false
    if (target.operation == Operation.Buy && target.post == null) return target.topic == null || target.topic.id == other.topic?.id
    if (!covers(other)) return false
    if (target.operation == Operation.Claim) {
        val before = target.rewardPeriod ?: return true
        val fresh = other.rewardPeriod ?: return true
        return before.owner != fresh.owner || fresh.day <= before.day
    }
    if (!target.operation.post && target.operation != Operation.Allocate && digest != null && digest != draft.intentDigest(extras, id)) return false
    return target.operation.money || target.operation.activity != null || target.operation.needsConsent ||
        packet && (extras.packetEnabled || extras.packet.isNotBlank()) || creation == null && target.operation.writing
}

internal fun AccountData.riskFor(draft: Draft, extras: Extras) = attempts.any { it.risk(draft, extras) } ||
    historyOfActions.any { (it.state == ResultState.Refresh || it.target.operation == Operation.Claim &&
        it.state in setOf(ResultState.Completed, ResultState.Satisfied) && it.target.rewardPeriod == null) && it.risk(draft, extras) }

internal val AccountData.checkingReward get() = attempts.any { it.target.operation == Operation.Claim &&
    it.dailyRewardOwner != null && it.state in setOf(ResultState.Prepared, ResultState.Unknown, ResultState.Checking) }

internal fun AccountData.claimBlocked(target: Target): Boolean {
    if (target.operation != Operation.Claim) return false
    if (checkingReward) return true
    val fresh = target.rewardPeriod
    return operations.any { row ->
        val before = row.target.rewardPeriod ?: return@any false
        row.covers(target) && row.state !in setOf(ResultState.NotSent, ResultState.Rejected) &&
            (fresh == null || fresh.owner != before.owner || fresh.day <= before.day)
    }
}

internal val AccountData.operations get() = attempts + historyOfActions

private fun Attempt.confirmsLaterEdit(old: Attempt): Boolean {
    if (target.operation != Operation.Edit || state !in setOf(ResultState.Completed, ResultState.Satisfied) ||
        id == old.id || target.post == null || target.topic == null || target.member == null ||
        target.member.uid != old.target.member?.uid || !covers(old.target)) return false
    if (editOrder > 0) return editOrder > old.editOrder
    // Pre-224 partial records have no sequence number. Only strictly disjoint intervals qualify.
    return old.editOrder == 0L && old.submittedAt != null && old.checkedAt != null && old.submittedAt <= old.checkedAt &&
        submittedAt != null && checkedAt != null && old.checkedAt < submittedAt && submittedAt <= checkedAt
}

internal fun AccountData.reconcileLegacyEdits(): AccountData {
    fun Attempt.recoverable() = target.operation == Operation.Edit && state == ResultState.Unverifiable &&
        editCheck == null && !checksStopped && !checkingNow && checks in 0..2
    val active = if (attempts.none { it.recoverable() }) attempts else attempts.map { old ->
        if (old.recoverable() && old.provenEditText(operations) != null)
            old.copy(state = ResultState.Checking, reason = "等待核实原楼正文，未保留新增附件的对应编号") else old
    }
    if (active === attempts && historyOfActions.none { it.target.operation == Operation.Edit && it.state == ResultState.Partial && it.editOrder == 0L && !it.superseded }) return this
    val revised = historyOfActions.mapIndexed { index, old ->
        if (old.target.operation == Operation.Edit && old.state == ResultState.Partial && !old.superseded && old.editOrder == 0L &&
            (0 until index).any { historyOfActions[it].confirmsLaterEdit(old) })
            old.copy(superseded = true, checksStopped = true) else old
    }
    return if (active == attempts && revised == historyOfActions) this else copy(attempts = active, historyOfActions = revised)
}

// A stale cached price cannot authorize another charge for the same post. A legacy
// purchase without a post id remains a separate risk, never proof of a particular floor.
internal fun AccountData.purchaseFor(target: Target): Attempt? {
    if (target.operation != Operation.Buy) return null
    return attempts.firstOrNull { it.covers(target) } ?: historyOfActions.firstOrNull {
        it.covers(target) && (it.paid || it.state in setOf(ResultState.Refresh, ResultState.Completed, ResultState.Satisfied))
    }
}

// A positive receipt and a visible, uniquely identified floor can arrive at different times.
internal val Attempt.awaitingFloor get() = (state == ResultState.Completed || state == ResultState.Partial) &&
    evidenceId == null && replyCheck != null && (target.operation == Operation.Reply || target.operation == Operation.Quote) && canRead()

internal val Attempt.awaitingEdit get() = target.operation == Operation.Edit && state == ResultState.Partial &&
    !checksStopped && !superseded && editCheck != null && canRead()

internal fun AccountData.pendingBookmark(topic: Long, add: Boolean): Attempt? {
    val operation = if (add) Operation.Favorite else Operation.Unfavorite
    return attempts.firstOrNull { it.target.operation == operation && it.target.topic?.id == topic }
}

internal fun AccountData.duplicate(draft: Draft, extras: Extras, moveLabel: String? = null) = when (draft.target.operation) {
    Operation.Buy -> purchaseFor(draft.target)
    Operation.Favorite, Operation.Unfavorite -> draft.target.topic?.let { pendingBookmark(it.id, draft.target.operation == Operation.Favorite) }
    // Moves have no saved creation. Recompute both the legacy ID-only and the named digest
    // with the pending record's own salt, including when that record has been archived.
    Operation.Move -> draft.category.toLongOrNull()?.let { category ->
        attempts.firstOrNull { row -> row.covers(draft.target) && !row.superseded && row.matchesCategory(category, moveLabel) }
    }
    else -> attempts.firstOrNull { it.blocks(draft, extras) }
        ?: historyOfActions.firstOrNull { (it.state == ResultState.Partial && it.target.operation.post || it.awaitingFloor) && it.blocks(draft, extras) }
}

internal fun Attempt.afterCheck(): Attempt {
    val exhausted = checks >= 3 && state == ResultState.Checking && !paid
    return copy(checkingNow = false, archived = archived || exhausted, checksStopped = checksStopped || checks >= 3 && awaitingEdit,
        state = if (exhausted) ResultState.Unverifiable else state,
        reason = when {
            exhausted -> "只读核验预算已用完，仍无唯一证据。原操作不会重发"
            state == ResultState.Refresh -> "已付款，等待原楼正文"
            state == ResultState.Checking -> "尚未取得唯一证据，稍后只读复查"
            else -> reason
        })
}

internal fun AccountData.replaceRecord(before: Attempt, after: Attempt, move: VerifiedMove? = null): AccountData {
    require(before.id == after.id && before.target == after.target)
    if (operations.singleOrNull { it.id == before.id } != before) return this
    val guarded = after.state in setOf(ResultState.Prepared, ResultState.Checking, ResultState.Unknown, ResultState.Unverifiable)
    val updated = copy(attempts = attempts.filterNot { it.id == before.id } + listOfNotNull(after.takeIf { guarded }),
        historyOfActions = listOfNotNull(after.takeUnless { guarded }) + historyOfActions.filterNot { it.id == before.id })
    if (after.target.operation == Operation.Move && move != null) {
        return updated.copy(attempts = updated.attempts.map { old ->
            if (!old.superseded && old.state in setOf(ResultState.Checking, ResultState.Unknown, ResultState.Unverifiable) &&
                move.replaces(old, after)) old.copy(state = ResultState.Unverifiable, archived = true, checkingNow = false,
                    checksStopped = true, superseded = true) else old
        })
    }
    if (after.target.operation != Operation.Edit || after.state !in setOf(ResultState.Completed, ResultState.Satisfied)) return updated
    fun retire(old: Attempt) = if (!old.superseded && old.state in setOf(ResultState.Checking, ResultState.Unknown,
        ResultState.Unverifiable, ResultState.Partial) && after.confirmsLaterEdit(old)) {
        if (old.state == ResultState.Partial) old.copy(superseded = true, checksStopped = true, checkingNow = false)
        else old.copy(archived = true, checksStopped = true, superseded = true, checkingNow = false,
            state = ResultState.Unverifiable, reason = "已确认后续编辑，无法用当前正文核实旧版本")
    } else old
    return updated.copy(attempts = updated.attempts.map(::retire), historyOfActions = updated.historyOfActions.map(::retire))
}
