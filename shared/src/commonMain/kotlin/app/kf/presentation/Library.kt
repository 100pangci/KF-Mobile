package app.kf.presentation

import app.kf.data.AccountData
import app.kf.data.ImagePolicy
import app.kf.data.LibraryStore
import app.kf.data.ReadingPosition
import app.kf.domain.Problem
import app.kf.domain.Topic
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock

/** One writer per account. A page arriving in the background never creates a visit. */
internal class Library(
    private val scope: CoroutineScope,
    private val store: LibraryStore,
    private val warn: (Problem) -> Unit,
) {
    private val lock = Mutex()
    private val profile = MutableStateFlow(AccountData(1))
    val data = profile.asStateFlow()
    private val images = MutableStateFlow(ImagePolicy.TextOnly)
    val imagePolicy = images.asStateFlow()
    private val saved = MutableStateFlow<List<Topic>>(emptyList())
    val favorites = saved.asStateFlow()
    private val failure = MutableStateFlow<Problem?>(null)
    val problem = failure.asStateFlow()
    private data class Stop(val topic: Topic, val position: ReadingPosition, val recording: Recording)
    private var pending: Stop? = null
    private var timer: Job? = null

    init { reload() }

    fun reload() = write { store.read() }

    fun toggle(topic: Topic) = write {
        store.set(topic, saved.value.none { it.ref.id == topic.ref.id })
    }

    fun setRecording(enabled: Boolean) {
        if (!enabled) discard()
        write { store.update { it.copy(preferences = it.preferences.copy(recordHistory = enabled)) } }
    }

    fun setImages(policy: ImagePolicy) = write {
        store.update { it.copy(preferences = it.preferences.copy(images = policy)) }
    }

    fun forget(id: Long?) {
        if (id == null || pending?.topic?.ref?.id == id) discard()
        write { store.update { it.forget(id) } }
    }

    fun observed(topic: Topic, position: ReadingPosition, recording: Recording = Recording.Normal) {
        if (!profile.value.preferences.recordHistory || recording == Recording.AfterScroll) return
        if (pending?.topic?.ref?.id != topic.ref.id) flush()
        pending = Stop(topic, position, recording)
        timer?.cancel()
        timer = scope.launch {
            // A brief detour should not replace the source, but a long stop is a real visit.
            delay(if (recording == Recording.Preview) 5_000 else 750)
            commit()
        }
    }

    private fun discard() {
        timer?.cancel()
        timer = null
        pending = null
    }

    fun flush() {
        if (pending?.recording == Recording.Preview) discard() else commit()
    }

    private fun commit() {
        val checkpoint = pending
        discard()
        val (topic, anchor, recording) = checkpoint ?: return
        val position = anchor.copy(updatedAt = Clock.System.now().toEpochMilliseconds())
        write {
            store.update { data ->
                // A detour may have become a visit while the original page was off screen.
                // Compare inside the writer, after any outstanding save has completed.
                val id = topic.ref.id
                if (recording == Recording.Returning && data.history.firstOrNull()?.topic?.ref?.id == id &&
                    data.positions[id]?.copy(updatedAt = anchor.updatedAt) == anchor) data
                else data.record(topic, position)
            }
        }
    }

    private fun write(operation: suspend () -> AccountData) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            lock.withLock {
                try {
                    val updated = operation()
                    profile.value = updated
                    images.value = updated.preferences.images
                    saved.value = updated.bookmarks
                    failure.value = null
                } catch (e: Exception) {
                    val issue = e.problem()
                    failure.value = issue
                    warn(issue)
                }
            }
        }
    }
}
