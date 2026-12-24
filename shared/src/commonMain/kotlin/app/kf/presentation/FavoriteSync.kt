package app.kf.presentation

import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.ForumClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class FavoriteState(
    val busy: Boolean = false, val problem: Problem? = null, val refreshed: Boolean = false,
    val tabs: List<Pair<String, CommunityRoute>> = emptyList(),
    val category: Long? = null, val subset: Set<Long>? = null,
)

/** The forum owns membership. Only an explicit user gesture enters change(). */
internal class FavoriteSync(private val scope: CoroutineScope, private val library: Library,
                            private val client: ForumClient?, private val expired: () -> Unit,
                            private val warn: (Problem) -> Unit) {
    private val current = MutableStateFlow(FavoriteState())
    val state = current.asStateFlow()

    fun refresh(category: Long? = null) = run(false) { api ->
        val page = api.community(CommunityRoute(Section.Favorites, id = category))
        if (category == null) apply(page) else {
            val topics = page.rows.mapNotNull { it.topic }
            library.syncBookmarks(topics, false)
            current.value = current.value.copy(category = category, subset = topics.mapTo(mutableSetOf()) { it.ref.id })
        }
    }

    fun change(topics: List<Topic>, add: Boolean) = run(true) { api ->
        library.awaitWrites()
        library.problem.value?.let { throw ForumFailure(it) }
        // Read before acting as well as after. A stale icon must never invert another client's change.
        apply(api.community(CommunityRoute(Section.Favorites)))
        for (topic in topics.distinctBy { it.ref.id }) {
            val id = topic.ref.id
            if ((id in library.data.value.confirmedBookmarks) == add) {
                if (!add) {
                    library.removeBookmarks(setOf(id))
                    library.awaitWrites()
                    library.problem.value?.let { throw ForumFailure(it) }
                }
                continue
            }
            val target = Target(if (add) Operation.Favorite else Operation.Unfavorite, topic = topic.ref)
            val form = api.prepare(target)
            val result = api.submit(form, Draft(target), Extras())
            if (result is Receipt.Rejected) throw ForumFailure(result.problem)
            form.verifiedFavorites?.let { apply(it) }
            if (result != Receipt.Confirmed) throw ForumFailure(Problem.Changed)
        }
    }

    private suspend fun apply(page: CommunityPage) {
        library.syncBookmarks(page.rows.mapNotNull { it.topic }, page.complete)
        current.value = current.value.copy(tabs = page.tabs, category = null, subset = null, refreshed = page.complete)
        if (!page.complete) throw ForumFailure(Problem.Changed)
    }

    private fun run(write: Boolean, action: suspend (ForumClient) -> Unit) {
        if (current.value.busy || client?.viewer == null) return
        current.value = current.value.copy(busy = true, problem = null)
        scope.launch {
            try { action(client) } catch (e: Exception) {
                val issue = e.problem()
                current.value = current.value.copy(problem = issue)
                if (issue == Problem.Expired) expired() else if (write) warn(issue)
            } finally { current.value = current.value.copy(busy = false) }
        }
    }
}
