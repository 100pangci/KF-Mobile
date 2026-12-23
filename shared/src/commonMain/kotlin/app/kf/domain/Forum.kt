package app.kf.domain

import kotlinx.serialization.Serializable

@Serializable
data class Board(val id: Long, val title: String, val group: String)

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
)

@Serializable
sealed interface Block {
    /** Emoticons occupy an object replacement character at their position in the text. */
    @Serializable data class Text(val value: String, val emoticons: List<String> = emptyList()) : Block
    @Serializable data class Quote(val value: String) : Block
    @Serializable data class Picture(val source: String) : Block
    @Serializable data class Link(val label: String, val destination: String) : Block
}

@Serializable
data class Post(val number: Int?, val author: String?, val time: String?, val content: List<Block>)

@Serializable
sealed interface ForumPage {
    @Serializable data class Home(
        val boards: List<Board>,
        val feed: List<Topic>,
        val fresh: List<Topic>,
        val promoted: List<Topic>,
    ) : ForumPage

    @Serializable data class Threads(val topics: List<Topic>, val next: PageKey.Listing?) : ForumPage
    @Serializable data class Reading(
        val title: String?, val board: String?, val posts: List<Post>, val next: PageKey.Read?,
    ) : ForumPage
}

sealed interface PageKey {
    val cacheKey: String
    data object Home : PageKey { override val cacheKey = "home" }
    @Serializable data class Listing(val boardId: Long, val page: Int = 1) : PageKey {
        override val cacheKey get() = "b:$boardId:$page"
    }
    @Serializable data class Read(val topic: TopicRef, val page: Int = 1, internal val origin: Int? = null) : PageKey {
        override val cacheKey get() = "r2:${topic.id}:$page"
    }
}

enum class Problem {
    Offline, Busy, Denied, Verification, Login, FormChanged, Expired, Changed, Storage, UserData, UnknownOwner, Unexpected
}

class ForumFailure(val problem: Problem) : Exception(problem.name)
