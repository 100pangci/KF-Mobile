package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.data.AccountData
import app.kf.data.pendingBookmark
import app.kf.data.CachedPages
import app.kf.data.ReadingPosition
import app.kf.domain.Topic
import app.kf.domain.Target
import app.kf.domain.Operation
import app.kf.presentation.*
import kotlin.time.Clock

internal fun ReadingPosition.label() = when (floor) {
    null -> "第 $page 页"
    0 -> "首楼"
    else -> "第 $floor 楼"
}

private fun ago(timestamp: Long): String {
    val minutes = (Clock.System.now().toEpochMilliseconds() - timestamp) / 60_000
    return when {
        minutes < 1 -> "刚刚"
        minutes < 60 -> "$minutes 分钟前"
        minutes < 1440 -> "${minutes / 60} 小时前"
        else -> "${minutes / 1440} 天前"
    }
}

private fun progress(topic: Topic, data: AccountData, cache: CachedPages, separateAvailability: Boolean = false): String {
    val id = topic.ref.id
    val position = data.positions[id]
    val target = position?.page ?: 1
    val availability = "第 $target 页" + if (cache.includes(id, target)) "可离线阅读" else "需联网"
    if (position == null) return availability
    val lastRead = listOfNotNull("上次读到${position.label()}",
        data.furthest[id]?.takeIf { it.label() != position.label() }?.let { "最远${it.label()}" },
        ago(position.updatedAt)).joinToString("  ·  ")
    return lastRead + (if (separateAvailability) "\n" else "  ·  ") + availability
}

@Composable
internal fun ContinueReading(reader: Reader) {
    val data by reader.library.data.collectAsStateWithLifecycle()
    val cached by reader.cached.collectAsStateWithLifecycle()
    val topic = data.history.firstOrNull { it.topic.ref.id in data.positions }?.topic ?: return
    val colors = MaterialTheme.colorScheme
    val large = LocalDensity.current.fontScale > 1.3f
    Surface(onClick = { reader.resume(topic) }, shape = MaterialTheme.shapes.medium,
        color = colors.surfaceContainerLow, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            if (!large) {
                Glyph(Symbol.Read, size = 21, tint = colors.primary)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("继续阅读", color = colors.primary, style = MaterialTheme.typography.labelMedium)
                    Text(topic.title, Modifier.padding(start = 9.dp), style = MaterialTheme.typography.titleSmall,
                        maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis)
                }
                Text(progress(topic, data, cached, separateAvailability = large), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall)
            }
            if (!large) Glyph(Symbol.Next, size = 19)
        }
    }
}

@Composable
internal fun LibraryScreen(reader: Reader, handleBack: @Composable (Boolean, () -> Unit) -> Unit) {
    val library = reader.library
    val data by library.data.collectAsStateWithLifecycle()
    val cached by reader.cached.collectAsStateWithLifecycle()
    var history by rememberSaveable(reader.libraryVisit) { mutableStateOf(reader.historyFirst) }
    var visit by rememberSaveable { mutableIntStateOf(reader.libraryVisit) }
    if (visit != reader.libraryVisit) {
        history = reader.historyFirst
        visit = reader.libraryVisit
    }
    val bookmarks = rememberLazyListState()
    val visits = rememberLazyListState()
    var remove by remember { mutableStateOf<Set<Long>?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var selection by remember(history) { mutableStateOf<Set<Long>?>(null) }
    var query by rememberSaveable(history) { mutableStateOf("") }
    var filtering by rememberSaveable(history) { mutableStateOf(false) }
    var order by rememberSaveable(history) { mutableStateOf(LibraryOrder.Recent) }
    var sorting by remember { mutableStateOf(false) }
    val sync by reader.favoriteSync.state.collectAsStateWithLifecycle()
    LaunchedEffect(reader, history) { if (!history) reader.favoriteSync.refresh() }
    val topics = remember(history, data, query, order, cached, sync.subset) {
        data.listTopics(history, query, order, cached).filter { history || sync.subset?.contains(it.ref.id) != false }
    }
    val legacy = remember(data) { data.bookmarks.filter { it.ref.id !in data.confirmedBookmarks } }
    val selected = selection
    val editing = selected != null
    fun closeFilter() { query = ""; filtering = false }
    handleBack(editing || filtering) { if (editing) selection = null else closeFilter() }
    val colors = MaterialTheme.colorScheme
    if (selected != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ selection = null }) { Glyph(Symbol.Close, "退出多选") }
            Text("已选 ${selected.size}", Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
            val all = selected.size == topics.size
            TextButton({ selection = if (all) emptySet() else topics.mapTo(mutableSetOf()) { it.ref.id } }) {
                Text(if (all) "全不选" else "全选")
            }
            TextButton({ remove = selected }, enabled = selected.isNotEmpty()) { Text("移除") }
        }
    } else if (filtering) {
        OutlinedTextField(query, { query = it }, Modifier.padding(horizontal = 16.dp, vertical = 6.dp).fillMaxWidth(),
            label = { Text(if (history) "筛选历史" else "筛选收藏") }, singleLine = true,
            placeholder = { Text("标题、作者或来源") },
            trailingIcon = { IconButton(::closeFilter) { Glyph(Symbol.Close, "退出筛选") } })
    } else {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            listOf("我的收藏", "阅读历史").forEachIndexed { index, label ->
                TabLabel(label, history == (index == 1)) { history = index == 1 }
            }
        }
        HorizontalDivider(thickness = .5.dp)
    }
    if (!editing) Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("${topics.size} 项", color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Text(order.label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        }
        if (!filtering) IconButton({ filtering = true }) { Glyph(Symbol.Search, "本地筛选", 21) }
        Box {
            IconButton({ sorting = true }) { Glyph(Symbol.Sort, "排序", 21) }
            DropdownMenu(sorting, { sorting = false }) {
                for (mode in LibraryOrder.entries) DropdownMenuItem({ Text(mode.label) }, { sorting = false; order = mode })
            }
        }
        if (!history && !filtering && reader.viewer != null) IconButton({ reader.favoriteSync.refresh() }, enabled = !sync.busy) { Glyph(Symbol.Refresh, "同步收藏", 21) }
        IconButton({ selection = emptySet() }, enabled = topics.isNotEmpty() && (history || reader.viewer != null && !sync.busy)) { Glyph(Symbol.Select, "批量移除", 21) }
    }
    if (!history && !editing && !filtering && reader.viewer != null) {
        if (sync.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (sync.changing.size > 1) Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("已处理 ${sync.processed} / ${sync.changing.size}", Modifier.weight(1f))
            TextButton(reader.favoriteSync::stop, enabled = !sync.stopping) { Text(if (sync.stopping) "正在停止…" else "停止剩余操作") }
        }
        if (sync.problem != null) Text(when {
            sync.problem == app.kf.domain.Problem.Busy -> "论坛限频，已停止。已提交的操作不会重复发送。"
            sync.processed > 0 -> "已处理 ${sync.processed} 项，剩余项目已停止。"
            else -> "同步未完成，已保留上次的收藏。"
        }, Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) {
            TabLabel("全部", sync.category == null) { reader.favoriteSync.refresh() }
            for ((label, route) in sync.tabs) if (route.id != null) TabLabel(label, sync.category == route.id) { reader.favoriteSync.refresh(route.id) }
            TextButton({ reader.composer.open(Target(Operation.Folder)) }, enabled = !sync.busy) { Text("新建分类") }
        }
        if (legacy.isNotEmpty() && sync.refreshed && sync.category == null) {
            TextButton({ reader.favoriteSync.change(legacy, add = true) }, Modifier.padding(horizontal = 8.dp), enabled = !sync.busy) {
                Text("将旧版的 ${legacy.size} 项收藏合并到论坛")
            }
        }
    }
    val state = if (history) visits else bookmarks
    var prior by remember(history) { mutableStateOf(query to order) }
    LaunchedEffect(query, order) {
        if (prior != (query to order)) state.scrollToItem(0)
        prior = query to order
    }
    LazyColumn(Modifier.fillMaxSize(), state = state) {
        if (history && !editing && !filtering) item("recording") {
            val recording = data.preferences.recordHistory
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ library.setRecording(!recording) }) { Glyph(if (recording) Symbol.Hide else Symbol.History, size = 18); Spacer(Modifier.width(6.dp)); Text(if (recording) "暂停记录" else "恢复记录") }
                Spacer(Modifier.weight(1f))
                TextButton({ clearing = true }, enabled = data.history.isNotEmpty() || data.positions.isNotEmpty() || data.recentBoards.isNotEmpty(),
                    colors = ButtonDefaults.textButtonColors(contentColor = colors.error)) { Text("清空历史") }
            }
            if (!recording) Text("已暂停记录，历史、阅读进度和最近访问的版块都不会更新。", Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
                color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        }
        if (topics.isEmpty()) item {
            EmptyState(if (history) Symbol.History else Symbol.Save, when { query.isNotBlank() -> "没有匹配的主题"; history -> "暂无阅读历史"; else -> "阅读主题时，点右上角的书签即可收藏" })
        }
        items(topics, key = { it.ref.id }) { topic ->
            val id = topic.ref.id
            val click = if (selected == null) Modifier.clickable { reader.resume(topic) }
                else Modifier.toggleable(id in selected, role = Role.Checkbox) { selection = if (it) selected + id else selected - id }
            val confirmed = id in data.confirmedBookmarks
            Row(Modifier.fillMaxWidth().then(click).padding(start = 18.dp, end = 6.dp, top = 14.dp, bottom = 14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                if (selected != null) Checkbox(id in selected, null, Modifier.padding(end = 12.dp))
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(topic.title, fontWeight = FontWeight.SemiBold, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    if (!history && !confirmed) Text("仅本机 · 未合并", style = MaterialTheme.typography.labelSmall, color = colors.primary)
                    Text(progress(topic, data, cached), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    val pages = remember(cached, id) { cached.numbers(id) }
                    if (pages.any { it != (data.positions[id]?.page ?: 1) }) Text("离线页  ${pages.pageRanges()}",
                        color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
                if (!editing) Box {
                    var menu by remember { mutableStateOf(false) }
                    IconButton({ menu = true }) { Glyph(Symbol.Menu, "管理${topic.title}", 20, colors.onSurfaceVariant) }
                    DropdownMenu(menu, { menu = false }) {
                        if (id in data.positions) DropdownMenuItem({ Text("从头阅读") }, { menu = false; reader.open(topic) })
                        if (!history && confirmed) DropdownMenuItem({ Text("移动分类") }, {
                            menu = false; reader.composer.open(Target(Operation.Move, topic = topic.ref))
                        }, enabled = !sync.busy && reader.viewer != null)
                        DropdownMenuItem({ Text(if (history) "删除这条历史" else if (confirmed) "取消收藏" else "合并到论坛") }, {
                            menu = false
                            if (history) remove = setOf(id) else reader.favoriteSync.change(listOf(topic), !confirmed)
                        }, enabled = history || reader.viewer != null && !sync.busy && data.pendingBookmark(id, !confirmed) == null)
                    }
                }
            }
            DividerInset()
        }
    }
    if (clearing || remove != null) {
        fun dismiss() { clearing = false; remove = null }
        val ids = remove.orEmpty()
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(when { clearing -> "清空全部阅读历史？"; history -> "删除 ${ids.size} 条阅读历史？"; else -> "移除 ${ids.size} 个收藏？" }) },
            text = { Text(when {
                clearing -> "同时删除全部续读位置、最远已读记录和最近访问的版块。保留收藏、固定版块、缓存和设置。"
                history -> "同时删除对应的续读位置和最远已读记录。保留收藏、版块和缓存。"
                else -> "所选收藏会从论坛和本机移除。保留历史、续读位置和缓存。"
            }) },
            dismissButton = { TextButton(::dismiss) { Text("取消") } },
            confirmButton = { TextButton({
                if (history) library.forgetTopics(remove) else reader.favoriteSync.change(topics.filter { it.ref.id in ids }, add = false)
                selection = null
                dismiss()
            }) { Text(when { clearing -> "确认清空"; history -> "确认删除"; else -> "确认移除" }) } })
    }
}
