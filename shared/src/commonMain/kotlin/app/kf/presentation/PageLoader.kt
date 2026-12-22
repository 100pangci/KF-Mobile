package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class Load<T>(
    val value: T? = null,
    val busy: Boolean = false,
    val appending: Boolean = false,
    val problem: Problem? = null,
)

internal fun Exception.problem(): Problem = when (this) {
    is CancellationException -> throw this
    is ForumFailure -> problem
    else -> Problem.Unexpected
}

internal class PageLoader<T : ForumPage>(
    private val scope: CoroutineScope,
    private val repository: ForumRepository,
    private val expired: () -> Unit,
    private val combine: (T?, ForumPage) -> T,
) {
    private val current = MutableStateFlow(Load<T>())
    val state = current.asStateFlow()
    private var job: Job? = null
    private var first: PageKey? = null
    private var failed: PageKey? = null

    fun open(key: PageKey) {
        reset()
        first = key
        request(key)
    }

    fun reset() {
        job?.cancel()
        job = null
        first = null
        failed = null
        current.value = Load()
    }

    fun refresh() { first?.let { request(it, force = true) } }
    fun retry() { failed?.let { request(it, force = true) } }
    fun more(key: PageKey?) {
        if (key != null && failed == null) request(key)
    }

    private fun request(key: PageKey, force: Boolean = false) {
        if (job?.isActive == true) return
        val append = key != first
        val previous = current.value.value
        failed = null
        current.value = Load(previous, busy = true, appending = append)
        job = scope.launch {
            try {
                repository.pages(key, force, includeCached = !force || previous == null).collect { page ->
                    val merged = combine(if (append) previous else null, page)
                    current.value = Load(merged, busy = true, appending = append)
                }
                current.value = Load(current.value.value)
            } catch (e: Exception) {
                val issue = e.problem()
                failed = key
                current.value = Load(current.value.value, appending = append, problem = issue)
                if (issue == Problem.Expired) expired()
            }
        }
    }
}
