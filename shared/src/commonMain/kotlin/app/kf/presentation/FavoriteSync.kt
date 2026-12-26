package app.kf.presentation

import app.kf.domain.*
import app.kf.data.Attempt
import app.kf.data.duplicate
import app.kf.domain.Target
import app.kf.data.nowMillis
import kotlin.uuid.Uuid
import app.kf.site.ForumClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job

internal data class FavoriteState(
    val busy: Boolean = false, val problem: Problem? = null, val refreshed: Boolean = false,
    val tabs: List<Pair<String, CommunityRoute>> = emptyList(),
    val category: Long? = null, val subset: Set<Long>? = null,
    val changing: Set<Long> = emptySet(), val processed: Int = 0, val stopping: Boolean = false,
)

/** The forum owns membership. Only an explicit user gesture enters change(). */
internal class FavoriteSync(private val scope: CoroutineScope, private val library: Library,
                            private val client: ForumClient?, private val expired: () -> Unit,
                            private val warn: (Problem) -> Unit) {
    private val current = MutableStateFlow(FavoriteState())
    val state = current.asStateFlow()

    private var sync: Job? = null
    private var fullSync = false

    fun moved(topic: Long, destination: Long, all: CommunityPage) {
        val state = current.value
        val selected = state.category?.takeIf { id -> all.tabs.any { it.second.id == id } }
        val subset = state.subset?.takeIf { selected != null }?.let { if (selected == destination) it + topic else it - topic }
        current.value = state.copy(tabs = all.tabs, category = selected, subset = subset, refreshed = true)
    }

    fun refresh(category: Long? = null) {
        if (current.value.busy || client?.viewer == null) return
        fullSync = category == null
        sync = run(emptySet()) { api ->
            val page = api.community(CommunityRoute(Section.Favorites, id = category))
            if (category == null) apply(page) else {
                val topics = page.rows.mapNotNull { it.topic }
                library.syncBookmarks(topics, false)
                current.value = current.value.copy(category = category, subset = topics.mapTo(mutableSetOf()) { it.ref.id })
            }
        }
    }

    fun stop() {
        if (current.value.changing.size > 1) current.value = current.value.copy(stopping = true)
    }

    fun change(topics: List<Topic>, add: Boolean) {
        if (current.value.changing.isNotEmpty() || topics.isEmpty() || client?.viewer == null) return
        val waiting = sync?.takeIf { it.isActive }
        val reuse = waiting != null && fullSync && add
        val distinct = topics.distinctBy { it.ref.id }
        run(distinct.mapTo(mutableSetOf()) { it.ref.id }) { api ->
            waiting?.join()
            // A failed in-flight sync also stops changes that need their own removal forms.
            if (waiting != null) current.value.problem?.let { throw ForumFailure(it) }
            library.awaitWrites()
            library.problem.value?.let { throw ForumFailure(it) }
            val inventory = if (reuse) null else api.inventory(if (add) emptyList() else distinct.map { it.ref })
            inventory?.let { apply(it.page) }
            val unchecked = mutableSetOf<Long>()
            suspend fun verify(): Boolean {
                if (unchecked.isEmpty()) return true
                apply(api.inventory().page)
                if (unchecked.any { (it in library.data.value.confirmedBookmarks) != add }) return false
                unchecked.clear()
                return true
            }
            for ((index, topic) in distinct.withIndex()) {
                if (current.value.stopping) break
                val id = topic.ref.id
                if ((id in library.data.value.confirmedBookmarks) != add) {
                    val target = Target(if (add) Operation.Favorite else Operation.Unfavorite, topic = topic.ref)
                    if (library.data.value.duplicate(Draft(target), Extras()) != null) {
                        current.value = current.value.copy(processed = index + 1)
                        continue
                    }
                    var intent: Attempt? = null
                    val accepted = try {
                        api.changeBookmark(topic.ref, add, inventory?.removals?.get(id), beforeSend = { draft ->
                            val row = Attempt(Uuid.random().toString(), draft.target, origin = "1.2.1",
                                createdAt = nowMillis(), submittedAt = nowMillis())
                            library.begin(row, draft)
                            intent = row
                        }) { current.value.stopping }.also { intent?.let { row -> library.finish(row, Receipt.Unknown) } }
                    } catch (e: ForumFailure) {
                        intent?.let { row -> library.finish(row, if (e.problem in setOf(Problem.Denied, Problem.Busy, Problem.Verification))
                            Receipt.Rejected(e.problem) else Receipt.Unknown) }
                        if (e.problem in setOf(Problem.Busy, Problem.Expired, Problem.Verification)) throw e
                        if (intent != null && e.problem in setOf(Problem.Offline, Problem.Unexpected, Problem.Changed)) return@run
                        verify()
                        throw e
                    }
                    if (!accepted && current.value.stopping) {
                        apply(api.inventory().page)
                        return@run
                    }
                    unchecked += id
                    if (!accepted && !verify()) return@run
                } else if (!add) {
                    library.removeBookmarks(setOf(id))
                    library.awaitWrites()
                    library.problem.value?.let { throw ForumFailure(it) }
                }
                current.value = current.value.copy(processed = index + 1)
            }
            verify()
        }
    }

    private suspend fun apply(page: CommunityPage) {
        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
        current.value = current.value.copy(tabs = page.tabs, category = null, subset = null, refreshed = page.complete)
        if (!page.complete) throw ForumFailure(Problem.Changed)
    }

    private fun run(ids: Set<Long>, action: suspend (ForumClient) -> Unit): Job {
        current.value = current.value.copy(busy = true, problem = null, changing = ids, processed = 0, stopping = false)
        return scope.launch {
            try { action(checkNotNull(client)) } catch (e: Exception) {
                val issue = e.problem()
                current.value = current.value.copy(problem = issue)
                if (issue == Problem.Expired) expired() else if (ids.isNotEmpty()) warn(issue)
            } finally {
                if (ids.isNotEmpty() || current.value.changing.isEmpty()) current.value = current.value.copy(
                    busy = false, changing = emptySet(), stopping = false)
            }
        }
    }
}
