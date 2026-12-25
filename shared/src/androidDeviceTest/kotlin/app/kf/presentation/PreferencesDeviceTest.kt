package app.kf.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.ui.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class PreferencesDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum().apply {
        homeBody = fixtureHome
        customPage = { id, number -> fixturePage(id, number, false) }
    }
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val store = AndroidAppearance(context)
    private val original = store.read()

    @After fun close() { store.write(original); forum.close() }

    private fun start(narrow: Boolean = false, resume: ReadingPosition? = null): Reader {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        store.write(Appearance())
        if (resume != null) {
            // Seed before the first layout. Adding history above a visible feed preserves its scroll anchor.
            ui.runOnUiThread {
                reader.library.observed(forum.topic, resume)
                reader.library.flush()
            }
            ui.waitUntil(10_000) { reader.library.data.value.positions[forum.topic.ref.id]?.floor == resume.floor }
        }
        ui.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides if (narrow) Density(density.density, 2f) else density) {
                Box(if (narrow) Modifier.width(320.dp) else Modifier) { AndroidKfApp(forum.model, handleBack = { _, _ -> }) }
            }
        }
        ui.waitUntil(10_000) { reader.home.state.value.value != null }
        return reader
    }

    private fun text(value: String) = ui.onNodeWithText(value)
    private fun icon(value: String) = ui.onNodeWithContentDescription(value)
    private fun settings() { icon("更多").performClick(); text("阅读设置").performClick() }

    @Test fun textAndControlsHaveContrastInBothModesAndSystemPalettes() {
        val ratios = mutableMapOf<String, Float>()
        ui.setContent {
            for (mode in listOf(ThemeMode.Light, ThemeMode.Dark)) {
                val dynamic = if (android.os.Build.VERSION.SDK_INT < 31) null else if (mode == ThemeMode.Dark)
                    dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
                CompositionLocalProvider(LocalAppearance provides Appearance(mode = mode)) {
                    for (palette in listOfNotNull(dynamic) + null) Theme(palette) {
                        val colors = MaterialTheme.colorScheme
                        val pairs = listOf(colors.onSurface to colors.surface, colors.onSurfaceVariant to colors.surface,
                            colors.primary to colors.surface, colors.primary to colors.surfaceContainerLow,
                            colors.onSurfaceVariant to colors.surfaceContainerHigh, colors.onPrimaryContainer to colors.primaryContainer)
                        ratios["$mode dynamic=${palette != null}"] = pairs.minOf { (text, background) ->
                            val a = text.luminance()
                            val b = background.luminance()
                            (maxOf(a, b) + .05f) / (minOf(a, b) + .05f)
                        }
                    }
                }
            }
        }
        ui.waitForIdle()
        assertTrue(ratios.size >= 2)
        assertTrue(ratios.values.all { it >= 4.5f }, ratios.toString())
        println("Minimum text contrast $ratios")
    }

    @Test fun appearancePersistsAcrossSettingsAndResetsIndependentlyOfHistory() {
        val reader = start()
        ui.runOnIdle { reader.library.setRecording(false) }
        settings()
        icon("增大字号").performClick()
        icon("增大行距").performClick()
        text("17 sp").assertIsDisplayed()
        text("29 sp").assertIsDisplayed()
        text("深色").performScrollTo().performClick()
        val dynamic = android.os.Build.VERSION.SDK_INT >= 31
        if (dynamic) text("系统动态色").performScrollTo().performClick()
        assertEquals(Appearance(ThemeMode.Dark, dynamic, 17, 1), AndroidAppearance(context).read())
        text("图片加载").performScrollTo().performClick()
        text("纯文字").performClick()
        ui.waitUntil(10_000) { reader.library.data.value.preferences.images == ImagePolicy.TextOnly }
        ui.onRoot().performKeyInput { pressKey(Key.Tab) }
        icon("返回").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        icon("更多").assertIsFocused()
        settings()
        text("深色").assertIsSelected()
        text("纯文字").performScrollTo().assertIsDisplayed()
        text("恢复默认设置").performScrollTo().performClick()
        text("确认恢复").performClick()
        ui.waitUntil(10_000) { reader.library.data.value.preferences.images == ImagePolicy.OnDemand }
        assertFalse(reader.library.data.value.preferences.recordHistory)
        assertEquals(Appearance(), AndroidAppearance(context).read())
        text("跟随系统").assertIsSelected()
    }

    @Test fun imageBytesRefreshInPlaceEvenIfClearingTakesLessThanOneFrame() {
        val reader = start()
        forum.files.imageBytes = 10240L
        settings()
        val count = ui.onNodeWithText("磁盘 10.0 KiB")
        ui.waitUntil(10_000) { ui.onAllNodesWithText("磁盘 10.0 KiB").fetchSemanticsNodes().isNotEmpty() }
        count.performScrollTo().assertIsDisplayed()
        icon("清理图片缓存").performScrollTo().performClick()
        text("取消").performClick()
        assertEquals(10240L, forum.files.imageBytes)
        icon("清理图片缓存").performClick()
        text("确认清理").performClick()
        ui.waitUntil(10_000) { ui.onAllNodesWithText("磁盘 0 B").fetchSemanticsNodes().isNotEmpty() }
        text("内存 0 B").assertIsDisplayed()
        assertSame(reader, assertIs<AppState.Active>(forum.model.state.value).reader)
        forum.files.imageBytes = 500
        icon("清理页面缓存").performScrollTo().performClick()
        text("确认清理").performClick()
        ui.waitUntil(10_000) { (forum.model.state.value as? AppState.Active)?.reader?.let { it !== reader } == true }
        assertEquals(500L, forum.files.imageBytes)
        assertNotNull(forum.files.readSession())
    }

    @Test fun boardMenusReorderAndRemoveWithoutHidingForumEntries() {
        val reader = start()
        val data = reader.library.data
        text("版块").performClick()
        text("示例版").performClick()
        ui.waitUntil(10_000) { data.value.recentBoards.isNotEmpty() }
        icon("返回").performClick()
        text("最近访问").assertIsDisplayed()
        for (name in listOf("示例版", "摄影交流")) {
            icon("管理$name").performClick()
            text("固定到常用版块").performClick()
            ui.waitUntil(10_000) { data.value.boards.any { it.title == name } }
        }
        icon("管理摄影交流").performClick()
        text("上移").performClick()
        ui.waitUntil(10_000) { data.value.boards.first().title == "摄影交流" }
        assertTrue(text("摄影交流").fetchSemanticsNode().positionInRoot.y < text("示例版").fetchSemanticsNode().positionInRoot.y)
        icon("管理示例版").performClick()
        text("取消固定").performClick()
        ui.waitUntil(10_000) { data.value.boards.size == 1 }
        icon("管理示例版").performClick()
        text("移出最近访问").performClick()
        ui.waitUntil(10_000) { data.value.recentBoards.isEmpty() }
        text("最近访问").assertDoesNotExist()
        text("示例版").assertIsDisplayed()
        ui.onNode(hasSetTextAction()).performTextInput("音乐")
        text("音乐分享").assertIsDisplayed()
        text("摄影交流").assertDoesNotExist()
    }

    @Test fun filterAndSelectAllOnlyRemoveTheMatchesInEachTab() {
        val reader = start()
        val topics = reader.home.state.value.value!!.feed.take(3)
        val data = reader.library.data
        ui.runOnIdle {
            for (topic in topics) {
                reader.library.toggle(topic)
                reader.library.observed(topic, ReadingPosition(1, 0, 0, 0, 0))
                reader.library.flush()
            }
        }
        ui.waitUntil(10_000) { data.value.history.size == 3 }
        icon("收藏").performClick()
        for (history in listOf(false, true)) {
            // The idle state also precedes the first LaunchedEffect. Wait for the list read
            // to finish before interacting with actions that are disabled during sync.
            ui.waitUntil(12_000) { reader.favoriteSync.state.value.let { it.refreshed && !it.busy } }
            if (history) text("阅读历史").performClick()
            icon("排序").performClick()
            text("最早在前").performClick()
            assertTrue(text(topics.first().title).fetchSemanticsNode().positionInRoot.y < text("山间的傍晚").fetchSemanticsNode().positionInRoot.y)
            icon("本地筛选").performClick()
            ui.onNode(hasSetTextAction()).performTextInput("摄影")
            text("2 项").assertIsDisplayed()
            icon("批量移除").assertIsEnabled().performClick()
            text("全选").performClick()
            text("已选 2").assertIsDisplayed()
            text("移除").performClick()
            text("取消").performClick()
            text("移除").performClick()
            text(if (history) "确认删除" else "确认移除").performClick()
            ui.waitUntil(10_000) { if (history) data.value.history.size == 1 else data.value.bookmarks.size == 1 }
            icon("退出筛选").performClick()
            assertEquals(if (history) 1 else 3, data.value.positions.size)
            assertEquals(2L, data.value.bookmarks.single().ref.id)
        }
        text("清空历史").performClick()
        text("确认清空").performClick()
        ui.waitUntil(10_000) { data.value.positions.isEmpty() }
        assertEquals(1, data.value.bookmarks.size)
        assertEquals(0, forum.bookmarkWrites.get())
    }

    @Test fun resumeShowsTheWholeOfflineStatusAt320DpWithDoubleFontSize() {
        start(narrow = true, resume = ReadingPosition(11, 328, 0, 0, 0))
        text("继续阅读").assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        val status = ui.onNodeWithText("第 11 页需联网", substring = true, useUnmergedTree = true)
        status.assertIsDisplayed().performSemanticsAction(SemanticsActions.GetTextLayoutResult) { assertTrue(it(layouts)) }
        val layout = layouts.single()
        assertTrue("上次读到第 328 楼" in layout.layoutInput.text.text)
        assertFalse(layout.hasVisualOverflow)
        assertFalse(layout.isLineEllipsized(layout.lineCount - 1))
        assertTrue(forum.readRequests.isEmpty())
    }

    @Test fun savingAQuickReplyWithDoubleFontSizeKeepsTheInputInPlace() {
        forum.community = true
        val reader = start(narrow = true)
        ui.runOnIdle { reader.composer.open(Target(Operation.Reply, 1, TopicRef(4, "media"))) }
        ui.waitUntil(12_000) { reader.composer.state.value?.defaults != null }
        val body = text("正文")
        fun bodyOffset(): Float {
            val title = text("回复").assertIsDisplayed().fetchSemanticsNode()
            val input = body.assertIsDisplayed().fetchSemanticsNode()
            // The IME can lift the entire sheet between samples. Compare both positions in
            // the same frame so a new line above the field still fails this check.
            return ui.runOnUiThread { input.positionInRoot.y - title.positionInRoot.y }
        }
        val before = bodyOffset()
        body.performTextInput("晚风")
        ui.waitUntil(10_000) { reader.composer.state.value?.saved == true }
        val status = ui.onNodeWithText("草稿已存", useUnmergedTree = true).assertIsDisplayed().fetchSemanticsNode()
        assertEquals(status.size.height.toFloat(), status.boundsInRoot.height, 1f)
        assertEquals(before, bodyOffset(), 1f)
        assertEquals("晚风", reader.library.data.value.drafts.single().body)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun skeletonOnlyOnFirstLoadAndCompactBarRetainsActionsOnNarrowDisplay() {
        val reader = start(narrow = true)
        val gate = CompletableDeferred<Unit>()
        forum.onRead = { gate.await() }
        text("示例主题").performClick()
        icon("正在加载内容").assertIsDisplayed()
        gate.complete(Unit)
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        icon("正在加载内容").assertDoesNotExist()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performTouchInput { swipeUp() }
        ui.waitForIdle()
        assertTrue(reader.journey.session!!.compactBar.value)
        for (name in listOf("返回", "刷新", "加入收藏", "阅读操作")) {
            icon(name).assertIsDisplayed().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        list.performTouchInput { swipeDown() }
        ui.waitForIdle()
        assertFalse(reader.journey.session!!.compactBar.value)
        val refresh = CompletableDeferred<Unit>()
        forum.onRead = { refresh.await() }
        icon("刷新").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.busy }
        icon("正在加载内容").assertDoesNotExist()
        ui.onAllNodesWithContentDescription("复制本楼正文")[0].assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        refresh.complete(Unit)
    }
}
