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
import app.kf.domain.Draft
import app.kf.domain.Operation
import app.kf.domain.CommunityPage
import app.kf.domain.ForumQuery
import app.kf.domain.PostId
import app.kf.site.ForumClient
import app.kf.site.Signal
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlin.uuid.Uuid

internal enum class Tab(val label: String) { Feed("首页"), Boards("版块"), Messages("消息"), Account("我的"), Saved("收藏") }

internal val messageSections = listOf(Section.Inbox, Section.Outbox, Section.Tracking, Section.Mentions, Section.Scores)

internal data class Navigation(
    val tab: Tab = Tab.Feed, val board: Board? = null, val topic: Topic? = null, val step: Int = 0,
    val filter: BoardFilter = BoardFilter(),
    val panel: CommunityFrame? = null,
    val reviewOrigin: Navigation? = null,
) {
    val messageRoot get() = tab == Tab.Messages && panel?.origin?.panel == null && panel?.route?.section in messageSections
    val atRoot get() = topic == null && board == null && (panel == null || messageRoot)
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
    internal val trace get() = client?.trace
    fun enableTrace() = trace?.start(scope)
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
    val favoriteSync = FavoriteSync(scope, library, client, expired, ::warn)
    // A search or community panel can remain underneath the visible topic for Back.
    private fun readingSession() = journey.session?.takeIf { route.value.topic?.ref?.id == it.destination.topic.ref.id }
    val composer = Composer(scope, library, repository, client, expired, ::warn, favoriteSync::moved, ::readingSession) { target, verified, page, mailbox ->
        val current = route.value
        val profile = target.operation == Operation.Profile
        if (target.operation.post || profile) home.invalidate()
        if (current.board != null && (current.board.id == target.board || profile)) listing.invalidate()
        val key = verified?.page
        if (key != null && verified.post != null && target.operation != Operation.Edit) {
            val topic = current.topic?.takeIf { it.ref.id == key.topic.id }?.copy(ref = key.topic) ?: Topic(key.topic, "已发表的主题")
            listing.pause()
            home.pause()
            current.panel?.cancel()
            trace?.record(Signal.Locate)
            journey.startAt(topic, key, verified.post, page)
            if (page != null) trace?.record(if (reading.state.value.pages.any { it.data === page }) Signal.Applied else Signal.Ignored)
        } else if (current.topic != null && (current.topic.ref.id == target.topic?.id || profile)) {
            if (page != null) {
                trace?.record(Signal.Refresh)
                val applied = reading.accept(page)
                trace?.record(if (applied) Signal.Applied else Signal.Ignored)
            } else if (target.operation != Operation.Buy) reading.invalidate()
        }
        if (target.operation == Operation.Mail || target.operation == Operation.DeleteMail) {
            val affected = if (target.operation == Operation.Mail) setOf(Section.Outbox, Section.Tracking) else setOf(target.box)
            // Keep each mailbox's page and position. A hidden list refreshes on return only.
            (mailboxes.values + listOfNotNull(current.panel)).distinct().filter { it.route.section in affected }.forEach { frame ->
                if (mailbox != null && frame.route.section == mailbox.first && frame.route.page == 1) frame.replaceMailbox(mailbox.second)
                else {
                    frame.invalidateMailbox()
                    if (frame === current.panel) frame.load()
                }
            }
        } else if (target.operation == Operation.Claim || target.operation == Operation.Equip) {
            current.panel?.activityCompleted(target)
        } else if (target.operation in setOf(Operation.Folder, Operation.Favorite, Operation.Unfavorite)) {
            favoriteSync.refresh()
        } else if (current.panel?.route?.section in setOf(Section.Member, Section.Banned)) {
            current.panel?.load()
        }
    }
    val favorites = library.favorites
    val bookmarkProblem = library.problem
    val cached = repository.cached
    private val additions = MutableStateFlow<Set<Long>>(emptySet())
    val feedAdditions = additions.asStateFlow()
    private var sequence = 0
    private var libraryOrigin = Tab.Feed
    var historyFirst = false
        private set
    var libraryVisit = 0
        private set
    fun openLibrary(history: Boolean = false) {
        historyFirst = history
        libraryVisit++
        select(Tab.Saved)
    }
    private val mailboxes = mutableMapOf<Section, CommunityFrame>()
    private var selectedBox = Section.Inbox
    internal class SavedResults(val state: CommunityState, val index: Int, val offset: Int)
    private val savedResults = MutableStateFlow<SavedResults?>(null)
    val lastResults = savedResults.asStateFlow()
    fun reopenResults() { savedResults.value?.let {
        show(CommunityRoute(Section.Results), it.state.page)
        route.value.panel?.takeIf { frame -> frame.route.section == Section.Results }?.restore(it.state, it.index, it.offset)
    } }
    fun searchForum(query: ForumQuery, fresh: Boolean = false) {
        if (viewer == null || route.value.panel?.route?.section == Section.Results) return
        val last = savedResults.value?.state
        if (!fresh && last?.remote == query && last.issue == null) return reopenResults()
        library.rememberSearch(query.keyword)
        show(Section.Results)
        route.value.panel?.remote(query)
    }
    fun forgetSearches() { library.clearSearches(); savedResults.value = null }
    val journey = ReadingJourney(scope, repository, reading, library, expired, ::warn) { topic ->
        route.value = route.value.copy(topic = topic, step = ++sequence)
    }

    private val recovery = client?.takeIf { it.viewer != null }?.let { api ->
        OperationRecovery(scope, library, api, repository, {
            home.state.value.busy || reading.state.value.busy || listing.state.value.busy ||
                favoriteSync.state.value.busy || composer.state.value?.let { it.sending || it.loading } == true ||
                route.value.panel?.state?.value?.loading == true
        }, expired, composer::replyResolved, favoriteSync::moved, onDailyReward = { page ->
            route.value.panel?.showDailyReward(page)
        }) { page ->
            trace?.record(Signal.Refresh)
            val applied = reading.state.value.pages.any { it.key.cacheKey == page.source?.cacheKey } &&
                !reading.state.value.busy && reading.accept(page)
            trace?.record(if (applied) Signal.Applied else Signal.Ignored)
        }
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
        val old = route.value
        if (!old.atRoot || tab == old.tab) return
        if (tab == Tab.Saved) libraryOrigin = old.tab
        old.panel?.cancel()
        route.value = Navigation(tab)
        if (tab == Tab.Feed || tab == Tab.Boards) home.resume() else home.pause()
        if (tab == Tab.Messages && viewer != null) mailbox(selectedBox)
    }

    fun mailbox(section: Section) {
        val current = route.value
        if (!current.atRoot || current.tab != Tab.Messages || section !in messageSections || viewer == null) return
        if (current.panel?.route?.section == section) return
        current.panel?.cancel()
        selectedBox = section
        val frame = mailboxes.getOrPut(section) {
            CommunityFrame(++sequence, CommunityRoute(section), Navigation(Tab.Messages), scope, repository, library, client, expired)
        }
        route.value = Navigation(Tab.Messages, panel = frame)
        val state = frame.state.value
        if (frame.needsRefresh || state.page == null && state.issue == null) frame.load()
    }

    fun show(section: Section) = show(CommunityRoute(section))

    fun review(draft: Draft) {
        composer.close()
        val target = draft.target
        target.operation.activity?.let { show(if (target.operation == Operation.BuyItem) Section.Inventory else it); return }
        when (target.operation) {
            Operation.Favorite, Operation.Unfavorite, Operation.Folder, Operation.Move -> favoriteSync.refresh()
            Operation.Mail -> show(if (draft.saveCopy) Section.Outbox else Section.Tracking)
            Operation.DeleteMail -> show(CommunityRoute(target.box ?: Section.Inbox, page = target.page))
            Operation.Profile -> viewer?.let { show(CommunityRoute(Section.Member, app.kf.domain.MemberRef(it))) }
            Operation.New -> if (route.value.board?.id == target.board && route.value.panel == null && route.value.topic == null &&
                route.value.filter == BoardFilter() && listing.state.value.focus == 1) listing.refresh()
                else target.board?.let { id ->
                    val board = home.state.value.value?.boards?.firstOrNull { it.id == id } ?: Board(id, "发布版块", "")
                    val origin = route.value
                    origin.panel?.cancel()
                    if (origin.topic != null) journey.visitBoard(BoardOrigin(origin.board, null, origin.panel))
                    route.value = Navigation(origin.tab, reviewOrigin = origin)
                    open(board)
                }
            Operation.Transfer, Operation.Withdraw -> show(Section.Ledger)
            Operation.Rate, Operation.Recommend -> show(Section.Scores)
            Operation.Dispute -> show(CommunityRoute(Section.Scores, selector = "8"))
            Operation.Search, Operation.ByMember, Operation.MoreSearch -> show(Section.Local)
            Operation.Block -> show(Section.Banned)
            else -> target.topic?.let { ref ->
                val current = route.value.topic
                if (current?.ref?.id == ref.id) reading.refresh()
                else {
                    val topic = Topic(ref, draft.title.ifBlank { "查看原主题" })
                    if (current != null) journey.follow(app.kf.domain.PostLink(PageKey.Read(ref)), topic.title) else open(topic)
                }
            }
        }
    }

    fun openReply(topic: Topic, id: PostId) {
        val panel = route.value.panel ?: return
        if (id is PostId.Reply) panel.resolve(topic, id, ::warn) { key ->
            if (route.value.panel === panel) {
                panel.cancel()
                journey.startAt(topic.copy(ref = key.topic), key, id)
            }
        } else open(topic)
    }

    fun show(target: CommunityRoute, results: CommunityPage? = null) {
        val origin = route.value
        val parent = if (origin.topic == null && origin.panel?.route?.section == target.section &&
            target.section !in setOf(Section.Member, Section.Results, Section.Local)) origin.panel.origin else origin
        if ((parent.panel?.depth ?: 0) >= 20) { warn(Problem.Busy); return }
        val frame = CommunityFrame(++sequence, target, parent, scope, repository, library, client, expired)
        if (origin.messageRoot && parent.panel == null && target.section == selectedBox) mailboxes[selectedBox] = frame
        if (origin.topic != null) journey.visitBoard(BoardOrigin(origin.board, null, origin.panel))
        home.pause()
        listing.pause()
        origin.panel?.cancel()
        route.value = origin.copy(topic = null, panel = frame, step = 0)
        if (results != null) frame.results(results) else frame.load()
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
        journey.visitBoard(BoardOrigin(current.board, parent, current.panel, current.reviewOrigin))
        library.visit(board)
        previousOptions = emptyList()
        route.value = current.copy(topic = null, board = board, step = 0, filter = key.filter, panel = null, reviewOrigin = null)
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
                else if (current.panel.needsRefresh) current.panel.load()
            }
            current.messageRoot -> select(Tab.Feed)
            current.panel != null -> {
                val frame = current.panel
                if (frame.route.section == Section.Results && frame.state.value.page != null) {
                    savedResults.value = SavedResults(frame.state.value, frame.firstIndex, frame.firstOffset)
                }
                frame.cancel()
                val origin = frame.origin
                route.value = origin.copy(topic = null)
                if (origin.topic != null) journey.back(fromBoard = true)
                else if (origin.panel?.needsRefresh == true) origin.panel.load()
                // A cancelled or interrupted detail request may already have marked the message read.
                else if (frame.route.section == Section.Message &&
                    origin.panel?.route?.section == Section.Inbox && origin.panel.state.value.page?.rows?.any {
                        it.target == frame.route && it.refreshOnReturn
                    } == true) origin.panel.load()
                else if (origin.panel == null) resumeParent(origin)
            }
            current.board != null -> {
                listing.reset()
                previousOptions = emptyList()
                current.reviewOrigin?.let { saved ->
                    route.value = saved.copy(topic = null)
                    saved.board?.let { listing.open(PageKey.Listing(it.id, filter = saved.filter), paused = saved.panel != null || saved.topic != null) }
                    if (saved.topic != null) journey.back(fromBoard = true)
                    else if (saved.panel == null) resumeParent(saved)
                    return
                }
                val origin = journey.boardOrigin()
                route.value = current.copy(board = origin?.parent, filter = origin?.page?.filter ?: BoardFilter(), panel = origin?.panel,
                    reviewOrigin = origin?.reviewOrigin)
                if (origin != null) {
                    origin.parent?.let {
                        listing.open(origin.page ?: PageKey.Listing(it.id), paused = true)
                    }
                    journey.back(fromBoard = true)
                } else resumeParent(current)
            }
            current.tab == Tab.Saved -> select(libraryOrigin)
            else -> select(Tab.Feed)
        }
    }

    private fun resumeParent(parent: Navigation) {
        if (parent.board != null) listing.resume()
        else if (parent.tab == Tab.Feed || parent.tab == Tab.Boards) home.resume()
    }

    fun recoverOfflinePages() {
        recovery?.connected()
        reading.recoverOffline()
        listing.recoverOffline()
        home.recoverOffline()
    }
    fun dismiss() { warning.value = null }
    fun warn(problem: Problem) { warning.value = problem }
    fun toggle(topic: Topic) = favoriteSync.change(listOf(topic), topic.ref.id !in library.data.value.confirmedBookmarks)
    fun retryBookmarks() {
        library.reload()
        scope.launch {
            library.awaitWrites()
            if (library.problem.value == null) recovery?.storageRestored()
        }
    }
    fun imageKey(address: String) = "$imageNamespace:$address"

    fun refreshEntry(topic: Topic) {
        val home = home.state.value.value
        val latest = listing.state.value.pages.topicRows().rows.map { it.item } +
            home?.let { it.feed + it.fresh + it.promoted }.orEmpty()
        journey.refreshEntry(latest.firstOrNull { it.ref.id == topic.ref.id } ?: topic)
    }
}
