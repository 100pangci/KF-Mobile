package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.*
import app.kf.domain.Target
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
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                FilledTonalButton({ reader.composer.open(Target(Operation.Mail)) }, Modifier.weight(1f), enabled = viewer != null) { Text("写私信") }
                FilledTonalButton({ reader.show(Section.Drafts) }, Modifier.weight(1f)) { Text("草稿箱") }
            }
        }
        val groups = listOf("消息与互动" to listOf(Section.Inbox, Section.Outbox, Section.Tracking, Section.Mentions, Section.Scores),
            "论坛" to listOf(Section.Favorites, Section.Shared, Section.Rank, Section.Local, Section.Help),
            "等级、资产与活动" to listOf(Section.Account, Section.Progress, Section.Growth, Section.Bank, Section.Game))
        for ((label, sections) in groups) {
            item { SectionTitle(label) }
            items(sections) { target ->
                MenuRow(target.title, enabled = viewer != null || target == Section.Local) { reader.show(target) }
            }
        }
        item { SectionTitle("账号设置") }
        item { MenuRow("站内资料与偏好", "签名、头像、每页数量与账户信息", viewer != null) { reader.composer.open(Target(Operation.Profile)) } }
        item { MenuRow("屏蔽列表", enabled = viewer != null) { reader.composer.open(Target(Operation.Block)) } }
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
        else if (frame.route.section !in setOf(Section.Message, Section.Drafts, Section.Results)) {
            IconButton(frame::load) { Glyph(Symbol.Refresh, "刷新") }
        }
    }
}

@Composable
internal fun CommunityScreen(reader: Reader, frame: CommunityFrame) {
    if (frame.route.section == Section.Drafts) { DraftScreen(reader); return }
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
        if (route.section == Section.Local) item {
            SearchBox(frame, state)
            FlowRow(Modifier.padding(horizontal = 12.dp)) {
                if (reader.viewer != null) TextButton({ reader.composer.open(Target(Operation.Search)) }) { Text("论坛搜索 · 先查看风险") }
                if (reader.hasResults) TextButton(reader::reopenResults) { Text("上次论坛结果") }
            }
        }
        if (route.section == Section.Favorites) item {
            TextButton({ reader.composer.open(Target(Operation.Folder)) }, Modifier.padding(horizontal = 12.dp)) { Text("新建站内分类") }
        }
        if (route.section == Section.Inbox) item {
            TextButton({ reader.composer.open(Target(Operation.Mail)) }, Modifier.padding(horizontal = 12.dp)) { Text("写私信") }
        }
        if (page == null && state.loading) item { LoadingSkeleton() }
        if (page == null && !state.loading && state.issue == null && route.section != Section.Local) {
            if (route.section == Section.Message) item {
                MenuRow("已停止等待，返回消息列表", "请求可能已送达，收件状态以重新读取的列表为准。", click = reader::back)
            } else item { MenuRow("已取消，点此重新加载", click = frame::load) }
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
            if (page.recipient != null || page.searchableMember != null) item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (page.recipient != null) FilledTonalButton({ reader.composer.open(Target(Operation.Mail, member = page.recipient)) }) { Text("写私信") }
                    if (page.searchableMember != null) TextButton({ reader.composer.open(Target(Operation.ByMember, member = page.searchableMember)) }) {
                        Text("站内主题 · 搜索")
                    }
                }
            }
            if (route.section == Section.Bank) item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ reader.show(Section.Ledger) }) { Text("操作记录") }
                    for (op in listOf(Operation.Transfer, Operation.Withdraw)) OutlinedButton({ reader.composer.open(Target(op)) }) { Text(op.label) }
                }
            }
            if (route.section == Section.Member) item {
                MenuRow("该用户的主题 · 本机", "仅显示已有可靠作者标识的主题") {
                    reader.show(CommunityRoute(Section.Local, member = route.member))
                }
            }
            if (route.section == Section.Favorites && page.rows.isNotEmpty()) item {
                val saved by reader.favorites.collectAsStateWithLifecycle()
                val topics = remember(page) { page.rows.mapNotNull { it.topic }.distinctBy { it.ref.id } }
                val present = remember(saved, topics) {
                    val ids = saved.mapTo(mutableSetOf()) { it.ref.id }
                    topics.count { it.ref.id in ids }
                }
                Column(Modifier.padding(horizontal = 18.dp, vertical = 6.dp)) {
                    Text("本页 ${topics.size} 个主题，已有 $present 个在本机收藏中。", style = MaterialTheme.typography.bodyMedium)
                    if (present < topics.size) TextButton({ reader.library.importTopics(topics) }) {
                        Text("将本页合并到本机收藏")
                    }
                }
            }
            if (page.tabs.isNotEmpty()) item {
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((label, target) in page.tabs) FilterChip(target == route.copy(page = 1), { if (target != route) reader.show(target) }, { Text(label) })
                }
            }
            page.previous?.let { item { MenuRow("上一页") { reader.show(it) } } }
            if (page.rows.isEmpty() && page.searchNext == null) item { Hint(if (route.section == Section.Local) "本机没有匹配的主题" else "暂无记录") }
            val rows = if (route.section in listOf(Section.Local, Section.Results, Section.GameRank, Section.Auras)) page.rows.take(state.limit) else page.rows
            items(rows) { entry ->
                when {
                    route.section == Section.Scores && entry.topic != null -> {
                        MenuRow(entry.title) { reader.open(entry.topic) }
                        entry.actions.singleOrNull()?.let { action ->
                            TextButton({ reader.composer.open(action) }, Modifier.padding(start = 12.dp)) { Text("查看评分详情") }
                        }
                    }
                    entry.actions.isNotEmpty() -> {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                entry.color?.let { rgb ->
                                    Box(Modifier.size(26.dp).background(Color(rgb or 0xff000000.toInt()), CircleShape))
                                    Spacer(Modifier.width(12.dp))
                                }
                                Text(entry.title, style = MaterialTheme.typography.bodyMedium)
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (target in entry.actions) OutlinedButton({ reader.composer.open(target) }, enabled = reader.viewer != null) {
                                    Text(target.operation.label)
                                }
                            }
                        }
                        DividerInset()
                    }
                    entry.post != null -> MenuRow(entry.title, entry.subtitle) {
                        val topic = requireNotNull(entry.topic)
                        if (entry.post.id != null) reader.openReply(topic, entry.post.id) else reader.open(topic)
                    }
                    entry.reply != null && entry.topic != null -> MenuRow(entry.title,
                        listOfNotNull(entry.topic.author, entry.topic.activity, "定位回复").joinToString(" · ")) { reader.openReply(entry.topic, entry.reply) }
                    entry.topic != null && route.section == Section.Favorites -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) { TopicItem(entry.topic, reader) }
                        ItemActions("管理站内收藏", listOf(Operation.Move, Operation.Unfavorite)) { op ->
                            reader.composer.open(Target(op, topic = entry.topic.ref))
                        }
                    }
                    entry.topic != null -> TopicItem(entry.topic, reader)
                    entry.target != null -> Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            MenuRow(entry.title, entry.subtitle) {
                                if (entry.confirmRead) confirm = entry.target else reader.show(entry.target)
                            }
                        }
                        if (route.section in setOf(Section.Inbox, Section.Outbox)) ItemActions("消息操作", listOfNotNull(
                            Operation.Mail.takeIf { entry.member != null }, Operation.DeleteMail)) { op ->
                            reader.composer.open(if (op == Operation.Mail) Target(op, member = entry.member)
                                else Target(op, message = entry.target.id, box = route.section, page = route.page))
                        }
                    }
                    route.section == Section.Message || route.section == Section.Help || route.section == Section.GameHelp -> SelectionContainer {
                        Text(entry.title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    else -> MenuRow(entry.title, entry.subtitle)
                }
            }
            if (rows.size < page.rows.size) item { MenuRow("加载更多 · ${rows.size} / ${page.rows.size}", click = frame::more) }
            else page.searchNext?.let { next -> item { MenuRow("论坛结果 · 第 ${next.page} 页", "可能继续计费，点击核对") { reader.composer.more(next) } } }
            page.next?.let { item { MenuRow("下一页") { reader.show(it) } } }
        }
    }
    confirm?.let { target -> AlertDialog(onDismissRequest = { confirm = null }, title = { Text("打开私信？") },
        text = { Text("论坛可能将这封私信标记为已读。") },
        confirmButton = { Button({ confirm = null; reader.show(target) }) { Text("打开") } },
        dismissButton = { TextButton({ confirm = null }) { Text("取消") } }) }
}

@Composable
private fun ItemActions(label: String, actions: List<Operation>, click: (Operation) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    Box {
        IconButton({ menu = true }) { Glyph(Symbol.Menu, label) }
        DropdownMenu(menu, { menu = false }) {
            for (op in actions) DropdownMenuItem({ Text(op.label) }, { menu = false; click(op) })
        }
    }
}

@Composable
private fun DraftScreen(reader: Reader) {
    val data by reader.library.data.collectAsStateWithLifecycle()
    var remove by remember { mutableStateOf<Draft?>(null) }
    LazyColumn {
        if (data.drafts.isEmpty()) item { Hint("没有保存的草稿或待核对操作") }
        items(data.drafts, key = { it.target.key }) { draft ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    MenuRow((if (draft.pending) "待核对 · " else "") + draft.target.operation.label,
                        draft.title.ifBlank { draft.body }.take(66)) { reader.composer.open(draft.target) }
                }
                if (!draft.pending) IconButton({ remove = draft }) { Glyph(Symbol.Close, "删除草稿") }
            }
        }
    }
    remove?.let { draft -> AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除这份本机草稿？") },
        confirmButton = { TextButton({ reader.composer.remove(draft); remove = null }) { Text("删除") } },
        dismissButton = { TextButton({ remove = null }) { Text("取消") } }) }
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
        else if (!state.loading && state.issue == null && state.query != null) {
            Text("已取消本机搜索，可以修改条件后重新搜索。", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
