package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.presentation.*

@Composable
fun KfApp(
    model: ForumModel,
    colors: ColorScheme? = null,
    toggleColors: (() -> Unit)? = null,
    handleBack: @Composable (Boolean, () -> Unit) -> Unit,
) {
    Theme(colors) {
        Surface(Modifier.fillMaxSize()) {
            val state by model.state.collectAsStateWithLifecycle()
            when (val app = state) {
                AppState.Starting -> Box(contentAlignment = Alignment.Center) {
                    Glyph(Symbol.Moon, size = 44, tint = MaterialTheme.colorScheme.primary)
                }
                is AppState.SignIn -> SignIn(app, model::login, model::deleteLocal)
                is AppState.Migration -> MigrationDialog(app.problem.message, model::retryMigration, model::isolateLegacy)
                AppState.CleanupFailed -> AlertDialog(
                    onDismissRequest = {}, title = { Text("本机清理尚未完成") },
                    text = { Text("请检查存储空间后重试。清理完成前，应用不会打开上次的会话。") },
                    confirmButton = { Button(model::retryCleanup) { Text("重试清理") } },
                )
                is AppState.Active -> key(app.reader) {
                    val reader = app.reader
                    val nav by reader.navigation.collectAsStateWithLifecycle()
                    handleBack(!nav.atRoot || nav.tab != Tab.Feed, reader::back)
                    ReaderShell(reader, nav, colors != null, toggleColors, app.slot, model)
                }
            }
        }
    }
}

@Composable
private fun ReaderShell(
    reader: Reader, nav: Navigation, dynamic: Boolean, toggle: (() -> Unit)?, slot: String?, model: ForumModel,
) {
    val favorites by reader.favorites.collectAsStateWithLifecycle()
    val notice by reader.notice.collectAsStateWithLifecycle()
    val holder = rememberSaveableStateHolder()
    DisposableEffect(nav.board?.id) {
        val id = nav.board?.id
        onDispose { if (id != null) holder.removeState("board-$id") }
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(notice) {
        notice?.let { snackbar.showSnackbar(it.message); reader.dismiss() }
    }
    val current = when {
        nav.topic != null -> reader.reading
        nav.board != null -> reader.listing
        else -> reader.home
    }
    val load by key(current) { current.state.collectAsStateWithLifecycle() }
    val selected = nav.topic?.let { topic -> favorites.any { it.ref.id == topic.ref.id } } ?: false
    Scaffold(
        modifier = Modifier.safeDrawingPadding(), contentWindowInsets = WindowInsets(0),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Toolbar(nav, selected, reader, current::refresh, load, dynamic, toggle, slot, model)
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (nav.atRoot) NavigationBar(windowInsets = WindowInsets(0)) {
            Tab.entries.forEach { tab ->
                val icon = when (tab) {
                    Tab.Feed -> Symbol.Feed
                    Tab.Boards -> Symbol.Grid
                    Tab.Saved -> if (nav.tab == tab) Symbol.Saved else Symbol.Save
                }
                NavigationBarItem(nav.tab == tab, { reader.select(tab) }, icon = { Glyph(icon) }, label = { Text(tab.label) })
            }
        } },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                if (nav.tab != Tab.Saved || !nav.atRoot) {
                    val status = load
                    Box(Modifier.fillMaxWidth().height(2.dp)) {
                        if (status.focus in status.loading) LinearProgressIndicator(Modifier.fillMaxSize())
                    }
                    if (nav.atRoot || (nav.topic == null && status.pages.isEmpty())) status.problem?.let { Failure(it, current::retry) }
                }
                when {
                    nav.topic != null -> key(nav.step) { TopicScreen(reader, nav.topic) }
                    nav.board != null -> holder.SaveableStateProvider("board-${nav.board.id}") { ListingScreen(reader) }
                    else -> holder.SaveableStateProvider(nav.tab.name) {
                        when (nav.tab) {
                            Tab.Saved -> {
                                if (slot == null) Text("本次登录未确认账号身份，收藏、历史和进度将在退出后清除。",
                                    Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium)
                                val issue by reader.bookmarkProblem.collectAsStateWithLifecycle()
                                issue?.let { Failure(it, reader::retryBookmarks) }
                                if (issue == null || favorites.isNotEmpty()) LibraryScreen(reader)
                            }
                            Tab.Feed -> FeedScreen(reader)
                            Tab.Boards -> BoardsScreen(reader)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Toolbar(nav: Navigation, saved: Boolean, reader: Reader, refresh: () -> Unit, load: Load<*>,
                     dynamic: Boolean, toggle: (() -> Unit)?, slot: String?, model: ForumModel) {
    var menu by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<LocalAction?>(null) }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (nav.atRoot) {
            Spacer(Modifier.width(12.dp))
            Glyph(Symbol.Moon, size = 25, tint = colors.primary)
            Spacer(Modifier.width(9.dp))
        } else IconButton(reader::back) { Glyph(Symbol.Back, "返回") }
        val title = when {
            nav.topic != null -> "主题阅读"
            nav.board != null -> nav.board.title
            nav.tab == Tab.Feed -> "绯月"
            nav.tab == Tab.Boards -> "全部版块"
            else -> "收藏与历史"
        }
        Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = if (nav.atRoot) 21.sp else 18.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        val retry = !nav.atRoot && load.value != null && load.problem != null
        if (retry) {
            TextButton(refresh) { Text("重试第 ${load.focus} 页", color = colors.error, maxLines = 1) }
        } else if (!nav.atRoot || nav.tab != Tab.Saved) {
            if (!nav.atRoot && (load.focus > 1 || load.next != null || load.pages.size > 1)) {
                Text("第 ${load.focus} 页", Modifier.padding(horizontal = 6.dp), maxLines = 1,
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            IconButton(refresh) { Glyph(Symbol.Refresh, "刷新", 22) }
        }
        if (nav.topic != null) {
            IconButton({ reader.toggle(nav.topic) }) {
                if (saved) Glyph(Symbol.Saved, "取消收藏", tint = colors.primary) else Glyph(Symbol.Save, "收藏到本机")
            }
            key(nav.step) { ReadingActions(reader, nav.topic) }
        } else if (nav.atRoot) Box {
            IconButton({ menu = true }) { Glyph(Symbol.Menu, "更多") }
            DropdownMenu(menu, { menu = false }) {
                if (toggle != null) DropdownMenuItem({ Text(if (dynamic) "使用绯月配色" else "使用系统动态色") },
                    { menu = false; toggle() })
                DropdownMenuItem({ Text(slot?.accountLabel() ?: "临时会话 · 记录仅本次有效") }, {}, enabled = false)
                for (item in LocalAction.entries) {
                    if (slot == null && item == LocalAction.Delete) continue
                    DropdownMenuItem({ Text(item.label) }, { menu = false; action = item })
                }
            }
        }
    }
    action?.let { selectedAction ->
        ConfirmLocalAction(selectedAction, slot, active = true, dismiss = { action = null }) {
            action = null
            when (selectedAction) {
                LocalAction.Cache -> model.clearCache()
                LocalAction.Logout -> model.logout()
                LocalAction.Delete -> model.logout(deleteRecords = true)
            }
        }
    }
}
