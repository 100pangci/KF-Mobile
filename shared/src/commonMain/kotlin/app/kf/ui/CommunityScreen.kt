package app.kf.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.data.Attempt
import app.kf.data.claimBlocked
import app.kf.data.checkingReward
import app.kf.data.ResultState
import app.kf.data.operations
import app.kf.data.resultLabel
import kotlin.time.Instant
import app.kf.presentation.*
import app.kf.site.pastedTopic
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun AccountScreen(reader: Reader, settings: () -> Unit) {
    val viewer = reader.viewer
    val data by reader.library.data.collectAsStateWithLifecycle()
    var records by remember { mutableStateOf(false) }
    if (records) OperationHistory(reader, data.operations) { records = false }
    val list = rememberLazyListState()
    ScrollToTopOnReselect(list)
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Row(Modifier.fillMaxWidth().clickable(enabled = viewer != null) {
                viewer?.let { reader.show(CommunityRoute(Section.Member, MemberRef(it))) }
            }.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                    Glyph(Symbol.Moon, size = 34, tint = colors.primary)
                }
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(if (viewer != null) "我的资料" else "临时会话", style = MaterialTheme.typography.titleLarge)
                    Text(if (viewer != null) "查看签名、等级与发帖统计" else "账号未确认，记录仅本次有效", color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (viewer != null) Glyph(Symbol.Next, size = 18)
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp)) {
                @Composable fun Shortcut(icon: Symbol, label: String, click: () -> Unit) {
                    Column(Modifier.weight(1f).clickable(onClick = click).padding(vertical = 9.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Glyph(icon, size = 23, tint = colors.primary)
                        Text(label, style = MaterialTheme.typography.labelLarge)
                    }
                }
                Shortcut(Symbol.Save, "收藏") { reader.openLibrary() }
                Shortcut(Symbol.History, "历史") { reader.openLibrary(history = true) }
                Shortcut(Symbol.Edit, "草稿箱") { reader.show(Section.Drafts) }
                Shortcut(Symbol.Settings, "设置", settings)
            }
        }
        item {
            MenuRow("操作记录", "查看结果与历史归档", icon = Symbol.History) { records = true }
        }
        val groups = listOf("论坛" to listOf(Section.Shared to Symbol.Share,
            Section.Rank to Symbol.Trophy, Section.Help to Symbol.Help),
            "等级、资产与活动" to listOf(Section.Bank to Symbol.Bank, Section.Account to Symbol.Star, Section.Progress to Symbol.Timer,
                Section.Growth to Symbol.Sparkles, Section.Game to Symbol.Game))
        for ((label, sections) in groups) {
            item { HorizontalDivider(thickness = 7.dp, color = colors.surfaceContainerLow); SectionTitle(label) }
            items(sections) { (target, mark) ->
                MenuRow(target.title, enabled = viewer != null, icon = mark) { reader.show(target) }
            }
        }
        item { HorizontalDivider(thickness = 7.dp, color = colors.surfaceContainerLow); SectionTitle("账号设置") }
        item { MenuRow("站内资料与偏好", "签名、头像、每页数量与账户信息", viewer != null, Symbol.User) { reader.composer.open(Target(Operation.Profile)) } }
        item { MenuRow("屏蔽列表", enabled = viewer != null, icon = Symbol.Ban) { reader.composer.open(Target(Operation.Block)) } }
    }
}

private fun Attempt.description(): String = listOfNotNull(target.topic?.let { "主题 ${it.id}" }
    ?: target.board?.let { "版块 $it" }, target.floor?.let { if (it == 0) "首楼" else "第 $it 楼" },
    target.item?.let { "项目 $it" }, createdAt?.let { Instant.fromEpochMilliseconds(it).toString().take(16).replace('T', ' ') + " UTC" }
        ?: "旧版记录，时间未知").joinToString(" · ")

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OperationHistory(reader: Reader, rows: List<Attempt>, dismiss: () -> Unit) {
    var detail by remember { mutableStateOf<String?>(null) }
    val selected = rows.firstOrNull { it.id == detail }
    val ordered = remember(rows) { rows.sortedByDescending { it.createdAt ?: 0 } }
    val counts = remember(rows) { rows.groupingBy { it.resultLabel }.eachCount() }
    val unfiled = rows.filter { !it.archived && it.state != ResultState.Prepared }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        LazyColumn(Modifier.fillMaxWidth().fillMaxHeight(.85f), contentPadding = PaddingValues(bottom = 20.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("操作记录 · ${rows.size}", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (unfiled.isNotEmpty()) TextButton({ reader.library.archive(unfiled) }) { Text("全部归档") }
                }
                Text(if (rows.isEmpty()) "暂无操作记录" else counts.entries.joinToString("　") { "${it.key} ${it.value}" },
                    Modifier.padding(horizontal = 20.dp, vertical = 10.dp), style = MaterialTheme.typography.bodyMedium)
                Text("归档保留创作和防重保护，不会重新提交。", Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            items(ordered, key = { it.id }) { row ->
                HorizontalDivider()
                MenuRow(row.target.operation.label + " · " + row.resultLabel, row.description() + if (row.archived) " · 已归档" else "") { detail = row.id }
            }
        }
    }
    if (selected != null) AlertDialog(onDismissRequest = { detail = null }, title = { Text(selected.target.operation.label) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(selected.description())
            Text(selected.resultLabel, style = MaterialTheme.typography.titleMedium)
            if (selected.reason.isNotEmpty()) Text(selected.reason)
            if (selected.superseded && selected.target.operation == Operation.Move) Text("已确认同一主题随后移到其他分类，旧记录不再阻止移回。")
            else if (selected.superseded) Text("同一楼层已有确认的后续编辑，旧版本不再阻止回改。")
            else if (selected.state == ResultState.Unverifiable) Text("无法确认当时是否执行。归档不会解除重复操作保护。")
            if (selected.state == ResultState.Refresh) Text("已保留付款记录，不会再次付款。")
            val draft = selected.creation
            if (draft != null) SelectionContainer { Text(listOf(draft.title, draft.body).filter { it.isNotBlank() }.joinToString("\n")) }
        } }, confirmButton = { TextButton({ detail = null }) { Text("关闭") } },
        dismissButton = { if (!selected.archived) TextButton({ reader.library.archive(listOf(selected)); detail = null }) { Text("归档") } })
}

@Composable
internal fun SectionTitle(text: String) {
    Text(text, Modifier.padding(horizontal = 20.dp, vertical = 12.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun MenuRow(label: String, subtitle: String = "", enabled: Boolean = true, icon: Symbol? = null, click: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().then(if (click != null) Modifier.clickable(enabled = enabled, onClick = click) else Modifier)
        .heightIn(min = 52.dp).padding(horizontal = 20.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            Glyph(icon, size = 20, tint = if (enabled) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outline)
            Spacer(Modifier.width(14.dp))
        }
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
internal fun MessageTabs(reader: Reader, selected: Section) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        for (box in messageSections) TabLabel(when (box) {
            Section.Tracking -> "跟踪"
            Section.Mentions -> "提及我"
            Section.Scores -> "评分"
            else -> box.title
        }, selected == box) { reader.mailbox(box) }
    }
    HorizontalDivider(thickness = .5.dp)
}

@Composable
internal fun CommunityBar(reader: Reader, frame: CommunityFrame) {
    val state by frame.state.collectAsStateWithLifecycle()
    val query = state.remote
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(reader::back) { Glyph(Symbol.Back, "返回") }
        Text(state.remote?.let { it.keyword.ifBlank { if (it.member != null) "用户主题" else "作者搜索" } } ?: frame.route.section.title,
            Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 1)
        if (state.loading) TextButton(frame::cancel) { Text("取消") }
        else if (query != null) {
            if (state.issue != Problem.SearchFee) IconButton({ frame.remote(query) }, enabled = state.wait == 0) { Glyph(Symbol.Refresh, "重新搜索") }
        } else if (frame.route.section !in setOf(Section.Message, Section.Drafts, Section.Results, Section.Local)) {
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
    val mailbox = route.section in messageSections && frame.origin.tab == app.kf.presentation.Tab.Messages && frame.origin.panel == null
    if (mailbox) ScrollToTopOnReselect(list)
    if (route.section == Section.Results) LaunchedEffect(frame, list) {
        snapshotFlow { list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset }.collectLatest { (index, offset) ->
            frame.firstIndex = index; frame.firstOffset = offset
        }
    }
    val next = page?.searchNext
    val query = state.remote
    if (query != null && page != null && page.rows.isNotEmpty()) {
        val scope = when {
            query.member != null -> "用户主题"
            query.board != null -> "版内"
            else -> "全站"
        }
        Text(listOfNotNull(scope, query.author.takeIf { it.isNotBlank() }?.let { "作者 · $it" }, "已加载 ${page.rows.size} 条").joinToString("  ·  "),
            Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 9.dp), style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    if (next?.continuous == true && query != null && state.issue == null && !state.loading && !state.pagingPaused) {
        LaunchedEffect(next, list, state.limit) {
            snapshotFlow { list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }.collectLatest { last ->
                if (last > 0 && last >= page.rows.size - 4 && list.isScrollInProgress) frame.remote(query, next)
            }
        }
    }
    DisposableEffect(frame) {
        onDispose { frame.firstIndex = list.firstVisibleItemIndex; frame.firstOffset = list.firstVisibleItemScrollOffset }
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (state.loading) LinearProgressIndicator(Modifier.fillMaxSize())
    }
    state.issue?.let { issue ->
        when {
            route.section == Section.Message -> Hint(issue.message)
            state.wait > 0 -> Text("请在 ${state.wait} 秒后重试", Modifier.padding(16.dp))
            query != null && issue in setOf(Problem.SearchFee, Problem.SearchExpired) -> Hint(issue.message)
            query != null -> Failure(issue) { frame.remote(query, state.failedPage) }
            else -> Failure(issue, frame::load)
        }
    }
    val content: @Composable () -> Unit = {
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = list, contentPadding = PaddingValues(bottom = 24.dp)) {
        if (route.section == Section.Local) item {
            SearchBox(reader, frame, state)
        }
        if (route.section == Section.Inbox && !mailbox) item {
            MenuRow("写私信", icon = Symbol.Mail) { reader.composer.open(Target(Operation.Mail)) }
        }
        if (page == null && state.loading) item { LoadingSkeleton() }
        if (page == null && !state.loading && state.issue == null && route.section != Section.Local) {
            if (route.section == Section.Message) item {
                MenuRow("已停止等待，返回消息列表", click = reader::back)
            } else if (state.remote != null) item { MenuRow("搜索已取消，返回修改条件", click = reader::back) }
            else item { MenuRow("已取消，点此重新加载", click = frame::load) }
        }
        if (page != null) {
            if (page.title.isNotEmpty() || page.detail.isNotEmpty()) item { CommunityHeader(route.section, page) }
            if (page.content.isNotEmpty()) item { CommunityContent(reader, page.content) }
            else if (route.section == Section.Message) item { Hint("这封私信没有可显示的内容") }
            if (page.recipient != null || page.searchableMember != null) item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (page.recipient != null) FilledTonalButton({ reader.composer.open(Target(Operation.Mail, member = page.recipient)) }) {
                        Glyph(Symbol.Mail, size = 18); Spacer(Modifier.width(7.dp)); Text(if (route.section == Section.Message) "回复私信" else "写私信")
                    }
                    if (page.searchableMember != null) OutlinedButton({ reader.searchForum(ForumQuery(member = page.searchableMember)) }) {
                        Glyph(Symbol.Search, size = 18); Spacer(Modifier.width(7.dp)); Text("用户主题")
                    }
                }
            }
            if (route.section == Section.Bank) item {
                FlowRow(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilledTonalButton({ reader.show(Section.Ledger) }) { Glyph(Symbol.History, size = 18); Spacer(Modifier.width(6.dp)); Text("操作记录") }
                    for (op in listOf(Operation.Transfer, Operation.Withdraw)) OutlinedButton({ reader.composer.open(Target(op)) }) { Text(op.label) }
                }
            }
            if (route.section == Section.Member) item {
                MenuRow("该用户的主题 · 本机", "仅显示已确认作者的本机主题", icon = Symbol.Read) {
                    reader.show(CommunityRoute(Section.Local, member = route.member))
                }
            }
            if (page.tabs.isNotEmpty()) item {
                Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    for ((label, target) in page.tabs) TabLabel(label, target == route.copy(page = 1)) { if (target != route) reader.show(target) }
                }
                HorizontalDivider(thickness = .5.dp)
            }
            page.previous?.let { item { MenuRow("上一页") { reader.show(it) } } }
            if (page.rows.isEmpty() && page.searchNext == null) item {
                EmptyState(if (mailbox) Symbol.Mail else Symbol.Search, when (route.section) {
                    Section.Local -> "本机没有匹配的主题"
                    Section.Results -> "没有匹配的主题，试试其他关键词"
                    Section.Outbox -> "发件箱里还没有副本"
                    Section.Inbox -> "还没有收到私信"
                    Section.Tracking -> "暂无跟踪中的消息"
                    Section.Mentions -> "还没有人提及你"
                    Section.Favorites -> "站内收藏为空"
                    else -> "暂无记录"
                })
            }
            val rows = when (route.section) {
                Section.Local, Section.GameRank, Section.Auras -> page.rows.take(state.limit)
                Section.Member, Section.Bank, Section.Message -> emptyList()
                else -> page.rows
            }
            items(rows, key = if (route.section == Section.Results) ({ entry: Entry -> "${entry.topic?.ref?.id}/${entry.reply?.id}" }) else null) { entry ->
                when {
                    entry.target?.section == Section.Message -> MessageRow(entry, route, reader) {
                        reader.show(entry.target)
                    }
                    route.section == Section.Ledger -> MenuRow(entry.title, entry.subtitle, icon = Symbol.Wallet)
                    route.section in setOf(Section.Account, Section.Game) && entry.subtitle.isNotBlank() && entry.actions.isEmpty() -> Statistic(entry)
                    route.section == Section.Scores && entry.topic != null -> {
                        MenuRow(entry.title, entry.subtitle, icon = Symbol.Star) { reader.open(entry.topic) }
                        entry.actions.singleOrNull()?.let { action ->
                            OutlinedButton({ reader.composer.open(action) }, Modifier.padding(start = 18.dp)) { Text("查看评分详情") }
                        }
                    }
                    entry.actions.isNotEmpty() -> {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (entry.color == null) {
                                    Avatar(entry.title, 36, when (route.section) {
                                        Section.Inventory -> Symbol.Box
                                        Section.Shop -> Symbol.Coin
                                        Section.Game -> Symbol.Game
                                        else -> Symbol.Sparkles
                                    })
                                    Spacer(Modifier.width(12.dp))
                                } else entry.color.let { rgb ->
                                    Box(Modifier.size(26.dp).background(Color(rgb or 0xff000000.toInt()), CircleShape))
                                    Spacer(Modifier.width(12.dp))
                                }
                                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(entry.title, style = MaterialTheme.typography.titleSmall)
                                    if (entry.subtitle.isNotBlank()) Text(entry.subtitle, style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                itemVerticalAlignment = Alignment.CenterVertically) {
                                if (entry.priceLabel != null) Text("标价 · ${entry.priceLabel}", Modifier.weight(1f),
                                    color = MaterialTheme.colorScheme.warning, style = MaterialTheme.typography.labelLarge)
                                for (target in entry.actions) {
                                    if (target.operation == Operation.Claim) {
                                        val records by reader.library.data.collectAsStateWithLifecycle()
                                        if (records.claimBlocked(target)) {
                                            val same = target.rewardPeriod != null && records.operations.any { it.target == target &&
                                                it.state !in setOf(ResultState.Rejected, ResultState.NotSent) }
                                            Text(when {
                                                records.checkingReward -> "正在核验今日奖励"
                                                same -> "本周期已有领取记录"
                                                else -> "已有领取记录，尚未确认新周期"
                                            }, style = MaterialTheme.typography.bodyMedium)
                                            continue
                                        }
                                    }
                                    OutlinedButton({ reader.composer.open(target) }, enabled = reader.viewer != null,
                                        shape = MaterialTheme.shapes.medium) {
                                        if (target.operation == Operation.Smelt) Glyph(Symbol.Warning, size = 16, tint = MaterialTheme.colorScheme.warning)
                                        Text(target.operation.label, Modifier.padding(horizontal = 3.dp))
                                    }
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
                    entry.topic != null -> TopicItem(entry.topic, reader)
                    entry.target != null -> MenuRow(entry.title, entry.subtitle, icon = Symbol.User) { reader.show(entry.target) }
                    route.section == Section.Help || route.section == Section.GameHelp -> SelectionContainer {
                        Text(entry.title, Modifier.padding(horizontal = 20.dp, vertical = 8.dp), style = MaterialTheme.typography.bodyLarge)
                    }
                    else -> MenuRow(entry.title, entry.subtitle)
                }
            }
            if (rows.isNotEmpty() && rows.size < page.rows.size) item { MenuRow("加载更多 · ${rows.size} / ${page.rows.size}", click = frame::more) }
            else if (next != null && query != null && state.issue == null) item {
                MenuRow(if (state.loading) "正在加载第 ${next.page} 页" else "加载第 ${next.page} 页", enabled = !state.loading) {
                    frame.remote(query, next)
                }
            }
            page.next?.let { item { MenuRow("下一页") { reader.show(it) } } }
        }
    }
    }
    if (mailbox) PullToRefreshBox(state.loading && page != null, frame::load) { content() } else content()
}

@Composable
private fun MessageRow(entry: Entry, route: CommunityRoute, reader: Reader, open: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).clickable(onClick = open).padding(start = 18.dp, end = 8.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box {
                Avatar(entry.correspondent, 42)
                if (entry.unread) Spacer(Modifier.align(Alignment.TopEnd).size(10.dp).background(colors.unread, CircleShape))
            }
            Column(Modifier.padding(start = 13.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(entry.title, style = MaterialTheme.typography.bodyLarge, fontWeight = if (entry.unread) FontWeight.Bold else FontWeight.Medium)
                Text(entry.subtitle, color = if (entry.unread) colors.primary else colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
        if (route.section in setOf(Section.Inbox, Section.Outbox)) ItemActions("消息操作", listOfNotNull(
            Operation.Mail.takeIf { entry.member != null }, Operation.DeleteMail)) { op ->
            reader.composer.open(if (op == Operation.Mail) Target(op, member = entry.member)
                else Target(op, message = requireNotNull(entry.target).id, box = route.section, page = route.page))
        }
    }
    HorizontalDivider(Modifier.padding(start = 73.dp), thickness = .5.dp)
}

@Composable
internal fun EmptyState(icon: Symbol, text: String) {
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Glyph(icon, size = 34, tint = MaterialTheme.colorScheme.outline)
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Statistic(entry: Entry) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(entry.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(entry.subtitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.secondary)
    }
    DividerInset()
}

@Composable
private fun CommunityHeader(section: Section, page: CommunityPage) {
    val c = MaterialTheme.colorScheme
    val bank = section == Section.Bank
    val member = section == Section.Member
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (member) { Avatar(page.title, 58); Spacer(Modifier.width(14.dp)) }
            if (section == Section.Message && page.detail.isNotBlank()) {
                Avatar(page.detail, 42); Spacer(Modifier.width(12.dp))
            }
            if (bank || section in setOf(Section.Growth, Section.Progress, Section.Account)) {
                Glyph(if (bank) Symbol.Bank else Symbol.Trophy, size = 26, tint = if (bank) c.success else c.warning)
                Spacer(Modifier.width(12.dp))
            }
            Column {
                if (page.title.isNotEmpty()) Text(page.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                if (page.detail.isNotEmpty() && !bank) Text(page.detail, Modifier.padding(top = 5.dp), color = c.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            }
        }
        if ((member || bank) && page.rows.isNotEmpty()) {
            val columns = if (LocalDensity.current.fontScale > 1.3f) 2 else 3
            Column(Modifier.fillMaxWidth().background(if (bank) c.tertiaryContainer else c.surfaceContainerLow, MaterialTheme.shapes.medium).padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                for (group in page.rows.chunked(columns)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (entry in group) Column(Modifier.weight(1f)) {
                        Text(entry.title, style = MaterialTheme.typography.bodySmall, color = if (bank) c.onTertiaryContainer else c.onSurfaceVariant)
                        Text(entry.subtitle, style = MaterialTheme.typography.titleMedium, color = if (bank) c.onTertiaryContainer else c.onSurface)
                    }
                }
            }
        }
        if (bank && page.detail.isNotBlank()) Text(page.detail, style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
    }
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
        if (data.drafts.isEmpty()) item { EmptyState(Symbol.Edit, "还没有草稿") }
        items(data.drafts, key = { it.target.key }) { draft ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    MenuRow(draft.target.operation.label,
                        remember(draft) { draft.excerpt() }, icon = when {
                            draft.target.operation == Operation.Mail -> Symbol.Mail
                            else -> Symbol.Edit
                        }) { reader.composer.open(draft.target) }
                }
                IconButton({ remove = draft }) { Glyph(Symbol.Close, "删除草稿") }
            }
        }
    }
    remove?.let { draft -> AlertDialog(onDismissRequest = { remove = null }, title = { Text("删除这份本机草稿？") },
        confirmButton = { TextButton({ reader.composer.remove(draft); remove = null }) { Text("删除") } },
        dismissButton = { TextButton({ remove = null }) { Text("取消") } }) }
}

@Composable
private fun SearchBox(reader: Reader, frame: CommunityFrame, state: CommunityState) {
    val focus = LocalFocusManager.current
    var value by remember { mutableStateOf(frame.keyword) }
    var area by remember { mutableStateOf(frame.area) }
    var forum by remember { mutableStateOf(frame.forum) }
    var author by remember { mutableStateOf(frame.author) }
    val data by reader.library.data.collectAsStateWithLifecycle()
    val link = forum && (value.contains("://") || value.trimStart().startsWith("//"))
    val target = remember(value, link) { if (link) value.pastedTopic() else null }
    val valid = when {
        link -> target != null
        forum -> value.isNotBlank() || author.isNotBlank()
        else -> value.isNotBlank() || frame.route.member != null
    }
    fun submit() {
        if (!valid || state.loading || reader.navigation.value.topic != null || reader.navigation.value.panel !== frame) return
        focus.clearFocus()
        when {
            target != null -> reader.open(Topic(target, "主题 ${target.id}"))
            forum -> reader.searchForum(ForumQuery(value.trim(), author.trim(), frame.route.id))
            else -> frame.search()
        }
    }
    Column(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) {
        if (reader.viewer != null && frame.route.member == null) Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            TabLabel(if (frame.route.id == null) "论坛" else "版内", forum) { if (!forum) { forum = true; frame.switchSearch(true) } }
            TabLabel("本机", !forum) { if (forum) { forum = false; frame.switchSearch(false) } }
        }
        val hint = when {
            forum -> "标题关键词或站内主题链接"
            frame.route.member == null -> "搜索本机内容"
            else -> "筛选该作者的缓存主题"
        }
        SearchField(value, hint, "清空关键词", {
            // Preserve overlong links as invalid, never open a truncated prefix.
            value = if (it.contains("://")) it.trim().take(257) else it.take(120)
            frame.keyword = value
        }, Modifier.fillMaxWidth(), ::submit)
        if (link) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(target?.let { "主题 ${it.id}" } ?: "请粘贴包含 tid 和 sf 的绯月主题首页链接", Modifier.weight(1f),
                    style = MaterialTheme.typography.bodyMedium)
                Button(::submit, enabled = !state.loading && valid) { Text("打开主题") }
            }
            return@Column
        }
        if (forum) SearchField(author, "作者用户名（可选）", "清空用户名", { author = it.take(100); frame.author = author },
            Modifier.padding(top = 8.dp).fillMaxWidth(), ::submit)
        else Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (choice in SearchArea.entries) TabLabel(choice.label, choice == area) { area = choice; frame.area = choice }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (!forum) "仅查缓存、收藏和历史" else "遇到收费提示会停止搜索", Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Button(::submit, enabled = !state.loading && valid) { Text("搜索") }
        }
        if (state.page != null) Text("${state.query?.area?.label} · ${state.query?.term.orEmpty()}  ${state.page.rows.size} 项",
            Modifier.padding(top = 12.dp), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
        else if (!state.loading && state.issue == null && state.query != null) {
            Text("已取消本机搜索，可以修改条件后重新搜索。", style = MaterialTheme.typography.bodyMedium)
        }
        if (state.page == null && !state.loading && frame.route.member == null) {
            val last by reader.lastResults.collectAsStateWithLifecycle()
            if (last != null) MenuRow("上次论坛结果", icon = Symbol.History, click = reader::reopenResults)
            if (data.searches.isNotEmpty() || last != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("搜索历史", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                    TextButton(reader::forgetSearches) { Text("清除历史") }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for (term in data.searches) SuggestionChip({ value = term; frame.keyword = term }, { Text(term, maxLines = 1) })
                }
            }
        }
    }
}
