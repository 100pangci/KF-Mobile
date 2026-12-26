package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.ForumClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CommunityState(
    val page: CommunityPage? = null, val loading: Boolean = false, val issue: Problem? = null,
    val query: LocalQuery? = null, val version: Int = 0,
    val limit: Int = 25,
    val remote: ForumQuery? = null, val wait: Int = 0, val pagingPaused: Boolean = false,
    val failedPage: SearchCursor? = null,
)

/** Requests only start on navigation, explicit refresh or search submission. */
internal class CommunityFrame(
    val key: Int, val route: CommunityRoute, val origin: Navigation,
    private val scope: CoroutineScope, private val repository: ForumRepository, private val library: Library,
    private val client: ForumClient?, private val expired: () -> Unit,
) {
    val depth: Int = (origin.panel?.depth ?: 0) + 1
    private val current = MutableStateFlow(CommunityState())
    val state = current.asStateFlow()
    private var request: Job? = null
    private var lookup: Job? = null
    private var generation = 0
    var keyword = ""
    var author = ""
    var forum = client?.viewer != null && route.member == null && route.section == Section.Local
    var area = SearchArea.All
    var firstIndex = 0
    var firstOffset = 0
    var needsRefresh = false
        private set

    fun invalidateMailbox() {
        check(route.section in messageSections)
        cancel()
        needsRefresh = true
    }

    fun replaceMailbox(page: CommunityPage) {
        check(route.section in setOf(Section.Outbox, Section.Tracking) && route.page == 1)
        cancel()
        needsRefresh = false
        current.value = CommunityState(page = page, version = current.value.version + 1)
    }

    fun results(page: CommunityPage) { current.value = CommunityState(page = page) }

    fun showDailyReward(page: CommunityPage) {
        val state = current.value
        if (route.section != Section.Growth || state.loading || !page.claimedToday ||
            state.page?.rows?.any { Target(Operation.Claim) in it.actions } != true) return
        current.value = state.copy(page = page, issue = null)
    }

    fun activityCompleted(target: Target) {
        if (route.section != target.operation.activity) return
        cancel()
        val state = current.value
        val page = state.page ?: return
        val rows = page.rows.map { row ->
            if (target !in row.actions) row
            else if (target.operation == Operation.Claim) Entry("本次奖励已领取")
            // This row's smelt control is stale too. Never submit it from the pre-equip snapshot.
            else Entry(row.title, "装备完毕")
        }
        current.value = state.copy(page = CommunityPage(page.title, page.detail, rows, page.tabs, page.next, page.previous),
            loading = false, version = state.version + 1)
    }
    fun restore(state: CommunityState, index: Int, offset: Int) {
        current.value = state.copy(loading = false, wait = 0, pagingPaused = state.pagingPaused || state.loading)
        firstIndex = index
        firstOffset = offset
    }
    fun append(page: CommunityPage) {
        val old = current.value
        val rows = (old.page?.rows.orEmpty() + page.rows).distinctBy { it.topic?.ref?.id to it.reply }
        current.value = old.copy(page = CommunityPage(rows = rows, detail = page.detail, searchNext = page.searchNext),
            issue = null, loading = false, failedPage = null, limit = old.limit + 25)
    }
    fun more() { current.value = current.value.let { it.copy(limit = it.limit + 25) } }

    fun resolve(topic: Topic, reply: PostId.Reply, warn: (Problem) -> Unit, open: (PageKey.Read) -> Unit) {
        if (current.value.loading || client == null) return
        // A reply lookup must not replace a search error, restart its request or interrupt its cooldown.
        val token = generation
        current.value = current.value.copy(loading = true)
        lookup = scope.launch {
            try {
                val key = client.resolveReply(topic.ref, reply)
                if (generation == token) open(key)
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                current.value = current.value.copy(loading = false)
                if (issue == Problem.Expired) expired() else warn(issue)
            }
        }
    }

    fun load() {
        if (current.value.loading) return
        when (route.section) {
            Section.Local -> if (!forum && (route.member != null || keyword.isNotBlank())) search(refresh = true)
            Section.Drafts, Section.Results -> Unit
            else -> launch(null) {
                val api = client ?: throw ForumFailure(Problem.UnknownOwner)
                val owner = api.viewer ?: throw ForumFailure(Problem.UnknownOwner)
                api.community(route).also { page ->
                    if (route.section == Section.Tracking && route.page == 1 && owner == api.viewer) {
                        val results = app.kf.site.matchTracking(api.recoveryRows(), page, owner, api.publicationRows())
                        if (results.isNotEmpty()) library.resolve(results)
                    }
                }
            }
        }
    }

    fun remote(query: ForumQuery, next: SearchCursor? = null) {
        val old = current.value
        if (route.section != Section.Results || old.loading || old.wait > 0 || client == null) return
        if (next != null && (old.page?.searchNext !== next || old.remote != query)) return
        cancel()
        val token = generation
        current.value = old.copy(loading = true, remote = query, issue = null, pagingPaused = false, failedPage = null)
        request = scope.launch {
            try {
                val result = client.search(query, next)
                if (token != generation) return@launch
                if (next == null) current.value = CommunityState(page = result, remote = query, version = old.version + 1)
                else append(result)
            } catch (e: Exception) {
                val problem = e.problem()
                if (token != generation) return@launch
                if (problem == Problem.Expired) expired()
                val wait = (e as? ForumFailure)?.waitSeconds ?: 0
                // A failed refresh can leave an older list on screen. Retry only the request that failed.
                current.value = current.value.copy(loading = false, issue = problem, wait = wait, failedPage = next)
                repeat(wait) {
                    delay(1000)
                    if (token != generation) return@launch
                    current.value = current.value.copy(wait = wait - it - 1)
                }
            }
        }
    }

    fun switchSearch(online: Boolean) {
        cancel()
        forum = online
        current.value = CommunityState()
    }

    fun search(refresh: Boolean = false) {
        val query = LocalQuery(keyword.trim(), area, route.member?.uid)
        if (query.term.isEmpty() && query.memberId == null) return
        if (!refresh && query.matches(current.value.query) && (current.value.loading || current.value.page != null)) return
        if (!refresh) library.rememberSearch(query.term)
        launch(query) {
            val topics = repository.search(query, library.data.value)
            CommunityPage(rows = topics.map { Entry(it.title, topic = it) })
        }
    }

    fun cancel() {
        generation++
        lookup?.cancel()
        lookup = null
        request?.cancel()
        request = null
        val old = current.value
        current.value = old.copy(loading = false, wait = 0, pagingPaused = old.pagingPaused || old.remote != null && old.loading)
    }

    private fun launch(query: LocalQuery?, action: suspend () -> CommunityPage) {
        cancel()
        val token = generation
        val old = current.value
        current.value = old.copy(loading = true, issue = null, query = query, page = if (query == null) old.page else null)
        request = scope.launch {
            try {
                val page = action()
                if (token == generation) {
                    needsRefresh = false
                    current.value = CommunityState(page, query = query, version = old.version + 1)
                }
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                if (issue == Problem.Expired) expired()
                current.value = current.value.copy(loading = false, issue = issue,
                    page = if (issue == Problem.Denied || issue == Problem.Expired) null else current.value.page)
            }
        }
    }
}
