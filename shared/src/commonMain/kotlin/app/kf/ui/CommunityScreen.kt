package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.*
import app.kf.presentation.*

@Composable
internal fun AccountScreen(reader: Reader) {
    val viewer = reader.viewer
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Surface(modifier = Modifier.fillMaxWidth().padding(16.dp), color = MaterialTheme.colorScheme.primaryContainer,
                shape = MaterialTheme.shapes.extraLarge, enabled = viewer != null,
                onClick = { viewer?.let { reader.show(CommunityRoute(Section.Member, MemberRef(it))) } }) {
                Row(Modifier.padding(22.dp), verticalAlignment = Alignment.CenterVertically) {
                    Glyph(Symbol.Moon, size = 32)
                    Text(if (viewer != null) "我的资料" else "临时会话 · 账号未确认", Modifier.weight(1f).padding(start = 16.dp),
                        style = MaterialTheme.typography.titleLarge)
                    if (viewer != null) Glyph(Symbol.Next)
                }
            }
        }
        val groups = listOf("消息与互动" to listOf(Section.Inbox, Section.Outbox, Section.Tracking, Section.Mentions, Section.Scores),
            "论坛" to listOf(Section.Favorites, Section.Shared, Section.Rank, Section.Help, Section.Local))
        for ((label, sections) in groups) {
            item { SectionTitle(label) }
            items(sections) { target ->
                MenuRow(target.title, enabled = viewer != null || target == Section.Local) { reader.show(target) }
            }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun MenuRow(label: String, subtitle: String = "", enabled: Boolean = true, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(enabled = enabled, onClick = click) else Modifier)
        .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label, color = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outline,
                style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            if (subtitle.isNotBlank()) Text(subtitle, Modifier.padding(top = 4.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium)
        }
        if (click != null && enabled) Glyph(Symbol.Next, size = 18, tint = MaterialTheme.colorScheme.outline)
    }
    DividerInset()
}

@Composable
internal fun CommunityBar(reader: Reader, frame: CommunityFrame) {
    val state by frame.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(reader::back) { Glyph(Symbol.Back, "返回") }
        Text(frame.route.section.title, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
        if (state.loading) TextButton(frame::cancel) { Text("取消") }
        else if (frame.route.section != Section.Message && frame.route.section != Section.Drafts) {
            IconButton(frame::load) { Glyph(Symbol.Refresh, "刷新") }
        }
    }
}

@Composable
internal fun CommunityScreen(reader: Reader, frame: CommunityFrame) {
    val state by frame.state.collectAsStateWithLifecycle()
    val page = state.page
    val route = frame.route
    val list = rememberLazyListState(frame.firstIndex, frame.firstOffset)
    var confirm by remember { mutableStateOf<CommunityRoute?>(null) }
    DisposableEffect(frame) {
        onDispose { frame.firstIndex = list.firstVisibleItemIndex; frame.firstOffset = list.firstVisibleItemScrollOffset }
    }
    if (state.loading) LinearProgressIndicator(Modifier.fillMaxWidth())
    state.issue?.let { if (route.section == Section.Message) Hint(it.message) else Failure(it, frame::load) }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (route.section == Section.Local) item { SearchBox(frame, state) }
        if (page == null && state.loading) item { LoadingSkeleton() }
        if (page == null && !state.loading && state.issue == null && route.section != Section.Local) {
            item { MenuRow("已取消，点此重新加载", click = frame::load) }
        }
        if (page != null) {
            if (page.title.isNotEmpty() || page.detail.isNotEmpty()) item {
                Surface(color = MaterialTheme.colorScheme.surfaceContainerLow, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(20.dp)) {
                        if (page.title.isNotEmpty()) Text(page.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge)
                        if (page.detail.isNotEmpty()) Text(page.detail, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            if (route.section == Section.Member) item {
                MenuRow("该用户的主题 · 本机", "仅显示已有可靠作者标识的主题") {
                    reader.show(CommunityRoute(Section.Local, member = route.member))
                }
            }
            if (route.section == Section.Favorites && page.rows.isNotEmpty()) item {
                TextButton({ reader.library.importTopics(page.rows.mapNotNull { it.topic }) }, Modifier.padding(horizontal = 12.dp)) {
                    Text("将本页合并到本机收藏")
                }
            }
            if (page.tabs.isNotEmpty()) item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, target) in page.tabs) FilterChip(target == route, { if (target != route) reader.show(target) }, { Text(label) })
                }
            }
            page.previous?.let { item { MenuRow("上一页") { reader.show(it) } } }
            if (page.rows.isEmpty()) item { Hint(if (route.section == Section.Local) "本机没有匹配的主题" else "暂无记录") }
            items(page.rows) { entry ->
                when {
                    entry.post != null -> MenuRow(entry.title, entry.subtitle) { reader.open(requireNotNull(entry.topic)) }
                    entry.topic != null -> TopicItem(entry.topic, reader)
                    entry.target != null -> MenuRow(entry.title, entry.subtitle) {
                        if (entry.confirmRead) confirm = entry.target else reader.show(entry.target)
                    }
                    route.section == Section.Message || route.section == Section.Help -> SelectionContainer {
                        Text(entry.title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    else -> MenuRow(entry.title, entry.subtitle)
                }
            }
            page.next?.let { item { MenuRow("下一页") { reader.show(it) } } }
        }
    }
    confirm?.let { target -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text("打开私信？") },
        text = { Text("论坛可能将这封私信标记为已读。") },
        confirmButton = { Button({ confirm = null; reader.show(target) }) { Text("打开") } },
        dismissButton = { TextButton({ confirm = null }) { Text("取消") } }) }
}

@Composable
private fun SearchBox(frame: CommunityFrame, state: CommunityState) {
    val focus = LocalFocusManager.current
    var value by remember { mutableStateOf(frame.keyword) }
    var area by remember { mutableStateOf(frame.area) }
    fun submit() { focus.clearFocus(); frame.search() }
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        OutlinedTextField(value, { value = it.take(120); frame.keyword = value }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(if (frame.route.member == null) "搜索本机内容" else "筛选该作者的缓存主题") },
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { submit() }),
            trailingIcon = { if (value.isNotEmpty()) IconButton({ value = ""; frame.keyword = "" }) { Glyph(Symbol.Close, "清空关键词") } })
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (choice in SearchArea.entries) FilterChip(choice == area, { area = choice; frame.area = choice }, { Text(choice.label) })
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("仅查缓存、收藏和历史。论坛搜索的费用与频率尚未确认。", Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(::submit, enabled = !state.loading && (value.isNotBlank() || frame.route.member != null)) { Text("搜索") }
        }
        if (state.page != null) Text("${state.query?.area?.label} · ${state.query?.term.orEmpty()}  ${state.page.rows.size} 项",
            Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
    }
}
