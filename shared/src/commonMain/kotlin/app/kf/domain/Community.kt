package app.kf.domain

@kotlinx.serialization.Serializable
internal enum class Section(val title: String) {
    Account("等级与奖励"), Member("用户主页"), Local("搜索"), Drafts("草稿箱"), Results("论坛搜索结果"),
    Shared("最新共享"), Rank("会员排行"), Help("帮助规定"), Favorites("站内收藏"),
    Mentions("被 @ 记录"), Scores("我的评分"), Author("只看该作者"),
    Inbox("收件箱"), Outbox("发件箱"), Tracking("消息跟踪"), Message("私信详情"),
    Banned("屏蔽列表"), Preferences("站内资料与偏好"),
    Bank("KFB 银行"), Ledger("银行操作记录"), Progress("进度分"),
    Growth("神秘等级与奖励"), Game("争夺首页"), Inventory("我的物品"), Auras("战力光环"),
    GameRank("争夺排行"), Shop("物品商店"), GameHelp("争夺帮助"),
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
    val member: MemberRef? = null, val refreshOnReturn: Boolean = false, val post: Post? = null, val reply: PostId.Reply? = null,
    val actions: List<Target> = emptyList(), val color: Int? = null,
    val correspondent: String? = null, val unread: Boolean = false, val priceLabel: String? = null,
)

internal class CommunityPage(
    val title: String = "", val detail: String = "", val rows: List<Entry> = emptyList(),
    val tabs: List<Pair<String, CommunityRoute>> = emptyList(),
    val next: CommunityRoute? = null, val previous: CommunityRoute? = null,
    val recipient: MemberRef? = null,
    val searchableMember: MemberRef? = null,
    val complete: Boolean = false, val activeCategory: Long? = null,
    /** A paginated tracking head can prove an insertion, never an absence. */
    val trackingHead: Boolean = false,
    val searchNext: SearchCursor? = null,
    val content: List<Block> = emptyList(),
    val allocation: Map<String, String>? = null,
    val categoryPage: Long? = null,
    val categoryChoices: Map<Long, String> = emptyMap(),
    val claimedToday: Boolean = false,
)

/** Opaque, non-serializable. Only the issuing session can resolve this pagination handle. */
internal class SearchCursor(val page: Int, val continuous: Boolean = false)

internal data class ForumQuery(val keyword: String = "", val author: String = "", val board: Long? = null, val member: MemberRef? = null) {
    override fun toString() = "ForumQuery"
}

internal enum class SearchArea(val label: String) { All("全部"), Title("标题"), Author("作者"), Text("已缓存正文"), Saved("收藏"), History("历史") }

internal class LocalQuery(val term: String, val area: SearchArea, val memberId: Long? = null) {
    fun matches(other: LocalQuery?) = term == other?.term && area == other.area && memberId == other.memberId
}
