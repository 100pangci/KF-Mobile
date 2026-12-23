package app.kf.presentation

import app.kf.data.Bookmarks
import app.kf.data.ForumRepository
import app.kf.domain.Board
import app.kf.domain.ForumPage.Home
import app.kf.domain.ForumPage.Reading
import app.kf.domain.ForumPage.Threads
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.Topic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

internal enum class Tab(val label: String) { Feed("动态"), Boards("版块"), Saved("收藏") }

internal data class Navigation(val tab: Tab = Tab.Feed, val board: Board? = null, val topic: Topic? = null) {
    val atRoot get() = topic == null && board == null
}

internal class Reader(
    private val scope: CoroutineScope,
    repository: ForumRepository,
    private val bookmarks: Bookmarks,
    private val imageNamespace: String = Uuid.random().toString(),
    expired: () -> Unit,
) {
    val home = PageLoader<Home>(scope, repository, expired) { _, page -> page as Home }
    val listing = PageLoader<Threads>(scope, repository, expired) { previous, page ->
        page as Threads
        if (previous == null) page else Threads((previous.topics + page.topics).distinctBy { it.ref.id }, page.next)
    }
    val reading = PageLoader<Reading>(scope, repository, expired) { previous, page ->
        page as Reading
        if (previous == null) page else {
            val numbers = previous.posts.mapNotNull { it.number }.toSet()
            previous.copy(posts = previous.posts + page.posts.filterNot { it.number in numbers }, next = page.next)
        }
    }
    private val route = MutableStateFlow(Navigation())
    val navigation = route.asStateFlow()
    private val saved = MutableStateFlow<List<Topic>>(emptyList())
    val favorites = saved.asStateFlow()
    private val bookmarkFailure = MutableStateFlow<Problem?>(null)
    val bookmarkProblem = bookmarkFailure.asStateFlow()
    private val writing = Mutex()
    private val warning = MutableStateFlow<Problem?>(null)
    val notice = warning.asStateFlow()

    init {
        home.open(PageKey.Home)
        updateBookmarks(null)
    }

    fun select(tab: Tab) { route.value = Navigation(tab) }

    fun open(board: Board) {
        route.value = route.value.copy(board = board)
        listing.open(PageKey.Listing(board.id))
    }

    fun open(topic: Topic) {
        route.value = route.value.copy(topic = topic)
        reading.open(PageKey.Read(topic.ref))
    }

    fun back() {
        val current = route.value
        when {
            current.topic != null -> {
                route.value = current.copy(topic = null)
                reading.reset()
            }
            current.board != null -> {
                route.value = current.copy(board = null)
                listing.reset()
            }
            else -> select(Tab.Feed)
        }
    }

    fun moreTopics() = listing.more(listing.state.value.value?.next)
    fun morePosts() = reading.more(reading.state.value.value?.next)

    fun recoverOfflinePages() {
        for (loader in listOf(reading, listing, home)) {
            if (loader.state.value.problem == Problem.Offline) loader.retry()
        }
    }
    fun dismiss() { warning.value = null }
    fun warn(problem: Problem) { warning.value = problem }
    fun toggle(topic: Topic) = updateBookmarks(topic)
    fun retryBookmarks() = updateBookmarks(null)
    fun imageKey(address: String) = "$imageNamespace:$address"

    private fun updateBookmarks(topic: Topic?) {
        scope.launch {
            writing.withLock {
                try {
                    if (topic != null) bookmarks.set(topic, saved.value.none { it.ref.id == topic.ref.id })
                    saved.value = bookmarks.all()
                    bookmarkFailure.value = null
                } catch (e: Exception) {
                    val issue = e.problem()
                    if (topic == null || issue == Problem.UserData) bookmarkFailure.value = issue
                    warning.value = issue
                }
            }
        }
    }
}
