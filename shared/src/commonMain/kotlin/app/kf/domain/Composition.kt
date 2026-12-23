package app.kf.domain

import kotlinx.serialization.Serializable

@Serializable
internal enum class Operation(val label: String) {
    New("发表主题"), Reply("回复帖子"), Quote("引用回复"), Edit("编辑帖子"),
    Mail("写私信"), Block("屏蔽列表"), DeleteMail("删除站内消息"),
    Favorite("加入站内收藏"), Unfavorite("移出站内收藏"), Folder("新建收藏分类"), Move("移动站内收藏"),
    Profile("修改站内资料"), Promote("推帖"), Recommend("提交优秀"),
    Search("论坛搜索"), ByMember("用户主题"),
    Transfer("贡献转账"), Withdraw("提取 KFB"), Rate("进入评分"), Buy("购买付费内容"),
    ;
    val post get() = this == New || this == Reply || this == Quote || this == Edit
    val writing get() = post || this == Mail
    val search get() = this == Search || this == ByMember
    val money get() = this == Transfer || this == Withdraw
    val needsConsent get() = money || search || this == Rate || this == Promote || this == Recommend || this == Buy
}

@Serializable
internal data class Target(
    val operation: Operation, val board: Long? = null, val topic: TopicRef? = null,
    val member: MemberRef? = null, val post: PostId? = null, val floor: Int? = null,
    val message: Long? = null, val box: Section? = null, val page: Int = 1,
) {
    val key get() = listOf(operation.name, board, topic?.id, member?.uid, post, message, box).joinToString("/")
    override fun toString() = operation.name
}

@Serializable
internal data class Draft(
    val target: Target, val title: String = "", val body: String = "", val keywords: String = "",
    val category: String = "", val recipient: String = "", val saveCopy: Boolean = false,
    val pending: Boolean = false, val files: Int = 0,
    val resource: ResourceTitle? = null,
) {
    override fun toString() = "Draft(${target.operation})"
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

internal fun Draft.postError(defaults: EditorDefaults): String? {
    val details = resource
    val date = defaults.resourceDate
    if ((date == null) != (details == null)) return "表单格式已改变，请核对资源标题"
    if (details != null && (details.service.isBlank() || details.size.isBlank() || details.duration.isBlank())) return "请填写网盘类型、资源体积和有效期限"
    val final = if (details != null && date != null) details.title(date, title) else title
    if (final.forumLength() > 100) return "标题超过站点的 100 字节上限"
    if (body.forumLength() !in 12..50_000) return "正文需在 12 至 50000 字节之间"
    return null
}

internal class Upload(val extension: String, val bytes: ByteArray)

/** Transient controls. Passwords, selected bytes and financial choices never enter saved drafts. */
internal data class Extras(
    val uploads: List<Upload> = emptyList(), val packet: String = "", val count: String = "", val random: Boolean = false,
    val email: String = "", val width: String = "", val height: String = "", val oldPassword: String = "",
    val newPassword: String = "", val confirmPassword: String = "", val topics: String = "", val posts: String = "",
    val amount: String = "", val accountType: String = "", val accepted: Boolean = false,
) { override fun toString() = "Extras" }

internal class EditorDefaults(
    val draft: Draft, val categories: Map<String, String> = emptyMap(), val packet: Boolean = false,
    val attachments: Boolean = false, val extras: Extras = Extras(), val topics: Map<String, String> = emptyMap(),
    val posts: Map<String, String> = emptyMap(), val notice: String = "", val balances: Map<String, String> = emptyMap(),
    val resourceDate: String? = null, val price: Int? = null,
)

internal fun EditorDefaults.moneyError(draft: Draft, extras: Extras): String? {
    val transfer = draft.target.operation == Operation.Transfer
    if (transfer && (draft.recipient.isBlank() || draft.recipient != draft.recipient.trim() ||
            draft.recipient.any { it in ",，;；" || it.isISOControl() })) return "请填写一个完整的收款用户名"
    if (!transfer && extras.accountType !in setOf("1", "2")) return "请选择活期或定期"
    val amount = extras.amount
    if (!amount.matches(Regex("(?:0|[1-9][0-9]{0,11})(?:\\.[0-9]{1,6})?")) || amount.toDouble() <= 0) return "请输入有效的正数金额"
    if (transfer && amount.toDouble() !in 0.1..10.0) return "单次转账需在 0.1 至 10 贡献之间"
    val available = balances[if (transfer) "贡献" else extras.accountType]?.toDoubleOrNull() ?: return "无法核实可用余额"
    if (amount.toDouble() > available) return "可用余额不足"
    return null
}

internal sealed interface Receipt {
    data object Unknown : Receipt
    data class Rejected(val problem: Problem, val reason: String? = null) : Receipt
    data object Confirmed : Receipt
    class Results(val result: CommunityPage) : Receipt
}
