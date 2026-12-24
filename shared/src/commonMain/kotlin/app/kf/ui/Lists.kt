package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.Board
import app.kf.domain.BoardFilter
import app.kf.domain.BoardOption
import app.kf.domain.CommunityRoute
import app.kf.domain.Section
import app.kf.domain.Problem
import app.kf.domain.Topic
import app.kf.presentation.Reader
import app.kf.presentation.topicRows

@Composable
internal fun FeedScreen(reader: Reader) {
    val load by reader.home.state.collectAsStateWithLifecycle()
    val home = load.value
    val additions by reader.feedAdditions.collectAsStateWithLifecycle()
    var selected by rememberSaveable { mutableIntStateOf(0) }
    val stream = when (selected) { 1 -> home?.fresh; 2 -> home?.promoted; else -> home?.feed }
    val states = listOf(rememberLazyListState(), rememberLazyListState(), rememberLazyListState())
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val short = maxHeight < 360.dp
        Column {
            if (!short) ContinueReading(reader)
            if (home != null && !short) FeedTabs(selected) { selected = it }
            LazyColumn(Modifier.fillMaxSize(), state = states[selected]) {
                if (short) {
                    item("resume") { ContinueReading(reader) }
                    if (home != null) item("tabs") { FeedTabs(selected) { selected = it } }
                }
                when {
                    stream == null && load.busy -> item { LoadingSkeleton() }
                    stream == null -> Unit
                    stream.isEmpty() -> item { Hint("暂时没有可读的主题") }
                    else -> topicItems(stream, reader, if (selected == 0) additions else emptySet())
                }
            }
        }
    }
}

@Composable
private fun FeedTabs(selected: Int, select: (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val largeText = LocalDensity.current.fontScale > 1.3f
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = if (largeText) 10.dp else 18.dp),
        horizontalArrangement = Arrangement.spacedBy(if (largeText) 8.dp else 26.dp)) {
        listOf("社区动态", "新主题", "被推帖").forEachIndexed { index, title ->
            val current = selected == index
            Column(Modifier.selectable(current, role = Role.Tab) { select(index) }.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Bottom) {
                Text(title, Modifier.padding(vertical = 10.dp), fontWeight = if (current) FontWeight.Bold else FontWeight.Normal,
                    fontSize = if (largeText) 14.sp else 15.sp, color = if (current) colors.primary else colors.onSurfaceVariant)
                Spacer(Modifier.height(3.dp).width(26.dp).then(if (current) Modifier.background(colors.primary, RoundedCornerShape(2.dp)) else Modifier))
            }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
internal fun BoardsScreen(reader: Reader) {
    val load by reader.home.state.collectAsStateWithLifecycle()
    val data by reader.library.data.collectAsStateWithLifecycle()
    val boards = load.value?.boards.orEmpty()
    var query by rememberSaveable { mutableStateOf("") }
    val groups = remember(query, boards, data.boards, data.recentBoards) {
        val directory = boards.associateBy { it.id }
        val shown = mutableSetOf<Long>()
        fun matching(source: List<Board>) = source.map { directory[it.id] ?: it }
            .filter { it.title.contains(query.trim(), ignoreCase = true) && shown.add(it.id) }
        buildList {
            add("常用版块" to matching(data.boards))
            add("最近访问" to matching(data.recentBoards))
            addAll(matching(boards).groupBy { it.group }.toList())
        }.filter { it.second.isNotEmpty() }
    }
    OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
        label = { Text("筛选版块") }, leadingIcon = { Glyph(Symbol.Search, size = 21) },
        trailingIcon = { if (query.isNotEmpty()) IconButton({ query = "" }) { Glyph(Symbol.Close, "清空筛选") } },
        shape = RoundedCornerShape(16.dp), singleLine = true)
    if (groups.isEmpty()) {
        if (load.value == null && load.busy) LoadingSkeleton() else if (load.value != null) Hint("没有匹配的版块")
        return
    }
    key(query) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp)) {
            groups.forEachIndexed { index, (title, group) ->
                item(key = "group-$index-$title", contentType = "label") {
                    Text(title, Modifier.padding(start = 20.dp, top = 16.dp, bottom = 6.dp).semantics { heading() },
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold)
                }
                items(group, key = { it.id }, contentType = { "board" }) { board ->
                    val pinned = data.boards.indexOfFirst { it.id == board.id }
                    val recent = data.recentBoards.any { it.id == board.id }
                    var open by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().clickable { reader.open(board) }.heightIn(min = 56.dp)
                        .padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(board.title, Modifier.weight(1f), fontSize = 16.sp)
                        if (pinned >= 0) Glyph(Symbol.Pin, size = 18, tint = MaterialTheme.colorScheme.primary)
                        Box {
                            IconButton({ open = true }) { Glyph(Symbol.Menu, "管理${board.title}") }
                            DropdownMenu(open, { open = false }) {
                                DropdownMenuItem({ Text(if (pinned >= 0) "取消固定" else "固定到常用版块") }, {
                                    open = false; reader.library.pin(board, pinned < 0)
                                })
                                if (pinned >= 0) {
                                    DropdownMenuItem({ Text("上移") }, { open = false; reader.library.moveBoard(board.id, -1) }, enabled = pinned > 0)
                                    DropdownMenuItem({ Text("下移") }, { open = false; reader.library.moveBoard(board.id, 1) }, enabled = pinned < data.boards.lastIndex)
                                }
                                if (recent) DropdownMenuItem({ Text("移出最近访问") }, { open = false; reader.library.removeRecent(board.id) })
                            }
                        }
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
    val nav by reader.navigation.collectAsStateWithLifecycle()
    val options = load.value?.options ?: reader.options()
    if (options.isNotEmpty() || nav.filter != BoardFilter()) BoardControls(options, nav.filter, reader::filterBy)
    if (load.pages.isEmpty() && load.busy) { LoadingSkeleton(); return }
    if (load.value?.topics?.isEmpty() == true && load.pages.size == 1) Hint("当前条件下没有主题")
    var expanded by rememberSaveable { mutableStateOf(false) }
    val topics = remember(load.pages) { load.pages.topicRows() }
    val pinned = remember(topics) { topics.rows.filter { it.item.pinned } }
    val regular = remember(topics) { topics.copy(rows = topics.rows.filterNot { it.item.pinned }) }
    val heading: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerLow)
            .clickable { expanded = !expanded }.heightIn(min = 48.dp).padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text("置顶主题  ${pinned.size}", Modifier.weight(1f), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (expanded) "收起" else "展开", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
        }
    }
    PagedColumn(reader.listing, load, regular, header = if (pinned.isEmpty()) null else heading,
        leading = if (expanded) pinned else emptyList()) { TopicItem(it.item, reader) }
}

@Composable
private fun BoardControls(options: List<BoardOption>, filter: BoardFilter, change: (BoardFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val all = BoardOption("全部", BoardFilter())
        for (option in listOf(all) + options) {
            FilterChip(selected = option.filter == filter, onClick = { change(option.filter) },
                label = { Text(option.label) })
        }
    }
    HorizontalDivider()
}

private fun LazyListScope.topicItems(topics: List<Topic>, reader: Reader, additions: Set<Long>) {
    items(topics, key = { it.ref.id }, contentType = { "topic" }) { topic ->
        TopicItem(topic, reader, topic.ref.id in additions)
    }
}

@Composable
internal fun TopicItem(topic: Topic, reader: Reader, added: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    var choose by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clickable {
        // A row needs the current position only when tapped. Only the open dialog observes changes.
        if (topic.ref.id in reader.library.data.value.positions) choose = true else reader.open(topic)
    }.padding(horizontal = 18.dp, vertical = 13.dp)) {
        Text(topic.title, maxLines = 3, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp, lineHeight = 25.sp, letterSpacing = 0.sp)
        FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp)) {
            topic.category?.let {
                Text(it, color = colors.primary, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (topic.member != null && topic.author != null) Text(topic.author,
                Modifier.clickable(onClickLabel = "查看用户主页") { reader.show(CommunityRoute(Section.Member, topic.member)) },
                color = colors.primary, style = MaterialTheme.typography.bodySmall)
            for (text in listOfNotNull(topic.author.takeIf { topic.member == null }, topic.activity)) Text(text, color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            topic.replies?.let {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Glyph(Symbol.Chat, "回复", size = 15, tint = colors.onSurfaceVariant)
                    Text("$it", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
            }
            if (added) Text("新出现在动态", style = MaterialTheme.typography.labelMedium, color = colors.primary)
        }
    }
    val progress = if (choose) reader.library.data.collectAsStateWithLifecycle().value.positions[topic.ref.id] else null
    if (progress != null) AlertDialog(onDismissRequest = { choose = false },
        title = { Text(topic.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text("上次读到${progress.label()}") },
        dismissButton = { TextButton({ choose = false; reader.open(topic) }) { Text("从头阅读") } },
        confirmButton = { TextButton({ choose = false; reader.resume(topic) }) { Text("继续阅读") } })
    DividerInset()
}

@Composable
internal fun LoadingSkeleton() {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().semantics { contentDescription = "正在加载内容" }.padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        repeat(5) { row ->
            Spacer(Modifier.fillMaxWidth(if (row % 2 == 0) .84f else .66f).height(18.dp)
                .background(colors.surfaceContainerHigh, MaterialTheme.shapes.small))
            Spacer(Modifier.fillMaxWidth(.44f).height(12.dp).background(colors.surfaceContainer, MaterialTheme.shapes.small))
            Spacer(Modifier.height(10.dp))
        }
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
