package app.kf.presentation

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import app.kf.data.AccountRecords
import app.kf.data.ReadingPosition
import app.kf.domain.*
import app.kf.ui.KfApp
import app.kf.ui.Appearance
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.io.IOException
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class ResumeDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum().apply { customPage = { id, n -> fixturePage(id, n, false) } }
    private val key = PageKey.Read(forum.topic.ref, 11, 1, blankToRead = true)
    private val located = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "定位到的楼层")

    @After fun close() = forum.close()

    private fun start(): Reader {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent {
            var appearance by remember { mutableStateOf(Appearance()) }
            KfApp(forum.model, appearance = appearance, save = { appearance = it }, handleBack = { _, _ -> })
        }
        return reader
    }

    private fun jump(action: String, number: Int) {
        ui.onNodeWithContentDescription("阅读操作").performClick()
        ui.onNodeWithText(action).performClick()
        ui.onNode(hasSetTextAction()).performTextInput(number.toString())
        ui.onNodeWithText("前往").performClick()
    }

    private fun reachParagraph(): Reader {
        val reader = start()
        ui.waitUntil(10_000) { reader.home.state.value.value != null }
        ui.onNodeWithText(forum.topic.title).performClick()
        val state = reader.reading.state
        ui.waitUntil(10_000) { state.value.value?.source?.page == 1 }
        jump("跳页", 11)
        ui.waitUntil(10_000) { state.value.pages.any { it.number == 10 } && !state.value.busy }
        ui.onNodeWithText("第 11 页").assertIsDisplayed()
        ui.onNodeWithText("320 楼").assertIsDisplayed()
        assertEquals(11, state.value.focus)
        jump("跳楼", 328)
        ui.waitUntil(10_000) { state.value.pages.singleOrNull()?.number == 11 }
        ui.onNodeWithText("328 楼").assertIsDisplayed()
        ui.onNode(located).assert(hasText("328 楼"))
        ui.onNode(hasScrollToIndexAction()).performSemanticsAction(SemanticsActions.ScrollBy) {
            assertTrue(it(0f, 1203f))
        }
        ui.waitForIdle()
        ui.onNode(located).assertDoesNotExist()
        ui.waitUntil(10_000) { reader.library.data.value.positions[2L]?.floor == 328 }
        val position = reader.library.data.value.positions.getValue(2)
        assertEquals(PostId.Reply(1028), position.post)
        assertEquals(key, position.entry)
        assertTrue(position.paragraph > 0)
        assertEquals(1203, position.offset)
        return reader
    }

    private fun paragraph() = ui.onNodeWithText("第 5 段内容", substring = true).assertIsDisplayed().fetchSemanticsNode().positionInRoot.y

    @Test fun changingTypeReflowsTheSameParagraphAndReturningKeepsTheNewOffset() {
        val reader = reachParagraph()
        val original = reader.journey.session!!.last!!
        ui.onNodeWithContentDescription("阅读操作").performClick()
        ui.onNodeWithText("字号与行距").performClick()
        repeat(3) { ui.onNodeWithContentDescription("增大字号").performClick() }
        ui.onNodeWithContentDescription("增大行距").performClick()
        ui.onNodeWithText("19 sp").assertIsDisplayed()
        ui.onNodeWithText("完成").performClick()
        val adjusted = ui.runOnIdle { reader.journey.session!!.last!! }
        assertEquals(original.floor, adjusted.floor)
        assertEquals(original.paragraph, adjusted.paragraph)
        assertEquals(original.fraction, adjusted.fraction, .03f)
        assertTrue(adjusted.offset > original.offset)
        val y = paragraph()
        jump("跳楼", 323)
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        ui.onNodeWithText("323 楼").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        assertEquals(y, paragraph(), 1f)
        println("Reflow floor 328 offset ${original.offset} -> ${adjusted.offset}, paragraph at $y and ${paragraph()}")
    }

    @Test fun sameTopicQuoteCrossTopicLinkAndLocalAuthorListReturnToTheSameParagraph() {
        val reader = reachParagraph()
        val original = reader.library.data.value.positions.getValue(2)
        val y = paragraph()
        fun back(): Float {
            ui.onNodeWithContentDescription("返回").performClick()
            ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
            ui.onNode(located).assertDoesNotExist()
            return paragraph().also { assertEquals(y, it, 1f) }
        }
        ui.onNodeWithText("查看原回复").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        ui.onNodeWithText("323 楼").assertIsDisplayed()
        ui.onNode(located).assert(hasText("323 楼"))
        val quoted = back()
        ui.onNodeWithText("查看另一主题").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source?.topic?.id == 3L }
        ui.onNodeWithText("跨主题目标").assertIsDisplayed()
        val linked = back()
        ui.onNodeWithContentDescription("阅读操作").performClick()
        ui.onNodeWithText("只看楼主 · 已加载").performClick()
        ui.onNodeWithText("第 320 楼").assertIsDisplayed()
        ui.onNodeWithText("第 321 楼").assertDoesNotExist()
        ui.onNodeWithText("第 322 楼").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        ui.onNodeWithText("322 楼").assertIsDisplayed()
        ui.onNode(located).assert(hasText("322 楼"))
        val author = back()
        assertEquals(original, reader.library.data.value.positions.getValue(2))
        assertEquals(1, reader.library.data.value.history.size)
        println("Synthetic return paragraph at $y, quote $quoted, topic $linked, author $author")
    }

    @Test fun returningFromTheBottomOfThePageUpdatesBothTheViewportAndTheLibrary() {
        val reader = reachParagraph()
        val before = paragraph()
        val state = reader.reading.state
        jump("跳楼", 350)
        ui.waitUntil(10_000) { !state.value.busy && state.value.pages.any { it.number == 12 } }
        ui.onNodeWithText("350 楼").assertIsDisplayed()
        assertEquals(Recording.Preview, ui.runOnIdle { reader.journey.session!!.recording })
        // Let the preview turn into a real visit, then return and leave the reader.
        ui.waitUntil(12_000) { (reader.library.data.value.positions[2L]?.floor ?: 0) > 328 }
        val furthest = reader.library.data.value.positions.getValue(2).floor
        ui.onNodeWithContentDescription("返回").performClick()
        ui.waitUntil(10_000) { state.value.pages.singleOrNull()?.number == 11 }
        val after = paragraph()
        assertEquals(before, after, 1f)
        ui.runOnIdle { forum.model.onBackground() }
        ui.waitUntil(10_000) { reader.library.data.value.positions[2L]?.floor == 328 }
        val disk = runBlocking { AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(328, disk.positions.getValue(2).floor)
        assertEquals(furthest, disk.furthest.getValue(2).floor)
        println("Synthetic recorded return $before to $after, stored 328, furthest $furthest")
    }

    @Test fun userScrollWinsOverDelayedRevalidationAndDiskKeepsTheNewStop() {
        val reader = reachParagraph()
        val gate = CompletableDeferred<Unit>()
        forum.onRead = { gate.await() }
        forum.customPage = { id, n -> fixturePage(id, n, true).replace("id=pid1028", "id=pid9500") }
        ui.runOnIdle { reader.resume(forum.topic) }
        val state = reader.reading.state
        ui.waitUntil(10_000) { state.value.busy && state.value.value?.source == key }
        paragraph()
        ui.onNode(hasScrollToIndexAction()).performScrollToIndex(16)
        fun top() = ui.onNodeWithText("335 楼").assertIsDisplayed().fetchSemanticsNode().positionInRoot.y
        val before = top()
        gate.complete(Unit)
        ui.waitUntil(10_000) { !state.value.busy && state.value.value?.posts?.size == 34 }
        val after = top()
        assertEquals(before, after, 1f)
        ui.runOnIdle { forum.model.onBackground() }
        ui.waitUntil(10_000) { reader.library.data.value.positions[2L]?.floor == 335 }
        val fresh = runBlocking { AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(335, fresh.positions.getValue(2).floor)
        assertEquals(335, fresh.furthest.getValue(2).floor)
        println("Synthetic late validation 335 before $before after $after")
    }

    @Test fun feedRowReadsCurrentProgressAtTapAndStopsOfferingResumeAfterDeletion() {
        val reader = start()
        ui.waitUntil(10_000) { reader.home.state.value.value != null }
        val row = ui.onNode(hasText(forum.topic.title) and hasClickAction() and hasText("继续阅读").not())
        row.assertIsDisplayed()
        ui.runOnIdle {
            reader.library.observed(forum.topic, ReadingPosition(11, 328, 4, 425, 0, PostId.Reply(1028), key, .3f))
            forum.model.onBackground()
        }
        ui.waitUntil(10_000) { reader.library.data.value.positions[2L]?.floor == 328 }
        row.performClick()
        ui.onNode(hasAnyAncestor(isDialog()) and hasText("上次读到第 328 楼", substring = true)).assertIsDisplayed()
        ui.onNode(hasAnyAncestor(isDialog()) and hasText("继续阅读")).performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        ui.onNodeWithContentDescription("返回").performClick()
        ui.runOnIdle { reader.library.forget(2L) }
        ui.waitUntil(10_000) { reader.library.data.value.positions.isEmpty() }
        row.performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source?.page == 1 }
        ui.onNode(isDialog()).assertDoesNotExist()
    }

    @Test fun historyLibraryControlsAndCacheMissPreserveTheAccountAndExplicitProgress() {
        val reader = start()
        val a = ReadingPosition(11, 328, 4, 425, 0, PostId.Reply(1028), key, .3f)
        ui.runOnIdle {
            forum.saved.add(forum.topic.ref.id)
            reader.library.toggle(forum.topic)
            reader.library.observed(forum.topic, a)
            forum.model.onBackground()
        }
        ui.waitUntil(10_000) { reader.library.data.value.positions[2L]?.floor == 328 }
        ui.onNodeWithText("继续阅读").performClick()
        ui.waitUntil(10_000) { reader.reading.state.value.value?.source == key }
        ui.onNodeWithText("阅读标记 3").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithContentDescription("收藏").performClick()
        ui.onNodeWithText("可离线阅读", substring = true).assertIsDisplayed()
        ui.waitUntil(10_000) { !reader.favoriteSync.state.value.busy && 2L in reader.library.data.value.confirmedBookmarks }
        ui.onNodeWithContentDescription("管理示例主题").performClick()
        ui.onNodeWithText("从头阅读").assertIsDisplayed()
        ui.onNodeWithText("取消收藏").performClick()
        ui.waitUntil(10_000) { reader.favorites.value.isEmpty() }
        ui.onNodeWithText("阅读历史").performClick()
        ui.onNodeWithText("上次读到第 328 楼", substring = true).assertIsDisplayed()
        ui.onNodeWithText("暂停记录").performClick()
        ui.waitUntil(10_000) { !reader.library.data.value.preferences.recordHistory }
        ui.runOnIdle { forum.model.clearCache() }
        ui.waitUntil(10_000) { forum.model.state.value is AppState.Active }
        val next = assertIs<AppState.Active>(forum.model.state.value).reader
        ui.waitUntil(10_000) { next.library.data.value.positions[2L]?.floor == 328 }
        assertFalse(next.library.data.value.preferences.recordHistory)
        ui.onNodeWithText("需联网", substring = true).assertIsDisplayed()
        forum.onRead = { throw IOException("Offline test") }
        ui.onNodeWithText("继续阅读").performClick()
        ui.waitUntil(10_000) { next.reading.state.value.problem == Problem.Offline }
        ui.onNodeWithText("第 11 页尚未缓存", substring = true).assertIsDisplayed()
        assertEquals(328, next.library.data.value.positions.getValue(2).floor)
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithContentDescription("收藏").performClick()
        ui.onNodeWithText("阅读历史").performClick()
        ui.onNodeWithText("恢复记录").performClick()
        ui.waitUntil(10_000) { next.library.data.value.preferences.recordHistory }
        ui.onNodeWithContentDescription("管理", substring = true).performClick()
        ui.onNodeWithText("删除这条历史").performClick()
        ui.onNodeWithText("确认删除").performClick()
        ui.waitUntil(10_000) { next.library.data.value.positions.isEmpty() }
        ui.onNodeWithText("暂无阅读历史").assertIsDisplayed()
    }
}
