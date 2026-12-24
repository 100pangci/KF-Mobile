package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kf.domain.ForumPage
import app.kf.presentation.Load
import app.kf.presentation.PageLoader
import app.kf.presentation.PageRow
import app.kf.presentation.PageRows
import kotlinx.coroutines.flow.filterNotNull

private enum class Kind { Heading, Earlier, Row, Boundary, Error, Later, End }
private data class Line<T>(val key: String, val page: Int, val kind: Kind, val row: PageRow<T>? = null)
// A shorter loading row would push the last visible replies down before the next page arrives.
private val pageEdge = Modifier.fillMaxWidth().heightIn(min = 56.dp)

/** Posts and board topics share the same keys for measurement, anchoring and page selection. */
@Composable
internal fun <T, P : ForumPage> PagedColumn(
    loader: PageLoader<P>,
    load: Load<P>,
    content: PageRows<T>,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    leading: List<PageRow<T>> = emptyList(),
    restoring: @Composable (LazyListState, List<String>) -> Boolean = { _, _ -> false },
    render: @Composable (PageRow<T>) -> Unit,
) {
    val list = rememberLazyListState()
    val hasHeader = header != null
    val lines = remember(content, leading, hasHeader, load.pages, load.previous, load.next, load.failures) {
        buildList<Line<T>> {
            load.previous?.let { add(Line("earlier", it.page, Kind.Earlier)) }
            if (hasHeader) add(Line("heading", load.pages.firstOrNull()?.number ?: 1, Kind.Heading))
            leading.forEach { add(Line(it.key, it.page, Kind.Row, it)) }
            val byPage = content.rows.groupBy { it.page }
            for (page in load.pages) {
                val n = page.number
                if (n in load.failures) add(Line("error:$n", n, Kind.Error))
                if (n in content.boundaries) add(Line("boundary:$n", n, Kind.Boundary))
                byPage[n]?.forEach { add(Line(it.key, n, Kind.Row, it)) }
            }
            if (load.next != null) add(Line("later", load.next.page, Kind.Later))
            else if (load.pages.isNotEmpty()) add(Line("end", load.pages.last().number, Kind.End))
        }
    }
    if (!restoring(list, remember(lines) { lines.map { it.key } })) TrackWindow(list, lines, loader, load)
    LazyColumn(modifier.fillMaxSize(), state = list) {
        items(lines, key = { it.key }, contentType = { it.kind }) { line ->
            val n = line.page
            when (line.kind) {
                Kind.Heading -> header?.invoke()
                Kind.Row -> render(checkNotNull(line.row))
                Kind.Error -> load.failures[n]?.let { Failure(it) { loader.retry(n) } }
                Kind.Boundary -> Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("第 ${n - 1}、$n 页内容可能有变动", Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton({ loader.recheck(n) }, enabled = !load.busy) { Text("重新加载这两页") }
                }
                Kind.Earlier, Kind.Later -> Box(pageEdge, contentAlignment = Alignment.Center) {
                    val issue = load.failures[n]
                    when {
                        issue != null -> Failure(issue) { loader.retry(n) }
                        n in load.loading -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                        line.kind == Kind.Earlier -> TextButton(loader::previous) { Text("加载上一页") }
                        else -> TextButton(loader::next) { Text("加载下一页") }
                    }
                }
                Kind.End -> Box(pageEdge, contentAlignment = Alignment.Center) {
                    Text("暂时没有更多内容", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private data class Viewport(val first: Int, val pages: IntRange, val nearStart: Boolean, val nearEnd: Boolean)
private data class AnchorKey(val key: String, val floorKey: String?)

/** Read the previous layout before the new sequence is measured. Keep the first surviving
 * visible row at its signed pixel offset, including when a whole page precedes it. */
private class Anchor {
    private var keys = emptyList<AnchorKey>()

    fun update(list: LazyListState, lines: List<Line<*>>, next: List<AnchorKey>) {
        if (next == keys) return
        val previous = keys
        keys = next
        // requestScrollToItem cancels an ongoing gesture. During a drag or fling Compose's
        // stable item keys keep the scroll anchor and let the user's motion continue.
        if (previous.isEmpty() || list.isScrollInProgress) return
        val visible = list.layoutInfo.visibleItemsInfo
        for (item in visible) {
            val key = item.key as? String ?: continue
            val old = previous.getOrNull(item.index) ?: return
            if (old.key != key) return
            var target = next.indexOfFirst { it.key == key }
            // A legacy snapshot can gain an ID on refresh. Only bridge a floor key to a
            // verified ID, never two different replies which happen to share the same number.
            if (target < 0) target = next.indexOfFirst { it.floorKey == key || it.key == old.floorKey }
            if (target < 0 || (lines[target].kind != Kind.Row && lines[target].kind != Kind.Heading)) continue
            if (target != item.index || item != visible.first() || next[target].key != key) {
                list.requestScrollToItem(target, -item.offset)
            }
            return
        }
    }
}

@Composable
private fun TrackWindow(list: LazyListState, lines: List<Line<*>>, loader: PageLoader<*>, load: Load<*>) {
    val anchor = remember(list) { Anchor() }
    val keys = remember(lines) { lines.map { AnchorKey(it.key, it.row?.floorKey) } }
    SideEffect { anchor.update(list, lines, keys) }
    // A single page with no neighbors already has the only possible focus. Keep anchoring
    // on refresh, but don't collect every scroll layout until a paging link appears.
    if (load.pages.size == 1 && load.previous == null && load.next == null) return
    LaunchedEffect(list, lines, loader, load.loading, load.failures) {
        snapshotFlow {
            val layout = list.layoutInfo
            // A layout from the previous frame can still contain the old page indices.
            if (layout.totalItemsCount != lines.size) return@snapshotFlow null
            var first = -1
            var last = -1
            var low = Int.MAX_VALUE
            var high = Int.MIN_VALUE
            for (item in layout.visibleItemsInfo) {
                val line = lines.getOrNull(item.index) ?: return@snapshotFlow null
                if (line.key != item.key) return@snapshotFlow null
                if (line.kind != Kind.Row) continue
                if (first < 0) first = item.index
                last = item.index
                // Expanded pinned rows need not be in page order.
                low = minOf(low, line.page)
                high = maxOf(high, line.page)
            }
            if (first < 0) return@snapshotFlow null
            Viewport(lines[first].page, low..high, first <= 3, last >= lines.lastIndex - 3)
        }.filterNotNull().collect { viewport ->
            loader.viewport(viewport.first, viewport.pages)
            if (viewport.nearStart && (list.lastScrolledBackward || !viewport.nearEnd)) {
                loader.prefetch(backwards = true)
            } else if (viewport.nearEnd) loader.prefetch(backwards = false)
        }
    }
}
