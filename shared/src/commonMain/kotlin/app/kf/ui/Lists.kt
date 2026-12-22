package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.presentation.Load
import app.kf.presentation.Reader
import kotlinx.coroutines.flow.first

@Composable
internal fun FeedScreen(reader: Reader) {
    val load by reader.home.state.collectAsStateWithLifecycle()
    val home = load.value ?: return
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val streams = listOf(home.feed, home.fresh, home.promoted)
    val states = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp), horizontalArrangement = Arrangement.spacedBy(26.dp)) {
        listOf("社区动态", "新主题", "被推帖").forEachIndexed { index, title ->
            val current = selected == index
            Column(Modifier.selectable(current, role = Role.Tab) { selected = index }.heightIn(min = 46.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Text(title, Modifier.padding(vertical = 10.dp), fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    fontSize = 15.sp, color = if (current) colors.primary else colors.onSurfaceVariant)
                Spacer(Modifier.height(3.dp).width(26.dp).then(if (current) Modifier.background(colors.primary, RoundedCornerShape(2.dp)) else Modifier))
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
    if (streams[selected].isEmpty()) Hint("暂时没有可读的主题")
    else LazyColumn(Modifier.fillMaxSize(), state = states[selected]) {
        topicItems(streams[selected], reader::open)
    }
}

@Composable
internal fun BoardsScreen(reader: Reader) {
    val load by reader.home.state.collectAsStateWithLifecycle()
    val home = load.value ?: return
    var query by rememberSaveable { mutableStateOf("") }
    val groups = remember(query, home.boards) {
        home.boards.filter { it.title.contains(query.trim(), ignoreCase = true) }.groupBy { it.group }
    }
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp),
        placeholder = { Text("筛选版块") }, leadingIcon = { Glyph(Symbol.Search, size = 21) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Glyph(Symbol.Close, "清空") } },
        shape = RoundedCornerShape(16.dp), singleLine = true)
    if (groups.isEmpty()) Hint("没有匹配的版块")
    key(query) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            groups.forEach { (title, boards) ->
                item(key = "group-$title", contentType = "label") {
                    Text(title, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp),
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold)
                }
                items(boards, key = { it.id }, contentType = { "board" }) { board ->
                    Row(Modifier.fillMaxWidth().clickable { reader.open(board) }.heightIn(min = 52.dp)
                        .padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(board.title, Modifier.weight(1f), fontSize = 16.sp)
                        Glyph(Symbol.Next, size = 17, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    DividerInset()
                }
            }
        }
    }
}

@Composable
internal fun ListingScreen(reader: Reader) {
    val load by reader.listing.state.collectAsStateWithLifecycle()
    val page = load.value ?: return
    val list = rememberLazyListState()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val pinned = remember(page) { page.topics.filter { it.pinned } }
    val regular = remember(page) { page.topics.filterNot { it.pinned } }
    Prefetch(list, page.next, load, reader::moreTopics)
    LazyColumn(Modifier.fillMaxSize(), state = list) {
        if (pinned.isNotEmpty()) {
            item("pinned") {
                Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
                    .clickable { expanded = !expanded }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("置顶主题  ${pinned.size}", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Text(if (expanded) "收起" else "展开", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
                }
            }
            if (expanded) topicItems(pinned, reader::open)
        }
        topicItems(regular, reader::open)
        item("more") { Pagination(load, page.next != null, reader::moreTopics, reader.listing::retry) }
    }
}

@Composable
internal fun SavedScreen(topics: List<Topic>, open: (Topic) -> Unit) {
    if (topics.isEmpty()) Hint("阅读主题时，点右上角的书签即可收藏")
    else LazyColumn(Modifier.fillMaxSize()) { topicItems(topics, open) }
}

private fun LazyListScope.topicItems(topics: List<Topic>, open: (Topic) -> Unit) {
    items(topics, key = { it.ref.id }, contentType = { "topic" }) { topic ->
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().clickable { open(topic) }.padding(horizontal = 18.dp, vertical = 13.dp)) {
            Text(topic.title, maxLines = 3, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
                fontSize = 16.sp, lineHeight = 23.sp, letterSpacing = 0.sp)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                topic.category?.let {
                    Text(it, color = colors.primary, style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.widthIn(max = 100.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Text(listOfNotNull(topic.author, topic.activity).joinToString("  ·  "), Modifier.weight(1f),
                    color = colors.onSurfaceVariant, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                topic.replies?.let {
                    Glyph(Symbol.Chat, size = 15, tint = colors.onSurfaceVariant)
                    Text("$it", fontSize = 12.sp, color = colors.onSurfaceVariant)
                }
            }
        }
        DividerInset()
    }
}

@Composable
internal fun DividerInset() = HorizontalDivider(Modifier.padding(horizontal = 18.dp),
    thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)

@Composable
internal fun Hint(message: String) {
    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun Failure(issue: Problem, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(issue.message, Modifier.weight(1f).padding(vertical = 8.dp), style = MaterialTheme.typography.bodyMedium)
        TextButton(retry) { Text("重试") }
    }
}

@Composable
internal fun Prefetch(list: LazyListState, next: Any?, load: Load<*>, more: () -> Unit) {
    LaunchedEffect(list, next, load.busy, load.problem) {
        if (next == null || load.busy || load.problem != null) return@LaunchedEffect
        snapshotFlow {
            val layout = list.layoutInfo
            layout.totalItemsCount > 0 && (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) >= layout.totalItemsCount - 4
        }.first { it }
        more()
    }
}

@Composable
internal fun Pagination(load: Load<*>, more: Boolean, next: () -> Unit, retry: () -> Unit) {
    Box(Modifier.fillMaxWidth().heightIn(min = 64.dp), contentAlignment = Alignment.Center) {
        when {
            load.appending && load.problem != null -> Failure(load.problem, retry)
            load.busy -> CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
            more -> TextButton(next) { Text("加载下一页") }
            else -> Hint("已读到末尾")
        }
    }
}
