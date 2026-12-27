package app.kf.presentation

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.kf.domain.Problem
import app.kf.ui.KfApp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.io.IOException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class ReadingDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum()

    @After fun close() = forum.close()

    @Test fun delayedFavoriteUpdatesInPlaceWithoutAnyFurtherGesture() {
        forum.delayBookmark = true
        forum.customPage = { _, _ -> app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=2&sf=abc'>收藏</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_body>山里下雪了</div></div>""" }
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.favoriteSync.state.value.refreshed && !reader.favoriteSync.state.value.busy }
        val session = reader.journey.session
        val reads = forum.inventoryReads.get()
        ui.onNodeWithContentDescription("加入收藏").performClick()
        ui.waitUntil(12_000) { forum.bookmarkWrites.get() == 1 && !reader.favoriteSync.state.value.busy }
        ui.onNodeWithText("山里下雪了").assertIsDisplayed()
        ui.onNodeWithContentDescription("加入收藏").assertDoesNotExist()
        ui.onNodeWithContentDescription("收藏正在同步").assertIsNotEnabled()
        assertTrue(reader.library.data.value.confirmedBookmarks.isEmpty())
        assertNull(reader.notice.value)
        forum.saved.add(2L)
        ui.waitUntil(25_000) { 2L in reader.library.data.value.confirmedBookmarks }
        ui.onNodeWithContentDescription("取消收藏").assertIsDisplayed()
        assertSame(session, reader.journey.session)
        assertEquals(1, forum.bookmarkWrites.get())
        assertEquals(3, forum.inventoryReads.get() - reads)
        assertEquals(1, reader.library.data.value.historyOfActions.single().checks)
    }

    @Test fun bookmarkButtonWritesOnceAndUpdatesTheSameLibraryFromTheForum() {
        forum.customPage = { _, _ -> app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=2&sf=abc'>收藏</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_body>日落</div></div>""" }
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.favoriteSync.state.value.refreshed && !reader.favoriteSync.state.value.busy }
        timedGesture("add", ui.onNodeWithContentDescription("正在更新收藏"), ui.onNodeWithContentDescription("取消收藏")) {
            ui.onNodeWithContentDescription("加入收藏").performClick()
            ui.onNodeWithContentDescription("正在更新收藏").assertIsDisplayed()
            ui.runOnIdle { reader.toggle(forum.topic) }
        }
        ui.waitUntil(12_000) { 2L in reader.library.data.value.confirmedBookmarks && !reader.favoriteSync.state.value.busy }
        assertEquals(1, forum.bookmarkWrites.get())
        assertNull(reader.composer.state.value)
        val added = forum.inventoryReads.get()
        assertEquals(1, forum.readRequests.size, "reuse the action issued with the reading page")
        timedGesture("remove", ui.onNodeWithContentDescription("正在更新收藏"), ui.onNodeWithContentDescription("加入收藏")) {
            ui.onNodeWithContentDescription("取消收藏").performClick()
        }
        ui.waitUntil(12_000) { reader.favorites.value.isEmpty() && !reader.favoriteSync.state.value.busy }
        assertEquals(2, forum.bookmarkWrites.get())
        assertTrue(forum.saved.isEmpty())
        assertEquals(2, forum.inventoryReads.get() - added, "removal must share one inventory and its action, then verify once")
    }

    @Test fun logoutAndDeleteRequireSeparateConfirmationsAndHideTopicTitles() {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        val label = "本机账号 · ${forum.files.accountSlot(71).take(8).uppercase()}"
        ui.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.runOnIdle { reader.library.toggle(forum.topic) }
        ui.waitUntil(10_000) { reader.favorites.value.isNotEmpty() }
        ui.onNodeWithContentDescription("更多").performClick()
        ui.onNodeWithText(label).assertIsDisplayed()
        ui.onNodeWithText("退出登录").performClick()
        ui.onNodeWithText("退出").performClick()
        ui.waitUntil(10_000) { forum.model.state.value is AppState.SignIn }
        ui.onNodeWithText("管理本机数据").performClick()
        ui.onNodeWithText(label).performClick()
        ui.onNodeWithText(forum.topic.title, substring = true).assertDoesNotExist()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText(label).performClick()
        ui.onNodeWithText("永久删除").performClick()
        ui.waitUntil(10_000) { (forum.model.state.value as? AppState.SignIn)?.accounts?.isEmpty() == true }
        ui.onNodeWithText("管理本机数据").assertDoesNotExist()
        assertTrue(forum.files.listAccounts().isEmpty())
    }

    // The clickable header merges the author, floor and time. Measure the floor label itself.
    // A prefetched LazyColumn item can already have non-zero bounds while its parent is unplaced.
    private fun floorPositions() = ui.onAllNodes(hasText(" 楼", substring = true), useUnmergedTree = true)
        .fetchSemanticsNodes().filter { node ->
            node.boundsInRoot.height > 0f && generateSequence(node.layoutInfo) { it.parentInfo }
                .all { it.isAttached && it.isPlaced }
        }.map { node ->
            node.config[SemanticsProperties.Text].single().text.removeSuffix(" 楼").toInt() to node.positionInRoot.y
        }

    private fun visibleNumbers() = floorPositions().map { it.first }

    private fun openBoard(): Pair<Reader, StateRestorationTester> {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        val restoration = StateRestorationTester(ui)
        restoration.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.onNodeWithText("版块").performClick()
        ui.onNodeWithText(forum.board.title).performClick()
        ui.waitUntil(10_000) { reader.listing.state.value.value != null }
        return reader to restoration
    }

    private fun openTopic(): Pair<Reader, StateRestorationTester> {
        val (reader, restoration) = openBoard()
        ui.onNodeWithText(forum.topic.title).performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        return reader to restoration
    }

    private fun refresh(reader: Reader) {
        forum.revision++
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) {
            val state = reader.reading.state.value
            !state.busy && state.value?.title == "版本 ${forum.revision}"
        }
        ui.waitForIdle()
    }

    private fun top(number: Int) = ui.onNodeWithText("$number 楼", useUnmergedTree = true).fetchSemanticsNode().positionInRoot.y

    @Test fun boardRefreshAndTopicBackPreserveAnExpandedBoardAndItsThirdPage() {
        forum.longBoard = true
        val (reader, _) = openBoard()
        val state = reader.listing.state
        ui.onNodeWithText("展开").performClick()
        ui.onNodeWithText("置顶示例").assertIsDisplayed()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToIndex(19)
        ui.waitUntil(10_000) { state.value.pages.size == 2 && !state.value.busy }
        list.performScrollToIndex(2)
        ui.onNodeWithText("第二页置顶").assertIsDisplayed()
        ui.onNodeWithText("讨论 1").assertIsDisplayed()
        ui.waitUntil(10_000) { state.value.focus == 2 }
        ui.onNodeWithText("第 2 页").assertIsDisplayed()
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) { forum.boardRequests.size == 3 && !state.value.busy }
        assertEquals(listOf(1, 2, 2), forum.boardRequests.toList())
        list.performScrollToIndex(38)
        ui.waitUntil(10_000) { state.value.pages.size == 3 && !state.value.busy }
        list.performScrollToIndex(42)
        ui.waitUntil(10_000) { state.value.focus == 3 }
        fun position() = ui.onNodeWithText("讨论 40").assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        val before = position()
        forum.insertTopic = true
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) { state.value.value?.topics?.any { it.ref.id == 501L } == true && !state.value.busy }
        val after = position()
        assertEquals(before, after, 1f)
        ui.onNodeWithText("讨论 40").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("返回").performClick()
        val returned = position()
        assertEquals(before, returned, 1f)
        assertEquals(3, state.value.focus)
        assertEquals(listOf(1, 2, 2, 3, 3), forum.boardRequests.toList())
        assertEquals(2, state.value.pages.topicRows().rows.count { it.item.pinned })
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(0)
        ui.onNodeWithText("收起").assertIsDisplayed()
        ui.onNodeWithText("置顶示例").assertIsDisplayed()
        println("Synthetic board topic 40 before $before, after $after, returned $returned")
    }

    @Test fun thirdPageSurvivesStateRestorationRefreshAndOfflineRetry() {
        val (reader, restoration) = openTopic()
        for (size in listOf(12, 24, 36)) {
            ui.waitUntil(10_000) { reader.reading.state.value.pages.sumOf { it.data.posts.size } >= size }
            ui.onNode(hasScrollToIndexAction()).performScrollToIndex(if (size == 36) 30 else size)
        }
        ui.onNodeWithText("29 楼").assertIsDisplayed()
        ui.waitUntil(10_000) { reader.reading.state.value.focus == 3 }
        ui.onNodeWithText("第 3 页").assertIsDisplayed()
        val before = visibleNumbers()
        val y = top(29)
        assertTrue(29 in before)
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(before, visibleNumbers())

        refresh(reader)
        val after = visibleNumbers()
        val count = reader.reading.state.value.pages.sumOf { it.data.posts.size }
        println("Synthetic visible floors before refresh $before, after $after, retained rows $count")
        assertEquals(before, after)
        assertEquals(y, top(29), 1f)
        assertEquals(36, count)
        forum.onRead = { throw IOException("Offline test") }
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.problem == Problem.Offline }
        ui.onNodeWithText("重试第 3 页").assertIsDisplayed()
        assertEquals(before, visibleNumbers())
        assertEquals(y, top(29), 1f)
        forum.onRead = {}
        ui.runOnIdle { forum.model.onConnected() }
        ui.waitUntil(10_000) { !reader.reading.state.value.busy && reader.reading.state.value.problem == null }
        assertEquals(before, visibleNumbers())
        assertEquals(y, top(29), 1f)
        assertEquals(listOf(1, 2, 3, 3, 3, 3), forum.readRequests.toList())
        forum.overlapThird = true
        refresh(reader)
        val rows = reader.reading.state.value.pages.postRows()
        assertEquals((0..35).toList(), rows.rows.map { it.item.number })
        assertTrue(rows.boundaries.isEmpty())
        assertEquals(before, visibleNumbers())
        assertEquals(y, top(29), 1f)
        forum.overlapThird = false
        forum.omitFloor = 24
        refresh(reader)
        assertEquals(before, visibleNumbers())
        assertEquals(y, top(29), 1f)
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(25)
        forum.omitFloor = null
        ui.onNodeWithText("重新加载这两页").performClick()
        ui.waitUntil(10_000) {
            val load = reader.reading.state.value
            !load.busy && load.pages.postRows().boundaries.isEmpty()
        }
        assertEquals(listOf(1, 2, 3, 3, 3, 3, 3, 3, 2, 3), forum.readRequests.toList())
        ui.onNodeWithText("重新加载这两页").assertDoesNotExist()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText(forum.topic.title).assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText(forum.board.title).assertIsDisplayed()
        assertEquals(Navigation(Tab.Boards), reader.navigation.value)
    }

    @Test fun insertingAndRemovingAnEarlierReplyKeepsTheVisibleFloorAndOffset() {
        forum.omitFloor = 1
        val (reader, _) = openTopic()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        val aligned = top(3)
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) { assertTrue(it(0f, 19f)) }
        ui.waitForIdle()
        val y = top(3)
        assertTrue(y < aligned)
        val before = floorPositions()
        forum.omitFloor = null
        refresh(reader)
        val inserted = floorPositions()
        assertEquals(y, top(3), 1f)
        forum.omitFloor = 1
        refresh(reader)
        val removed = floorPositions()
        println("Synthetic visible floors before insert $before, after insert $inserted, after removal $removed, y=$y, aligned=$aligned")
        assertEquals(3, before.first().first)
        assertEquals(before, inserted)
        assertEquals(before, removed)
        assertEquals(y, top(3), 1f)

        // The same floor-only fallback must work in both directions across older snapshots.
        forum.legacyFloors = true
        forum.omitFloor = null
        refresh(reader)
        assertEquals(before, floorPositions())
        forum.legacyFloors = false
        forum.omitFloor = 1
        refresh(reader)
        assertEquals(before, floorPositions())
    }

    @Test fun refreshingASinglePageReactivatesPagingWithoutMovingTheVisibleReply() {
        forum.pageCount = 1
        val (reader, _) = openTopic()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(9)
        ui.waitForIdle()
        val y = top(9)
        assertTrue(9 in visibleNumbers())
        assertEquals(listOf(1), forum.readRequests.toList())
        assertNull(reader.reading.state.value.next)
        forum.pageCount = 2
        val next = CompletableDeferred<Unit>()
        forum.onRead = { if (forum.readRequests.last() == 2) next.await() }
        forum.revision++
        ui.onNodeWithContentDescription("刷新").performClick()
        ui.waitUntil(10_000) { 2 in reader.reading.state.value.loading }
        assertEquals("版本 ${forum.revision}", reader.reading.state.value.value?.title)
        assertEquals(y, top(9), 1f)
        next.complete(Unit)
        ui.waitUntil(10_000) {
            val state = reader.reading.state.value
            !state.busy && state.value?.title == "版本 ${forum.revision}" && state.pages.map { it.number } == listOf(1, 2)
        }
        assertEquals(1, reader.reading.state.value.focus)
        assertEquals(listOf(1, 1, 2), forum.readRequests.toList())
        assertEquals(y, top(9), 1f)
    }

    @Test fun evictingAndPrependingWholePagesKeepsTheSamePixelAndHitsCache() {
        forum.pageCount = 7
        val (reader, _) = openTopic()
        val load = reader.reading.state
        fun scrollTo(number: Int) {
            val index = load.value.pages.postRows().rows.indexOfFirst { it.item.number == number }
            assertTrue(index >= 0)
            ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1 + index)
        }
        for (page in 1..6) {
            ui.waitUntil(10_000) { load.value.pages.lastOrNull()?.number == page && !load.value.busy }
            scrollTo(page * 12 - 1)
        }
        ui.waitUntil(10_000) { load.value.pages.lastOrNull()?.number == 7 && !load.value.busy }
        scrollTo(65)
        ui.waitUntil(10_000) { load.value.focus == 6 && load.value.pages.first().number == 4 }
        val y = top(65)
        assertEquals(65, visibleNumbers().first())
        scrollTo(38)
        ui.waitUntil(10_000) { load.value.pages.first().number == 3 && !load.value.busy }
        assertEquals(38, visibleNumbers().first())
        assertEquals(y, top(38), 1f)
        assertTrue(load.value.pages.size <= PageLoader.CAPACITY)
        assertEquals((1..7).toList(), forum.readRequests.toList())
        println("Synthetic visible floors after reverse ${visibleNumbers()}, window ${load.value.pages.map { it.number }}, y=$y")
    }
}
