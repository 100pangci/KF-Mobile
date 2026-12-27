package app.kf.site

import app.kf.data.AccountData
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.ui.previewText
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.client.request.forms.FormDataContent
import io.ktor.http.*
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlin.test.*

internal val mailExample = viewerMenu + """<form name=FORM action=message.php method=post>
    <input type=hidden name=action value=write><input type=hidden name=step value=2>
    <input name=pwuser value=小川><input name=msg_title><textarea name=atc_content></textarea>
    <input type=checkbox name=ifsave value=1><input type=submit name=Submit value=发送></form>"""

internal val bankExample = viewerMenu + """<div class=k_bank><div class=k_bank_tip>单次 0.1 ~ 10，目前免手续费，活期按日计息</div>
    <div class=k_bank_mine><b>2.5</b></div><div class=k_bank_note>定期需存满 3 个月</div><ul class=k_bank_stats>
    <li><span>当前所持</span><b>30 KFB</b></li><li><span>活期存款</span><b>5 KFB</b></li><li><span>定期存款</span><b>300 KFB</b></li></ul>
    <div class=k_bank_card><form action='hack.php?H_name=bank' name=form3 method=post><input type=hidden name=action value=virement>
    <label>转账数额（贡献，最小 0.1，最大 10）</label><input name=to_money><input name=pwuser><textarea name=memo></textarea>
    <input type=submit name=submit value=确认转账></form></div><div class=k_bank_card>
    <form action='hack.php?H_name=bank' name=form2 method=post><input type=hidden name=action value=draw>
    <input type=radio name=btype value=1><input type=radio name=btype value=2><input name=drawmoney>
    <input type=submit name=submit value=确认取款></form></div></div>"""

internal val newExample = viewerMenu + """<form action=post.php name=FORM method=post enctype='multipart/form-data'>
    <input type=hidden name=step value=2><input type=hidden name=action value=new>
    <input type=hidden name=verify value=ephemeral><input type=hidden name=fid value=1>
    <input type=hidden name=tid value=0><input type=hidden name=special value=0>
    <input name=atc_title><select name=p_type><option value=''>请选择</option><option value=2>摄影</option></select>
    <textarea name=atc_content></textarea><input name=diy_guanjianci><input type=checkbox name=packet_on value=1>
    <div class=katt_box></div></form><div class=katt_row><input name=attachment_ type=file></div>"""

internal val editExample = newExample.replace("value=new", "value=modify").replace("name=tid value=0", "name=tid value=2")
    .replace("</textarea>", "山顶原来的文字</textarea>").replace("value=2>摄影", "selected value=2>摄影")
    .replace("</form>", "<input type=hidden name=pid value=33><input type=hidden name=article value=2></form>")

internal val imageEditExample = editExample.replace("</textarea>", " [attachment=6]</textarea>")
    .replace("</form>", """<div class=katt_list><div class=katt_row>
        <input type=checkbox checked name='keep[]' value=6><input type=hidden name='downrvrc[6]' value=0>
        <input type=hidden name='attdesc[6]' value=''></div></div></form>""")

internal val buyExample = viewerMenu + """<h1 class=k_head_title>示例游记</h1><div class=k_flr id=pidtpc>
    <div class=k_flr_no data-no=0></div><div class=k_flr_body>可读段落<fieldset><legend>此帖售价 10 KFB
    <select><option>不显示购买名单</option></select><input type=button value='愿意购买,支付KFB'
    onclick='location.href="job.php?action=buytopic&amp;tid=2&amp;pid=tpc&amp;verify=once"'></legend>
    <b>购买后可见本内容</b>受限段落</fieldset></div></div>"""

class WritingTest {
    @Test fun roundFiveSitePhotoEditPreservesTheOriginalBlankTitleOnTheWire() = runTest {
        val edit = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        fun prepare(title: String) = WriteForms.prepare(edit,
            imageEditExample.replace("<input name=atc_title>", "<input name=atc_title value='$title'>"), 71)
        val extras = Extras(listOf(Upload("png", byteArrayOf(1))))
        for ((original, title) in listOf(" " to " ", "" to "", "原题" to "", " " to "新标题")) {
            val form = prepare(original)
            assertEquals(original, form.defaults.draft.title)
            val draft = form.defaults.draft.copy(title = title, body = "新文字和原图 [attachment=6]", files = 1)
            val sent = form.replaceWith(prepare(original)).consume(draft, extras).body!!.toByteArray().decodeToString()
            val field = sent.split("Content-Disposition:").single { "name=atc_title" in it || "name=\"atc_title\"" in it }
            assertEquals(title, field.substringAfter("\r\n\r\n").substringBefore("\r\n"))
            assertContains(sent, "新文字和原图 [attachment=6] [upload=1]")
        }
        assertFailsWith<ForumFailure> { prepare(" ").replaceWith(prepare("")) }
    }

    @Test fun roundFiveSiteEditPreservesOnlyTheMatchingFreeAttachmentFields() = runTest {
        val edit = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        fun prepare(html: String = imageEditExample) = WriteForms.prepare(edit, html, 71)
        val form = prepare()
        assertEquals(listOf(6L), form.defaults.draft.originals)
        assertEquals(setOf(6L), form.defaults.removable)
        val draft = form.defaults.draft.copy(body = "山路上的新照片 [attachment=6]", files = 1)
        val extras = Extras(listOf(Upload("png", byteArrayOf(1))))
        val sent = form.consume(draft, extras).body!!.toByteArray().decodeToString()
        for (item in listOf("keep[]", "downrvrc[6]", "attdesc[6]", "[attachment=6]", "[upload=1]", "attachment_1")) {
            assertEquals(2, sent.split(item).size, item)
        }
        val removed = prepare().consume(draft.copy(removed = setOf(6)), extras).body!!.toByteArray().decodeToString()
        for (item in listOf("keep[]", "downrvrc[6]", "attdesc[6]", "[attachment=6]")) assertFalse(item in removed)
        for (bad in listOf(imageEditExample.replace("downrvrc[6]", "downrvrc[9]"), imageEditExample.replace("attdesc[6]", "unexpected[6]"),
            imageEditExample.replace("downrvrc[6]' value=0", "downrvrc[6]' value=9"), imageEditExample.replace("checked", "disabled"),
            imageEditExample.replace("</form>", "<input type=hidden name='attdesc[6]' value=''></form>"))) {
            assertFailsWith<ForumFailure> { prepare(bad) }
        }
        assertFailsWith<ForumFailure> { prepare().consume(draft.copy(body = "山路上的新照片 [attachment=7]"), extras) }
    }

    private val topic = TopicRef(2, "abc")
    private val buy = Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0)
    private val create = Target(Operation.New, board = 1)
    private fun client(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).apply { bindOwner(71) }

    @Test fun quoteFromVisibleFloorIsSingleUseAndNeverAuthorizesAPriceChange() = runTest {
        var reads = 0
        val engine = MockEngine { request -> when (request.url.encodedPath) {
            "/read.php" -> respond(if (++reads == 1) buyExample else buyExample.replace("10 KFB", "11 KFB"))
            "/hack.php" -> respond(bankExample)
            else -> fail("A changed price must never be paid")
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.fetch(PageKey.Read(topic))
            val quote = api.prepare(buy)
            assertEquals(1, reads)
            assertEquals(10, quote.defaults.price)
            assertIs<Receipt.Rejected>(api.submit(quote, Draft(buy), Extras(accepted = true)))
            assertEquals(2, reads)
            assertEquals(11, api.prepare(buy).defaults.price)
            assertEquals(3, reads)
            api.fetch(PageKey.Read(topic))
            api.bindOwner(72)
            assertEquals(Problem.Expired, assertFailsWith<ForumFailure> { api.prepare(buy) }.problem)
            assertEquals(5, reads)
        }
    }

    @Test fun ordinaryAndStructuredPostFormsAreBoundToTheBoardAndNeverReuseAField() = runTest {
        for (input in listOf(newExample.replace("fid value=1", "fid value=9"), newExample.replace("post.php", "https://example.org/post.php"),
            newExample.replace("name=verify", "name=other"), newExample.replace("name=atc_title", "name=verify"), newExample + newExample)) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(create, input, 71) }
        }
        val form = WriteForms.prepare(create, newExample, 71)
        assertEquals(mapOf("2" to "摄影"), form.defaults.categories)
        val draft = Draft(create, title = "日落", body = "日落时分的海边。", category = "2", files = 1)
        val extra = Extras(uploads = listOf(Upload("png", byteArrayOf(1, 2, 3))))
        val multipart = form.consume(draft, extra).body!!.toByteArray().decodeToString()
        for (field in listOf("ephemeral", "attachment_1", "file1.png", "[upload=1]", "日落")) assertTrue(field in multipart)
        assertFalse("packet_on" in multipart)
        assertFailsWith<ForumFailure> { form.consume(draft, extra) }
        val structured = newExample.replace("<input name=atc_title>", """<input type=hidden name=atc_title><input name=diy_xinzuo value=1>
            <input id=diy_titlewplx><input id=diy_titlezytj><input id=diy_titleyxqx><input id=diy_titlezygs>
            <input id=diy_titlezigou><input id=diy_titlezpmc><script>function titleyl(){biaotlr="[05.30]" + diy_titlezpmc;}</script>""")
        val resource = WriteForms.prepare(create, structured, 71)
        val parts = ResourceTitle("云盘", "12M", "一周", "zip", purchased = true, recent = true)
        assertEquals("[05.30][自购][新作]日落[云盘一周][12M][zip]", parts.title(resource.defaults.resourceDate!!, draft.title, true))
        val bytes = resource.consume(draft.copy(resource = parts), extra).body!!.toByteArray().decodeToString()
        assertTrue("[05.30][自购]日落[云盘一周][12M][zip]" in bytes && "diy_xinzuo" in bytes && "[新作]" !in bytes)
    }

    @Test fun invalidLengthsAttachmentAndFinancialChoicesFailBeforeSubmission() {
        val draft = Draft(create, "照片", "夜空的第一个月亮", category = "2")
        fun attempt(d: Draft = draft, extra: Extras = Extras()) = WriteForms.prepare(create, newExample, 71).consume(d, extra)
        for (d in listOf(draft.copy(category = ""), draft.copy(body = "短"), draft.copy(title = "海".repeat(34)),
            draft.copy(body = "a".repeat(50001)), draft.copy(files = 1), draft.copy(keywords = "a,b,c,d,e,f"))) {
            assertFailsWith<ForumFailure> { attempt(d) }
        }
        assertFailsWith<ForumFailure> { attempt(extra = Extras(packet = "1", count = "2")) }
        assertFailsWith<ForumFailure> { attempt(extra = Extras(packet = "1", count = "501", accepted = true)) }
        assertFailsWith<ForumFailure> { attempt(draft.copy(files = 1), Extras(uploads = listOf(Upload("jpg", ByteArray(1048577))))) }
        assertNotNull(attempt(extra = Extras(packet = "1", count = "2", random = true, accepted = true)).body)
        assertEquals("阴天也很美", previewText("[b]阴天[/b][strike]也[/strike]很美").text)
        assertEquals("【售价 5 KFB】测试", previewText("[sell=5]测试[/sell]").text)
        assertTrue("ephemeral" !in Json.encodeToString(AccountData(1, drafts = listOf(draft))))
        assertFalse(Extras(newPassword = "example").toString().contains("example"))
    }

    @Test fun replyQuoteAndEditRequireExactTargetIncludingFloorAndOwner() {
        val reply = Target(Operation.Reply, 1, topic)
        val response = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        assertEquals(reply, WriteForms.prepare(reply, response, 71).defaults.draft.target)
        val quote = reply.copy(operation = Operation.Quote, post = PostId.Reply(33), floor = 2)
        val quoted = response.replace("value=reply", "value=quote").replace("</textarea>", "[quote]原文[/quote]</textarea>")
            .replace("</form>", "<input type=hidden name=pid value=33><input type=hidden name=article value=2></form>")
        assertEquals("[quote]原文[/quote]", WriteForms.prepare(quote, quoted, 71).defaults.draft.body)
        assertFailsWith<ForumFailure> { WriteForms.prepare(quote.copy(floor = 3), quoted, 71) }
        val edit = quote.copy(operation = Operation.Edit, member = MemberRef(71))
        val html = quoted.replace("value=quote", "value=modify")
        assertEquals(edit, WriteForms.prepare(edit, html, 71).defaults.draft.target)
        assertEquals(Problem.Denied, assertFailsWith<ForumFailure> { WriteForms.prepare(edit.copy(member = MemberRef(81)), html, 71) }.problem)
    }

    @Test fun bankRequiresCurrentTermsAndBalancesAndNeverSubmitsBothForms() {
        for (op in listOf(Operation.Transfer, Operation.Withdraw)) {
            val target = Target(op)
            val draft = Draft(target, recipient = "星光", body = "礼物")
            fun send(amount: String, consent: Boolean = true, type: String = "1") = WriteForms.prepare(target, bankExample, 71)
                .consume(draft, Extras(amount = amount, accountType = type, accepted = consent))
            for (bad in listOf("0", "-1", "0.1e1", "NaN", "11", "6")) assertFailsWith<ForumFailure> { send(bad) }
            assertFailsWith<ForumFailure> { send("1", false) }
            val args = parseQueryString((send("1").body as FormDataContent).bytes().decodeToString())
            if (op == Operation.Transfer) {
                assertEquals("1", args["to_money"]); assertNull(args["drawmoney"])
                assertFailsWith<ForumFailure> { send("2.51") }
                assertFailsWith<ForumFailure> { WriteForms.prepare(target, bankExample.replace("目前免手续费", "收手续费"), 71) }
            } else {
                assertEquals("1", args["drawmoney"]); assertNull(args["to_money"])
                assertFailsWith<ForumFailure> { send("2", type = "3") }
                assertNotNull(send("60", type = "2").body)
            }
        }
    }

    @Test fun withdrawalsAndPacketsNeverRoundAwayADifferenceInTheLastDigit() = runTest {
        assertTrue(amountAtMost("00010.0100", "10.01"))
        assertTrue(amountAtMost("9.999999", "10.0"))
        assertFalse(amountAtMost("2.50000000000000001", "2.5"))
        assertFalse(amountAtMost("0.10001", "0.10"))
        assertFalse(amountAtMost("1e2", "300"))
        val target = Target(Operation.Withdraw)
        val html = bankExample.replace("300 KFB", "999,999,999,999.100000 KFB")
        val form = WriteForms.prepare(target, html, 71)
        val options = Extras(accountType = "2", amount = "999999999999.100001", accepted = true)
        assertEquals("可用余额不足", form.defaults.moneyError(Draft(target), options))
        assertFailsWith<ForumFailure> { form.consume(Draft(target), options) }
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            respond(if (request.url.encodedPath == "/hack.php") bankExample else newExample)
        }
        client(engine).use { api ->
            val gift = Extras(packetEnabled = true, packet = "2.50000000000000001", count = "2", accepted = true)
            val draft = Draft(create, "照片", "夜空的第一个月亮", category = "2")
            val rejected = assertIs<Receipt.Rejected>(api.submit(api.prepare(create), draft, gift))
            assertEquals(Problem.Denied, rejected.problem)
            assertEquals(2, engine.requestHistory.size)
        }
    }

    @Test fun noProtectedTextOrActionTicketInSnapshotsAndNoScriptExecution() {
        val result = ForumParser.parse(PageKey.Read(topic), buyExample) as ForumPage.Reading
        assertEquals(10, result.posts.single().controls.price)
        val page = Json.encodeToString(result)
        for (private in listOf("受限段落", "verify", "job.php", "once")) assertFalse(private in page)
        for (hidden in listOf("hidden", "aria-hidden=true", "style='display:none'")) {
            val html = buyExample.replace("<legend>", "<legend $hidden>")
            val reading = ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading
            assertFalse("受限段落" in Json.encodeToString(reading))
            assertNull(reading.posts.single().controls.price)
            assertFailsWith<ForumFailure> { WriteForms.prepare(buy, html, 71) }
        }
        for (bogus in listOf(buyExample.replace("tid=2", "tid=3"), buyExample.replace("job.php", "https://example.org/job.php"),
            buyExample.replace("location.href", "execute();location.href"), buyExample.replace("10 KFB", "-1 KFB"),
            buyExample.replace("pid=tpc", "pid=4"), buyExample.replace("amp;verify", "amp;x=1&amp;verify"))) {
            assertFailsWith<ForumFailure> { WriteForms.prepare(buy, bogus, 71) }
        }
    }

    @Test fun purchasedContentKeepsThePriceButExcludesTheBuyerListAndOnlyTheSameFloorCanConfirm() = runTest {
        val locked = buyExample.replace("可读段落<fieldset>", "可读段落<br><fieldset>").replace("10 KFB", "10 KFB,已有 2 人购买")
        val visible = locked.substringBefore("<input type=button") + "</legend><br>已解锁的示例<br></fieldset></div></div>"
        assertEquals(10, WriteForms.prepare(buy, locked, 71).defaults.price)
        assertTrue(unlocked(visible, 71, buy, 10))
        val wrongTopic = "<div class=k_head_acts><a href='post.php?action=reply&tid=3&fid=1'>回复</a></div>"
        assertFalse(unlocked(visible + wrongTopic, 71, buy, 10))
        assertFalse(unlocked(visible.replace("<legend>", "<legend hidden>"), 71, buy, 10))
        for (page in listOf(locked, visible.replace("已解锁的示例", "购买后可见本内容"), visible.replace("已解锁的示例", ""),
            visible.replace("data-no=0", "data-no=1"), visible.replace("10 KFB", "11 KFB"))) assertFalse(unlocked(page, 71, buy, 10))
        val text = (ForumParser.parse(PageKey.Read(topic), visible) as ForumPage.Reading).posts.single().content.plainText()
        assertTrue("已解锁的示例" in text && "购买名单" !in text)
        var payments = 0
        val engine = MockEngine { request -> when (request.url.encodedPath) {
            "/read.php" -> respond(if (payments == 0) locked else visible)
            "/hack.php" -> respond(bankExample)
            "/job.php" -> { payments++; throw kotlinx.io.IOException("response lost") }
            else -> fail()
        } }
        client(engine).use { api ->
            val form = api.prepare(buy)
            assertEquals(Receipt.Confirmed, api.submit(form, Draft(buy), Extras(accepted = true)))
            assertEquals(assertNotNull(form.verifiedPage), api.checkPurchase(buy))
            assertFailsWith<ForumFailure> { api.submit(form, Draft(buy), Extras(accepted = true)) }
            assertEquals(1, payments)
        }
    }

    @Test fun replyMetaRefreshHasNoFloorAndMustResolveOneNewMatchingAuthorAndBody() = runTest {
        val target = Target(Operation.Reply, 1, topic)
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = viewerMenu + """<h1 class=k_head_title>星空</h1><div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid22><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a><div class=k_flr_body>晚风和星星</div></div>"""
        val row = """<div class=k_flr id=pid23><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a><div class=k_flr_body>晚风和<b>星星</b></div></div>"""
        val receiptTag = "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc&amp;page=1#a'>"
        val other = receiptTag.replace("tid=2", "tid=3")
        for ((addition, redirect) in listOf(row to receiptTag, "" to receiptTag, row.replace("uid=71", "uid=15") to receiptTag,
            (row + row.replace("pid23", "pid24")) to receiptTag, row to other, row to other + receiptTag,
            row to receiptTag.replace("url=", "unexpected="), row to "missing location")) {
            var posted = false
            val engine = MockEngine { request -> when {
                request.method == HttpMethod.Post -> {
                    posted = true
                    if (redirect == "missing location") respond("", HttpStatusCode.Found) else respond(redirect + "发帖完成")
                }
                request.url.encodedPath == "/post.php" -> respond(form)
                else -> respond(before + if (posted) addition else "")
            } }
            client(engine).use { api ->
                val prepared = api.prepare(target)
                val receipt = api.submit(prepared, Draft(target, body = "晚风和[b]星星[/b]", category = "2"), Extras())
                val valid = addition == row && redirect == receiptTag
                assertEquals(if (valid) Receipt.Confirmed else Receipt.Unknown, receipt)
                assertEquals(if (valid) PostId.Reply(23) else null, prepared.verifiedPost?.post)
                if (redirect != receiptTag) {
                    assertEquals(3, engine.requestHistory.size)
                    assertNull(prepared.replyCheck)
                    if (redirect == other + receiptTag) assertNull(prepared.independentCheck)
                }
                assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
            }
        }
    }

    @Test fun quotedMatchingRequiresTheIntendedFloorAndOrderedEmoticons() {
        val quote = Target(Operation.Quote, 1, topic, post = PostId.Reply(8))
        val draft = Draft(quote, body = "[quote]前文[/quote]\n[b]很漂亮[/b] [s:10][s:11]")
        val table = parseEmoticons("0000000000", "face[10]=['em/em01.gif',''];\nface[11]=['em/em02.gif',''];")
        val text = Block.Text("很漂亮 \uFFFC\uFFFC", table.values.toList())
        val quoted = Block.Quote("前文", PostLink(null, quote.post))
        val post = Post(9, "甲", null, listOf(quoted, text))
        assertTrue(post.matchesBody(draft, table))
        assertFalse(post.matchesBody(draft, emptyMap()))
        assertFalse(post.copy(content = listOf(quoted.copy(target = null), text)).matchesBody(draft, table))
        assertFalse(post.copy(content = listOf(text)).matchesBody(draft, table))
        assertFalse(post.copy(content = listOf(quoted, text.copy(emoticons = text.emoticons.reversed()))).matchesBody(draft, table))
        assertFalse(post.matchesBody(draft.copy(target = quote.copy(post = PostId.Reply(7))), table))
    }

    @Test fun aChangedPriceOrInsufficientBalanceStopsBeforeTheActionLink() = runTest {
        for (scenario in listOf("changed", "insufficient", "stable")) {
            var reads = 0
            val engine = MockEngine { request ->
                when (request.url.encodedPath) {
                    "/read.php" -> respond(if (reads++ > 0 && scenario == "changed") buyExample.replace("10 KFB", "20 KFB") else buyExample)
                    "/hack.php" -> respond(if (scenario == "insufficient") bankExample.replace("30 KFB", "5 KFB") else bankExample)
                    "/job.php" -> respond("触发动作后返回了无法识别的页面")
                    else -> fail()
                }
            }
            client(engine).use { api ->
                val form = api.prepare(buy)
                val outcome = api.submit(form, Draft(buy), Extras(accepted = true))
                if (scenario == "stable") assertEquals(Receipt.Unknown, outcome) else assertIs<Receipt.Rejected>(outcome)
                assertEquals(if (scenario == "stable") 1 else 0, engine.requestHistory.count { it.url.encodedPath == "/job.php" })
            }
        }
    }

    @Test fun postErrorsAreNeverRetriedAndSuccessCannotBeInferredFromEchoedBody() = runTest {
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Reply, "<div class=k_flr_body>回复成功</div>", 71))
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Mail, "消息发送成功", 71))
        assertEquals(Problem.Busy, assertIs<Receipt.Rejected>(WriteForms.receipt(Operation.Mail, "操作频繁", 71)).problem)
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.New, "发帖成功，红包发放失败，贡献不足。", 71))
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Withdraw, "已执行，但无权查看记录", 71))
        assertEquals(Problem.Denied, assertIs<Receipt.Rejected>(WriteForms.receipt(Operation.Buy, "余额不足！", 71)).problem)
        assertEquals(Problem.Verification, assertIs<Receipt.Rejected>(WriteForms.receipt(Operation.New, "验证码不正确。", 71)).problem)
        val engine = MockEngine { request ->
            if (request.url.parameters["action"] == "sendbox") respond(emptySentBox)
            else if (request.method == HttpMethod.Get) respond(mailExample) else respond("", HttpStatusCode.ServiceUnavailable,
                headersOf(HttpHeaders.RetryAfter, "0"))
        }
        val target = Target(Operation.Mail)
        client(engine).use { api ->
            val form = api.prepare(target)
            val draft = form.defaults.draft.copy(title = "示例", body = "测试", saveCopy = true)
            assertEquals(Receipt.Unknown, api.submit(form, draft, Extras()))
            assertFailsWith<ForumFailure> { api.submit(form, draft, Extras()) }
            assertTrue(api.automaticPaused)
            assertEquals(listOf("write", "sendbox", null), engine.requestHistory.map { it.url.parameters["action"] })
            assertEquals(2, engine.requestHistory.count { it.url.parameters["action"] != "sendbox" })
            val sent = engine.requestHistory.single { it.method == HttpMethod.Post }
            assertEquals("1", parseQueryString((sent.body as FormDataContent).bytes().decodeToString())["ifsave"])
        }
    }
}
