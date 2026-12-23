package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.data.AccountData
import app.kf.data.CachedPages
import app.kf.data.ReadingPosition
import app.kf.domain.Topic
import app.kf.presentation.Reader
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

private fun progress(topic: Topic, data: AccountData, cache: CachedPages): String {
    val id = topic.ref.id
    val position = data.positions[id]
    val offline = cache.includes(id, position?.page ?: 1)
    return buildList {
        if (position != null) {
            add("上次读到${position.label()}")
            data.furthest[id]?.takeIf { it.label() != position.label() }?.let { add("最远${it.label()}") }
            add(ago(position.updatedAt))
        }
        add(if (offline) "可离线阅读" else "需联网")
    }.joinToString("  ·  ")
}

@Composable
internal fun ContinueReading(reader: Reader) {
    val data by reader.library.data.collectAsStateWithLifecycle()
    val cached by reader.cached.collectAsStateWithLifecycle()
    val topic = data.history.firstOrNull { it.topic.ref.id in data.positions }?.topic ?: return
    val colors = MaterialTheme.colorScheme
    Surface(onClick = { reader.resume(topic) }, shape = MaterialTheme.shapes.large,
        color = colors.primaryContainer, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("继续阅读", color = colors.onPrimaryContainer, style = MaterialTheme.typography.labelLarge)
                Text(topic.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(progress(topic, data, cached), style = MaterialTheme.typography.bodySmall)
            }
            Glyph(Symbol.Next, size = 19)
        }
    }
}

@Composable
internal fun LibraryScreen(reader: Reader) {
    val library = reader.library
    val data by library.data.collectAsStateWithLifecycle()
    val cached by reader.cached.collectAsStateWithLifecycle()
    var history by rememberSaveable { mutableStateOf(false) }
    val bookmarks = rememberLazyListState()
    val visits = rememberLazyListState()
    var remove by remember { mutableStateOf<Long?>(null) }
    var clearing by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    SingleChoiceSegmentedButtonRow(Modifier.padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth()) {
        listOf("我的收藏", "阅读历史").forEachIndexed { index, label ->
            SegmentedButton(selected = history == (index == 1), onClick = { history = index == 1 },
                shape = SegmentedButtonDefaults.itemShape(index, 2)) { Text(label) }
        }
    }
    if (history) {
        val recording = data.preferences.recordHistory
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton({ library.setRecording(!recording) }) { Text(if (recording) "暂停记录" else "恢复记录") }
            Spacer(Modifier.weight(1f))
            TextButton({ clearing = true }, enabled = data.history.isNotEmpty() || data.positions.isNotEmpty()) { Text("清空历史") }
        }
        if (!recording) Text("已暂停记录，历史和阅读进度都不会更新。", Modifier.padding(horizontal = 18.dp, vertical = 6.dp),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
    }
    val topics = if (history) data.history.map { it.topic } else data.bookmarks
    if (topics.isEmpty()) Hint(if (history) "暂无阅读历史" else "阅读主题时，点右上角的书签即可收藏")
    else LazyColumn(Modifier.fillMaxSize(), state = if (history) visits else bookmarks) {
        items(topics, key = { it.ref.id }) { topic ->
            val id = topic.ref.id
            Column(Modifier.fillMaxWidth().clickable { reader.resume(topic) }.padding(horizontal = 18.dp, vertical = 12.dp)) {
                Text(topic.title, fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                Text(progress(topic, data, cached), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    TextButton({ reader.resume(topic) }) { Text(if (id in data.positions) "继续阅读" else "打开主题") }
                    if (id in data.positions) TextButton({ reader.open(topic) }) { Text("从头阅读") }
                    Spacer(Modifier.weight(1f))
                    IconButton({ if (history) remove = id else reader.toggle(topic) }) {
                        if (history) Glyph(Symbol.Close, "删除这条历史", size = 19)
                        else Glyph(Symbol.Saved, "取消收藏", tint = colors.primary)
                    }
                }
            }
            DividerInset()
        }
    }
    if (clearing || remove != null) {
        fun dismiss() { clearing = false; remove = null }
        AlertDialog(onDismissRequest = ::dismiss,
            title = { Text(if (clearing) "清空全部阅读历史？" else "删除这条阅读历史？") },
            text = { Text("同时删除对应的续读位置和最远已读记录。收藏和页面缓存会保留。") },
            dismissButton = { TextButton(::dismiss) { Text("取消") } },
            confirmButton = { TextButton({ library.forget(remove); dismiss() }) { Text(if (clearing) "确认清空" else "确认删除") } })
    }
}
