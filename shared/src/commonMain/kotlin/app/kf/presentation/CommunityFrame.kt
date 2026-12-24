package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.domain.*
import app.kf.site.ForumClient
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class CommunityState(
    val page: CommunityPage? = null, val loading: Boolean = false, val issue: Problem? = null,
    val query: LocalQuery? = null, val version: Int = 0,
    val limit: Int = 25,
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
    private var generation = 0
    var keyword = ""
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

    fun results(page: CommunityPage) { current.value = CommunityState(page = page) }
    fun append(page: CommunityPage) {
        val old = current.value
        val rows = (old.page?.rows.orEmpty() + page.rows).distinctBy { it.topic?.ref?.id to it.reply }
        current.value = old.copy(page = CommunityPage(rows = rows, detail = page.detail, searchNext = page.searchNext),
            issue = null, limit = old.limit + 25)
    }
    fun more() { current.value = current.value.let { it.copy(limit = it.limit + 25) } }

    fun resolve(topic: Topic, reply: PostId.Reply, open: (PageKey.Read) -> Unit) {
        if (current.value.loading || client == null) return
        cancel()
        val token = generation
        current.value = current.value.copy(loading = true, issue = null)
        request = scope.launch {
            try {
                val key = client.resolveReply(topic.ref, reply)
                if (generation == token) open(key)
            } catch (e: Exception) {
                val issue = e.problem()
                if (token != generation) return@launch
                current.value = current.value.copy(loading = false, issue = issue)
                if (issue == Problem.Expired) expired()
            }
        }
    }

    fun load() {
        if (current.value.loading) return
        when (route.section) {
            Section.Local -> if (route.member != null || keyword.isNotBlank()) search(refresh = true)
            Section.Drafts, Section.Results -> Unit
            else -> launch(null) { client?.community(route) ?: throw ForumFailure(Problem.UnknownOwner) }
        }
    }

    fun search(refresh: Boolean = false) {
        val query = LocalQuery(keyword.trim(), area, route.member?.uid)
        if (query.term.isEmpty() && query.memberId == null) return
        if (!refresh && query.matches(current.value.query) && (current.value.loading || current.value.page != null)) return
        launch(query) {
            val topics = repository.search(query, library.data.value)
            CommunityPage(rows = topics.map { Entry(it.title, topic = it) })
        }
    }

    fun cancel() {
        generation++
        request?.cancel()
        request = null
        current.value = current.value.copy(loading = false)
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
