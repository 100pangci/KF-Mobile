package app.kf.presentation

import app.kf.data.LibraryStore
import app.kf.data.ForumRepository
import app.kf.domain.Board
import app.kf.domain.BoardFilter
import app.kf.domain.BoardOption
import app.kf.domain.ForumPage.Home
import app.kf.domain.ForumPage.Reading
import app.kf.domain.ForumPage.Threads
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.domain.CommunityRoute
import app.kf.domain.Section
import app.kf.site.ForumClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

internal enum class Tab(val label: String) { Feed("动态"), Boards("版块"), Saved("收藏"), Account("我的") }

internal data class Navigation(
    val tab: Tab = Tab.Feed, val board: Board? = null, val topic: Topic? = null, val step: Int = 0,
    val filter: BoardFilter = BoardFilter(),
    val panel: CommunityFrame? = null,
) {
    val atRoot get() = topic == null && board == null && panel == null
}

internal class Reader(
    private val scope: CoroutineScope,
    private val repository: ForumRepository,
    records: LibraryStore,
    private val imageNamespace: String = Uuid.random().toString(),
    private val client: ForumClient? = null,
    private val expired: () -> Unit,
) {
    val viewer get() = client?.viewer
    val home = PageLoader<Home>(scope, repository, expired) { it as Home }
    val listing = PageLoader<Threads>(scope, repository, expired) { it as Threads }
    val reading = PageLoader<Reading>(scope, repository, expired) { it as Reading }
    private val route = MutableStateFlow(Navigation())
    private var previousOptions = emptyList<BoardOption>()
    fun options() = listing.state.value.value?.options ?: previousOptions
    val navigation = route.asStateFlow()
    private val warning = MutableStateFlow<Problem?>(null)
    val notice = warning.asStateFlow()
    val library = Library(scope, records, ::warn)
    val favorites = library.favorites
    val bookmarkProblem = library.problem
    val cached = repository.cached
    private val additions = MutableStateFlow<Set<Long>>(emptySet())
    val feedAdditions = additions.asStateFlow()
    private var sequence = 0
    val journey = ReadingJourney(scope, repository, reading, library, expired, ::warn) { topic ->
        route.value = route.value.copy(topic = topic, step = ++sequence)
    }

    init {
        home.open(PageKey.Home)
        scope.launch {
            // Only compare actual homepage entries. The site's numeric badge has no verified meaning.
            var previous: Set<Long>? = null
            home.state.mapNotNull { it.value?.feed }.distinctUntilChanged().collect { topics ->
                val ids = topics.mapTo(mutableSetOf()) { it.ref.id }
                additions.value = previous?.let { ids - it }.orEmpty()
                previous = ids
            }
        }
        scope.launch {
            try { repository.refreshIndex() } catch (e: Exception) { warn(e.problem()) }
        }
    }

    fun select(tab: Tab) {
        if (!route.value.atRoot) return
        route.value = Navigation(tab)
        if (tab == Tab.Saved || tab == Tab.Account) home.pause() else home.resume()
    }

    fun show(section: Section) = show(CommunityRoute(section))

    fun show(target: CommunityRoute) {
        val origin = route.value
        if ((origin.panel?.depth ?: 0) >= 20) return
        val frame = CommunityFrame(++sequence, target, origin, scope, repository, library, client, expired)
        if (origin.topic != null) journey.visitBoard(BoardOrigin(origin.board, null, origin.panel))
        home.pause()
        listing.pause()
        origin.panel?.cancel()
        route.value = origin.copy(topic = null, panel = frame, step = 0)
        frame.load()
    }

    fun open(board: Board) {
        home.pause()
        library.visit(board)
        previousOptions = emptyList()
        route.value = route.value.copy(board = board, filter = BoardFilter())
        listing.open(PageKey.Listing(board.id))
    }

    fun filterBy(filter: BoardFilter) {
        val current = route.value
        val board = current.board ?: return
        if (current.topic != null || current.filter == filter) return
        previousOptions = options()
        if (filter != BoardFilter() && previousOptions.none { it.filter == filter }) return
        route.value = current.copy(filter = filter)
        listing.open(PageKey.Listing(board.id, filter = filter))
    }

    fun followBoard(key: PageKey.Listing, label: String) {
        val current = route.value
        if (current.topic == null) return
        val board = home.state.value.value?.boards?.firstOrNull { it.id == key.boardId }
            ?: Board(key.boardId, label.take(100), "")
        val pages = listing.state.value
        val parent = pages.pages.firstOrNull { it.number == pages.focus }?.key as? PageKey.Listing
        journey.visitBoard(BoardOrigin(current.board, parent, current.panel))
        library.visit(board)
        previousOptions = emptyList()
        route.value = current.copy(topic = null, board = board, step = 0, filter = key.filter, panel = null)
        listing.open(key)
    }

    fun open(topic: Topic) = enter(topic, resume = false)
    fun resume(topic: Topic) = enter(topic, resume = true)

    private fun enter(topic: Topic, resume: Boolean) {
        route.value.panel?.cancel()
        if (route.value.board == null) home.pause() else listing.pause()
        journey.start(topic, resume)
    }

    fun back() {
        val current = route.value
        when {
            current.topic != null -> {
                if (journey.back()) return
                route.value = current.copy(topic = null, step = 0)
                if (current.panel == null) resumeParent(current)
            }
            current.panel != null -> {
                val frame = current.panel
                frame.cancel()
                val origin = frame.origin
                route.value = origin.copy(topic = null)
                if (origin.topic != null) journey.back(fromBoard = true)
                else if (origin.panel == null) resumeParent(origin)
            }
            current.board != null -> {
                val origin = journey.boardOrigin()
                listing.reset()
                previousOptions = emptyList()
                route.value = current.copy(board = origin?.parent, filter = origin?.page?.filter ?: BoardFilter(), panel = origin?.panel)
                if (origin != null) {
                    origin.parent?.let {
                        listing.open(origin.page ?: PageKey.Listing(it.id), paused = true)
                    }
                    journey.back(fromBoard = true)
                } else if (current.tab != Tab.Saved) home.resume()
            }
            else -> select(Tab.Feed)
        }
    }

    private fun resumeParent(parent: Navigation) {
        if (parent.board != null) listing.resume()
        else if (parent.tab == Tab.Feed || parent.tab == Tab.Boards) home.resume()
    }

    fun recoverOfflinePages() {
        reading.recoverOffline()
        listing.recoverOffline()
        home.recoverOffline()
    }
    fun dismiss() { warning.value = null }
    fun warn(problem: Problem) { warning.value = problem }
    fun toggle(topic: Topic) = library.toggle(topic)
    fun retryBookmarks() = library.reload()
    fun imageKey(address: String) = "$imageNamespace:$address"

    fun refreshEntry(topic: Topic) {
        val home = home.state.value.value
        val latest = listing.state.value.pages.topicRows().rows.map { it.item } +
            home?.let { it.feed + it.fresh + it.promoted }.orEmpty()
        journey.refreshEntry(latest.firstOrNull { it.ref.id == topic.ref.id } ?: topic)
    }
}
