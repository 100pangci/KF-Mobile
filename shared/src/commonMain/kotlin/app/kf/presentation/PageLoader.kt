package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal data class LoadedPage<out T : ForumPage>(val key: PageKey, val data: T, val savedAt: Long) {
    val number get() = key.page
}

/** Only content pages occupy the window. A failed request at either edge must not evict good data. */
internal data class Load<out T : ForumPage>(
    val pages: List<LoadedPage<T>> = emptyList(),
    val focus: Int = 1,
    val previous: PageKey? = null,
    val next: PageKey? = null,
    val loading: Set<Int> = emptySet(),
    val failures: Map<Int, Problem> = emptyMap(),
) {
    val value get() = pages.firstOrNull { it.number == focus }?.data
    val busy get() = loading.isNotEmpty()
    val problem get() = failures[focus]
}

internal fun Exception.problem(): Problem = when (this) {
    is CancellationException -> throw this
    is ForumFailure -> problem
    else -> Problem.Unexpected
}

private fun Problem.blocksAutomaticRequests() = this == Problem.Busy || this == Problem.Verification

/** Owned by one Reader on the UI dispatcher. The repository owns shared network flights. */
internal class PageLoader<T : ForumPage>(
    private val scope: CoroutineScope,
    private val repository: ForumRepository,
    private val expired: () -> Unit,
    private val decode: (ForumPage) -> T,
) {
    private val current = MutableStateFlow(Load<T>())
    val state = current.asStateFlow()
    private var entry: PageKey? = null
    private var focus = 1
    private var visible = 1..1
    private var active = false
    private var retryOnResume = false
    private var invalidated = false
    private var throttled = false
    private var pages = emptyList<LoadedPage<T>>()
    private class Request(val key: PageKey, val job: Job)
    private val requests = mutableMapOf<Int, Request>()
    private val failures = mutableMapOf<Int, Problem>()
    // Older cached pages have no backward link. Remember only routes that we actually opened.
    private val visited = linkedMapOf<Int, PageKey>()

    fun open(key: PageKey, validate: Boolean = false, paused: Boolean = false, verified: ForumPage.Reading? = null) {
        reset()
        entry = key
        focus = key.page
        visible = key.page..key.page
        active = !paused
        if (paused) publish() else if (verified == null || !accept(verified)) request(key, force = validate)
    }

    /** A write has already fetched this page. Retain the other pages and the active viewport. */
    fun accept(page: ForumPage.Reading): Boolean {
        val key = page.source ?: return false
        val root = entry as? PageKey.Read ?: return false
        if (key.topic.id != root.topic.id || keyAt(key.page) == null) return false
        cancel(key.page)
        failures.remove(key.page)
        replace(LoadedPage(key, decode(page), kotlin.time.Clock.System.now().toEpochMilliseconds()))
        return true
    }

    fun reset() {
        pause()
        entry = null
        retryOnResume = false
        invalidated = false
        throttled = false
        pages = emptyList()
        failures.clear()
        visited.clear()
        current.value = Load()
    }

    fun pause() {
        active = false
        val old = requests.values.toList()
        requests.clear()
        old.forEach { it.job.cancel() }
        publish()
    }

    fun resume() {
        active = true
        if (invalidated) invalidate()
        if (pages.isEmpty() && failures.isEmpty()) entry?.let { request(it) }
        if (retryOnResume) {
            retryOnResume = false
            recoverOffline()
        }
    }

    /** Expanded pinned topics can put a later page ahead of the first ordinary topic. */
    fun viewport(first: Int, range: IntRange = first..first) {
        if (!active || first !in range || range.first !in loadedRange() || range.last !in loadedRange()) return
        if (focus == first && visible == range) return
        focus = first
        visible = range
        // Reversing direction may make an outstanding append farther away than the pages it
        // would displace. Drop the subscription before it can push the viewport out of the window.
        for (number in requests.keys.filter { distance(it) > RADIUS }) cancel(number)
        pages = pages.filter { distance(it.number) <= RADIUS }
        publish()
    }

    fun refresh() { keyAt(focus)?.let { request(it, force = true) } }

    fun invalidate(page: Int = focus) {
        invalidated = !active
        if (!active || throttled) return
        val key = keyAt(page) ?: keyAt(focus) ?: return
        cancel(key.page)
        request(key, force = true)
    }
    fun retry() = retry(focus)

    fun retry(page: Int) {
        if (page in failures) keyAt(page)?.let { request(it, force = true) }
    }

    fun recoverOffline() {
        if (throttled) return
        val page = failures.filterValues { it == Problem.Offline }.keys.minByOrNull(::distance) ?: return
        if (active) retry(page) else retryOnResume = true
    }

    fun previous() = extend(current.value.previous)
    fun next() = extend(current.value.next)

    /** Permission can also be revoked while renewing the topic entry outside this loader. */
    fun deny(key: PageKey.Read) {
        if ((entry as? PageKey.Read)?.topic?.id != key.topic.id) return
        reset()
        active = true
        entry = key
        focus = key.page
        visible = focus..focus
        failures[focus] = Problem.Denied
        publish()
    }

    fun prefetch(backwards: Boolean) {
        val load = current.value
        if (load.busy || throttled) return
        val target = (if (backwards) load.previous else load.next) ?: return
        if (distance(target.page) > RADIUS || visible.last - visible.first + 1 >= CAPACITY) return
        if (pages.size == CAPACITY) {
            val opposite = if (backwards) pages.last() else pages.first()
            if (distance(target.page) > distance(opposite.number)) return
        }
        extend(target, prefetch = true)
    }

    /** A user-requested boundary check stops after these two pages, or at the first error. */
    fun recheck(right: Int) {
        val left = pages.firstOrNull { it.number == right - 1 } ?: return
        if (right !in loadedRange() || requests.isNotEmpty()) return
        request(left.key, force = true) {
            val refreshed = pages.firstOrNull { it.number == right - 1 } ?: return@request
            if (right in loadedRange()) (adjacent(refreshed, 1) ?: keyAt(right))?.let { request(it, force = true) }
        }
    }

    private fun extend(target: PageKey?, prefetch: Boolean = false) {
        if (target != null && target.page !in failures) request(target, prefetch = prefetch)
    }

    private fun cancel(number: Int) { requests.remove(number)?.job?.cancel() }

    private fun loadedRange() = if (pages.isEmpty()) IntRange.EMPTY else pages.first().number..pages.last().number

    private fun distance(page: Int) = abs(page - page.coerceIn(visible))

    private fun keyAt(number: Int): PageKey? = when {
        pages.isEmpty() -> entry?.takeIf { it.page == number }
        else -> pages.firstOrNull { it.number == number }?.key
            ?: current.value.previous?.takeIf { it.page == number }
            ?: current.value.next?.takeIf { it.page == number }
    }

    private fun adjacent(page: LoadedPage<T>, delta: Int): PageKey? {
        val candidate = if (delta < 0) page.data.previous ?: visited[page.number - 1] else page.data.next
        if (candidate == null || candidate.page < 1 || candidate.page - page.number != delta) return null
        val matches = when (val root = entry) {
            is PageKey.Read -> candidate is PageKey.Read && root.topic.id == candidate.topic.id
            is PageKey.Listing -> candidate is PageKey.Listing && root.sameList(candidate)
            else -> false
        }
        return candidate.takeIf { matches }
    }

    private fun publish() {
        val before = pages.firstOrNull()?.let { adjacent(it, -1) }
        val after = pages.lastOrNull()?.let { adjacent(it, 1) }
        val range = loadedRange()
        fun retained(n: Int) = n in range || n == before?.page || n == after?.page ||
            (pages.isEmpty() && n == entry?.page)
        failures.keys.removeAll { !retained(it) }
        val obsolete = requests.filter { (n, request) ->
            !retained(n) || (n == before?.page && request.key != before) ||
                (n == after?.page && request.key != after)
        }
        obsolete.keys.forEach(::cancel)
        current.value = Load(pages, focus, before, after, requests.keys.toSet(), failures.toMap())
    }

    private fun replace(page: LoadedPage<T>) {
        val number = page.number
        visited.remove(number)
        visited[number] = page.key
        if (visited.size > ROUTES) visited.remove(visited.keys.first())
        val updated = (pages.filterNot { it.number == number } + page).sortedBy { it.number }
        pages = if (updated.size <= CAPACITY) updated else {
            val first = updated.first().number
            val last = updated.last().number
            // A manual edge tap can advance even when all five unusually short pages fit on screen.
            val dropFirst = number == last
            val removed = if (dropFirst) first else last
            cancel(removed)
            if (dropFirst) updated.drop(1) else updated.dropLast(1)
        }
        val range = loadedRange()
        focus = focus.coerceIn(range)
        visible = visible.first.coerceIn(range)..visible.last.coerceIn(range)
        publish()
    }

    private fun request(key: PageKey, force: Boolean = false, prefetch: Boolean = false, onSuccess: (() -> Unit)? = null) {
        val number = key.page
        if (!active || number in requests) return
        val includeCached = number !in loadedRange()
        // Keep a rate limit or verification challenge in effect even after edge eviction. Only a
        // successful user action started after that response may resume automatic requests.
        val manualAfterLimit = throttled
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val token = coroutineContext.job
            try {
                repository.snapshots(key, force, includeCached, prefetch).collect { snapshot ->
                    if (requests[number]?.job === token) replace(LoadedPage(key, decode(snapshot.page), snapshot.savedAt))
                }
            } catch (e: Exception) {
                val issue = e.problem()
                if (requests[number]?.job === token) {
                    if (issue == Problem.Denied && key is PageKey.Read) {
                        deny(key)
                        return@launch
                    }
                    failures[number] = issue
                    if (issue.blocksAutomaticRequests()) throttled = true
                    if (issue == Problem.Expired) expired()
                }
            } finally {
                if (requests[number]?.job === token) {
                    requests.remove(number)
                    publish()
                    if (token.isActive && number !in failures) {
                        if (manualAfterLimit && failures.values.none { it.blocksAutomaticRequests() }) throttled = false
                        onSuccess?.invoke()
                    }
                }
            }
        }
        requests[number] = Request(key, job)
        failures.remove(number)
        publish()
        job.start()
    }

    companion object {
        private const val RADIUS = 2
        const val CAPACITY = 2 * RADIUS + 1
        private const val ROUTES = 240
    }
}
