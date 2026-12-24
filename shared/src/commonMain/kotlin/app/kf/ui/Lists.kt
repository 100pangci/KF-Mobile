package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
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
    val data by reader.library.data.collectAsStateWithLifecycle()
    val shortcuts = remember(data.boards, data.recentBoards, home) {
        val available = home?.boards.orEmpty().associateBy { it.id }
        (data.boards + data.recentBoards.take(3)).distinctBy { it.id }.map { available[it.id] ?: it }
    }
    val state = states[selected]
    ScrollToTopOnReselect(state)
    FeedTabs(selected) { if (it == selected) state.requestScrollToItem(0) else selected = it }
    LazyColumn(Modifier.fillMaxSize(), state = state) {
        if (shortcuts.isNotEmpty()) item("shortcuts") {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp)) {
                for (board in shortcuts) Row(Modifier.clickable { reader.open(board) }.heightIn(min = 48.dp)
                    .padding(horizontal = 9.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(if (board in data.boards) Symbol.Pin else Symbol.History, size = 15, tint = MaterialTheme.colorScheme.secondary)
                    Text(board.title, Modifier.padding(start = 5.dp), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
        item("resume") { ContinueReading(reader) }
        when {
            stream == null && load.busy -> item { LoadingSkeleton() }
            stream == null -> Unit
            stream.isEmpty() -> item { Hint("这里还没有主题，换个栏目看看吧") }
            else -> topicItems(stream, reader, if (selected == 0) additions else emptySet(), data.positions)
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
            TabLabel(title, selected == index) { select(index) }
        }
    }
    HorizontalDivider(color = colors.outlineVariant)
}

@Composable
internal fun SearchField(value: String, hint: String, clear: String, edit: (String) -> Unit, modifier: Modifier, submit: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val focus = LocalFocusManager.current
    BasicTextField(value, edit, modifier.background(colors.surfaceContainer, MaterialTheme.shapes.medium),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface), singleLine = true, cursorBrush = SolidColor(colors.primary),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus(); submit?.invoke() })) { input ->
        Row(Modifier.heightIn(min = 48.dp).padding(start = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(Symbol.Search, hint, 19, colors.onSurfaceVariant)
            Box(Modifier.weight(1f).padding(horizontal = 10.dp)) {
                if (value.isEmpty()) Text(hint, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                input()
            }
            if (value.isNotEmpty()) IconButton({ edit("") }) { Glyph(Symbol.Close, clear, 19) }
        }
    }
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
    SearchField(query, "筛选版块", "清空筛选", { query = it }, Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp))
    if (groups.isEmpty()) {
        if (load.value == null && load.busy) LoadingSkeleton() else if (load.value != null) Hint("没有匹配的版块")
        return
    }
    key(query) {
        val state = rememberLazyListState()
        ScrollToTopOnReselect(state)
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 16.dp)) {
            groups.forEachIndexed { index, (title, group) ->
                item(key = "group-$index-$title", contentType = "label") {
                    Row(Modifier.fillMaxWidth().padding(start = 18.dp, top = 14.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                        Text(group.size.toString(), Modifier.padding(start = 8.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                items(group, key = { it.id }, contentType = { "board" }) { board ->
                    val pinned = data.boards.indexOfFirst { it.id == board.id }
                    val recent = data.recentBoards.any { it.id == board.id }
                    var open by remember { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth().clickable { reader.open(board) }.heightIn(min = 56.dp)
                        .padding(start = 20.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(board.title, 34, boardIcon(board.title))
                        Text(board.title, Modifier.weight(1f).padding(horizontal = 12.dp), fontSize = 16.sp)
                        if (pinned >= 0) Glyph(Symbol.Pin, size = 18, tint = MaterialTheme.colorScheme.primary)
                        Box {
                            IconButton({ open = true }) { Glyph(Symbol.Menu, "管理${board.title}", 21, MaterialTheme.colorScheme.onSurfaceVariant) }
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
                    HorizontalDivider(Modifier.padding(start = 66.dp, end = 18.dp), thickness = .5.dp)
                }
            }
        }
    }
}

private fun boardIcon(title: String): Symbol = when {
    "摄影" in title || "图片" in title -> Symbol.Camera
    "音乐" in title || "音声" in title -> Symbol.Music
    "画" in title || "绘" in title -> Symbol.Brush
    "书" in title || "小说" in title || "文学" in title -> Symbol.Read
    "游" in title || title.contains("gal", ignoreCase = true) -> Symbol.Game
    "下载" in title -> Symbol.Download
    "电子" in title || "技术" in title -> Symbol.Monitor
    "旅行" in title -> Symbol.Compass
    else -> Symbol.Chat
}

@Composable
internal fun ListingScreen(reader: Reader) {
    val load by reader.listing.state.collectAsStateWithLifecycle()
    val nav by reader.navigation.collectAsStateWithLifecycle()
    val options = load.value?.options ?: reader.options()
    val data by reader.library.data.collectAsStateWithLifecycle()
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
            Glyph(Symbol.Pin, size = 17, tint = MaterialTheme.colorScheme.primary)
            Text("置顶主题  ${pinned.size}", Modifier.weight(1f).padding(start = 8.dp), fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(if (expanded) "收起" else "展开", color = MaterialTheme.colorScheme.primary, fontSize = 14.sp)
        }
    }
    PagedColumn(reader.listing, load, regular, header = if (pinned.isEmpty()) null else heading,
        leading = if (expanded) pinned else emptyList()) { TopicItem(it.item, reader, progress = data.positions[it.item.ref.id]?.label()) }
}

@Composable
private fun BoardControls(options: List<BoardOption>, filter: BoardFilter, change: (BoardFilter) -> Unit) {
    val (categories, orders) = remember(options) { options.partition { it.filter.order == null } }
    Row(Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            for (option in listOf(BoardOption("全部", BoardFilter())) + categories) {
                TabLabel(option.label, option.filter == filter || option.filter == BoardFilter() && filter.category == null) { change(option.filter) }
            }
        }
        if (orders.isNotEmpty()) Box {
            var open by remember { mutableStateOf(false) }
            val chosen = orders.firstOrNull { it.filter == filter }
            Row(Modifier.clickable { open = true }.heightIn(min = 48.dp).padding(horizontal = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Glyph(Symbol.Sort, "排序", 18, MaterialTheme.colorScheme.secondary)
                Text(chosen?.label ?: "排序", style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    modifier = Modifier.widthIn(max = 108.dp), overflow = TextOverflow.Ellipsis)
            }
            DropdownMenu(open, { open = false }) {
                for (item in listOf(BoardOption("默认顺序", BoardFilter())) + orders) {
                    DropdownMenuItem({ Text(item.label) }, { open = false; change(item.filter) },
                        trailingIcon = { if (item.filter == filter) Glyph(Symbol.Check, size = 18) })
                }
            }
        }
    }
    HorizontalDivider()
}

private fun LazyListScope.topicItems(topics: List<Topic>, reader: Reader, additions: Set<Long>, positions: Map<Long, app.kf.data.ReadingPosition>) {
    items(topics, key = { it.ref.id }, contentType = { "topic" }) { topic ->
        TopicItem(topic, reader, topic.ref.id in additions, positions[topic.ref.id]?.label(), feed = true)
    }
}

@Composable
internal fun TopicItem(topic: Topic, reader: Reader, added: Boolean = false, progress: String? = null, feed: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    var choose by remember { mutableStateOf(false) }
    fun author() { topic.member?.let { reader.show(CommunityRoute(Section.Member, it)) } }
    Row(Modifier.fillMaxWidth().clickable {
        // A row needs the current position only when tapped. Only the open dialog observes changes.
        if (topic.ref.id in reader.library.data.value.positions) choose = true else reader.open(topic)
    }.padding(horizontal = 18.dp, vertical = if (feed) 15.dp else 13.dp)) {
        if (feed && LocalDensity.current.fontScale < 1.5f) {
            Box(Modifier.padding(end = 12.dp, top = 2.dp).then(if (topic.member == null) Modifier else
                Modifier.clickable(onClickLabel = "查看用户主页", onClick = ::author))) { Avatar(topic.author, 37) }
        }
        Column(Modifier.weight(1f)) {
            Text(topic.title, maxLines = 3, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.titleMedium, color = if (progress != null) colors.onSurfaceVariant else colors.onSurface)
            if (topic.member == null && LocalDensity.current.fontScale < 1.5f && progress == null && !added) {
                // A plain byline has no separate touch targets. Measure and draw it as one paragraph.
                val byline = remember(topic.category, topic.author, topic.activity, colors.secondary) {
                    buildAnnotatedString {
                        topic.category?.let { withStyle(SpanStyle(color = colors.secondary, fontWeight = FontWeight.Medium)) { append(it) } }
                        for (part in listOfNotNull(topic.author, topic.activity)) {
                            if (length > 0) append("\u2002 ")
                            append(part)
                        }
                    }
                }
                if (byline.isNotEmpty()) Text(byline, Modifier.padding(top = 6.dp), color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else FlowRow(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp)) {
                topic.category?.let {
                    Text(it, color = colors.secondary, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (topic.member != null && topic.author != null) Text(topic.author,
                    Modifier.clickable(onClickLabel = "查看用户主页", onClick = ::author),
                    color = colors.primary, style = MaterialTheme.typography.bodySmall)
                for (text in listOfNotNull(topic.author.takeIf { topic.member == null }, topic.activity)) Text(text, color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (added) Text("新动态", style = MaterialTheme.typography.labelMedium, color = colors.unread)
                if (progress != null) Text("读到$progress", color = colors.primary, style = MaterialTheme.typography.labelMedium)
            }
        }
        topic.replies?.let {
            Row(Modifier.padding(start = 10.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Glyph(Symbol.Chat, "回复", size = 15, tint = colors.onSurfaceVariant)
                Text("$it", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
        }
    }
    val current = if (choose) reader.library.data.collectAsStateWithLifecycle().value.positions[topic.ref.id] else null
    if (current != null) AlertDialog(onDismissRequest = { choose = false },
        title = { Text(topic.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = { Text("上次读到${current.label()}") },
        dismissButton = { TextButton({ choose = false; reader.open(topic) }) { Text("从头阅读") } },
        confirmButton = { Button({ choose = false; reader.resume(topic) }) { Text("继续阅读") } })
    HorizontalDivider(Modifier.padding(start = if (feed && LocalDensity.current.fontScale < 1.5f) 67.dp else 18.dp, end = 18.dp), thickness = .5.dp)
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
    Column(Modifier.fillMaxWidth().padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Glyph(Symbol.Moon, size = 32, tint = MaterialTheme.colorScheme.outline)
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
internal fun Failure(issue: Problem, retry: () -> Unit) {
    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.errorContainer).padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Glyph(if (issue == Problem.Offline) Symbol.Cloud else Symbol.Warning, size = 19, tint = MaterialTheme.colorScheme.onErrorContainer)
        Text(issue.message, Modifier.weight(1f).padding(10.dp), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onErrorContainer)
        TextButton(retry) { Text("重试") }
    }
}
