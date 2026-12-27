package app.kf.presentation

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.runtime.CompositionLocalProvider
import app.kf.data.TestFiles
import app.kf.data.ResultState
import app.kf.data.operations
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.ui.KfApp
import app.kf.ui.LocalMediaClient
import app.kf.ui.LocalPicker
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.After
import org.junit.Rule
import kotlin.test.*

class CommunityDeviceTest {
    @Test fun roundFiveDelayedEditKeepsTheOriginalAndUpdatesWithoutAnotherGesture() = delayedPhotoEdit(true)
    @Test fun roundFiveSiteEditLocatesNewTextWithoutClaimingEitherImage() = delayedPhotoEdit(false)
    @Test fun roundFiveSiteUnusableLocationStillUpdatesOnlyTheEditedFloor() = delayedPhotoEdit(false, opaque = true)
    @Test fun locateEditedTextInPlaceAfterSuccessWithNoPhotoId() = delayedPhotoEdit(false, received = true)

    @Test fun roundSixKeepOriginalAndRefreshTextWithoutPickingAFile() = delayedPhotoEdit(false, received = true, keepOnly = true)

    @Test fun roundSixObserveInPlaceWithoutChangingEditTraffic() = delayedPhotoEdit(false, received = true, keepOnly = true, trace = true)

    @Test fun roundSixKeepUnusableRedirectUpdatesOriginalWithoutFollowingIt() =
        delayedPhotoEdit(false, opaque = true, keepOnly = true, trace = true)

    private fun delayedPhotoEdit(numbered: Boolean, opaque: Boolean = false, received: Boolean = false, keepOnly: Boolean = false,
                                 trace: Boolean = false) {
        val original = "山顶原来的文字"
        val revised = "补上山路的照片"
        val marker = if (numbered) "" else " [attachment=6]"
        val oldImage = if (numbered) "<img data-aid=6 src='attachment/a.png'>" else "<img src='attachment/a.png'>"
        val newImage = if (numbered) "<img data-aid=7 src='attachment/b.png'>" else "<img src='attachment/b.png'>"
        if (numbered) {
            forum.editForm = app.kf.site.editExample.replace("</form>", "<input type=checkbox checked name='keep[]' value=6></form>")
            forum.postReceipt = app.kf.site.viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div><i data-aid=7></i></div>"
        } else if (opaque || received) {
            forum.editForm = app.kf.site.imageEditExample.replace("<input name=atc_title>", "<input name=atc_title value=' '>")
            forum.postReceipt = (if (received) app.kf.site.viewerMenu +
                "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div></div>" else "") +
                if (opaque && keepOnly) "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=unknown'>"
                else "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#a'>"
        } else {
            forum.editForm = app.kf.site.imageEditExample
            forum.loseReply = true
        }
        val expectedReads = if (opaque) listOf(1, 1) else listOf(1, 1, 1)
        val footer = "<div id=edit33 style='color:gray'>[ 此帖被示例在2026-03-08 17:32重新编辑 ]</div>"
        forum.customPage = { _, _ ->
            val updated = forum.readRequests.size >= expectedReads.size
            app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
                <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
                <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div>
                <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
                <div class=k_floormenu><a href='post.php?action=modify&fid=1&tid=2&pid=33&article=2'>修改</a></div>
                <div class=k_flr_body>${if (updated) revised else original}$oldImage${if (updated && !keepOnly) newImage else ""}${if (updated && (opaque || received)) footer else ""}</div></div>""" +
                if ((received || keepOnly) && updated) "<div class=k_flr id=pid34><div class=k_flr_no data-no=3></div><div class=k_flr_body>后来的一层</div></div>" else ""
        }
        val reader = open { _, receive -> receive(Upload("png", fixturePng("/dusk.png"))) }
        ui.runOnIdle { if (trace) reader.enableTrace(); reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        val session = reader.journey.session
        ui.onAllNodesWithContentDescription("楼层操作").onLast().performClick()
        ui.onNodeWithText("编辑帖子").performScrollTo().performClick(); editor(reader)
        ui.onNode(hasSetTextAction() and hasText(original + marker)).performScrollTo().performTextReplacement(revised + marker)
        if (!keepOnly) ui.onNodeWithText("添加附件").performScrollTo().performClick()
        else {
            val edit = assertNotNull(reader.composer.state.value)
            assertEquals(listOf(6L), edit.draft.originals)
            assertTrue(edit.draft.removed.isEmpty() && edit.extras.uploads.isEmpty())
        }
        ui.onNodeWithText("提交").assertIsEnabled().performClick()
        ui.waitUntil(12_000) { reader.composer.state.value == null }
        ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
        ui.onNodeWithText(original).assertIsDisplayed()
        assertEquals(if (numbered || received) ResultState.Partial else ResultState.Checking, reader.library.data.value.operations.single().state)
        val expected = if (numbered) ResultState.Completed else ResultState.Partial
        ui.waitUntil(30_000) { reader.library.data.value.operations.single().let { it.state == expected && it.checks == 1 && !it.checkingNow } }
        ui.waitUntil(5_000) { ui.onAllNodesWithText(revised).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(revised).assertIsDisplayed()
        assertSame(session, reader.journey.session)
        assertEquals(1, forum.submissions.get())
        assertEquals(expectedReads, forum.readRequests.toList())
        val saved = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }.operations.single()
        assertNull(saved.evidenceId)
        assertEquals(1, saved.checks)
        assertEquals(if (numbered) listOf(7L) else emptyList(), saved.editCheck?.issued)
        if (keepOnly) {
            assertEquals(0, saved.creation?.files)
            assertEquals(listOf(6L), saved.creation?.originals)
            ui.onNodeWithText(original).assertDoesNotExist()
            ui.onNodeWithText("后来的一层").assertExists()
            if (trace) {
                ui.waitUntil(5_000) { reader.trace?.summary()?.contains("原楼进入视口") == true }
                val report = assertNotNull(reader.trace?.summary())
                for (event in listOf("编辑器收起", "保留原图 1", "新增上传 0", "识别独立编辑说明",
                    "原附件或标题未核实", "派发刷新", "页面已应用", "原楼进入视口")) assertContains(report, event)
                if (opaque) {
                    assertContains(report, "回执未知")
                    assertContains(report, "后台核验读取")
                    assertFalse("已收回执待正文" in report)
                } else {
                    assertContains(report, "已收回执待正文")
                    assertContains(report, "新文未匹配")
                }
                assertFalse(revised in report || original in report || "新楼进入视口" in report)
            } else assertNull(reader.trace?.summary())
        }
        if (!numbered) {
            assertTrue(saved.checksStopped)
            assertEquals(revised + marker, saved.creation?.body)
            if (opaque || received) assertEquals(" ", saved.creation?.title)
            assertContains(saved.reason, "原楼正文已核实")
            assertContains(saved.reason.orEmpty(), "原附件")
        }
    }

    @Test fun twoSameSubjectMessagesKeepBothBodiesWhenOnlyOneTrackingRowArrives() {
        val actions = java.util.concurrent.CopyOnWriteArrayList<String>()
        forum.mailboxFixture = { action ->
            actions += action ?: "submit"
            when (action) {
                "write" -> app.kf.site.mailExample.replace("value=小川", "")
                "scout" -> if (forum.submissions.get() == 2) app.kf.site.trackingRow else app.kf.site.emptyTracking
                null -> "未知"
                else -> error("Unexpected mailbox read")
            }
        }
        val reader = open()
        ui.onNodeWithText("我的").performClick()
        val bodies = listOf("周末去山谷", "周末去湖边")
        for (body in bodies) {
            ui.onNodeWithContentDescription("写私信").performClick(); editor(reader)
            ui.onNodeWithText("收件人").performTextReplacement("小川")
            ui.onNodeWithText("标题").performTextInput("星空")
            ui.onNodeWithText("正文").performTextInput(body)
            ui.onNodeWithText("发送").performClick()
            ui.waitUntil(15_000) { reader.composer.state.value == null }
            ui.onNodeWithText("我的社区").assertIsDisplayed()
            ui.onNodeWithContentDescription("写私信").assertIsEnabled()
        }
        ui.waitUntil(27_000) { reader.library.data.value.attempts.any { it.checks > 0 && !it.checkingNow } }
        val data = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(bodies.toSet(), data.attempts.map { it.creation?.body }.toSet())
        assertTrue(data.attempts.all { it.evidenceId == null && it.blocks(it.creation!!) })
        assertTrue(data.historyOfActions.isEmpty())
        assertEquals(2, actions.count { it == "submit" })
        assertEquals(2, actions.count { it == "write" })
        assertTrue(actions.count { it == "scout" } in 5..6)
        assertEquals(0, forum.detailReads.get())
        ui.onNodeWithText("我的社区").assertIsDisplayed()
    }

    @Test fun conflictingReceiptReturnsToTheTopicWithoutASecondGesture() {
        val start = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>山间小路</div></div>"""
        forum.customPage = { _, _ -> start }
        forum.postReceipt = "<meta http-equiv=refresh content='0;url=read.php?tid=9&amp;sf=abc#a'>"
        val reader = open()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        val session = reader.journey.session
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput("山间的雾散了")
        ui.onNodeWithText("发送").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        ui.onNodeWithText("山间小路").assertIsDisplayed()
        ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
        ui.waitUntil(8_000) { ui.onAllNodesWithText("正在确认回复帖子结果").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText("正在确认回复帖子结果").assertIsDisplayed()
        ui.onNodeWithText("另写一篇").assertDoesNotExist()
        assertSame(session, reader.journey.session)
        val row = reader.library.data.value.attempts.single()
        assertEquals(ResultState.Checking, row.state)
        assertEquals("山间的雾散了", row.creation?.body)
        assertTrue(row.blocks(requireNotNull(row.creation)))
        assertEquals(1, forum.submissions.get())
        assertEquals(2, forum.readRequests.size)
        forum.customPage = { _, _ -> start + """<div class=k_flr id=pid44><div class=k_flr_no data-no=1></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
            <div class=k_flr_body>山间的雾散了</div></div>""" }
        ui.waitUntil(25_000) { reader.journey.session?.destination?.position?.post == PostId.Reply(44) }
        ui.onNodeWithText("山间的雾散了").assertIsDisplayed()
        assertEquals(3, forum.readRequests.size)
        assertEquals(1, forum.submissions.get())
        assertEquals("2/44", reader.library.data.value.historyOfActions.single().evidenceId)
    }

    @Test fun unknownMailWithNoBaselineShowsOneNoticeAndLeavesWritingAvailable() {
        val actions = java.util.concurrent.CopyOnWriteArrayList<String>()
        forum.mailboxFixture = { action ->
            actions += action ?: "submit"
            when (action) {
                "write", "scout" -> app.kf.site.mailExample.replace("value=小川", "")
                null -> "结果未知"
                else -> null
            }
        }
        val reader = open()
        ui.onNodeWithText("消息").performClick(); panel(reader, Section.Inbox)
        writeMessage(reader, copy = false, result = "暂时无法确认私信是否受理")
        ui.waitUntil(15_000) { ui.onNodeWithText("暂时无法确认私信是否受理，内容已保留").isDisplayed() }
        ui.onNodeWithText("暂时无法确认私信是否受理，内容已保留").assertIsDisplayed()
        ui.onNodeWithText("周六观星的集合时间").assertIsDisplayed()
        ui.onNodeWithContentDescription("写私信").assertIsEnabled()
        assertNull(reader.composer.state.value)
        assertEquals(listOf("receivebox", "write", "scout", "submit"), actions.toList())
        assertEquals(1, forum.submissions.get())
        assertEquals(0, forum.detailReads.get())
        val restored = runBlocking { withTimeout(15_000) { assertIs<AppState.Active>(forum.recreate()).reader.also { it.library.awaitWrites() } } }
        val row = restored.library.data.value.attempts.single()
        assertEquals(ResultState.Unverifiable, row.state)
        assertEquals("周末一起出发", row.creation?.body)
        assertTrue(row.blocks(requireNotNull(row.creation)))
        assertNull(restored.composer.message.value)
        assertEquals(1, forum.submissions.get())
    }

    @Test fun twoLostUploadsCannotBothClaimTheOnlyVisibleImage() {
        val first = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>山路</div></div>"""
        val reply = """<div class=k_flr id=pid43><div class=k_flr_no data-no=1></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
            <div class=k_flr_body>山间的日落<img src='attachment/2026/43.png' data-aid='73'></div></div>"""
        forum.loseReply = true
        forum.customPage = { _, _ -> if (forum.submissions.get() < 2) first else first + reply }
        val reader = open { _, receive -> receive(Upload("png", fixturePng(if (forum.submissions.get() == 0) "/dusk.png" else "/day.png"))) }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        repeat(2) { i ->
            ui.onNodeWithContentDescription("快捷回复").performClick()
            editor(reader)
            ui.onNodeWithText("正文").performTextInput("山间的日落")
            ui.onNodeWithContentDescription("完整编辑").performClick()
            ui.onNodeWithText("添加附件").performScrollTo().performClick()
            ui.onNodeWithText("发送").assertIsEnabled().performClick()
            ui.waitUntil(20_000) { reader.composer.state.value == null }
            ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
            ui.onNodeWithText("另写一篇").assertDoesNotExist()
            assertEquals(i + 1, forum.submissions.get())
            assertNull(reader.journey.session?.destination?.position?.post)
        }
        val data = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(2, data.attempts.size)
        assertTrue(data.operations.all { it.evidenceId == null && it.state == ResultState.Checking })
        assertEquals(5, forum.readRequests.size)
    }

    @Test fun movingFromDefaultUpdatesOnlyTheVisibleFilterAndKeepsBothBookmarks() = moveFromDefault(listOf(2, 3))

    @Test fun movingTheOnlyBookmarkNeedsBothCategoriesBeforeAndAfterTheWrite() = moveFromDefault(listOf(2))

    @Test fun roundFiveMoveBackAfterALostResultAndAConfirmedDifferentCategory() =
        moveFromDefault(listOf(2, 3), lostFirst = true)

    private fun moveFromDefault(bookmarks: List<Int>, lostFirst: Boolean = false) {
        forum.loseFirstMove = lostFirst
        val visible = java.util.concurrent.atomic.AtomicBoolean(!lostFirst)
        forum.favoriteFixture = { category ->
            val moved = visible.get() && forum.submissions.get() % 2 == 1
            val ids = bookmarks.filter { category == null || (category == "5") == (it == 2 && moved) }
            val rows = ids.joinToString("") { """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>山峰$it</a></td>
                <td><input type=checkbox name='delid[]' value=$it></td></tr>""" }
            app.kf.site.viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${ids.size} 篇</div><div class=k_fav_cate>
                <a class=k_fav_catea href='profile.php?action=favor'>全部收藏</a>
                <a class=k_fav_catea href='profile.php?action=favor&type=0'>默认分类</a><a class=k_fav_catea href='profile.php?action=favor&type=5'>摄影</a>
                <a class=k_fav_catedel href='profile.php?action=favor&job=deltype&type=5' onclick='return false'>删除</a></div>
                <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$rows</table>
                <input type=radio name=job value=change><select name=type><option value=0></option><option value=5>摄影</option></select></form></div>"""
        }
        val reader = open()
        ui.runOnIdle { reader.openLibrary() }
        ui.waitUntil(12_000) { reader.favoriteSync.state.value.refreshed }
        ui.onNodeWithText("默认分类").performClick()
        ui.waitUntil(12_000) { reader.favoriteSync.state.value.category == 0L && !reader.favoriteSync.state.value.busy }
        ui.onNodeWithContentDescription("管理山峰2").performClick()
        ui.onNodeWithText("移动分类").performClick(); editor(reader)
        ui.onAllNodesWithText("摄影").onLast().performScrollTo().performClick()
        ui.onNodeWithText("提交").performClick()
        ui.waitUntil(20_000) { reader.composer.state.value == null }
        assertEquals(0L, reader.favoriteSync.state.value.category)
        val expected = bookmarks.map(Int::toLong).toSet()
        if (lostFirst) {
            assertEquals(1, forum.submissions.get())
            ui.onNodeWithText("山峰2").assertIsDisplayed()
            val prior = reader.library.data.value.operations.single()
            assertEquals(ResultState.Checking, prior.state)
            visible.set(true)
            fun move(from: String, id: Long, to: String) {
                ui.onNodeWithText(from).performClick()
                ui.waitUntil(12_000) { reader.favoriteSync.state.value.category == id && !reader.favoriteSync.state.value.busy }
                ui.onNodeWithContentDescription("管理山峰2").performClick()
                ui.onNodeWithText("移动分类").performClick(); editor(reader)
                ui.onAllNodesWithText(to).onLast().performScrollTo().performClick()
                ui.onNodeWithText("提交").assertIsEnabled().performClick()
                ui.waitUntil(20_000) { reader.composer.state.value == null }
                ui.onNodeWithText("山峰2").assertDoesNotExist()
                assertEquals(id, reader.favoriteSync.state.value.category)
                assertEquals(expected, reader.library.data.value.confirmedBookmarks)
            }
            move("摄影", 5, "默认分类")
            assertEquals(2, forum.submissions.get())
            val retired = reader.library.data.value.operations.single { it.id == prior.id }
            assertTrue(retired.superseded && retired.checksStopped)
            move("默认分类", 0, "摄影")
            assertEquals(3, forum.submissions.get())
            assertEquals(retired, reader.library.data.value.operations.single { it.id == prior.id })
            assertEquals(2, reader.library.data.value.operations.count { it.state == ResultState.Satisfied })
            ui.onNodeWithText("山峰3").assertIsDisplayed()
            return
        }
        assertEquals(expected - 2L, reader.favoriteSync.state.value.subset)
        assertEquals(expected, reader.library.data.value.confirmedBookmarks)
        ui.onNodeWithText("山峰2").assertDoesNotExist()
        if (3 in bookmarks) ui.onNodeWithText("山峰3").assertIsDisplayed()
        assertEquals(ResultState.Satisfied, reader.library.data.value.operations.single().state)
        assertEquals(if (bookmarks.size == 1) 9 else 7, forum.inventoryReads.get())
        assertEquals(1, forum.submissions.get())

        // A second, independent intent. The default tab now has all topics after the move.
        ui.onNodeWithText("摄影").performClick()
        ui.waitUntil(12_000) { reader.favoriteSync.state.value.category == 5L && !reader.favoriteSync.state.value.busy }
        ui.onNodeWithContentDescription("管理山峰2").performClick()
        ui.onNodeWithText("移动分类").performClick(); editor(reader)
        ui.onAllNodesWithText("默认分类").onLast().performScrollTo().performClick()
        ui.onNodeWithText("提交").performClick()
        ui.waitUntil(20_000) { reader.composer.state.value == null }
        ui.onNodeWithText("阅读主题时，点右上角的书签即可收藏").assertIsDisplayed()
        ui.onNodeWithText("山峰2").assertDoesNotExist()
        assertEquals(5L, reader.favoriteSync.state.value.category)
        assertEquals(emptySet(), reader.favoriteSync.state.value.subset)
        assertEquals(expected, reader.library.data.value.confirmedBookmarks)
        assertEquals(listOf(ResultState.Satisfied, ResultState.Satisfied), reader.library.data.value.operations.map { it.state })
        assertEquals(if (bookmarks.size == 1) 17 else 15, forum.inventoryReads.get())
        assertEquals(2, forum.submissions.get())
    }

    @Test fun samePeriodDespiteTicketRotationCannotBeClaimedAgain() {
        val page = app.kf.site.growthExample.replace("每日奖励", "每日奖励（领取周期：2026-12-26）")
        forum.growthFixture = page
        val reader = open()
        fun enter() {
            ui.runOnIdle { reader.show(CommunityRoute(Section.Growth)) }
            panel(reader, Section.Growth)
        }
        enter()
        ui.onNodeWithText("领取神秘奖励").performClick(); editor(reader)
        ui.onNodeWithText("提交").performClick(); ui.onNodeWithText("确认提交").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        forum.growthFixture = page.replace("safeid=example", "safeid=rotated")
        ui.runOnIdle { reader.back() }
        enter()
        ui.onNodeWithText("本周期已有领取记录").assertIsDisplayed()
        ui.onNodeWithText("领取神秘奖励").assertDoesNotExist()
        assertNull(reader.composer.state.value)
        assertEquals(1, forum.claims.get())
    }

    @Test fun quickReplyThenEditFromTheFloorKeepsBothResultsAcrossRecreation() {
        val start = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>山路</div></div>"""
        val original = "山顶原来的文字"
        val revised = "山顶修正的文字"
        forum.customPage = { _, _ ->
            val count = forum.submissions.get()
            if (count == 0) start else start + """<div class=k_flr id=pid33><div class=k_flr_no data-no=2></div>
                <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
                <div class=k_floormenu><a href='post.php?action=modify&fid=1&tid=2&pid=33&article=2'>修改</a></div>
                <div class=k_flr_body>${if (count == 1) original else revised}</div></div>"""
        }
        val reader = open()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput(original)
        ui.onNodeWithText("发送").performClick()
        ui.waitUntil(20_000) { reader.journey.session?.destination?.position?.post == PostId.Reply(33) && !reader.reading.state.value.busy }
        ui.onNodeWithText(original).assertIsDisplayed()
        ui.onAllNodesWithContentDescription("楼层操作").onLast().performClick()
        ui.onNodeWithText("编辑帖子").performScrollTo().performClick(); editor(reader)
        ui.onNode(hasSetTextAction() and hasText(original)).performScrollTo().performTextReplacement(revised)
        ui.onNodeWithText("提交").assertIsEnabled().performClick()
        ui.waitUntil(20_000) { reader.composer.state.value == null && reader.library.data.value.historyOfActions.size == 2 }
        ui.onNodeWithText(revised).assertIsDisplayed()
        val restored = runBlocking { withTimeout(15_000) { assertIs<AppState.Active>(forum.recreate()).reader.also { it.library.awaitWrites() } } }
        val saved = restored.library.data.value
        assertTrue(saved.attempts.isEmpty())
        assertEquals(listOf(ResultState.Satisfied, ResultState.Completed), saved.historyOfActions.map { it.state })
        assertEquals(listOf("2/33"), saved.historyOfActions.mapNotNull { it.evidenceId })
        assertEquals(2, forum.submissions.get())
        assertEquals(listOf(1,1,1,1), forum.readRequests.toList())
    }

    @get:Rule val ui = createComposeRule()
    private val forum = OfflineForum().apply { community = true }
    private val images = OfflineImages()
    @After fun close() = forum.close()

    private fun open(picker: ((Boolean, (Upload?) -> Unit) -> Unit)? = null): Reader {
        val reader = runBlocking { withTimeout(15_000) { forum.signIn() } }
        ui.setContent { CompositionLocalProvider(LocalMediaClient provides images.client, LocalPicker provides picker) {
            KfApp(forum.model, handleBack = { _, _ -> })
        } }
        return reader
    }
    private fun editor(reader: Reader) = ui.waitUntil(12_000) { reader.composer.state.value?.defaults != null }
    private fun panel(reader: Reader, section: Section) = ui.waitUntil(12_000) {
        reader.navigation.value.panel?.let { it.route.section == section && it.state.value.page != null } == true
    }

    @Test fun equipmentReceiptRemovesBothStaleControlsAndPersists() {
        val reader = open()
        ui.runOnIdle { reader.show(CommunityRoute(Section.Inventory)) }
        panel(reader, Section.Inventory)
        ui.onNodeWithText("装备").performScrollTo().performClick()
        editor(reader)
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, forum.submissions.get())
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("确认提交").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        ui.onNodeWithText("装备").assertDoesNotExist()
        ui.onNodeWithText("熔炼").assertDoesNotExist()
        ui.onNodeWithText("打开盒子").assertExists()
        assertEquals(1, forum.submissions.get())
        val saved = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(ResultState.Completed, saved.operations.single().state)
        assertContains(saved.operations.single().reason.orEmpty(), "装备完毕")
    }

    @Test fun claimRequiresConsentAndReplacesTheActionInTheVisiblePanel() {
        val reader = open()
        ui.runOnIdle { reader.show(CommunityRoute(Section.Growth)) }
        panel(reader, Section.Growth)
        ui.onNodeWithText("领取神秘奖励").performClick()
        editor(reader)
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, forum.claims.get())
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("确认提交").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        ui.onNodeWithText("本次奖励已领取").assertIsDisplayed()
        ui.onNodeWithText("领取神秘奖励").assertDoesNotExist()
        assertEquals(ResultState.Completed, reader.library.data.value.operations.single().state)
        assertEquals(1, forum.claims.get())
    }

    @Test fun purchaseHasOneAmountButtonAndReplacesTheGateInTheSameReadingSession() {
        val locked = app.kf.site.buyExample
        val unlocked = locked.substringBefore("<input type=button") + "</legend>日落观景路线</fieldset></div></div>"
        forum.customPage = { _, _ -> if (forum.purchases.get() == 0) locked else unlocked }
        val reader = open()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        val session = reader.journey.session
        ui.onNodeWithText("购买前核对 · 10 KFB").performClick(); editor(reader)
        ui.onNodeWithText("提交").assertDoesNotExist()
        ui.onNodeWithText("示例游记 · 首楼", substring = true).assertIsDisplayed()
        assertEquals(1, forum.readRequests.size, "opening the sheet should reuse the visible price")
        assertEquals(0, forum.purchases.get())
        timedGesture("buy", ui.onNodeWithText("正在付款…"), ui.onNodeWithText("日落观景路线", substring = true)) {
            ui.onNodeWithText("支付 10 KFB").assertIsEnabled().performClick()
        }
        ui.waitUntil(20_000) { reader.composer.state.value == null && reader.reading.state.value.value?.posts?.singleOrNull()?.controls?.price == null }
        ui.onNodeWithText("日落观景路线", substring = true).assertIsDisplayed()
        ui.onNodeWithText("购买后可见本内容").assertDoesNotExist()
        assertSame(session, reader.journey.session)
        assertEquals(1, forum.purchases.get())
        assertEquals(3, forum.readRequests.size, "open, revalidate and verify once")
        assertTrue(reader.library.data.value.drafts.isEmpty())
    }

    @Test fun sendingOneQuickReplyLocatesTheNewFloorAfterAnAmbiguousReceipt() {
        val start = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>山路上的风景</div></div>"""
        val response = """<div class=k_flr id=pid42><div class=k_flr_no data-no=1></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a><div class=k_flr_body>晚风和<b>星星</b></div></div>"""
        forum.customPage = { _, _ -> if (forum.submissions.get() == 0) start else start + response }
        val reader = open()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput("晚风和[b]星星[/b]")
        timedGesture("reply", ui.onNodeWithText("正在发送…"), ui.onNodeWithText("晚风和星星")) {
            ui.onNodeWithText("发送").performClick()
        }
        ui.waitUntil(20_000) { reader.journey.session?.destination?.position?.post == PostId.Reply(42) && !reader.reading.state.value.busy }
        ui.onNodeWithText("晚风和星星").assertIsDisplayed()
        assertEquals(3, forum.readRequests.size)
        assertEquals(1, forum.submissions.get())
        assertNull(reader.composer.state.value)
        assertTrue(reader.library.data.value.drafts.isEmpty())
    }

    @Test fun pastedTopicOpensOnlyTheSpecifiedThreadWithoutPostingASearch() {
        forum.customPage = { tid, _ ->
            app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
                <div class=k_head_acts><a href='post.php?action=reply&tid=$tid&fid=1'>回复</a></div>
                <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>指定主题 $tid</div></div>"""
        }
        val reader = open()
        ui.onNodeWithContentDescription("搜索").performClick()
        val input = ui.onAllNodes(hasSetTextAction())[0]
        val url = "https://bbs.99gal.com/read.php?tid=73&sf=aBc"
        input.performTextInput(url + "&tid=42")
        input.performImeAction()
        ui.onNodeWithText("打开主题").assertIsNotEnabled()
        input.performTextReplacement(url)
        ui.onNodeWithText("主题 73").assertExists()
        assertTrue(forum.readRequests.isEmpty())
        assertEquals(0, forum.submissions.get())
        ui.onNodeWithText("打开主题").performClick()
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithText("指定主题 73").assertIsDisplayed()
        ui.onNodeWithContentDescription("快捷回复").assertExists()
        assertEquals(TopicRef(73, "aBc"), reader.navigation.value.topic?.ref)
        ui.waitUntil(5_000) { reader.library.data.value.history.isNotEmpty() }
        assertEquals("示例主题", reader.library.data.value.history.first().topic.title)
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("主题 73").assertExists()
        assertEquals(listOf(1), forum.readRequests.toList())
        assertEquals(0, forum.submissions.get())
        assertTrue(reader.library.data.value.searches.isEmpty())
    }

    @Test fun keyboardSearchAndPagingHaveNoDialogOrDraftAndReturnWithoutReplaying() {
        val reader = open()
        ui.onNodeWithContentDescription("搜索").performClick()
        ui.onNodeWithText("论坛").assertIsSelected()
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("星")
        assertEquals(0, forum.submissions.get())
        timedGesture("search", ui.onNodeWithText("取消"), ui.onNodeWithText("用旧相机记录冬季星空")) {
            ui.onAllNodes(hasSetTextAction())[0].performImeAction()
        }
        panel(reader, Section.Results)
        ui.onNode(isDialog()).assertDoesNotExist()
        assertEquals(1, forum.homeRequests.get(), "use the search form from the authenticated homepage")
        assertEquals(1, forum.submissions.get())
        assertEquals(0, forum.resultPages.get())
        ui.onNodeWithText("加载第 2 页").performClick()
        ui.waitUntil(12_000) { reader.navigation.value.panel?.state?.value?.page?.rows?.size == 4 }
        ui.onAllNodesWithText("用旧相机记录冬季星空").assertCountEquals(1)
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("上次论坛结果").performClick()
        ui.onNodeWithText("海边观星的防潮经验").assertExists()
        assertEquals(1, forum.submissions.get())
        assertEquals(1, forum.resultPages.get())
        assertTrue(reader.library.data.value.drafts.isEmpty())
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("清除历史").performClick()
        ui.onNodeWithText("上次论坛结果").assertDoesNotExist()
        ui.waitUntil(5_000) { reader.library.data.value.searches.isEmpty() }
        assertEquals(1, forum.submissions.get())
    }

    @Test fun unopenedPrivateMessageOpensOnceAndRefreshesTheSameMailboxOnReturn() {
        val reader = open()
        ui.onNodeWithText("消息").performClick(); panel(reader, Section.Inbox)
        ui.onNodeWithText("收件箱").assertIsSelected()
        val inbox = reader.navigation.value.panel
        ui.onNodeWithText("发件箱").performClick(); panel(reader, Section.Outbox)
        ui.onNodeWithText("发件箱里还没有副本").assertIsDisplayed()
        ui.onNodeWithText("我的").performClick()
        ui.onNodeWithText("消息").performClick(); panel(reader, Section.Outbox)
        ui.onNodeWithText("收件箱").performClick(); panel(reader, Section.Inbox)
        assertSame(inbox, reader.navigation.value.panel)
        assertEquals(0, forum.detailReads.get())
        ui.onNodeWithText("周六观星的集合时间").performClick()
        panel(reader, Section.Message)
        ui.onNodeWithText("记得带三脚架", substring = true).assertIsDisplayed()
        assertEquals(1, forum.detailReads.get())
        ui.onNodeWithContentDescription("返回").performClick()
        assertSame(inbox, reader.navigation.value.panel)
        assertEquals(0, forum.submissions.get())
    }

    private fun writeMessage(reader: Reader, copy: Boolean, result: String = "论坛已受理私信") {
        ui.onNodeWithContentDescription("写私信").performClick(); editor(reader)
        ui.onNodeWithText("收件人").performTextReplacement("小川")
        ui.onNodeWithText("标题").performTextInput("星空")
        ui.onNodeWithText("正文").performTextInput("周末一起出发")
        if (copy) ui.onNode(isToggleable()).performScrollTo().performClick()
        timedGesture(if (copy) "copy" else "mail", ui.onNodeWithText("正在发送…"), ui.onNodeWithText(result, substring = true)) {
            ui.onNodeWithText("发送").performClick()
        }
        ui.onNodeWithText("确认提交").assertDoesNotExist()
    }

    @Test fun defaultMailLeavesEditorOnScopedAcceptanceWithoutSavingOrOpeningMessages() {
        val actions = java.util.concurrent.CopyOnWriteArrayList<String>()
        forum.mailboxFixture = { action ->
            actions += action ?: "submit"
            when (action) {
                "write" -> app.kf.site.mailExample.replace("value=小川", "")
                null -> """<head><meta http-equiv=refresh content="1;url=message.php?action=receivebox"></head>
                    <body><center><div>提示信息<br><span>操作完成</span><br><a href="message.php?action=receivebox">如果您的浏览器没有自动跳转,请点击这里</a></div></center></body>"""
                else -> null
            }
        }
        val reader = open()
        ui.onNodeWithText("消息").performClick(); panel(reader, Section.Inbox)
        writeMessage(reader, copy = false)
        ui.waitUntil(12_000) { reader.composer.state.value?.sending != true }
        assertEquals(listOf(false), forum.copyChoices.toList())
        assertEquals(listOf("receivebox", "write", "scout", "submit"), actions.toList())
        assertEquals(0, forum.detailReads.get())
        assertEquals(ResultState.Accepted, reader.library.data.value.historyOfActions.single().state)
        assertFalse(reader.composer.state.value?.draft?.pending == true, "default mail remained pending after one accepted POST")
        assertNull(reader.composer.state.value)
        ui.onNodeWithText("周六观星的集合时间").assertIsDisplayed()
        assertTrue(reader.library.data.value.drafts.isEmpty())
    }

    @Test fun accountShortcutVerifiesANewTrackingRowWithoutReadingAnyMessageOrSavingACopy() = checkTracking(false)

    @Test fun pagedTrackingCanReturnToAccountWithoutReadingOtherPages() = checkTracking(true)

    private fun checkTracking(paged: Boolean) {
        fun tracking(): String {
            val sent = forum.submissions.get() != 0
            if (!paged) return if (sent) app.kf.site.trackingRow else app.kf.site.emptyTracking
            val template = app.kf.site.trackingRow
            val row = template.substringAfter("<table class=k_msg_tbl>").substringBefore("</table>")
            val rows = (if (sent) listOf(19, 14, 12) else listOf(14, 12, 10)).joinToString("") { row.replace("14", it.toString()) }
            return template.replace(row, rows) + "<div class=k_msg_pages><a href='message.php?action=scout&amp;page=2'>下页</a></div>"
        }
        val actions = java.util.concurrent.CopyOnWriteArrayList<String>()
        forum.mailboxFixture = { action ->
            actions += action ?: "submit"
            when (action) {
                "write" -> app.kf.site.mailExample.replace("value=小川", "")
                "scout" -> tracking()
                null -> "处理结束"
                else -> error("Unexpected mailbox request")
            }
        }
        val reader = open()
        ui.onNodeWithText("我的").performClick()
        writeMessage(reader, copy = false, result = "已找到新增的发送记录")
        ui.waitUntil(12_000) { reader.composer.state.value == null }
        ui.onNodeWithText("我的社区").assertIsDisplayed()
        assertEquals(listOf("write", "scout", "submit", "scout"), actions.toList())
        assertTrue(reader.library.data.value.attempts.isEmpty())
        assertTrue(reader.library.data.value.drafts.isEmpty())
        assertEquals(listOf(false), forum.copyChoices.toList())
    }

    @Test fun imageReplyFindsNewPostAndDoesNotDownloadVerifiedBodyAgain() = photoReply(true)
    @Test fun roundFiveSiteReplyFollowsOneNewFloorWhenLocalImageHasNoNumber() = photoReply(false)
    @Test fun locateReplyBeyondTheViewportWithAnIdOnlyOnTheReceipt() = photoReply(false, received = true)
    @Test fun locateReplyThenEditTheSamePhotoPostWithTwoDelayedPages() = photoReply(false, editAfter = true)

    private fun photoReply(numbered: Boolean, received: Boolean = false, editAfter: Boolean = false) {
        val offscreen = received || editAfter
        val caption = if (editAfter) "山间的日落，远处的云层映出晚霞。".repeat(6).take(88) else "山间的日落"
        val first = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>山路上的风景</div></div>""" +
            if (offscreen) (1..10).joinToString("") { n ->
                "<div class=k_flr id=pid${n+30}><div class=k_flr_no data-no=$n></div><div class=k_flr_body>此前的回复 $n</div></div>"
            } else ""
        val menu = if (editAfter) "<div class=k_floormenu><a href='post.php?action=modify&fid=1&tid=2&pid=43&article=11'>修改</a></div>" else ""
        val reply = """<div class=k_flr id=pid43><div class=k_flr_no data-no=${if (offscreen) 11 else 1}></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
            $menu<div class=k_flr_body>$caption<img src='attachment/2026/43.png' data-aid='73'></div></div>"""
        forum.customPage = { _, _ -> when {
            forum.submissions.get() == 0 -> first
            numbered -> first + reply
            forum.readRequests.size < 4 -> first
            else -> first + reply.replace(" data-aid='73'", "")
        } }
        forum.loseReply = !numbered && !received
        if (received) forum.postReceipt = app.kf.site.viewerMenu +
            "<div class=k_msgbox><div class=k_msgbox_txt>回复成功</div><i data-aid=73></i></div>" +
            "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#a'>"
        val reader = open { _, receive -> receive(Upload("png", fixturePng(if (forum.submissions.get() == 0) "/dusk.png" else "/night.png"))) }
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput(caption)
        ui.onNodeWithContentDescription("完整编辑").performClick()
        ui.onNodeWithText("添加附件").performScrollTo().performClick()
        ui.onNodeWithContentDescription("附件 1 预览").performScrollTo().assertIsDisplayed()
        if (numbered) timedGesture("image", ui.onNodeWithText("正在发送…"), ui.onNodeWithText("1 楼")) {
            ui.onNodeWithText("发送").performClick()
        } else {
            ui.onNodeWithText("发送").performClick()
            ui.waitUntil(12_000) { reader.composer.state.value == null }
            ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
            ui.waitUntil(30_000) { ui.onAllNodesWithText(caption).fetchSemanticsNodes().isNotEmpty() }
            val row = reader.library.data.value.operations.single()
            assertEquals(ResultState.Partial, row.state)
            assertEquals("2/43", row.evidenceId)
            assertEquals(1, row.checks)
            if (received) assertEquals(listOf(73L), row.replyCheck?.issued)
            if (offscreen) ui.onNodeWithText("11 楼").assertIsDisplayed()
        }
        ui.waitUntil(20_000) { reader.composer.state.value?.sending != true && !reader.reading.state.value.busy }
        assertEquals(1, forum.submissions.get())
        assertEquals(PostId.Reply(43), reader.journey.session?.destination?.position?.post)
        ui.onNodeWithText(caption).assertIsDisplayed()
        assertEquals(if (numbered) 3 else 4, forum.readRequests.size)
        assertNull(reader.composer.state.value)
        assertTrue(reader.library.data.value.drafts.isEmpty())
        if (editAfter) editLocatedPhoto(reader, caption, first + reply.replace(" data-aid='73'", ""))
    }

    private fun editLocatedPhoto(reader: Reader, caption: String, page: String) {
        val revised = caption + "入夜以后又拍下了同一座山和山脚下渐渐亮起来的灯火，风也停了。".take(29)
        assertEquals(117, revised.length)
        val session = reader.journey.session
        forum.editForm = app.kf.site.imageEditExample.replace("山顶原来的文字", caption)
            .replace("name=pid value=33", "name=pid value=43").replace("name=article value=2", "name=article value=11")
            .replace("<input name=atc_title>", "<input name=atc_title value=' '>")
        forum.loseReply = false
        forum.postReceipt = "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#a'>"
        val later = "<div class=k_flr id=pid44><div class=k_flr_no data-no=12></div><div class=k_flr_body>山脚下的灯光</div></div>"
        val addition = "<img src='attachment/2026/44.png'><div id=edit43 style='color:gray'>[ 此帖被示例在2026-03-08 17:32重新编辑 ]</div>"
        forum.customPage = { _, _ -> page.replace(caption, revised).replace("43.png'>", "43.png'>$addition") + later }
        ui.onAllNodesWithContentDescription("楼层操作").onLast().performClick()
        ui.onNodeWithText("编辑帖子").performScrollTo().performClick(); editor(reader)
        ui.onNode(hasSetTextAction() and hasText("$caption [attachment=6]")).performScrollTo().performTextReplacement("$revised [attachment=6]")
        ui.onNodeWithText("添加附件").performScrollTo().performClick()
        ui.onNodeWithText("提交").assertIsEnabled().performClick()
        ui.waitUntil(12_000) { reader.composer.state.value == null }
        ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
        ui.onNodeWithText(caption).assertIsDisplayed()
        ui.waitUntil(30_000) { ui.onAllNodesWithText(revised).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(revised).assertIsDisplayed()
        ui.onNodeWithText("11 楼").assertIsDisplayed()
        assertSame(session, reader.journey.session)
        val records = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }.operations
        assertEquals(2, records.size)
        assertTrue(records.all { it.state == ResultState.Partial && it.checks == 1 })
        assertEquals("2/43", records.single { it.target.operation == Operation.Reply }.evidenceId)
        val edit = records.single { it.target.operation == Operation.Edit }
        assertNull(edit.evidenceId)
        assertEquals(PostId.Reply(43), edit.target.post)
        assertEquals("$revised [attachment=6]", edit.creation?.body)
        assertEquals(2, forum.submissions.get())
        assertEquals(List(5) { 1 }, forum.readRequests.toList())
    }

    @Test fun delayedExternalImageReplyIsLocatedWithoutAnotherGestureOrResending() = delayedImageReply(false)

    @Test fun delayedReplyFromSearchAlsoFollowsTheSameReadingSession() = delayedImageReply(true)

    @Test fun sameWifiResetDuringRecoveryFindsTheFloorWithoutAnotherGesture() = delayedImageReply(false, reset = true)

    private fun delayedImageReply(fromSearch: Boolean, reset: Boolean = false) {
        val start = app.kf.site.viewerMenu + """<h1 class=k_head_title>示例主题</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>湖边</div></div>"""
        val image = "https://example.org/pictures/trees.png"
        val response = """<div class=k_flr id=pid44><div class=k_flr_no data-no=1></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>示例</a>
            <div class=k_flr_body>傍晚的树林。<br><img src='$image'></div></div>"""
        forum.customPage = { _, _ -> start }
        val reader = open()
        if (fromSearch) {
            ui.onNodeWithContentDescription("搜索").performClick()
            ui.onAllNodes(hasSetTextAction())[0].performTextInput("https://bbs.99gal.com/read.php?tid=2&sf=abc")
            ui.onNodeWithText("打开主题").performClick()
        } else ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput("傍晚的树林。\n[img]$image[/img]")
        ui.onNodeWithText("发送").performClick()
        ui.waitUntil(20_000) { reader.composer.state.value == null }
        ui.onNodeWithContentDescription("快捷回复").assertIsDisplayed()
        assertEquals(3, forum.readRequests.size)
        assertEquals(1, reader.library.data.value.attempts.size)
        assertTrue(reader.library.data.value.drafts.isEmpty())
        ui.onNodeWithText("发送").assertDoesNotExist()
        forum.customPage = { _, _ ->
            if (reset && forum.readRequests.size == 4) throw kotlinx.io.IOException("reset")
            start + response
        }
        ui.onNodeWithText("重新核对回复").assertDoesNotExist()
        ui.onNodeWithText("待核对", substring = true).assertDoesNotExist()
        ui.waitUntil(if (reset) 65_000 else 25_000) { reader.journey.session?.destination?.position?.post == PostId.Reply(44) }
        ui.onNodeWithText("傍晚的树林。").assertIsDisplayed()
        assertEquals(if (reset) 5 else 4, forum.readRequests.size)
        assertEquals(1, forum.submissions.get())
        assertNull(reader.composer.state.value)
        assertTrue(reader.library.data.value.attempts.isEmpty())
        assertEquals(if (reset) 2 else 1, reader.library.data.value.historyOfActions.single().checks)
    }

    @Test fun delayedUnlockNeedsNoFurtherGestureAndNeverRepeatsPayment() {
        val locked = app.kf.site.buyExample
        val unlocked = locked.substringBefore("<input type=button") + "</legend>山路已开放</fieldset></div></div>"
        forum.customPage = { _, _ -> locked }
        val reader = open()
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        val session = reader.journey.session
        ui.onNodeWithText("购买前核对 · 10 KFB").performClick(); editor(reader)
        ui.onNodeWithText("支付 10 KFB").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        assertEquals(ResultState.Checking, reader.library.data.value.attempts.single().state)
        assertEquals(3, forum.readRequests.size)
        ui.onNodeWithText("购买前核对 · 10 KFB").assertDoesNotExist()
        ui.onNodeWithText("支付 10 KFB").assertDoesNotExist()
        ui.onNodeWithText("请勿重复购买", substring = true).assertDoesNotExist()
        ui.onNodeWithText("重新加载本楼").assertDoesNotExist()
        forum.customPage = { _, _ -> unlocked }
        ui.waitUntil(25_000) { reader.composer.state.value == null && reader.reading.state.value.value?.posts?.singleOrNull()?.controls?.price == null }
        ui.onNodeWithText("山路已开放", substring = true).assertIsDisplayed()
        assertSame(session, reader.journey.session)
        assertEquals(ResultState.Satisfied, reader.library.data.value.operations.single().state)
        assertEquals(4, forum.readRequests.size)
        assertEquals(1, forum.purchases.get())
    }

    @Test fun confirmedMailUpdatesTrackingAndRefreshesTheSameOutboxOnlyWhenVisible() {
        val requests = java.util.concurrent.CopyOnWriteArrayList<String>()
        forum.mailboxFixture = { action ->
            requests += action ?: "submit"
            when (action) {
                "sendbox" -> if (forum.submissions.get() == 1) app.kf.site.sentBox else app.kf.site.emptySentBox
                "readsnd" -> app.kf.site.viewerMenu + """<div class=k_msg_read><div class=k_msg_read_tit>星空</div>
                    <div class=k_msg_read_body>周末一起出发</div></div>"""
                null -> app.kf.site.viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>短消息发送成功！</div></div>"
                else -> null
            }
        }
        val reader = open()
        ui.onNodeWithText("消息").performClick(); panel(reader, Section.Inbox)
        ui.onNodeWithText("发件箱").performClick(); panel(reader, Section.Outbox)
        val outbox = checkNotNull(reader.navigation.value.panel)
        ui.onNodeWithText("跟踪").performClick(); panel(reader, Section.Tracking)
        val tracking = checkNotNull(reader.navigation.value.panel)
        writeMessage(reader, copy = true, result = "副本已保存到发件箱")
        ui.waitUntil(12_000) { tracking.state.value.version == 2 }
        assertEquals(2, outbox.state.value.version)
        assertNull(reader.composer.state.value)
        assertEquals(listOf(true), forum.copyChoices.toList())
        ui.onNodeWithText("发件箱").performClick()
        ui.waitUntil(12_000) { outbox.state.value.version == 2 }
        assertSame(outbox, reader.navigation.value.panel)
        ui.onNodeWithText("星空").assertIsDisplayed()
        assertEquals(3, requests.count { it == "sendbox" }, "open, preflight and verification only")
        ui.runOnIdle { reader.composer.open(Target(Operation.DeleteMail, message = 14, box = Section.Outbox)) }
        editor(reader)
        ui.runOnIdle { reader.composer.send(accepted = true) }
        ui.waitUntil(12_000) { outbox.state.value.version == 3 }
        ui.runOnIdle { reader.composer.close() }
        ui.onNodeWithText("发件箱里还没有副本").assertIsDisplayed()
        assertEquals(2, forum.submissions.get())
        assertEquals(1, requests.count { it == "readsnd" })
        assertEquals(1, requests.count { it == "receivebox" })
        assertEquals(2, requests.count { it == "scout" })
        assertEquals(0, forum.detailReads.get())
    }

    @Test fun roundSixLocalReceiptSummaryDoesNotExposeInputOrStealFocus() {
        val marker = "SYNTHETIC_PRIVATE_47"
        val caption = "雨后的山路 $marker"
        val first = app.kf.site.viewerMenu + """<h1 class=k_head_title>山景$marker</h1>
            <div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pidtpc><div class=k_flr_no data-no=0></div><div class=k_flr_body>旧楼</div></div>"""
        val reply = """<div class=k_flr id=pid7821439><div class=k_flr_no data-no=1></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>甲$marker</a><div class=k_flr_body>$caption</div></div>"""
        forum.customPage = { _, _ -> first + if (forum.submissions.get() == 0) "" else reply }
        forum.postReceipt = app.kf.site.viewerMenu + """<div class=k_msgbox title='$marker'><div class=k_msgbox_txt>回复成功</div></div>
            <meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#pid7821439'>"""
        val reader = open()
        fun diagnostics() {
            ui.onNodeWithText("设置").performClick()
            ui.onNodeWithText("回执诊断").performScrollTo().performClick()
        }
        ui.onNodeWithText("我的").performClick()
        diagnostics()
        ui.onNodeWithText("开启诊断").assertIsDisplayed().performClick()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithContentDescription("返回").performClick()
        assertTrue(forum.readRequests.isEmpty())
        ui.runOnIdle { reader.open(forum.topic) }
        ui.waitUntil(12_000) { reader.reading.state.value.value != null }
        ui.onNodeWithContentDescription("快捷回复").performClick(); editor(reader)
        ui.onNodeWithText("正文").performTextInput(caption)
        ui.onNodeWithText("发送").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null && ui.onNodeWithText(caption).isDisplayed() }
        ui.onNodeWithText("1 楼").assertIsDisplayed()
        assertEquals(1, forum.submissions.get())
        assertEquals(listOf(1, 1, 1), forum.readRequests.toList())
        assertEquals("2/7821439", reader.library.data.value.historyOfActions.single().evidenceId)
        // The located post can have a return point in the same topic. Account for that
        // navigation separately, only after the text is actually visible.
        ui.runOnIdle {
            reader.back()
            if (reader.navigation.value.topic != null) reader.back()
        }
        ui.onNodeWithText("我的").assertIsSelected()
        val beforeInspection = forum.readRequests.toList()
        diagnostics()
        ui.onNodeWithText("新楼进入视口", substring = true).assertExists()
        for (secret in listOf(marker, "7821439", "read.php", "pid782", "k_msgbox", "profile.php", "雨后的山路")) {
            ui.onAllNodesWithText(secret, substring = true, useUnmergedTree = true).assertCountEquals(0)
        }
        ui.onNodeWithText("停止并清除").performClick()
        ui.onNodeWithText("开启诊断").assertExists()
        ui.onNodeWithText("新楼进入视口", substring = true).assertDoesNotExist()
        assertEquals(1, forum.submissions.get())
        assertEquals(beforeInspection, forum.readRequests.toList())
    }

    @Test fun shortcutsRetainTheReturnTabAndSelectTheRequestedLibrary() {
        val reader = open()
        ui.onNodeWithText("我的").performClick()
        for ((choice, tab) in listOf("收藏" to "我的收藏", "历史" to "阅读历史", "收藏" to "我的收藏")) {
            ui.onNodeWithText(choice).performClick()
            ui.onNodeWithText(tab).assertIsSelected()
            ui.onNodeWithContentDescription("返回").performClick()
            ui.onNodeWithText("我的").assertIsSelected()
        }
        ui.onNodeWithText("草稿箱").performClick()
        ui.onNodeWithText("还没有草稿").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("设置").performClick()
        ui.onNodeWithText("阅读预览").assertIsDisplayed()
        ui.onNodeWithContentDescription("返回").performClick()
        ui.onNodeWithText("我的").assertIsSelected()
        assertEquals(0, forum.detailReads.get())
        assertEquals(0, forum.submissions.get())
        assertEquals(Tab.Account, reader.navigation.value.tab)
    }

    @Test fun cancellingAnInFlightMessageOnlyRefreshesTheListAndNeverReplaysTheDetail() {
        forum.onMessage = { awaitCancellation() }
        val reader = open()
        ui.runOnIdle { reader.show(Section.Inbox) }; panel(reader, Section.Inbox)
        val inbox = checkNotNull(reader.navigation.value.panel)
        ui.onNodeWithText("周六观星的集合时间").performClick()
        ui.waitUntil(12_000) { forum.detailReads.get() == 1 }
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("已取消，点此重新加载").assertDoesNotExist()
        ui.onNodeWithText("已停止等待，返回消息列表").performClick()
        ui.waitUntil(12_000) { inbox.state.value.version == 2 }
        assertSame(inbox, reader.navigation.value.panel)
        assertEquals(1, forum.detailReads.get())
        assertEquals(0, forum.submissions.get())
    }

    @Test fun favoritesMergeByIdAndDoNotUploadLegacyEntriesWithoutAGesture() {
        val reader = open()
        val local = Topic(TopicRef(9, "abc"), "仅保留在本机")
        ui.runOnIdle {
            reader.library.importTopics(listOf(forum.topic, local))
            reader.openLibrary()
        }
        ui.waitUntil(8_000) { reader.favorites.value.size == 3 }
        ui.onNodeWithText("将旧版的 1 项收藏合并到论坛").assertIsDisplayed()
        ui.onNodeWithText("站内的新标题").assertExists()
        val stored = runBlocking { app.kf.data.AccountRecords(forum.files, forum.files.accountSlot(71)).read() }
        assertEquals(listOf(2L, 5L, 9L), stored.bookmarks.map { it.ref.id })
        assertEquals(setOf(2L, 5L), stored.confirmedBookmarks)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun profileChangesRequireCompletePasswordsAndSummarizeOnlyTheChangedFields() {
        val reader = open()
        ui.runOnIdle { reader.composer.open(Target(Operation.Profile)) }; editor(reader)
        ui.onNodeWithText("提交").assertIsNotEnabled()
        ui.onNodeWithText("二十条").performScrollTo().performClick()
        ui.onNodeWithText("原密码").performScrollTo().performTextInput("example")
        ui.waitUntil(8_000) { reader.composer.state.value?.extras?.oldPassword == "example" }
        ui.onNodeWithText("提交").assertIsNotEnabled()
        ui.onNodeWithText("新密码").performScrollTo().performTextInput("sample")
        ui.onNodeWithText("确认新密码").performScrollTo().performTextInput("sample")
        ui.waitUntil(8_000) { reader.composer.state.value?.extras?.confirmPassword == "sample" }
        ui.onNodeWithText("提交").assertIsEnabled().performClick()
        ui.onNodeWithText("每页主题 · 二十条").assertIsDisplayed()
        ui.onNodeWithText("将修改登录密码，请确认已记住新密码。").assertIsDisplayed()
        ui.onNodeWithText("新邮箱", substring = true).assertDoesNotExist()
        ui.onNodeWithText("取消").performClick()
        assertTrue(reader.library.data.value.drafts.isEmpty())
        assertEquals(0, forum.submissions.get())
    }

    @Test fun boardFilterNativeEditorPreviewAndLocalDraftRecovery() {
        val reader = open()
        ui.onNodeWithText("版块").performClick(); ui.onNodeWithText(forum.board.title).performClick()
        ui.waitUntil(12_000) { reader.listing.state.value.value != null }
        ui.onNodeWithText("摄影").performClick()
        ui.waitUntil(12_000) { reader.navigation.value.filter.category == 2L && reader.listing.state.value.value != null }
        ui.onNodeWithContentDescription("发表主题").performClick(); editor(reader)
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("观星手记")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("[b]山顶的星星[/b]非常亮。")
        ui.onNodeWithText("预览").performClick()
        ui.onNodeWithText("山顶的星星非常亮。").assertExists()
        ui.onNodeWithText("继续编辑").performClick()
        ui.runOnIdle { reader.composer.close() }
        ui.waitUntil(8_000) { reader.composer.state.value == null }
        val draft = reader.library.data.value.drafts.single()
        assertEquals("观星手记", draft.title)
        ui.onNodeWithContentDescription("发表主题").performClick(); editor(reader)
        assertEquals(draft, reader.composer.state.value?.draft)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun smileySelectionInsertsTheServerKeyAndNeverSendsTheDraft() {
        val reader = open()
        ui.runOnIdle { reader.composer.open(Target(Operation.New, board = 1)) }; editor(reader)
        ui.onNodeWithContentDescription("表情").performClick()
        ui.waitUntil(12_000) { ui.onAllNodesWithContentDescription("插入表情 10").fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithContentDescription("插入表情 10").performClick()
        ui.waitForIdle()
        assertEquals(" [s:10] ", reader.composer.state.value?.draft?.body)
        assertFalse(images.receivedCredentials)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun switchingReplyModesKeepsTheSelectionAndNeverSubmits() {
        val reader = open()
        ui.runOnIdle { reader.composer.open(Target(Operation.Reply, 1, TopicRef(4, "media"))) }; editor(reader)
        val body = ui.onNodeWithText("正文")
        body.performTextInput("晚风和星星")
        val range = androidx.compose.ui.text.TextRange(3, 5)
        fun checkSelection() = assertEquals(range, body.fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange])
        body.performTextInputSelection(range)
        checkSelection()
        ui.onNodeWithContentDescription("完整编辑").performClick()
        checkSelection()
        ui.onNodeWithText("预览").performClick()
        ui.onNodeWithText("继续编辑").performClick()
        checkSelection()
        ui.onNodeWithContentDescription("粗体").performClick()
        assertEquals("晚风和[b]星星[/b]", reader.composer.state.value?.draft?.body)
        ui.onNodeWithContentDescription("快捷回复模式").performClick()
        ui.onNodeWithText("晚风和[b]星星[/b]").assertExists()
        ui.onNodeWithText("发送").assertIsEnabled()
        assertEquals(0, forum.submissions.get())
        ui.runOnIdle { reader.composer.close() }
        ui.waitUntil(8_000) { reader.composer.state.value == null }
        assertEquals("晚风和[b]星星[/b]", reader.library.data.value.drafts.single().body)
    }

    @Test fun restoredKeywordsAreVisibleEvenAfterFoldingAndBeforeConsent() {
        val reader = open()
        val target = Target(Operation.New, board = 1)
        runBlocking { reader.library.saveDraft(Draft(target, "星空", "周末一起去拍流星雨", category = "2", keywords = "星空,远山")) }
        ui.runOnIdle { reader.composer.open(target) }; editor(reader)
        ui.onNodeWithText("星空,远山").performScrollTo().assertIsDisplayed()
        ui.onNodeWithContentDescription("收起高级选项").performScrollTo().performClick()
        ui.onNodeWithText("可能通知用户 · 星空,远山").performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("发表").performClick()
        ui.onNodeWithText("关键词可能通知用户 · 星空,远山").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, forum.submissions.get())
    }

    @Test fun addingAndRemovingAnImageUsesOnlyTheSelectedBytes() {
        val png = fixturePng("/dusk.png")
        val reader = open { avatar, receive ->
            assertFalse(avatar)
            receive(Upload("png", png))
        }
        ui.runOnIdle { reader.composer.open(Target(Operation.New, board = 1)) }; editor(reader)
        ui.onNodeWithText("添加附件").performScrollTo().performClick()
        ui.onNodeWithContentDescription("附件 1 预览").performScrollTo().assertIsDisplayed()
        assertSame(png, reader.composer.state.value!!.extras.uploads.single().bytes)
        assertEquals(1, reader.composer.state.value!!.draft.files)
        ui.onNodeWithContentDescription("移除附件 1").performClick()
        ui.onNodeWithContentDescription("附件 1 预览").assertDoesNotExist()
        assertEquals(0, reader.composer.state.value!!.draft.files)
        assertTrue(reader.composer.state.value!!.extras.uploads.isEmpty())
        assertTrue(images.paths.isEmpty())
        assertEquals(0, forum.submissions.get())
    }

    @Test fun restoringTwoAttachmentsRequiresBothSelectionsOrExplicitRemoval() {
        val reader = open { avatar, receive ->
            assertFalse(avatar)
            receive(Upload("png", byteArrayOf(1, 2, 3)))
        }
        val target = Target(Operation.New, board = 1)
        runBlocking { reader.library.saveDraft(Draft(target, "星空", "周末一起去拍流星雨", category = "2", files = 2)) }
        ui.runOnIdle { reader.composer.open(target) }; editor(reader)
        ui.onNodeWithText("发表").assertIsNotEnabled()
        ui.onNodeWithText("添加附件").performScrollTo().performClick()
        ui.onNodeWithText("发表").assertIsNotEnabled()
        assertEquals(2, reader.composer.state.value!!.draft.files)
        ui.onNodeWithText("移除附件记录（还差 1 个）").performScrollTo().performClick()
        ui.onNodeWithText("发表").assertIsEnabled()
        assertEquals(1, reader.composer.state.value!!.draft.files)
        assertEquals(0, forum.submissions.get())
    }

    @Test fun editingARestoredPostShowsBothVersionsBeforeEnablingSubmission() {
        val reader = open()
        val target = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val draft = Draft(target, body = "手机上改过的文字", category = "2")
        runBlocking { reader.library.saveDraft(draft) }
        ui.runOnIdle { reader.composer.open(target) }; editor(reader)
        ui.onNodeWithText("提交").assertIsNotEnabled()
        ui.onNodeWithText("山顶原来的文字", substring = true).assertIsDisplayed()
        ui.onNodeWithText("已对照，继续编辑").performScrollTo().performClick()
        ui.onNodeWithText(draft.body).performScrollTo().assertIsDisplayed()
        ui.onNodeWithText("提交").assertIsEnabled()
        assertEquals(0, forum.submissions.get())
    }

    @Test fun inventoryShowsOneBoxAndRequiresConsentEvenForASingleAction() {
        val reader = open()
        ui.runOnIdle { reader.show(Section.Game) }; panel(reader, Section.Game)
        ui.onNodeWithText("我的物品").performClick(); panel(reader, Section.Inventory)
        ui.onAllNodesWithText("普通 盒子", substring = true).assertCountEquals(1)
        ui.onNodeWithText("打开盒子").performClick(); editor(reader)
        ui.onNodeWithText("提交").performClick()
        ui.onNode(isToggleable() and hasAnyAncestor(isDialog())).assertDoesNotExist()
        ui.onNodeWithText("物品会被消耗，操作可能无法撤销。请核对以下物品。").assertIsDisplayed()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, forum.submissions.get())
    }

    @Test fun transferShowsFeeConsentBeforeSendingAndUnknownDoesNotReplay() {
        val reader = open()
        ui.onNodeWithText("我的").performClick()
        ui.onNode(hasScrollToIndexAction()).performScrollToNode(hasText("KFB 银行"))
        ui.onNodeWithText("KFB 银行").performClick(); panel(reader, Section.Bank)
        ui.onNodeWithText("贡献转账").performClick(); editor(reader)
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("小川")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("1.5")
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("转出 1.5 贡献").assertIsEnabled()
        ui.onNodeWithText("取消").performClick()
        assertEquals(0, forum.submissions.get())
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("转出 1.5 贡献").performClick()
        ui.waitUntil(15_000) { reader.composer.state.value == null }
        ui.onNodeWithText("贡献转账结果未核实，已保留记录").assertIsDisplayed()
        ui.runOnIdle { forum.model.onConnected() }
        ui.onNodeWithText("贡献转账").performClick()
        editor(reader)
        ui.onAllNodes(hasSetTextAction())[0].performTextInput("小川")
        ui.onAllNodes(hasSetTextAction())[1].performTextInput("1.50")
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("另行转出 1.50 贡献").assertExists()
        ui.onNodeWithText("取消").performClick()
        ui.onAllNodes(hasSetTextAction())[0].performTextReplacement("小林")
        ui.onNodeWithText("提交").performClick()
        ui.onNodeWithText("转出 1.50 贡献").assertIsEnabled()
        ui.onNodeWithText("取消").performClick()
        ui.onNodeWithText("结束检查").assertDoesNotExist()
        assertTrue(reader.library.data.value.drafts.isEmpty())
        assertEquals(1, reader.library.data.value.attempts.size)
        assertEquals(1, forum.submissions.get())
    }

    @Test fun diskFailureRestartAndSwitchingAccountsProtectPrivateDrafts() = runBlocking {
        withTimeout(35_000) {
            suspend fun logout() {
                withContext(Dispatchers.Main) { forum.model.logout() }
                forum.model.state.first { it is AppState.SignIn }
            }
            val reader = forum.signIn()
            val target = Target(Operation.Mail)
            withContext(Dispatchers.Main) { reader.composer.open(target) }
            val note = reader.composer.state.first { it?.defaults != null }!!.draft.copy(title = "私信草稿", body = "下周末去看星星")
            forum.files.failAt = TestFiles.Failure.DiskFull
            withContext(Dispatchers.Main) { reader.composer.edit(note); reader.composer.send() }
            reader.composer.state.first { it?.issue == Problem.Storage }
            assertEquals(0, forum.submissions.get())
            forum.files.failAt = null
            logout()
            forum.uid = 82
            val other = forum.signIn("另一个示例")
            other.library.awaitWrites(); assertTrue(other.library.data.value.drafts.isEmpty())
            logout(); forum.uid = 71
            val resumed = forum.signIn()
            resumed.library.awaitWrites(); assertEquals(note, resumed.library.data.value.drafts.single())
            withContext(Dispatchers.Main) { resumed.composer.open(target) }
            resumed.composer.state.first { it?.defaults != null }
            withContext(Dispatchers.Main) { resumed.composer.send() }
            resumed.composer.state.first { it == null }
            val restarted = assertIs<AppState.Active>(forum.recreate()).reader
            withContext(Dispatchers.Main) { restarted.composer.open(target) }
            val restored = restarted.composer.state.first { it?.defaults != null }!!
            assertFalse(restored.draft.pending)
            assertTrue(restored.draft.body.isEmpty())
            withContext(Dispatchers.Main) { restarted.composer.edit(note) }
            assertTrue(restarted.library.data.value.attempts.single().blocks(note))
            withContext(Dispatchers.Main) { restarted.composer.send(); forum.model.onConnected() }
            restarted.library.awaitWrites()
            assertTrue(restarted.library.data.value.attempts.single().blocks(note))
            assertEquals(1, forum.submissions.get())
        }
    }

    @Test fun historyAndBulkArchiveKeepThePaidGuardWithoutOpeningAnyAction() {
        val seed = """{"version":1,"attempts":[{"id":"reward","target":{"operation":"Claim"}},
            {"id":"sent","target":{"operation":"Mail"}},
            {"id":"paid","target":{"operation":"Buy"},"paid":true}]}"""
        forum.files.writeRecords(forum.files.accountSlot(71), seed.encodeToByteArray())
        val reader = open()
        ui.onNodeWithText("我的").performClick()
        ui.onNodeWithText("最近未完成的操作").assertDoesNotExist()
        ui.onNodeWithText("待核对", substring = true).assertDoesNotExist()
        ui.onNodeWithText("需要决定", substring = true).assertDoesNotExist()
        ui.onNodeWithText("操作记录").performClick()
        ui.onNodeWithText("操作记录 · 3").assertIsDisplayed()
        ui.onNodeWithText("领取神秘奖励 · 历史结果无法核实").performClick()
        ui.onNodeWithText("缺少当时的领取周期", substring = true).assertExists()
        ui.onNodeWithText("关闭").performClick()
        ui.onNodeWithText("全部归档").performClick()
        ui.waitUntil(8_000) { reader.library.data.value.operations.all { it.archived } }
        assertEquals(ResultState.Refresh, reader.library.data.value.historyOfActions.single().state)
        assertEquals(0, forum.purchases.get())
        assertEquals(0, forum.submissions.get())
    }
}
