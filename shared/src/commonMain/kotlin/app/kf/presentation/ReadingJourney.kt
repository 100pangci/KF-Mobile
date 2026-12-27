package app.kf.presentation

import app.kf.data.ForumRepository
import app.kf.data.ReadingPosition
import app.kf.domain.*
import app.kf.domain.ForumPage.Reading
import app.kf.domain.PageKey.Read
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.single
import kotlinx.coroutines.launch
import kotlin.math.abs

internal data class Destination(
    val topic: Topic, val key: Read, val position: ReadingPosition? = null, val atEnd: Boolean = false,
)

internal enum class Recording { Normal, Preview, Returning, AfterScroll }

internal class ReadingSession(val destination: Destination, var recording: Recording) {
    val original = MutableStateFlow<Long?>(null)
    val compactBar = MutableStateFlow(destination.position?.compactBar == true)
    val visibleFloor = MutableStateFlow(destination.position?.floor)
    var last: ReadingPosition? = null
    var moved = false
    var movement = 0L
        private set
    fun userMoved() {
        movement++
        moved = true
        recording = Recording.Normal
    }
    var corrected = false
    val message = MutableStateFlow<String?>(null)
}

internal data class Landing(val row: PageRow<Post>, val exact: Boolean)
internal data class BoardOrigin(val parent: Board?, val page: PageKey.Listing?, val panel: CommunityFrame? = null,
                                val reviewOrigin: Navigation? = null)

internal fun List<PageRow<Post>>.locate(position: ReadingPosition): Landing? {
    if (position.post != null) firstOrNull { it.item.id == position.post }?.let { return Landing(it, true) }
    val floor = position.floor
    if (floor != null) {
        val numbered = filter { it.item.number == floor }
        numbered.singleOrNull()?.let { return Landing(it, position.post == null || it.item.id == null) }
        filter { it.item.number != null }.minByOrNull { abs(it.item.number!! - floor) }?.let { return Landing(it, false) }
    }
    val local = filter { it.page == position.page }
    return (local.getOrNull(position.ordinal) ?: local.lastOrNull() ?: firstOrNull())?.let { Landing(it, false) }
}

/** The return stack holds locations, never page bodies. Only explicit user actions search the cache. */
internal class ReadingJourney(
    private val scope: CoroutineScope,
    private val repo: ForumRepository,
    private val loader: PageLoader<Reading>,
    private val library: Library,
    private val expired: () -> Unit,
    private val warn: (Problem) -> Unit,
    private val navigate: (Topic) -> Unit,
) {
    private data class ReturnPoint(val destination: Destination, val recording: Recording, val board: BoardOrigin?)
    private val stack = ArrayDeque<ReturnPoint>()
    private var lookup: Job? = null
    private val finding = MutableStateFlow(false)
    val searching = finding.asStateFlow()
    var session: ReadingSession? = null
        private set

    fun start(topic: Topic, resume: Boolean) {
        while (stack.isNotEmpty() && stack.last().board == null) stack.removeLast()
        val anchor = if (resume) library.data.value.positions[topic.ref.id] else null
        val route = anchor?.entry?.takeIf { it.topic.id == topic.ref.id && it.page == anchor.page && it.page > 0 }
        if (anchor != null && anchor.page != 1 && route == null) {
            open(Destination(topic, Read(topic.ref)), Recording.AfterScroll)
            session?.message?.value = "上次的页入口不完整，已打开主题首页"
        } else open(Destination(topic, route ?: Read(topic.ref), anchor), validate = anchor != null)
    }

    fun startAt(topic: Topic, key: Read, post: PostId, verified: Reading? = null) {
        if (verified != null && session != null) rememberSource()
        else while (stack.isNotEmpty() && stack.last().board == null) stack.removeLast()
        open(Destination(topic, key, ReadingPosition(key.page, null, -1, 0, 0, post, key)), Recording.Preview, verified = verified)
    }

    private fun open(destination: Destination, recording: Recording = Recording.Normal, validate: Boolean = false, verified: Reading? = null) {
        check(destination.key.topic.id == destination.topic.ref.id)
        lookup?.cancel()
        finding.value = false
        library.flush()
        val active = ReadingSession(destination, recording)
        session = active
        if (destination.key.page > 1) scope.launch {
            try {
                val first = repo.cachedReading(destination.topic.ref.id, 1)
                if (active === session && active.original.value == null) {
                    active.original.value = first?.posts?.singleOrNull { it.id == PostId.Original }?.authorId
                }
            } catch (e: Exception) { e.problem() }
        }
        loader.open(destination.key, validate, verified = verified)
        navigate(destination.topic)
    }

    private fun leave() {
        lookup?.cancel()
        finding.value = false
        library.flush()
        session = null
        loader.reset()
    }

    fun visitBoard(origin: BoardOrigin) {
        rememberSource(origin)
        leave()
    }

    fun boardOrigin(): BoardOrigin? = stack.lastOrNull()?.board

    fun back(fromBoard: Boolean = false): Boolean {
        if (stack.isEmpty() || (boardOrigin() != null && !fromBoard)) {
            leave()
            return false
        }
        val point = stack.removeLast()
        open(point.destination, point.recording)
        // Returning to the original page after a moved reply must not redirect again.
        session?.corrected = true
        return true
    }

    fun observe(owner: ReadingSession, position: ReadingPosition, userMoved: Boolean) {
        if (owner !== session || position.entry?.topic?.id != owner.destination.topic.ref.id ||
            position.entry.page != position.page || loader.state.value.problem == Problem.Denied) return
        if (userMoved) owner.userMoved()
        if (position == owner.last) return
        owner.last = position
        owner.visibleFloor.value = position.floor
        // A pasted link has no title until the selected page has been parsed.
        val topic = owner.destination.topic
        val title = loader.state.value.pages.firstOrNull { it.key == position.entry }?.data?.title
        val visit = if (title.isNullOrBlank() || title == topic.title) topic else topic.copy(title = title)
        library.observed(visit, position, owner.recording) {
            // A later nested jump must return to this now-established stop, even on immediate backgrounding.
            if (session === owner && owner.recording == Recording.Preview) owner.recording = Recording.Normal
        }
    }

    private fun rememberSource(board: BoardOrigin? = null) {
        val current = session ?: return
        val position = (current.last ?: current.destination.position)?.copy(compactBar = current.compactBar.value)
        val source = current.destination.copy(key = position?.entry ?: current.destination.key, position = position,
            atEnd = position == null && current.destination.atEnd)
        if (stack.size == 24) stack.removeFirst()
        val onReturn = when (current.recording) {
            Recording.Normal, Recording.Returning -> Recording.Returning
            else -> current.recording
        }
        stack.addLast(ReturnPoint(source, onReturn, board))
    }

    private fun jump(destination: Destination, recording: Recording = Recording.Preview) {
        if (session == null) return
        rememberSource()
        open(destination, recording)
    }

    private fun search(action: suspend (ReadingSession) -> Unit) {
        val current = session ?: return
        if (finding.value) return
        finding.value = true
        lookup = scope.launch {
            try { action(current) } catch (e: Exception) {
                val issue = e.problem()
                if (session === current) {
                    when (issue) {
                        Problem.Expired -> expired()
                        Problem.Denied -> loader.deny(current.destination.key)
                        else -> warn(issue)
                    }
                }
            } finally { if (current === session) finding.value = false }
        }
    }

    private fun known(topic: Topic): Map<Int, Read> = buildMap {
        val id = topic.ref.id
        put(1, Read(topic.ref))
        for (page in loader.state.value.pages.sortedBy { it.savedAt }) {
            val data = page.data
            for (key in data.links + listOfNotNull(data.previous, data.next)) if (key.topic.id == id) put(key.page, key)
        }
        for (page in loader.state.value.pages) (page.key as? Read)?.takeIf { it.topic.id == id }?.let { put(it.page, it) }
    }

    fun knownPages(): Set<Int> {
        val topic = session?.destination?.topic ?: return emptySet()
        return known(topic).keys + repo.cachedNumbers(topic.ref.id)
    }

    suspend fun tryNearby(owner: ReadingSession, position: ReadingPosition): Boolean {
        if (owner.corrected || owner.moved || position.post == null) return false
        owner.corrected = true
        val topic = owner.destination.topic
        try {
            for (n in listOf(position.page - 1, position.page + 1)) {
                val page = repo.cachedReading(topic.ref.id, n) ?: continue
                val post = page.posts.singleOrNull { it.id == position.post } ?: continue
                val key = page.source ?: cachedKey(topic, n) ?: continue
                if (owner !== session || owner.moved) return false
                jump(Destination(topic, key, position.copy(page = n, entry = key, floor = post.number)), Recording.AfterScroll)
                session?.corrected = true
                session?.message?.value = "原回复已移至第 $n 页"
                return true
            }
        } catch (e: Exception) { warn(e.problem()) }
        return false
    }

    private suspend fun cachedKey(topic: Topic, page: Int): Read? {
        val cached = repo.cachedReading(topic.ref.id, page) ?: return null
        if (cached.source != null) return cached.source
        if (page == 1) return Read(topic.ref)
        return repo.cachedReading(topic.ref.id, page - 1)?.next?.takeIf { it.page == page && it.topic.id == topic.ref.id }
    }

    fun page(number: Int) = search { owner ->
        val topic = owner.destination.topic
        val key = known(topic)[number] ?: cachedKey(topic, number)
        if (key == null) owner.message.value = "没有第 $number 页的可靠入口"
        else jump(Destination(topic, key))
    }

    fun cachedAlternative() = search { owner ->
        val topic = owner.destination.topic
        val target = owner.destination.key.page
        val key = repo.cachedNumbers(topic.ref.id).filter { it != target }.sortedBy { abs(it - target) }
            .firstNotNullOfOrNull { cachedKey(topic, it) }
        if (key != null) jump(Destination(topic, key), Recording.AfterScroll) else owner.message.value = "暂无其他可用缓存页"
    }

    fun floor(number: Int) = search { owner ->
        val topic = owner.destination.topic
        val rows = loader.state.value.pages.postRows().rows.filter { it.item.number == number }
        val row = rows.singleOrNull()
        if (row != null) {
            val key = known(topic).getValue(row.page)
            jump(Destination(topic, key, anchor(key, row.item)))
        } else if (rows.isNotEmpty()) owner.message.value = "有多个同号回复，无法确定位置"
        else {
            for (page in repo.cachedNumbers(topic.ref.id)) {
                val data = repo.cachedReading(topic.ref.id, page) ?: continue
                val post = data.posts.singleOrNull { it.number == number } ?: continue
                val key = data.source ?: cachedKey(topic, page) ?: continue
                jump(Destination(topic, key, anchor(key, post)))
                return@search
            }
            owner.message.value = "已加载和缓存的页面中未找到第 $number 楼"
        }
    }

    fun follow(link: PostLink, label: String) {
        val owner = session ?: return
        val topic = owner.destination.topic
        val local = link.page == null || link.page.topic.id == topic.ref.id
        if (local && link.post != null) {
            val row = loader.state.value.pages.postRows().rows.firstOrNull { it.item.id == link.post }
            if (row != null) {
                val key = known(topic).getValue(row.page)
                jump(Destination(topic, key, anchor(key, row.item)))
                return
            }
        }
        val key = link.page ?: return
        val target = if (local) topic else Topic(key.topic, label.take(100))
        val position = link.post?.let { ReadingPosition(key.page, null, -1, 0, 0, it, key) }
        jump(Destination(target, key, position))
    }

    fun end() {
        val topic = session?.destination?.topic ?: return
        val pages = loader.state.value.pages
        val last = pages.mapNotNull { it.data.last }.distinct().singleOrNull()
        if (last != null && last.topic.id == topic.ref.id && last.page >= pages.last().number) {
            jump(Destination(topic, last, atEnd = true))
        } else {
            val page = pages.lastOrNull() ?: return
            if (page.data.posts.isEmpty()) return
            jump(Destination(topic, page.key as Read, atEnd = true))
            session?.message?.value = "已跳到目前能看到的最后一楼，可能还有下一页"
        }
    }

    fun refreshEntry(topic: Topic) = search { owner ->
        val target = owner.destination
        if (topic.ref.id != target.topic.ref.id) return@search
        val before = owner.last
        val page = loader.state.value.focus
        val position = (before ?: target.position)?.takeIf { it.page == page }
        val first = Read(topic.ref)
        val data = repo.snapshots(first, force = true, includeCached = false).single().page as Reading
        if (owner !== session || owner.last != before || loader.state.value.focus != page) return@search
        val updated = if (page == 1) first else data.links.singleOrNull {
            it.page == page && it.topic.id == topic.ref.id
        }
        if (updated == null) owner.message.value = "主题首页没有提供该页的有效入口"
        else open(Destination(topic, updated, position?.copy(entry = updated)), owner.recording, validate = page > 1)
    }

    private fun anchor(key: Read, post: Post) = ReadingPosition(key.page, post.number, -1, 0, 0, post.id, key)
}
