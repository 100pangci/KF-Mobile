package app.kf.data

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.kf.domain.*
import app.kf.domain.Target
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ReadingPosition(
    val page: Int, val floor: Int?, val paragraph: Int, val offset: Int, val updatedAt: Long,
    val post: PostId? = null, val entry: PageKey.Read? = null, val fraction: Float = 0f,
    val ordinal: Int = 0,
    val gap: Int = 0,
    val compactBar: Boolean = false,
) {
    fun furtherThan(other: ReadingPosition): Boolean {
        val samePost = post != null && post == other.post
        if (!samePost && floor != null && other.floor != null && floor != other.floor) return floor > other.floor
        if (!samePost && page != other.page) return page > other.page
        if (!samePost && ordinal != other.ordinal) return ordinal > other.ordinal
        return paragraph > other.paragraph || (paragraph == other.paragraph && fraction > other.fraction)
    }
}

@Serializable
internal data class Visit(val topic: Topic, val visitedAt: Long)

@Serializable
internal enum class ImagePolicy { OnDemand, Automatic, TextOnly }

@Serializable
internal data class AccountPreferences(val recordHistory: Boolean = true, val images: ImagePolicy = ImagePolicy.OnDemand)

/** Lives only in the encrypted account file. Never store the request, session or uploaded bytes. */
@Serializable
internal data class Attempt(val id: String, val target: Target, val creation: Draft? = null,
                            val price: Int? = null, val paid: Boolean = false, val packet: Boolean = false,
                            val replyCheck: ReplyCheck? = null,
                            val origin: String = "", val createdAt: Long? = null, val submittedAt: Long? = null,
                            val checkedAt: Long? = null, val state: ResultState = ResultState.Unknown,
                            val reason: String = "", val checks: Int = 0, val nextAt: Long = 0,
                            val archived: Boolean = false, val digest: String? = null, val evidenceId: String? = null,
                            val mailCheck: MailCheck? = null, val checksStopped: Boolean = false,
                            val faces: FaceProof? = null, val allocationOwner: Long? = null,
                            val checkingNow: Boolean = false, val superseded: Boolean = false,
                            val moveBefore: String? = null, val editOrder: Long = 0,
                            val moveInventory: String? = null, val partition: CategoryProgress? = null,
                            // Set only after rechecking the authenticated daily offer, never backfilled.
                            val dailyRewardOwner: Long? = null,
                            val moveOrder: Long = 0, val moveOwner: Long? = null,
                            val priorMoves: Set<String> = emptySet(), val editCheck: EditCheck? = null) {
    fun covers(other: Target): Boolean {
        if (target.operation != other.operation) return false
        if (target.operation == Operation.Buy) return target.topic != null && target.topic.id == other.topic?.id &&
            target.post != null && target.post == other.post
        return target.key == other.key
    }

    fun blocks(draft: Draft, extras: Extras = Extras()): Boolean {
        // Composing to the same recipient from their profile or from a blank form is one action.
        val mail = target.operation == Operation.Mail && draft.target.operation == Operation.Mail
        if (!covers(draft.target) && !mail) return false
        if (target.operation == Operation.Edit && superseded) return false
        if (target.operation == Operation.Buy) return true
        if (creation == null) return false
        if (target.operation.post) {
            if (creation.files != draft.files) return false
            if (digest?.startsWith("post-v1:") == true) {
                draft.intentDigest(extras, id)?.let { return digest == it }
            }
            // Legacy records and drafts awaiting re-selection have no comparable bytes.
            if (creation.submittedBody().trim() != draft.submittedBody().trim()) return false
            return creation.title.trim() == draft.title.trim()
        }
        return creation.body.trim() == draft.body.trim() && creation.title.trim() == draft.title.trim() &&
            creation.recipient.trim().equals(draft.recipient.trim(), ignoreCase = true)
    }

    override fun toString() = "Attempt(${target.operation})"
}

/** Only IDs already observed in the authenticated inventory. No saved address is ever requested. */
@Serializable
internal data class CategoryProgress(val binding: String, val siblings: Int, val seen: Set<Long>)

/** Per account. A refill starts once, either at exhaustion or when a due batch no
 * longer fits. Smaller batches can still use the balance without moving the deadline. */
@Serializable
internal data class RecoveryWindow(val remaining: Int = 4, val refillAt: Long = 0) {
    fun current(now: Long) = if (refillAt > 0 && now >= refillAt) RecoveryWindow() else this
    fun waiting(now: Long) = if (refillAt > 0) this else copy(refillAt = now + 300_000)
    fun charge(now: Long): RecoveryWindow {
        check(remaining in 1..4)
        return (if (remaining == 1) waiting(now) else this).copy(remaining = remaining - 1)
    }
}

/** Separate from all evictable page data. A newer schema must never be rewritten as an empty profile. */
@Serializable
internal data class AccountData(
    val version: Int,
    val bookmarks: List<Topic> = emptyList(),
    val positions: Map<Long, ReadingPosition> = emptyMap(),
    val history: List<Visit> = emptyList(),
    val boards: List<Board> = emptyList(),
    val preferences: AccountPreferences = AccountPreferences(),
    val furthest: Map<Long, ReadingPosition> = emptyMap(),
    val recentBoards: List<Board> = emptyList(),
    val drafts: List<Draft> = emptyList(),
    val searches: List<String> = emptyList(),
    val confirmedBookmarks: Set<Long> = emptySet(),
    val attempts: List<Attempt> = emptyList(),
    val historyOfActions: List<Attempt> = emptyList(),
    val readLimits: app.kf.site.ReadLimits = app.kf.site.ReadLimits(),
    val recoveryWindow: RecoveryWindow = RecoveryWindow(),
) {
    fun migrateDrafts(): AccountData {
        if (drafts.none { it.pending || !it.target.operation.writing } && attempts.none { it.origin.isEmpty() }) return reconcileLegacyEdits()
        val rows = attempts + drafts.mapIndexedNotNull { index, draft ->
            val op = draft.target.operation
            if (!draft.pending) null else Attempt("v11-$index-${draft.target.key}", draft.target,
                draft.copy(pending = false).takeIf { op.writing }, packet = op == Operation.New)
        }
        val active = mutableListOf<Attempt>()
        val history = historyOfActions.toMutableList()
        val known = history.associateBy { it.id }.toMutableMap()
        for (row in rows) {
            val prior = known[row.id]
            if (prior != null) {
                check(prior.target == row.target && prior.creation == row.creation && prior.price == row.price && prior.paid == row.paid && prior.replyCheck == row.replyCheck && prior.packet == row.packet)
                continue
            }
            known[row.id] = row
            val source = if (row.id.startsWith("v11-")) "1.1" else "1.2.0"
            when {
                row.origin.isNotEmpty() -> active += row
                row.target.operation.search -> history += row.copy(origin = source, state = ResultState.Query, archived = true)
                row.paid && row.target.operation == Operation.Buy -> history += row.copy(origin = source, state = ResultState.Refresh, reason = "付款已确认，只恢复正文")
                row.canRead() -> active += row.copy(origin = source, state = ResultState.Checking, reason = "等待只读核验")
                else -> active += row.copy(origin = source, state = ResultState.Unverifiable, reason = row.missingReason(), archived = true)
            }
        }
        return copy(drafts = drafts.filter { it.target.operation.writing && !it.pending }, attempts = active, historyOfActions = history).reconcileLegacyEdits()
    }

    fun recoverInterrupted(): AccountData {
        var result = this
        for (row in operations) {
            if (row.checkingNow) {
                result = result.replaceRecord(row, row.afterCheck())
                continue
            }
            if (row.state !in setOf(ResultState.Prepared, ResultState.Unknown) || row !in attempts) continue
            val after = when (row.state) {
                ResultState.Prepared -> row.copy(state = ResultState.NotSent, reason = "未进入发送阶段")
                ResultState.Unknown -> if (row.canRead()) row.copy(state = ResultState.Checking, reason = "发送中断，等待只读复查")
                    else row.copy(state = ResultState.Unverifiable, archived = true, reason = row.missingReason())
                else -> continue
            }
            result = result.replaceRecord(row, after)
        }
        return result
    }
    fun withBookmarks(topics: List<Topic>) = copy(bookmarks = topics,
        confirmedBookmarks = confirmedBookmarks.intersect(topics.map { it.ref.id }.toSet()))

    /** Old versions only wrote bookmarks. Never interpret those rows as permission to upload them. */
    fun syncBookmarks(topics: List<Topic>, complete: Boolean): AccountData {
        val ids = topics.mapTo(mutableSetOf()) { it.ref.id }
        val keep = bookmarks.filter { it.ref.id !in ids && (!complete || it.ref.id !in confirmedBookmarks) }
        return copy(bookmarks = topics.distinctBy { it.ref.id } + keep,
            confirmedBookmarks = if (complete) ids else confirmedBookmarks + ids)
    }

    fun record(topic: Topic, position: ReadingPosition): AccountData {
        if (!preferences.recordHistory) return this
        val id = topic.ref.id
        val max = furthest[id] ?: positions[id]
        return copy(
            history = listOf(Visit(topic, position.updatedAt)) + history.filterNot { it.topic.ref.id == id },
            positions = positions + (id to position),
            furthest = furthest + (id to if (max == null || position.furtherThan(max)) position else max),
        )
    }

    fun visit(board: Board) = if (!preferences.recordHistory) this else copy(
        recentBoards = (listOf(board) + recentBoards.filterNot { it.id == board.id }).take(8),
    )

    fun pin(board: Board, pinned: Boolean): AccountData {
        if (pinned == boards.any { it.id == board.id }) return this
        return copy(boards = if (pinned) boards + board else boards.filterNot { it.id == board.id })
    }

    fun moveBoard(id: Long, direction: Int): AccountData {
        val source = boards.indexOfFirst { it.id == id }
        val target = source + direction
        if (source < 0 || target !in boards.indices) return this
        return copy(boards = boards.toMutableList().apply { add(target, removeAt(source)) })
    }

    fun forgetTopics(ids: Set<Long>?) = if (ids == null) copy(
        history = emptyList(), positions = emptyMap(), furthest = emptyMap(), recentBoards = emptyList(),
    ) else copy(history = history.filterNot { it.topic.ref.id in ids }, positions = positions - ids, furthest = furthest - ids)
}

internal class AccountRecords(private val files: SecureFiles, private val slot: String?) : LibraryStore {
    private val mutex = Mutex()
    private val priority = MutableStateFlow<List<String>>(emptyList())

    fun preferredPages() = priority.value

    private fun remember(data: AccountData) {
        val recent = data.history.mapNotNull { visit ->
            data.positions[visit.topic.ref.id]?.entry?.takeIf { it.topic.id == visit.topic.ref.id }?.cacheKey
        }.take(16)
        priority.value = (recent + data.bookmarks.take(24).map { PageKey.Read(it.ref).cacheKey }).distinct()
    }

    private fun load(): AccountData {
        try {
            val bytes = files.readRecords(slot) ?: return AccountData(1)
            val data = Json.decodeFromString<AccountData>(bytes.decodeToString()).also { check(it.version == 1) }
            return data
        } catch (_: Exception) {
            throw ForumFailure(Problem.UserData)
        }
    }

    override suspend fun read(): AccountData = update { it }

    override suspend fun update(transform: (AccountData) -> AccountData) = mutex.withLock {
        storage {
            val original = load()
            val migrated = try { original.migrateDrafts() } catch (_: IllegalStateException) { throw ForumFailure(Problem.UserData) }
            val data = transform(migrated)
            check(data.version == 1)
            if (data == original) return@storage original.also(::remember)
            val bytes = Json.encodeToString(data).encodeToByteArray()
            files.writeRecords(slot, bytes)
            if (!bytes.contentEquals(files.readRecords(slot))) {
                files.writeRecords(slot, Json.encodeToString(original).encodeToByteArray())
                throw ForumFailure(Problem.Storage)
            }
            remember(data)
            data
        }
    }

    /** The caller has already authenticated the original v0.1 ticket against the live homepage. */
    suspend fun migrate(namespace: String) {
        checkNotNull(slot)
        val old = storage {
            BundledSQLiteDriver().open(files.legacyDatabasePath(namespace)).use { db ->
                db.prepare("SELECT id, data FROM bookmarks ORDER BY rowid DESC").use { sql ->
                    buildList {
                        while (sql.step()) {
                            val raw = files.openLegacy(sql.getBlob(1))
                            val topic = Json.decodeFromString<Topic>(raw.decodeToString())
                            check(topic.ref.id == sql.getLong(0))
                            add(topic)
                        }
                    }
                }
            }
        }
        if (old.isNotEmpty()) update { data ->
            data.withBookmarks((data.bookmarks + old).distinctBy { it.ref.id })
        }
    }
}
