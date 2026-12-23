package app.kf.domain

import kotlinx.serialization.Serializable

@Serializable
internal enum class Operation(val label: String) {
    New("发表主题"), Reply("回复帖子"), Quote("引用回复"), Edit("编辑帖子"),
    Mail("写私信"), Block("屏蔽列表"), DeleteMail("删除站内消息"),
    Favorite("加入站内收藏"), Unfavorite("移出站内收藏"), Folder("新建收藏分类"), Move("移动站内收藏"),
    Profile("修改站内资料"), Promote("推帖"), Recommend("提交优秀"),
    Search("论坛搜索"), ByMember("用户主题"),
    ;
    val post get() = this == New || this == Reply || this == Quote || this == Edit
    val writing get() = post || this == Mail
    val search get() = this == Search || this == ByMember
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
) {
    override fun toString() = "Draft(${target.operation})"
}

internal class Upload(val extension: String, val bytes: ByteArray)

/** Transient controls. Passwords, selected bytes and financial choices never enter saved drafts. */
internal data class Extras(
    val uploads: List<Upload> = emptyList(), val packet: String = "", val count: String = "", val random: Boolean = false,
    val email: String = "", val width: String = "", val height: String = "", val oldPassword: String = "",
    val newPassword: String = "", val confirmPassword: String = "", val topics: String = "", val posts: String = "",
) { override fun toString() = "Extras" }

internal class EditorDefaults(
    val draft: Draft, val categories: Map<String, String> = emptyMap(), val packet: Boolean = false,
    val attachments: Boolean = false, val extras: Extras = Extras(), val topics: Map<String, String> = emptyMap(),
    val posts: Map<String, String> = emptyMap(), val notice: String = "",
)

internal sealed interface Receipt {
    data object Unknown : Receipt
    data class Rejected(val problem: Problem, val reason: String? = null) : Receipt
    data object Confirmed : Receipt
    class Results(val result: CommunityPage) : Receipt
}
