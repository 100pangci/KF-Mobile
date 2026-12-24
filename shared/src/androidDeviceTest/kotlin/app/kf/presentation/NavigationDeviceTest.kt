package app.kf.presentation

import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.kf.ui.AndroidReaderHost
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class NavigationDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum().apply {
        homeBody = fixtureHome + (20..45).joinToString("") { id ->
            "<div class=indexlbtc><a href='read.php?tid=$id&amp;sf=abc' title='《山谷手记 $id》' uname='小川'>" +
                "<span class=indexlbtc_l>摄影</span><span class=indexlbtc_s>昨天</span></a></div>"
        }
    }
    private lateinit var back: OnBackPressedDispatcher
    @After fun close() = forum.close()

    private fun start(): Reader {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent {
            back = checkNotNull(LocalOnBackPressedDispatcherOwner.current).onBackPressedDispatcher
            AndroidReaderHost(forum.model)
        }
        ui.waitUntil(10_000) { reader.home.state.value.value != null && !reader.home.state.value.busy }
        ui.waitForIdle()
        return reader
    }

    @Test fun switchingAndReselectingRestoresThenScrollsHomeAndOnePullRefreshesOnce() {
        val reader = start()
        val calls = forum.homeRequests.get()
        val list = ui.onNode(hasScrollToIndexAction())
        list.performScrollToNode(hasText("山谷手记 38"))
        fun y() = ui.onNodeWithText("山谷手记 38").assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        val before = y()
        ui.onNodeWithText("版块").performClick()
        ui.onNode(hasSetTextAction()).performTextInput("摄影")
        ui.onNodeWithText("首页").performClick()
        assertEquals(before, y(), 1f)
        ui.onNodeWithText("版块").performClick()
        ui.onNode(hasSetTextAction()).assertTextContains("摄影")
        ui.onNodeWithText("音乐分享").assertDoesNotExist()
        ui.onNodeWithText("首页").performClick()
        assertEquals(before, y(), 1f)
        ui.onNodeWithText("首页").performClick()
        ui.onNodeWithText("示例主题").assertIsDisplayed()
        assertEquals(calls, forum.homeRequests.get())
        list.performTouchInput { swipeDown() }
        ui.waitUntil(10_000) { forum.homeRequests.get() > calls && !reader.home.state.value.busy }
        ui.waitForIdle()
        assertEquals(calls + 1, forum.homeRequests.get())
        assertTrue(forum.readRequests.isEmpty())
    }

    @Test fun cancellingPredictiveBackKeepsTheReadingSessionAndCompletionPopsOnlyOnce() {
        val reader = start()
        ui.onNodeWithText("版块").performClick()
        ui.onNodeWithText(forum.board.title).performClick()
        ui.waitUntil(10_000) { reader.listing.state.value.value != null }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(10_000) { reader.reading.state.value.value != null }
        val session = ui.runOnIdle { checkNotNull(reader.journey.session) }
        val requests = forum.readRequests.toList()
        fun progress() {
            ui.runOnIdle { back.dispatchOnBackStarted(BackEventCompat(0f, 560f, 0f, BackEventCompat.EDGE_LEFT)) }
            ui.runOnIdle { back.dispatchOnBackProgressed(BackEventCompat(220f, 560f, .65f, BackEventCompat.EDGE_LEFT)) }
            ui.waitForIdle()
            assertSame(session, reader.journey.session)
        }
        progress()
        ui.runOnIdle { back.dispatchOnBackCancelled() }
        ui.waitForIdle()
        assertSame(session, reader.journey.session)
        assertEquals(requests, forum.readRequests.toList())
        ui.onNodeWithContentDescription("阅读操作").assertIsDisplayed()
        progress()
        ui.runOnIdle { back.onBackPressed() }
        ui.waitUntil(5_000) { reader.navigation.value.topic == null }
        assertNull(reader.journey.session)
        assertEquals(forum.board.id, reader.navigation.value.board?.id)
        assertEquals(listOf(1), forum.boardRequests.toList())
    }
}
