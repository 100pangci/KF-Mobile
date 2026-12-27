package app.kf.domain

import kotlinx.serialization.Serializable
import okio.ByteString.Companion.toByteString

@Serializable
internal enum class Operation(val label: String) {
    New("发表主题"), Reply("回复帖子"), Quote("引用回复"), Edit("编辑帖子"),
    Mail("写私信"), Block("屏蔽列表"), DeleteMail("删除站内消息"),
    Favorite("加入站内收藏"), Unfavorite("移出站内收藏"), Folder("新建收藏分类"), Move("移动站内收藏"),
    Profile("修改站内资料"), Promote("推帖"), Recommend("提交优秀"),
    Search("论坛搜索"), ByMember("用户主题"), MoreSearch("继续论坛搜索"),
    Transfer("贡献转账"), Withdraw("提取 KFB"), Rate("进入评分"), Buy("购买付费内容"),
    Claim("领取神秘奖励"), NameColor("修改等级颜色"), Allocate("修改点数分配"), Battle("战斗一次"),
    OpenBox("打开盒子"), Equip("装备"), Smelt("熔炼"), BuyItem("购买物品"), Aura("随机战力光环"),
    Dispute("评分详情与异议"),
    ;
    val post get() = this == New || this == Reply || this == Quote || this == Edit
    val writing get() = post || this == Mail || this == Dispute
    val search get() = this == Search || this == ByMember || this == MoreSearch
    val money get() = this == Transfer || this == Withdraw
    val activity get() = when (this) {
        Claim, NameColor -> Section.Growth
        Allocate, Battle -> Section.Game
        OpenBox, Equip, Smelt -> Section.Inventory
        BuyItem -> Section.Shop
        Aura -> Section.Auras
        else -> null
    }
    val needsConsent get() = money || this == Rate || this == Promote || this == Recommend || this == Buy || this == Dispute || activity != null
}

@Serializable
internal data class Target(
    val operation: Operation, val board: Long? = null, val topic: TopicRef? = null,
    val member: MemberRef? = null, val post: PostId? = null, val floor: Int? = null,
    val message: Long? = null, val box: Section? = null, val page: Int = 1,
    val item: Long? = null, val rewardPeriod: RewardPeriod? = null,
) {
    // Locator, referrer, optional board/author and page changes must not bypass a pending action.
    val key get() = listOf(operation.name, board.takeIf { operation == Operation.New || operation == Operation.Search },
        topic?.id, member?.uid.takeIf { operation == Operation.Mail || operation == Operation.ByMember }, post, message, box, item).joinToString("/")
    override fun toString() = operation.name
}

@Serializable
internal data class Draft(
    val target: Target, val title: String = "", val body: String = "", val keywords: String = "",
    val category: String = "", val recipient: String = "", val saveCopy: Boolean = false,
    val pending: Boolean = false, val files: Int = 0,
    val resource: ResourceTitle? = null,
    val originals: List<Long> = emptyList(), val removed: Set<Long> = emptySet(),
) {
    override fun toString() = "Draft(${target.operation})"
}

@Serializable
internal data class FaceProof(val root: String, val used: Map<Int, String>) {
    override fun toString() = "FaceProof"
}

/** A dated daily entitlement printed by the authenticated site, independent of the device clock. */
@Serializable
internal data class RewardPeriod(val owner: Long, val day: String)

@Serializable
internal data class ReplyCheck(
    val viewer: Long, val page: PageKey.Read, val last: PostId,
    val expected: PostId.Reply? = null, val requireNext: Boolean = false,
    val extensions: List<String> = emptyList(), val issued: List<Long> = emptyList(), val smileRoot: String? = null,
    val unpagedPost: Boolean = false,
) {
    override fun toString() = "ReplyCheck"
}

// Keeping the original attachments does not add upload slots. An explicit deletion
// still needs positive evidence for each retained ID; it cannot use this fallback.
internal val Draft.keepsOriginalsOnly get() = target.operation == Operation.Edit && files == 0 &&
    originals.isNotEmpty() && removed.isEmpty()

@Serializable
internal data class EditCheck(
    val extensions: List<String>, val issued: List<Long> = emptyList(), val receipt: Boolean = false,
    // A receipt may arrive before the edited page. Older partial records do not imply a new lookup.
    val awaitingBody: Boolean = false,
) {
    fun validFor(draft: Draft) = (draft.files in 1..5 || draft.keepsOriginalsOnly) && extensions.size == draft.files &&
        draft.originals.all { it > 0 } && draft.originals.distinct().size == draft.originals.size &&
        draft.originals.containsAll(draft.removed) &&
        (!awaitingBody || receipt) &&
        extensions.all { it in setOf("png", "jpg", "jpeg", "gif", "torrent") } &&
        (issued.isEmpty() || issued.size == draft.files && issued.distinct().size == issued.size &&
            issued.all { it > 0 && it !in draft.originals })
}

@Serializable
internal data class MailCheck(val viewer: Long, val previous: List<Long>, val complete: Boolean) {
    override fun toString() = "MailCheck"
}

@Serializable
internal data class ResourceTitle(
    val service: String = "", val size: String = "", val duration: String = "", val format: String = "",
    val purchased: Boolean = false, val recent: Boolean = false,
) {
    fun title(date: String, name: String, preview: Boolean = false): String = buildString {
        append(date)
        if (purchased) append("[自购]")
        if (recent && preview) append("[新作]")
        append("$name[$service$duration][$size]")
        if (format.isNotBlank()) append("[$format]")
    }
    override fun toString() = "ResourceTitle"
}

// The site's checkpost counts UTF-16 code units above 255 as three bytes.
internal fun String.forumLength() = fold(0) { n, c -> n + if (c.code > 255) 3 else 1 }

internal fun Draft.submittedBody() = buildString {
    append(if (target.operation != Operation.Edit || removed.isEmpty()) body else originalTag.replace(body) {
        if (it.groupValues[1].toLongOrNull() in removed) "" else it.value
    })
    for (n in 1..files.coerceIn(0, 5)) if (!body.contains("[upload=$n]", ignoreCase = true)) append(" [upload=$n] ")
}

internal fun Draft.postError(defaults: EditorDefaults): String? {
    val details = resource
    val date = defaults.resourceDate
    if ((date == null) != (details == null)) return "表单格式已改变，请核对资源标题"
    if (details != null && (details.service.isBlank() || details.size.isBlank() || details.duration.isBlank())) return "请填写网盘类型、资源体积和有效期限"
    val final = if (details != null && date != null) details.title(date, title) else title
    if (final.forumLength() > 100) return "标题超过站点的 100 字节上限"
    if (submittedBody().forumLength() !in 12..50_000) return "正文需在 12 至 50000 字节之间"
    val maxPrice = if (details == null) 10000 else 200
    val sales = saleTag.findAll(body).toList()
    if (sales.any { it.groupValues[1].toIntOrNull() !in 1..maxPrice }) return "出售金额须在 1 至 $maxPrice KFB 之间"
    if (sales.size != saleEnd.findAll(body).count()) return "请检查出售内容的起止标签"
    if (fileTag.findAll(body).any { it.groupValues[1].toIntOrNull() !in 1..files }) return "正文引用了未选择的附件"
    if (target.operation == Operation.Edit) for (tag in originalTag.findAll(body)) {
        val id = tag.groupValues[1].toLongOrNull()
        if (id == null || id.toString() != tag.groupValues[1] || id !in originals) return "正文引用的原附件不属于本楼"
    }
    return null
}

private val saleTag = Regex("""\[sell=([^]\n]*)]""", RegexOption.IGNORE_CASE)
private val saleEnd = Regex("""\[/sell]""", RegexOption.IGNORE_CASE)
private val fileTag = Regex("""\[upload=([^]\n]*)]""", RegexOption.IGNORE_CASE)
private val originalTag = Regex("""\[attachment=([^]\n]*)]""", RegexOption.IGNORE_CASE)

internal fun Draft.requiresConfirmation(extras: Extras): Boolean {
    val op = target.operation
    return pending || op.needsConsent || op == Operation.DeleteMail || op == Operation.Block ||
        op == Operation.Profile && (extras.newPassword.isNotEmpty() || extras.uploads.isNotEmpty()) ||
        op.post && (removed.isNotEmpty() || extras.packetEnabled || extras.packet.isNotBlank() || keywords.isNotBlank() || saleTag.containsMatchIn(body))
}

/** Constructed on the picker IO dispatcher after conversion. The multipart writer owns the same bytes. */
internal class Upload(val extension: String, val bytes: ByteArray) {
    val contentHash = bytes.toByteString().sha256().hex()
    val wireExtension = if (extension == "jpeg") "jpg" else extension
}

/** Transient controls. Passwords, selected bytes and financial choices never enter saved drafts. */
internal data class Extras(
    val uploads: List<Upload> = emptyList(), val packet: String = "", val count: String = "", val random: Boolean = false,
    val email: String = "", val width: String = "", val height: String = "", val oldPassword: String = "",
    val newPassword: String = "", val confirmPassword: String = "", val topics: String = "", val posts: String = "",
    val amount: String = "", val accountType: String = "", val accepted: Boolean = false, val packetEnabled: Boolean = false,
    val points: Map<String, String> = emptyMap(),
) { override fun toString() = "Extras" }

internal class EditorDefaults(
    val draft: Draft, val categories: Map<String, String> = emptyMap(), val packet: Boolean = false,
    val attachments: Boolean = false, val extras: Extras = Extras(), val topics: Map<String, String> = emptyMap(),
    val posts: Map<String, String> = emptyMap(), val notice: String = "", val balances: Map<String, String> = emptyMap(),
    val resourceDate: String? = null, val price: Int? = null,
    val cost: Cost? = null, val pointLabels: Map<String, String> = emptyMap(), val smileRoot: String? = null,
    val removable: Set<Long> = emptySet(),
)

internal data class Cost(val unit: String, val value: String) {
    override fun toString() = "Cost"
}

internal fun Extras.passwordError(): String? = when {
    oldPassword.isEmpty() && newPassword.isEmpty() && confirmPassword.isEmpty() -> null
    newPassword != confirmPassword -> "两次密码不一致"
    oldPassword.isBlank() || newPassword.isBlank() -> "修改密码需填写原密码和两次新密码"
    newPassword.encodeToByteArray().size > 16 -> "新密码不能超过 16 字节"
    else -> null
}

internal fun EditorDefaults.pointsError(choices: Map<String, String>): String? {
    if (choices.keys != pointLabels.keys || choices.values.any { !it.matches(Regex("[0-9]{1,3}")) }) return "各项需为 0 至 999 的整数"
    val total = extras.points.values.sumOf { it.toInt() }
    val used = choices.values.sumOf { it.toInt() }
    if (used != total) return "请保持分配总数不变，当前 $used / $total"
    if (choices.all { (key, value) -> value.toInt() == extras.points.getValue(key).toInt() }) return "点数分配尚未改变"
    return null
}

// Compare the decimal digits supplied by the site without rounding either side to a Double.
private val unsignedDecimal = Regex("""[0-9]+(?:\.[0-9]+)?""")
internal fun String.isPositiveAmount() = unsignedDecimal.matches(this) && toDoubleOrNull()?.let { it > 0 && it.isFinite() } == true

internal fun amountAtMost(value: String, limit: String): Boolean {
    if (!unsignedDecimal.matches(value) || !unsignedDecimal.matches(limit)) return false
    val a = value.substringBefore('.').trimStart('0')
    val b = limit.substringBefore('.').trimStart('0')
    if (a.length != b.length) return a.length < b.length
    if (a != b) return a < b
    return value.substringAfter('.', "").trimEnd('0') <= limit.substringAfter('.', "").trimEnd('0')
}

internal fun EditorDefaults.moneyError(draft: Draft, extras: Extras): String? {
    val transfer = draft.target.operation == Operation.Transfer
    if (transfer && (draft.recipient.isBlank() || draft.recipient != draft.recipient.trim() ||
            draft.recipient.any { it in ",，;；" || it.isISOControl() })) return "请填写一个完整的收款用户名"
    if (!transfer && extras.accountType !in setOf("1", "2")) return "请选择活期或定期"
    val amount = extras.amount
    if (!amount.matches(Regex("(?:0|[1-9][0-9]{0,11})(?:\\.[0-9]{1,6})?")) || amountAtMost(amount, "0")) return "请输入有效的正数金额"
    if (transfer && (!amountAtMost("0.1", amount) || !amountAtMost(amount, "10"))) return "单次转账需在 0.1 至 10 贡献之间"
    val available = balances[if (transfer) "贡献" else extras.accountType] ?: return "无法核实可用余额"
    if (!amountAtMost(amount, available)) return "可用余额不足"
    return null
}

internal sealed interface Receipt {
    data object Unknown : Receipt
    /** Acceptance is weaker than delivery or publication. Never offer another send. */
    data object Accepted : Receipt
    data object Moderated : Receipt
    data object Paid : Receipt
    data class Rejected(val problem: Problem, val reason: String? = null) : Receipt
    data object Confirmed : Receipt
}
