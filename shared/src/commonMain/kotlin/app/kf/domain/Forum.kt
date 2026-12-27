package app.kf.domain

import kotlinx.serialization.Serializable

@Serializable
data class Board(val id: Long, val title: String, val group: String)

@Serializable
enum class BoardOrder { Published, Replied }

/** Site controls are replacement links. Never carry a previous choice across an unrelated link. */
@Serializable
data class BoardFilter(val category: Long? = null, val order: BoardOrder? = null) {
    init { require(category == null || category > 0) }
    internal val suffix get() = if (category == null && order == null) "" else ":${category ?: 0}:${order?.name.orEmpty()}"
}

@Serializable
data class BoardOption(val label: String, val filter: BoardFilter)

@Serializable
data class MemberRef(val uid: Long, internal val locator: String? = null) {
    override fun toString() = "MemberRef"
}

/** The locator travels with a reference. Only the site adapter interprets it. */
@Serializable
data class TopicRef(val id: Long, internal val locator: String) {
    override fun toString() = "TopicRef($id)"
}

@Serializable
data class Topic(
    val ref: TopicRef,
    val title: String,
    val category: String? = null,
    val author: String? = null,
    val activity: String? = null,
    val replies: Int? = null,
    val pinned: Boolean = false,
    val member: MemberRef? = null,
    val source: PageKey.Listing? = null,
)

@Serializable
sealed interface Block {
    /** Emoticons occupy an object replacement character at their position in the text. */
    @Serializable data class Text(
        val value: String, val emoticons: List<String> = emptyList(), val spans: List<InlineSpan> = emptyList(),
        val preformatted: Boolean = false,
    ) : Block
    /** `value` and the two standalone link types remain readable in older page snapshots. */
    @Serializable data class Quote(
        val value: String = "", val target: PostLink? = null, val content: List<Block> = emptyList(),
    ) : Block {
        val blocks get() = if (content.isEmpty()) listOf(Text(value)) else content
    }
    @Serializable data class Fold(val title: String, val content: List<Block>, val open: Boolean = false) : Block
    @Serializable data class Notice(val message: String) : Block
    @Serializable data class TopicLink(val label: String, val target: PostLink) : Block
    @Serializable data class Picture(
        val source: String, val attachmentId: Long? = null,
        @kotlinx.serialization.Transient val invalidAttachmentId: Boolean = false,
    ) : Block
    @Serializable data class Link(val label: String, val destination: String) : Block
}

/** Sorted non-overlapping ranges in Text.value, before expanding the object placeholders. */
@Serializable
data class InlineSpan(val start: Int, val end: Int, val strike: Boolean = false, val link: BodyLink? = null,
                      val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

@Serializable
sealed interface BodyLink {
    @Serializable data class Discussion(val target: PostLink) : BodyLink
    @Serializable data class Forum(val target: PageKey.Listing) : BodyLink
    @Serializable data class Member(val target: MemberRef) : BodyLink
    @Serializable data class File(val address: String, val attachmentId: Long? = null) : BodyLink
    @Serializable data class External(val address: String) : BodyLink
}

internal fun List<Block>.plainText(expanded: (Block.Fold) -> Boolean = { it.open }): String = joinToString("\n") {
    when (it) {
        is Block.Text -> it.value.replace("\uFFFC", "[表情]")
        is Block.Quote -> it.blocks.plainText(expanded)
        is Block.Fold -> if (expanded(it)) it.title + "\n" + it.content.plainText(expanded) else it.title
        is Block.Notice -> it.message
        is Block.Picture -> "[图片]"
        is Block.Link -> it.label
        is Block.TopicLink -> it.label
    }
}

@Serializable
sealed interface PostId {
    @Serializable data object Original : PostId
    @Serializable data class Reply(val id: Long) : PostId
}

/** A null page is a document-local fragment. It may only resolve against this topic. */
@Serializable
data class PostLink(val page: PageKey.Read?, val post: PostId? = null)

@Serializable
data class Post(
    val number: Int?, val author: String?, val time: String?, val content: List<Block>,
    val id: PostId? = null, val authorId: Long? = null,
    val member: MemberRef? = null,
    val controls: FloorControls = FloorControls(),
    // Only fresh verification pages need the boundaries. Cached reading uses the ordinary blocks.
    @kotlinx.serialization.Transient val sales: List<Sale> = emptyList(),
    @kotlinx.serialization.Transient val hasEditNotice: Boolean = false,
) {
    data class Sale(val price: Int, val start: Int, val endExclusive: Int)

    // Ephemeral and excluded from equality and serialization. No back-reference to the reader.
    internal class Visibility(val window: kotlin.uuid.Uuid, val edit: Boolean)
    @kotlinx.serialization.Transient internal var visibility: Visibility? = null
}

@Serializable
data class FloorControls(val quote: Boolean = false, val edit: Boolean = false, val author: Boolean = false,
                         val recommend: Boolean = false, val price: Int? = null)

@Serializable
data class TopicControls(val replyBoard: Long? = null, val favorite: Boolean = false, val promote: Boolean = false,
                         val rate: Boolean = false)

@Serializable
sealed interface ForumPage {
    val previous: PageKey? get() = null
    val next: PageKey? get() = null

    @Serializable data class Home(
        val boards: List<Board>,
        val feed: List<Topic>,
        val fresh: List<Topic>,
        val promoted: List<Topic>,
    ) : ForumPage

    @Serializable data class Threads(
        val topics: List<Topic>, override val next: PageKey.Listing?, override val previous: PageKey.Listing? = null,
        val options: List<BoardOption> = emptyList(), val canPost: Boolean = false,
    ) : ForumPage
    @Serializable data class Reading(
        val title: String?, val board: String?, val posts: List<Post>, override val next: PageKey.Read?,
        override val previous: PageKey.Read? = null,
        val source: PageKey.Read? = null, val links: List<PageKey.Read> = emptyList(),
        val last: PageKey.Read? = null,
        val controls: TopicControls = TopicControls(),
    ) : ForumPage
}

sealed interface PageKey {
    val cacheKey: String
    val page: Int
    data object Home : PageKey {
        override val cacheKey = "home"
        override val page = 1
    }
    @Serializable data class Listing(
        val boardId: Long, override val page: Int = 1, internal val explicitFirst: Boolean = false,
        val filter: BoardFilter = BoardFilter(),
    ) : PageKey {
        override val cacheKey get() = "b:$boardId:$page${filter.suffix}"
        internal fun sameList(other: Listing) = boardId == other.boardId && filter == other.filter
    }
    @Serializable data class Read(
        val topic: TopicRef, override val page: Int = 1, internal val origin: Int? = null,
        internal val blankToRead: Boolean = false, internal val explicitFirst: Boolean = false,
    ) : PageKey {
        override val cacheKey get() = "r2:${topic.id}:$page"
    }
}

enum class Problem {
    Offline, Busy, Denied, Verification, Login, FormChanged, Expired, Changed, Storage, UserData, UnknownOwner, Unexpected,
    SearchExpired, SearchFee, SearchInvalid,
}

class ForumFailure(val problem: Problem, val waitSeconds: Int? = null) : Exception(problem.name)
