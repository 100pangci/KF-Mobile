package app.kf.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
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
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.presentation.*
import app.kf.data.pendingBookmark
import app.kf.data.ResultState
import app.kf.domain.ForumPage
import app.kf.domain.Section
import app.kf.domain.Operation
import app.kf.domain.Target
import kotlinx.coroutines.flow.MutableSharedFlow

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
    val feedback by reader.composer.message.collectAsStateWithLifecycle()
    LaunchedEffect(feedback) {
        feedback?.let { snackbar.showSnackbar(it); reader.composer.dismissMessage() }
    }
    val reselect = remember { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }
    LaunchedEffect(notice) {
        notice?.let { snackbar.showSnackbar(it.message); reader.dismiss() }
    }
    val current = when {
        nav.topic != null -> reader.reading
        nav.board != null -> reader.listing
        else -> reader.home
    }
    val load by key(current) { current.state.collectAsStateWithLifecycle() }
    // Cross-topic links can carry only a caption. Use the parsed title for display and sharing.
    val topic = nav.topic?.let { origin ->
        val title = (load.value as? ForumPage.Reading)?.title?.takeIf { it.isNotBlank() && it != origin.title }
        if (title == null) origin else origin.copy(title = title)
    }
    editor?.let { editing -> key(editing.draft.target.key) { EditorScreen(reader, editing, topic) } }
    CompositionLocalProvider(LocalReselect provides reselect) {
    Scaffold(
        modifier = Modifier.safeDrawingPadding(), contentWindowInsets = WindowInsets(0),
        // The enclosing Surface already paints the same color, including the system bar insets.
        containerColor = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurface,
        topBar = {
            if (settings) SettingsBar(::closeSettings)
            else if (nav.panel != null && nav.topic == null && !nav.atRoot) CommunityBar(reader, nav.panel)
            else Toolbar(nav, reader, current::refresh, load, slot, model, more, save) { settings = true }
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (nav.atRoot && !settings && nav.tab != Tab.Saved) MainNavigation(nav.tab) {
                if (it == nav.tab) reselect.tryEmit(Unit) else reader.select(it)
            }
            if (!settings && nav.topic != null) key(nav.step) { ReadingDock(reader, nav.topic, save) }
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
            // Keep scroll containers in their final coordinates, including the very first frame on return.
            Column(Modifier.widthIn(max = if (nav.topic == null) 760.dp else 690.dp).fillMaxSize()) {
                if (!settings && (nav.topic != null || nav.panel == null && (nav.board != null || nav.tab == Tab.Feed || nav.tab == Tab.Boards))) {
                    val status = load
                    Box(Modifier.fillMaxWidth().height(2.dp)) {
                        if (status.focus in status.loading) LinearProgressIndicator(Modifier.fillMaxSize())
                    }
                    if (nav.atRoot || (nav.topic == null && status.pages.isEmpty())) status.problem?.let { Failure(it, current::retry) }
                }
                when {
                    settings -> SettingsScreen(model, reader, supportsDynamic, save)
                    topic != null -> key(nav.step) { TopicScreen(reader, topic) }
                    nav.panel != null -> {
                        if (nav.messageRoot) holder.SaveableStateProvider("mail-tabs") { MessageTabs(reader, nav.panel.route.section) }
                        key(nav.panel.key) { CommunityScreen(reader, nav.panel) }
                    }
                    boardKey != null -> holder.SaveableStateProvider(boardKey) {
                        PullToRefreshBox(load.focus in load.loading && load.value != null, current::refresh) { Column { ListingScreen(reader) } }
                    }
                    else -> holder.SaveableStateProvider(nav.tab.name) {
                        when (nav.tab) {
                            Tab.Saved -> {
                                if (slot == null) Text("本次登录未确认账号身份，暂时无法同步收藏。历史和进度将在退出后清除。",
                                    Modifier.padding(horizontal = 18.dp, vertical = 8.dp),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodyMedium)
                                val issue by reader.bookmarkProblem.collectAsStateWithLifecycle()
                                issue?.let { Failure(it, reader::retryBookmarks) }
                                if (issue == null || favorites.isNotEmpty()) LibraryScreen(reader, handleBack)
                            }
                            Tab.Feed, Tab.Boards -> PullToRefreshBox(load.busy && load.value != null, current::refresh) {
                                Column { if (nav.tab == Tab.Feed) FeedScreen(reader) else BoardsScreen(reader) }
                            }
                            Tab.Messages -> Hint("重新登录后就能查看消息")
                            Tab.Account -> AccountScreen(reader) { settings = true }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun MainNavigation(current: Tab, select: (Tab) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalDivider(thickness = .5.dp)
        Row(Modifier.widthIn(max = 640.dp).fillMaxWidth().selectableGroup()) {
            for ((tab, symbol) in listOf(Tab.Feed to Symbol.Feed, Tab.Boards to Symbol.Grid,
                Tab.Messages to Symbol.Mail, Tab.Account to Symbol.User)) {
                val active = tab == current
                val ink by animateColorAsState(if (active) colors.primary else colors.onSurfaceVariant, tween(140))
                val scale by animateFloatAsState(if (active) 1.09f else 1f, tween(165))
                Column(Modifier.weight(1f).selectable(active, role = Role.Tab) { select(tab) }
                    .heightIn(min = 62.dp).padding(vertical = 7.dp), verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) { Glyph(symbol, size = 22, tint = ink) }
                    Text(tab.label, color = ink, style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
}

@Composable
private fun Toolbar(nav: Navigation, reader: Reader, refresh: () -> Unit, load: Load<*>,
                     slot: String?, model: ForumModel, more: FocusRequester, save: (Appearance) -> Unit, settings: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var action by remember { mutableStateOf<LocalAction?>(null) }
    val colors = MaterialTheme.colorScheme
    val compact = reader.journey.session?.compactBar?.collectAsStateWithLifecycle()?.value == true
    val largeText = LocalDensity.current.fontScale > 1.3f
    val height = if (compact) 48.dp else 56.dp
    val root = nav.atRoot && nav.tab != Tab.Saved
    Row(Modifier.fillMaxWidth().heightIn(min = height).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (root) {
            Spacer(Modifier.width(12.dp))
            if (nav.tab == Tab.Feed) {
                Glyph(Symbol.Moon, size = 27, tint = colors.primary)
                Spacer(Modifier.width(8.dp))
            }
        } else IconButton(reader::back, Modifier.size(48.dp)) { Glyph(Symbol.Back, "返回") }
        val title = when {
            nav.topic != null && compact -> (load.value as? ForumPage.Reading)?.title ?: nav.topic.title
            nav.topic != null -> (load.value as? ForumPage.Reading)?.board ?: nav.board?.title ?: nav.topic.category ?: "阅读"
            nav.board != null -> nav.board.title
            nav.tab == Tab.Feed -> "绯月"
            nav.tab == Tab.Boards -> "全部版块"
            nav.tab == Tab.Account -> "我的社区"
            nav.tab == Tab.Messages -> "消息中心"
            else -> "收藏与历史"
        }
        val retry = !nav.atRoot && load.value != null && load.problem != null
        val paged = !nav.atRoot && (load.focus > 1 || load.next != null || load.pages.size > 1)
        if (!retry && !(paged && nav.topic != null && largeText)) {
            Text(title, Modifier.weight(1f).then(if (!root && nav.topic == null) Modifier.arrive(title) else Modifier), fontWeight = FontWeight.SemiBold,
                fontSize = if (nav.atRoot) 21.sp else if (compact) 15.sp else 18.sp,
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
        if (root && nav.tab == Tab.Messages && nav.panel != null) {
            val state by nav.panel.state.collectAsStateWithLifecycle()
            if (state.loading) IconButton(nav.panel::cancel) { Glyph(Symbol.Close, "取消") }
            else IconButton(nav.panel::load) { Glyph(Symbol.Refresh, "刷新", 21) }
            IconButton({ reader.composer.open(Target(Operation.Mail)) }) { Glyph(Symbol.Write, "写私信", 22, colors.primary) }
        } else if (root) {
            if (nav.tab == Tab.Account && reader.viewer != null) IconButton({ reader.composer.open(Target(Operation.Mail)) }) {
                Glyph(Symbol.Write, "写私信", 22, colors.primary)
            }
            if (nav.tab == Tab.Feed) IconButton({ reader.openLibrary() }) { Glyph(Symbol.Save, "收藏", 22) }
            IconButton({ reader.show(Section.Local) }, Modifier.size(48.dp)) { Glyph(Symbol.Search, "搜索", 22) }
        }
        if (nav.topic == null && nav.board != null && reader.viewer != null) {
            val page = load.value as? app.kf.domain.ForumPage.Threads
            if (page?.canPost == true) IconButton({ reader.composer.open(Target(Operation.New, board = nav.board.id)) }) {
                Glyph(Symbol.Write, "发表主题", 22, colors.primary)
            }
            IconButton({ reader.show(app.kf.domain.CommunityRoute(Section.Local, id = nav.board.id)) }) { Glyph(Symbol.Search, "版内搜索") }
        }
        if (nav.topic != null) {
            val sync by reader.favoriteSync.state.collectAsStateWithLifecycle()
            val records by reader.library.data.collectAsStateWithLifecycle()
            val saved = nav.topic.ref.id in records.confirmedBookmarks
            val pending = records.pendingBookmark(nav.topic.ref.id, !saved)
            LaunchedEffect(reader, load.value != null) {
                if (load.value != null && !sync.refreshed && sync.problem == null) reader.favoriteSync.refresh()
            }
            val haptic = LocalHapticFeedback.current
            val scale by animateFloatAsState(if (saved) 1.09f else 1f)
            IconButton({ reader.favoriteSync.change(listOf(nav.topic), !saved); haptic.performHapticFeedback(HapticFeedbackType.ContextClick) },
                Modifier.size(48.dp), enabled = reader.viewer != null && sync.changing.isEmpty() && pending == null) {
                Box(Modifier.graphicsLayer { scaleX = scale; scaleY = scale }) {
                    if (nav.topic.ref.id in sync.changing) CircularProgressIndicator(Modifier.size(22.dp).semantics {
                        contentDescription = "正在更新收藏"
                    }, strokeWidth = 2.dp)
                    else if (pending != null) Glyph(Symbol.Timer, if (pending.state == ResultState.Checking) "收藏正在同步" else "收藏状态未确认", 22)
                    else if (saved) Glyph(Symbol.Saved, "取消收藏", 22, colors.primary) else Glyph(Symbol.Save, "加入收藏", 22)
                }
            }
            key(nav.step) { ReadingActions(reader, nav.topic, save) }
        } else if (nav.atRoot) Box {
            IconButton({ menu = true }, Modifier.size(48.dp).focusRequester(more).focusProperties { canFocus = true }) {
                Glyph(Symbol.Menu, "更多")
            }
            DropdownMenu(menu, { menu = false }) {
                DropdownMenuItem({ Text("阅读设置") }, { menu = false; settings() }, leadingIcon = { Glyph(Symbol.Settings, size = 19) })
                DropdownMenuItem({ Text(slot?.accountLabel() ?: "临时会话 · 记录仅本次有效") }, {}, enabled = false)
                for (item in LocalAction.entries) {
                    if (slot == null && item == LocalAction.Delete) continue
                    if (item == LocalAction.Delete) HorizontalDivider()
                    DropdownMenuItem({ Text(item.label, color = if (item == LocalAction.Delete) colors.error else colors.onSurface) },
                        { menu = false; action = item }, leadingIcon = { Glyph(when (item) {
                            LocalAction.Delete -> Symbol.Warning
                            LocalAction.Logout -> Symbol.Lock
                            LocalAction.Cache -> Symbol.Folder
                        }, size = 19, tint = if (item == LocalAction.Delete) colors.error else colors.onSurfaceVariant) })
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
