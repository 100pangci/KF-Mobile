package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.presentation.*
import app.kf.domain.Section
import app.kf.domain.Operation
import app.kf.domain.Target

@Composable
internal fun KfApp(
    model: ForumModel,
    colors: ColorScheme? = null,
    appearance: Appearance = Appearance(),
    save: (Appearance) -> Unit = {},
    supportsDynamic: Boolean = false,
    handleBack: @Composable (Boolean, () -> Unit) -> Unit,
) {
    CompositionLocalProvider(LocalAppearance provides appearance) { Theme(colors) {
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
                    ReaderShell(reader, nav, supportsDynamic, save, app.slot, model, handleBack)
                }
            }
        }
    } }
}

@Composable
private fun ReaderShell(
    reader: Reader, nav: Navigation, supportsDynamic: Boolean, save: (Appearance) -> Unit, slot: String?, model: ForumModel,
    handleBack: @Composable (Boolean, () -> Unit) -> Unit,
) {
    val favorites by reader.favorites.collectAsStateWithLifecycle()
    val notice by reader.notice.collectAsStateWithLifecycle()
    val editor by reader.composer.state.collectAsStateWithLifecycle()
    editor?.let { editing -> key(editing.draft.target.key) { EditorScreen(reader, editing) } }
    val holder = rememberSaveableStateHolder()
    var settings by rememberSaveable { mutableStateOf(false) }
    val more = remember { FocusRequester() }
    var restoreFocus by remember { mutableStateOf(false) }
    fun closeSettings() { settings = false; restoreFocus = true }
    handleBack(settings || !nav.atRoot || nav.tab != Tab.Feed) { if (settings) closeSettings() else reader.back() }
    LaunchedEffect(settings, nav.atRoot) {
        if (restoreFocus && !settings && nav.atRoot) {
            // Scaffold subcomposes the new toolbar during measurement, after the old button is detached.
            withFrameNanos { }
            more.requestFocus()
            restoreFocus = false
        }
    }
    val boardKey = nav.board?.let { "board-${it.id}${nav.filter.suffix}" }
    DisposableEffect(boardKey) {
        onDispose { if (boardKey != null) holder.removeState(boardKey) }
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
            if (settings) SettingsBar(::closeSettings)
            else if (nav.panel != null && nav.topic == null) CommunityBar(reader, nav.panel)
            else Toolbar(nav, selected, reader, current::refresh, load, slot, model, more, save) { settings = true }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = { if (nav.atRoot && !settings) NavigationBar(windowInsets = WindowInsets(0)) {
            Tab.entries.forEach { tab ->
                val icon = when (tab) {
                    Tab.Feed -> Symbol.Feed
                    Tab.Boards -> Symbol.Grid
                    Tab.Saved -> if (nav.tab == tab) Symbol.Saved else Symbol.Save
                    Tab.Account -> Symbol.Chat
                }
                NavigationBarItem(nav.tab == tab, { reader.select(tab) }, icon = { Glyph(icon) }, label = { Text(tab.label) })
            }
        } },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 760.dp).fillMaxSize()) {
                if (!settings && (nav.topic != null || nav.panel == null && (nav.board != null || nav.tab == Tab.Feed || nav.tab == Tab.Boards))) {
                    val status = load
                    Box(Modifier.fillMaxWidth().height(2.dp)) {
                        if (status.focus in status.loading) LinearProgressIndicator(Modifier.fillMaxSize())
                    }
                    if (nav.atRoot || (nav.topic == null && status.pages.isEmpty())) status.problem?.let { Failure(it, current::retry) }
                }
                when {
                    settings -> SettingsScreen(model, reader, supportsDynamic, save)
                    nav.topic != null -> key(nav.step) { TopicScreen(reader, nav.topic) }
                    nav.panel != null -> key(nav.panel.key) { CommunityScreen(reader, nav.panel) }
                    boardKey != null -> holder.SaveableStateProvider(boardKey) { ListingScreen(reader) }
                    else -> holder.SaveableStateProvider(nav.tab.name) {
                        when (nav.tab) {
                            Tab.Saved -> {
                                if (slot == null) Text("本次登录未确认账号身份，收藏、历史和进度将在退出后清除。",
                                    Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium)
                                val issue by reader.bookmarkProblem.collectAsStateWithLifecycle()
                                issue?.let { Failure(it, reader::retryBookmarks) }
                                if (issue == null || favorites.isNotEmpty()) LibraryScreen(reader, handleBack)
                            }
                            Tab.Feed -> FeedScreen(reader)
                            Tab.Boards -> BoardsScreen(reader)
                            Tab.Account -> AccountScreen(reader)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Toolbar(nav: Navigation, saved: Boolean, reader: Reader, refresh: () -> Unit, load: Load<*>,
                     slot: String?, model: ForumModel, more: FocusRequester, save: (Appearance) -> Unit, settings: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<LocalAction?>(null) }
    val colors = MaterialTheme.colorScheme
    val compact = reader.journey.session?.compactBar?.collectAsStateWithLifecycle()?.value == true
    val largeText = LocalDensity.current.fontScale > 1.3f
    val height = if (compact) 48.dp else if (nav.topic != null) 64.dp else 56.dp
    Row(Modifier.fillMaxWidth().heightIn(min = height).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (nav.atRoot) {
            Spacer(Modifier.width(12.dp))
            Glyph(Symbol.Moon, size = 25, tint = colors.primary)
            Spacer(Modifier.width(9.dp))
        } else IconButton(reader::back, Modifier.size(48.dp)) { Glyph(Symbol.Back, "返回") }
        val title = when {
            nav.topic != null -> if (largeText) "阅读" else "主题阅读"
            nav.board != null -> nav.board.title
            nav.tab == Tab.Feed -> "绯月"
            nav.tab == Tab.Boards -> "全部版块"
            nav.tab == Tab.Account -> "我的社区"
            else -> "收藏与历史"
        }
        val retry = !nav.atRoot && load.value != null && load.problem != null
        val paged = !nav.atRoot && (load.focus > 1 || load.next != null || load.pages.size > 1)
        if (!retry && !compact && !(paged && nav.topic != null && largeText)) {
            Text(title, Modifier.weight(1f), fontWeight = FontWeight.SemiBold, fontSize = if (nav.atRoot) 21.sp else 18.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        } else if (!retry) Spacer(Modifier.weight(1f))
        if (retry) {
            TextButton(refresh, Modifier.weight(1f)) { Text("重试第 ${load.focus} 页", color = colors.error) }
        } else if (!nav.atRoot || nav.tab == Tab.Feed || nav.tab == Tab.Boards) {
            if (paged) {
                Text("第 ${load.focus} 页", Modifier.padding(horizontal = 6.dp), maxLines = 1,
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            }
            IconButton(refresh, Modifier.size(48.dp)) { Glyph(Symbol.Refresh, "刷新", 22) }
        }
        if (nav.atRoot) IconButton({ reader.show(Section.Local) }, Modifier.size(48.dp)) { Glyph(Symbol.Search, "本机搜索") }
        if (nav.topic == null && nav.board != null && reader.viewer != null) {
            val page = load.value as? app.kf.domain.ForumPage.Threads
            if (page?.canPost == true) IconButton({ reader.composer.open(Target(Operation.New, board = nav.board.id)) }) {
                Glyph(Symbol.Add, "发表主题")
            }
            IconButton({ reader.composer.open(Target(Operation.Search, board = nav.board.id)) }) { Glyph(Symbol.Search, "版内搜索") }
        }
        if (nav.topic != null) {
            IconButton({ reader.toggle(nav.topic) }, Modifier.size(48.dp)) {
                if (saved) Glyph(Symbol.Saved, "取消收藏", tint = colors.primary) else Glyph(Symbol.Save, "收藏到本机")
            }
            key(nav.step) { ReadingActions(reader, nav.topic, save) }
        } else if (nav.atRoot) Box {
            IconButton({ menu = true }, Modifier.size(48.dp).focusRequester(more).focusProperties { canFocus = true }) {
                Glyph(Symbol.Menu, "更多")
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("阅读设置") }, { menu = false; settings() })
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
