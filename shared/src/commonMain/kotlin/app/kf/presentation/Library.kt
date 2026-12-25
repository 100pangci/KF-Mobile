package app.kf.presentation

import app.kf.data.AccountData
import app.kf.data.Attempt
import app.kf.data.ImagePolicy
import app.kf.data.LibraryStore
import app.kf.data.ReadingPosition
import app.kf.domain.Board
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.domain.Draft
import app.kf.domain.ReplyCheck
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

    fun reload() = write { store.read().migrateDrafts() }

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

    fun rememberSearch(term: String) {
        if (term.isBlank()) return
        write { store.update { data ->
            if (!data.preferences.recordHistory) data else data.copy(searches = (listOf(term) + data.searches).distinct().take(12))
        } }
    }

    fun clearSearches() = write { store.update { it.copy(searches = emptyList()) } }

    fun visit(board: Board) = write { store.update { it.visit(board) } }
    fun pin(board: Board, pinned: Boolean) = write { store.update { it.pin(board, pinned) } }
    fun moveBoard(id: Long, direction: Int) = write { store.update { it.moveBoard(id, direction) } }
    fun removeRecent(id: Long) = write {
        store.update { data -> data.copy(recentBoards = data.recentBoards.filterNot { it.id == id }) }
    }

    fun removeBookmarks(ids: Set<Long>) = write {
        store.update { data -> data.withBookmarks(data.bookmarks.filterNot { it.ref.id in ids }) }
    }

    fun importTopics(topics: List<Topic>) = write {
        store.update { data -> data.withBookmarks((data.bookmarks + topics).distinctBy { it.ref.id }) }
    }

    suspend fun syncBookmarks(topics: List<Topic>, complete: Boolean) = lock.withLock {
        val updated = store.update { it.syncBookmarks(topics, complete) }
        profile.value = updated
        saved.value = updated.bookmarks
    }

    fun forget(id: Long?) = forgetTopics(id?.let { setOf(it) })

    fun forgetTopics(ids: Set<Long>?) {
        if (ids == null || pending?.topic?.ref?.id in ids) discard()
        write { store.update { it.forgetTopics(ids) } }
    }

    fun observed(topic: Topic, position: ReadingPosition, recording: Recording = Recording.Normal, onSettledPreview: () -> Unit = {}) {
        if (!profile.value.preferences.recordHistory || recording == Recording.AfterScroll) return
        if (pending?.topic?.ref?.id != topic.ref.id) flush()
        pending = Stop(topic, position, recording)
        timer?.cancel()
        timer = scope.launch {
            // A brief detour should not replace the source, but a long stop is a real visit.
            delay(if (recording == Recording.Preview) 5_000 else 750)
            if (recording == Recording.Preview) onSettledPreview()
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

    suspend fun awaitWrites() = lock.withLock { }

    suspend fun saveDraft(draft: Draft, remove: Boolean = false) = lock.withLock {
        require(draft.target.operation.writing && !draft.pending)
        val updated = store.update { data ->
            val rest = data.drafts.filterNot { it.target.key == draft.target.key }
            data.copy(drafts = if (remove) rest else listOf(draft) + rest)
        }
        profile.value = updated
    }

    suspend fun begin(attempt: Attempt, draft: Draft) = lock.withLock {
        profile.value = store.update { original ->
            val data = original.migrateDrafts()
            if (data.attempts.any { it.blocks(draft) }) throw app.kf.domain.ForumFailure(Problem.UserData)
            data.copy(attempts = data.attempts + attempt, drafts = data.drafts.filterNot { it.target.key == draft.target.key })
        }
    }

    /** Only add evidence to the original outstanding operation. Never recreate a resolved one. */
    suspend fun rememberReply(attempt: Attempt, check: ReplyCheck) = lock.withLock {
        val updated = attempt.copy(replyCheck = check)
        profile.value = store.update { data ->
            require(data.attempts.singleOrNull { it.id == attempt.id } == attempt)
            data.copy(attempts = data.attempts.map { if (it.id == attempt.id) updated else it })
        }
        updated
    }

    suspend fun finish(attempt: Attempt, rejected: Draft? = null, paid: Boolean = false) = lock.withLock {
        profile.value = store.update { original ->
            val data = original.migrateDrafts()
            check(data.attempts.singleOrNull { it.id == attempt.id }?.target == attempt.target)
            val remaining = data.attempts.filterNot { it.id == attempt.id }
            data.copy(attempts = if (paid) remaining + attempt.copy(paid = true) else remaining,
                drafts = if (rejected == null || !rejected.target.operation.writing) data.drafts
                else listOf(rejected) + data.drafts.filterNot { it.target.key == rejected.target.key })
        }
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
