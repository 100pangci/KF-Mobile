package app.kf.presentation

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.kf.ui.KfApp
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class ReadingDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum()

    @After fun close() = forum.close()

    @Test fun logoutAndDeleteRequireSeparateConfirmationsAndHideTopicTitles() {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        val label = "本机账号 · ${forum.files.accountSlot(71).take(8).uppercase()}"
        ui.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.runOnIdle { reader.toggle(forum.topic) }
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

    private fun visibleNumbers(): List<Int> = ui.onAllNodes(hasText(" 楼", substring = true))
        .fetchSemanticsNodes().filter { it.boundsInRoot.height > 0f }.mapNotNull { node ->
            node.config[SemanticsProperties.Text].first().text.removeSuffix(" 楼").toIntOrNull()
        }

    private fun openTopic(): Pair<Reader, StateRestorationTester> {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        val restoration = StateRestorationTester(ui)
        restoration.setContent { KfApp(forum.model, handleBack = { _, _ -> }) }
        ui.onNodeWithText("版块").performClick()
        ui.onNodeWithText(forum.board.title).performClick()
        ui.waitUntil(10_000) { reader.listing.state.value.value != null }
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

    @Test fun thirdPageSurvivesStateRestorationButNotSuccessfulRefresh() {
        val (reader, restoration) = openTopic()
        for (size in listOf(12, 24, 36)) {
            ui.waitUntil(10_000) { (reader.reading.state.value.value?.posts?.size ?: 0) >= size }
            ui.onNode(hasScrollToIndexAction()).performScrollToIndex(if (size == 36) 30 else size)
        }
        ui.onNodeWithText("29 楼").assertIsDisplayed()
        val before = visibleNumbers()
        assertTrue(29 in before)
        restoration.emulateSavedInstanceStateRestore()
        assertEquals(before, visibleNumbers())

        refresh(reader)
        val after = visibleNumbers()
        val count = reader.reading.state.value.value?.posts?.size
        println("Synthetic visible floors before refresh $before, after $after, retained rows $count")
        assertTrue(after.isNotEmpty())
        assertFalse(29 in after)
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText(forum.topic.title).assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText(forum.board.title).assertIsDisplayed()
        assertEquals(Navigation(Tab.Boards), reader.navigation.value)
    }

    @Test fun insertingAnEarlierReplyCurrentlyMovesTheFirstVisibleFloor() {
        forum.omitFirstReply = true
        val (reader, _) = openTopic()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(3)
        val before = visibleNumbers()
        forum.omitFirstReply = false
        refresh(reader)
        val inserted = visibleNumbers()
        forum.omitFirstReply = true
        refresh(reader)
        val removed = visibleNumbers()
        println("Synthetic visible floors before insert $before, after insert $inserted, after removal $removed")
        assertEquals(3, before.first())
        assertEquals(2, inserted.first())
        assertEquals(before.first(), removed.first())
    }
}
