package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlin.test.*

internal const val settingsExample = viewerMenu + """<form name=creator method=post action='profile.php?action=modify' enctype='multipart/form-data'>
    <input type=hidden name=step value=2><input type=hidden name=timedf value=8>
    <input name=proemail value='demo@example.org'><input name=prohonor value='原签名'>
    <input name='uploadurl[1]' value=80><input name='uploadurl[2]' value=90>
    <input type=password name=oldpwd><input type=password name=propwd><input type=password name=check_pwd>
    <select name=t_num><option value=10>十条</option><option value=20>二十条</option></select>
    <select name=p_num><option selected value=20>二十楼</option></select></form>"""
private const val blockedExample = viewerMenu + """<form action='message.php' method=post><input type=hidden name=step value=2>
    <input type=hidden name=action value=banned><textarea name=banidinfo>远山</textarea></form>"""

class AccountPagesTest {
    @Test fun profileAndBlockListNeedMatchingIndependentReadbackAndNeverInferPasswordChanges() = runTest {
        for (mode in listOf("profile", "password", "unchanged", "blocked")) {
            val block = mode == "blocked"
            val target = Target(if (block) Operation.Block else Operation.Profile)
            val before = if (block) blockedExample else settingsExample
            var sent = false
            val engine = MockEngine { request ->
                if (request.method == HttpMethod.Post) {
                    assertFalse(sent); sent = true
                    if (!block) {
                        val parts = request.body.toByteArray().decodeToString()
                        assertTrue("timedf" in parts && "新签名" in parts)
                    }
                    respond("更新成功")
                } else respond(if (!sent || mode == "unchanged") before else before.replace("原签名", "新签名").replace("远山", "小川"))
            }
            ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).use { api ->
                api.bindOwner(71)
                val form = api.prepare(target)
                val input = form.defaults.draft.copy(body = if (block) "小川" else "新签名")
                val extra = form.defaults.extras.let { if (mode == "password") it.copy(oldPassword = "before", newPassword = "after", confirmPassword = "after") else it }
                assertEquals(if (mode in setOf("profile", "blocked")) Receipt.Confirmed else Receipt.Unknown, api.submit(form, input, extra))
                assertTrue(sent)
                assertEquals(if (mode == "password") 3 else 4, engine.requestHistory.size)
            }
        }
    }

    @Test fun preferencesFailClosedForInvalidDimensionsPasswordsAndUnexpectedHiddenFields() {
        val target = Target(Operation.Profile)
        val defaults = WriteForms.prepare(target, settingsExample, 71).defaults
        val base = defaults.extras
        for (extra in listOf(base.copy(width = "141"), base.copy(height = "201"), base.copy(topics = "100"),
            base.copy(email = ""), base.copy(newPassword = "other"), base.copy(newPassword = "other", confirmPassword = "other"),
            base.copy(oldPassword = "old"), base.copy(oldPassword = "old", newPassword = " ", confirmPassword = " "),
            base.copy(oldPassword = "old", newPassword = "长".repeat(6), confirmPassword = "长".repeat(6)))) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(target, settingsExample, 71).consume(defaults.draft, extra) }
        }
        assertFailsWith<ForumFailure> { WriteForms.prepare(target, settingsExample.replace("timedf", "unknown"), 71) }
        assertEquals("远山", CommunityPages.parse(CommunityRoute(Section.Banned), blockedExample, 71).rows.single().title)
    }

    @Test fun accountSummaryProgressAndIncomingLedgerDoNotExposeUnrelatedFieldsOrCrossFolders() {
        val account = viewerMenu + """<div class=ind_smcard><div class=ind_sm_top><div class=ind_sm_cell><small>贡献</small><span>2.5</span></div>
            <div class=ind_sm_cell><small>未知</small><span>忽略</span></div></div></div>"""
        assertEquals("2.5", CommunityPages.parse(CommunityRoute(Section.Account), account, 71).rows.single().subtitle)
        val progress = viewerMenu + """<div class=k_lv2_wrap><div class=k_lv2_score>进度 10</div>
            <div class=k_lv2_rec><a href='read.php?tid=2&sf=abc'>星空</a></div></div>"""
        assertEquals(2L, CommunityPages.parse(CommunityRoute(Section.Progress), progress, 71).rows.single().topic?.ref?.id)
        val ledger = viewerMenu + """<div class=k_bank><table class=k_bank_table><thead><tr>
            <th>ID</th><th>类型</th><th>描述</th><th>操作日期</th><th>IP</th></tr></thead><tbody>
            <tr><td>42</td><td>转入</td><td>测试</td><td>周一</td><td>192.0.2.1</td></tr></tbody></table>
            <div class=k_bank_pager><a href='hack.php?H_name=bank&action=log&type=&to=1&page=2'>下页</a></div></div>"""
        val incoming = CommunityRoute(Section.Ledger, selector = "1")
        val page = CommunityPages.parse(incoming, ledger, 71)
        assertEquals("转入 · 周一", page.rows.single().title)
        assertEquals("测试", page.rows.single().subtitle)
        assertEquals(incoming.copy(page = 2), page.next)
        assertNull(CommunityPages.parse(CommunityRoute(Section.Ledger), ledger, 71).next)
    }

    @Test fun promoteAndRateUseOnlyTheirExactTopicControlsAndRequireConsent() {
        val html = viewerMenu + """<h1 class=k_head_title>星空</h1><div class=k_head_acts><button class=k_head_btn--tui onclick='read_tui()'>推帖</button></div>
            <input id=tui_tid value=2><input type=hidden id=safeid value=sample>
            <script>function read_tui(){ajax({url:"diy_read_tui.php",type:"POST",data:"tid="+$("#tui_tid").val()+"&safeid="+$("#safeid").val()})}</script>
            <div class='k_flr k_flr--op' id=pidtpc><div class=k_flr_main><fieldset class=k_selftip>
            <a href='kf_fw_1wkfb.php?ptid=2&do=1&safeid=sample'>给本帖评分</a></fieldset></div></div>"""
        for (op in listOf(Operation.Promote, Operation.Rate)) {
            val target = Target(op, topic = TopicRef(2, "abc"))
            assertFailsWith<ForumFailure> { WriteForms.prepare(target, html, 71).consume(Draft(target), Extras()) }
            assertFailsWith<ForumFailure> { WriteForms.prepare(target.copy(topic = TopicRef(3, "abc")), html, 71) }
            val send = WriteForms.prepare(target, html, 71).consume(Draft(target), Extras(accepted = true))
            assertEquals(op == Operation.Rate, send.body == null)
        }
    }
}
