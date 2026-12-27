package app.kf.ui

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.text.TextLayoutResult
import app.kf.data.ReadingPosition
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Post
import app.kf.site.Signal
import app.kf.presentation.*
import kotlinx.coroutines.flow.first
import kotlin.math.abs
import kotlin.math.roundToInt

/** Coordinates live only as long as the composed post. Never retain a layout in the reader. */
internal class PostGeometry(count: Int) {
    var row: LayoutCoordinates? = null
    val blocks = arrayOfNulls<LayoutCoordinates>(count)
    val texts = arrayOfNulls<TextLayoutResult>(count)

    private fun bands(): List<Pair<Int, Int>> = buildList {
        val root = row?.takeIf { it.isAttached } ?: return@buildList
        for ((index, box) in blocks.withIndex()) {
            if (box == null || !box.isAttached) continue
            val top = root.localPositionOf(box, Offset.Zero).y.roundToInt()
            val layout = texts[index]
            if (layout == null) {
                add(top to box.size.height.coerceAtLeast(1))
                continue
            }
            val text = layout.layoutInput.text.text
            var start = 0
            for (i in text.indices) if (text[i] == '\n' || i == text.lastIndex) {
                val y = layout.getLineTop(layout.getLineForOffset(start)).roundToInt()
                val bottom = layout.getLineBottom(layout.getLineForOffset(i)).roundToInt()
                add(top + y to (bottom - y).coerceAtLeast(1))
                start = i + 1
            }
        }
    }

    fun intersectsBody(top: Int, bottom: Int): Boolean {
        val parent = row?.takeIf { it.isAttached } ?: return false
        return blocks.any { box ->
            if (box == null || !box.isAttached || box.size.height == 0) return@any false
            val y = parent.localPositionOf(box, Offset.Zero).y
            y < bottom && y + box.size.height > top
        }
    }

    fun measure(offset: Int): Triple<Int, Float, Int> {
        val bands = bands()
        val index = bands.indexOfLast { it.first <= offset }
        if (index < 0) return Triple(-1, 0f, 0)
        val (top, height) = bands[index]
        // Preserve the pixels below a paragraph without changing how older fractions reflow.
        val gap = (offset - top - height).coerceAtLeast(0)
        return Triple(index, ((offset - top).toFloat() / height).coerceIn(0f, 1f), gap)
    }

    fun offset(position: ReadingPosition): Int {
        if (position.paragraph < 0) return position.offset
        val bands = bands()
        val (top, height) = bands.getOrNull(position.paragraph) ?: return 0
        val next = bands.getOrNull(position.paragraph + 1)?.first ?: row?.size?.height ?: top + height
        val gap = position.gap.coerceIn(0, (next - top - height - 1).coerceAtLeast(0))
        return top + (height * position.fraction.coerceIn(0f, 1f)).roundToInt() + gap
    }
}

internal class ReadingViewport(private val reader: Reader, private val owner: ReadingSession) {
    val geometry = mutableMapOf<String, PostGeometry>()
    private val initial = owner.last ?: owner.destination.position
    // Only an explicit jump can mark a floor. Resume, return and approximate landings stay neutral.
    private val markTarget = initial != null && owner.last == null && owner.recording == Recording.Preview && !owner.corrected
    private data class Marker(val key: String, val offset: Int)
    private var marker by mutableStateOf<Marker?>(null)
    val highlighted get() = marker?.key
    private val end = owner.last == null && owner.destination.atEnd
    private var restoring by mutableStateOf(initial != null || end || owner.destination.key.page > 1)
    private var landed: Pair<String, Boolean>? = null
    private var lastKey: String? = null
    private var lastOffset = 0
    private var lastSize = 0
    private var lastViewport = 0

    @Composable
    fun track(list: LazyListState, keys: List<String>, load: Load<ForumPage.Reading>, rows: List<PageRow<Post>>): Boolean {
        LaunchedEffect(list) {
            list.interactionSource.interactions.collect {
                if (it is DragInteraction.Start) {
                    marker = null
                    owner.userMoved()
                    restoring = false
                }
            }
        }
        // An accessibility scroll can finish in a single frame without a drag interaction.
        // Compare against the actual landing, even before the first progress sample settles.
        marker?.let { target ->
            LaunchedEffect(list, target) {
                snapshotFlow {
                    list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == target.key }?.offset
                }.first { it != target.offset }
                if (marker == target) marker = null
            }
        }
        val page = initial?.page ?: owner.destination.key.page
        val source = load.pages.firstOrNull { it.number == page }?.data
        LaunchedEffect(list, keys, source) {
            if (source == null || rows.isEmpty() || reader.journey.session !== owner) return@LaunchedEffect
            // Reconcile an updated snapshot only until the reader starts moving. Ordinary
            // prefetches and retry banners must never restart a completed restoration.
            if (!restoring && (initial == null || owner.moved || list.isScrollInProgress)) return@LaunchedEffect
            val landing = when {
                initial != null -> rows.locate(initial)
                end -> rows.lastOrNull { it.page == page }?.let { Landing(it, true) }
                else -> rows.firstOrNull { it.page == page }?.let { Landing(it, true) }
            } ?: return@LaunchedEffect
            val identity = landing.row.key to landing.exact
            if (!restoring && landed == identity) return@LaunchedEffect
            val target = keys.indexOf(landing.row.key)
            if (target < 0) return@LaunchedEffect
            restoring = true
            if (!landing.exact && initial != null) {
                if (reader.journey.tryNearby(owner, initial)) return@LaunchedEffect
                if (!restoring) return@LaunchedEffect
                owner.message.value = "原回复可能已移动或删除，已定位到附近内容"
                owner.recording = Recording.AfterScroll
            }
            if (!restoring) return@LaunchedEffect
            list.scrollToItem(if (end) keys.lastIndex else target)
            withFrameNanos { }
            if (initial != null && landing.exact && restoring) {
                val offset = geometry[landing.row.key]?.offset(initial) ?: initial.offset
                if (offset != 0) list.scrollToItem(target, offset)
            }
            lastKey = null
            landed = identity
            marker = if (markTarget && landing.exact && !owner.moved) {
                list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == landing.row.key }?.let {
                    Marker(landing.row.key, it.offset)
                }
            } else null
            restoring = false
        }
        LaunchedEffect(list, keys, load.pages) {
            var sameContent = false
            // Do not subscribe to every intermediate layout while dragging or restoring.
            snapshotFlow { if (list.isScrollInProgress || restoring) null else list.layoutInfo }.collect { layout ->
                if (layout == null || layout.totalItemsCount != keys.size) return@collect
                // A navigation request or a lazy item composed outside the viewport is not visibility.
                val trace = reader.trace
                if (trace != null && reader.journey.session === owner && reader.composer.state.value == null) {
                    trace.token?.let { window ->
                        for (visible in layout.visibleItemsInfo) {
                            val id = visible.key as? String ?: continue
                            if (keys.getOrNull(visible.index) != id) continue
                            val post = rows.firstOrNull { it.key == id }?.item ?: continue
                            val mark = post.visibility?.takeIf { it.window == window } ?: continue
                            val intersects = runCatching {
                                geometry[id]?.intersectsBody(layout.viewportStartOffset - visible.offset,
                                    layout.viewportEndOffset - visible.offset) == true
                            }.getOrDefault(false)
                            if (intersects) {
                                trace.record(if (mark.edit) Signal.VisibleEdit else Signal.VisibleReply)
                                if (highlighted == id) trace.record(Signal.Highlight)
                                post.visibility = null
                            }
                        }
                    }
                }
                val item = layout.visibleItemsInfo.firstOrNull { (it.key as? String) in geometry } ?: return@collect
                val key = item.key as? String ?: return@collect
                if (keys.getOrNull(item.index) != key) return@collect
                val row = rows.firstOrNull { it.key == key } ?: return@collect
                val offset = -item.offset
                val metrics = geometry[key] ?: return@collect
                val previous = owner.last
                // Prefetching a neighbor and resizing an edge control can reposition a
                // bottom-aligned row. Neither event signals a user leaving a preview.
                val unchanged = sameContent && lastViewport == layout.viewportEndOffset
                sameContent = true
                lastViewport = layout.viewportEndOffset
                if (key == lastKey && lastOffset == offset && lastSize == item.size && previous?.page == row.page &&
                    previous.floor == row.item.number && previous.post == row.item.id) return@collect
                val reflow = key == lastKey && lastSize != item.size && previous != null
                val moved = unchanged && lastKey != null && !reflow && (key != lastKey || offset != lastOffset)
                lastSize = item.size
                lastKey = key
                lastOffset = offset
                if (reflow && previous.paragraph >= 0) {
                    val adjusted = metrics.offset(previous)
                    if (abs(adjusted - offset) > 1) {
                        list.requestScrollToItem(item.index, adjusted)
                        return@collect
                    }
                }
                val loaded = load.pages.firstOrNull { it.number == row.page } ?: return@collect
                val route = loaded.key as PageKey.Read
                val (paragraph, fraction, gap) = metrics.measure(offset)
                val ordinal = loaded.data.posts.indexOf(row.item).coerceAtLeast(0)
                reader.journey.observe(owner, ReadingPosition(route.page, row.item.number, paragraph, offset,
                    0, row.item.id, route, fraction, ordinal, gap, owner.compactBar.value), moved)
            }
        }
        return restoring
    }
}
