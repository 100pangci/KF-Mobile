package app.kf.domain

@kotlinx.serialization.Serializable
internal enum class Section(val title: String) {
    Account("我的社区"), Member("用户主页"), Local("本机搜索"), Drafts("草稿箱"),
    Shared("最新共享"), Rank("会员排行"), Help("帮助规定"), Favorites("站内收藏"),
    Mentions("被 @ 记录"), Scores("我的评分"), Author("只看该作者"),
    Inbox("收件箱"), Outbox("发件箱"), Tracking("消息跟踪"), Message("私信详情"),
    Banned("屏蔽列表"), Preferences("站内资料与偏好"),
    Bank("KFB 银行"), Ledger("银行操作记录"), Progress("进度分"),
}

/** Only retained by the active account's in-memory navigation stack. */
internal data class CommunityRoute(
    val section: Section, val member: MemberRef? = null, val topic: Topic? = null,
    val selector: String = "", val id: Long? = null, val page: Int = 1, val newOnly: Boolean = false,
) {
    override fun toString() = section.name
}

internal class Entry(
    val title: String, val subtitle: String = "", val topic: Topic? = null, val target: CommunityRoute? = null,
    val member: MemberRef? = null, val confirmRead: Boolean = false, val post: Post? = null,
)

internal class CommunityPage(
    val title: String = "", val detail: String = "", val rows: List<Entry> = emptyList(),
    val tabs: List<Pair<String, CommunityRoute>> = emptyList(),
    val next: CommunityRoute? = null, val previous: CommunityRoute? = null,
    val recipient: MemberRef? = null,
)

internal enum class SearchArea(val label: String) { All("全部"), Title("标题"), Author("作者"), Text("已缓存正文"), Saved("收藏"), History("历史") }

internal class LocalQuery(val term: String, val area: SearchArea, val memberId: Long? = null) {
    fun matches(other: LocalQuery?) = term == other?.term && area == other.area && memberId == other.memberId
}
