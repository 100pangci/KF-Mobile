package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.toByteArray
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlinx.serialization.json.Json
import kotlin.test.*

class ComposerTest {
    @Test fun roundSixKeepReceiptBeforeText() = keepPhotos(success = true, hint = false)
    @Test fun roundSixKeepLastPageHintBeforeText() = keepPhotos(success = true, hint = true)
    @Test fun roundSixKeepOnlyHintWithoutReceipt() = keepPhotos(success = false, hint = true)
    @Test fun roundSixKeepNumberedImmediate() = keepPhotos(success = false, hint = false, numbered = true)
    @Test fun roundSixKeepUnnumberedImmediate() = keepPhotos(success = true, hint = false, immediate = true)

    @Test fun roundSixKeepUnusableMetaStillChecksOnlyOriginal() = keepPhotos(success = false, hint = true, opaque = true)

    private fun keepPhotos(success: Boolean, hint: Boolean, numbered: Boolean = false, immediate: Boolean = numbered,
                           opaque: Boolean = false) = runTest {
        val topic = TopicRef(2, "abc")
        val target = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(33), 2)
        val row = imageEditExample.substringAfter("<div class=katt_list>").substringBefore("</div></div>") + "</div>"
        val form = imageEditExample.replace("<input name=atc_title>", "<input name=atc_title value=' '>")
            .replace(row, row + row.replace("6", "8")).replace("</textarea>", " [attachment=8]</textarea>")
        val words = "下山时云散了"
        val photos = listOf(6, 8).joinToString("") { "<img src='attachment/$it.png'" + if (numbered) " data-aid=$it>" else ">" }
        val footer = "<div id=edit33 style='color:gray'>[ 此帖被甲在2026-03-08 17:32重新编辑 ]</div>"
        fun page(body: String) = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>$body$photos$footer</div></div>"""
        val receipt = viewerMenu + (if (success) "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div></div>" else "") +
            if (hint) "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#pid33'>" else ""
        val store = Store()
        val calls = mutableListOf<String>()
        var visible = immediate
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> {
                calls += "edit"
                val wire = req.body.toByteArray().decodeToString()
                assertFalse("filename=" in wire || "attachment_1" in wire || "[upload=" in wire)
                assertContains(wire, "$words [attachment=6] [attachment=8]")
                fun fields(key: String) = wire.split("Content-Disposition:").filter { it.substringBefore("\r\n").trimEnd('"').endsWith(key) }
                    .map { it.substringAfter("\r\n\r\n").substringBefore("\r\n") }
                assertEquals(listOf(" "), fields("atc_title"))
                assertEquals(listOf("6", "8"), fields("keep[]"))
                for (id in listOf(6, 8)) {
                    assertEquals(listOf("0"), fields("downrvrc[$id]"))
                    assertEquals(listOf(""), fields("attdesc[$id]"))
                }
                respond(if (opaque) "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=unknown'>" else receipt)
            }
            req.url.encodedPath == "/post.php" -> { calls += "form"; respond(form) }
            else -> {
                assertEquals(PageKey.Read(topic).address(), req.url.toString())
                calls += if (visible) "new" else "old"
                respond(page(if (visible) words else "山顶原来的文字"))
            }
        } }
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(nowMillis() + 20_000 + testScheduler.currentTime) }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val refreshed = CompletableDeferred<ForumPage.Reading>()
            val editor = Composer(backgroundScope, library, repo, api, { fail() }, { fail() }) { _, _, page, _ ->
                if (page != null) assertTrue(refreshed.complete(page))
            }
            editor.open(target)
            val original = editor.ready().draft
            assertEquals(listOf(6L, 8L), original.originals)
            assertEquals(0, original.files)
            val draft = original.copy(body = original.body.replace("山顶原来的文字", words))
            editor.edit(draft); editor.send(); editor.send(); editor.awaitBackgroundResult()
            val expected = listOf("form", "form", "edit")
            val pending = store.records.operations.single()
            assertEquals(when { immediate -> expected + "new"; !success && hint -> expected; else -> expected + "old" }, calls, "${pending.state}")
            if (!immediate) {
                assertEquals(if (success) ResultState.Partial else ResultState.Checking, pending.state, calls.toString())
                assertEquals(success, pending.awaitingEdit, "$calls ${pending.state}")
                assertTrue(pending.blocks(draft))
                assertFalse(refreshed.isCompleted)
                visible = true
                OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }) { assertTrue(refreshed.complete(it)) }
                library.data.first { it.operations.single().let { row -> row.checks > 0 && !row.checkingNow } }
            }
            val saved = store.records.operations.single()
            assertEquals(if (numbered) ResultState.Satisfied else ResultState.Partial, saved.state, calls.toString())
            assertNull(saved.evidenceId)
            assertFalse(saved.awaitingEdit)
            assertEquals(if (immediate) 0 else 1, saved.checks)
            if (!numbered) {
                assertContains(saved.reason, "原楼正文已核实")
                assertContains(saved.reason, "原附件")
                assertFalse("本次上传" in saved.reason)
                assertEquals(draft, saved.creation)
                assertTrue(saved.blocks(draft))
            }
            assertEquals(words, (refreshed.await().posts.single().content.first() as Block.Text).value)
            assertEquals(1, calls.count { it == "edit" })
            assertEquals(1, calls.count { it == "new" })
        }
    }

    @Test fun locateEditedTextAfterReceiptWithoutUploadIdAndStaleFirstRead() = locatePhoto(edit = true)
    @Test fun locateReplyAfterReceiptWithAnUnnumberedPhotoOnThePage() = locatePhoto(edit = false, issued = true)
    @Test fun locateReplyAfterReceiptAndGenericLastPageHint() = locatePhoto(edit = false, hint = true)
    @Test fun locateReplyWithOnlyAPostIdAfterTheNextPageAppears() = locatePhoto(edit = false, rollover = true)
    @Test fun locateEditedTextAfterReceiptAndGenericLastPageHint() = locatePhoto(edit = true, hint = true)
    @Test fun locateEditedTextWithIssuedIdButNoNumbersOnEitherPicture() = locatePhoto(edit = true, issued = true)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun locatePhoto(edit: Boolean, issued: Boolean = false, hint: Boolean = false, rollover: Boolean = false) = runTest {
        val topic = TopicRef(2, "abc")
        val target = if (edit) Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(33), 2)
            else Target(Operation.Reply, 1, topic)
        val form = if (edit) imageEditExample.replace("<input name=atc_title>", "<input name=atc_title value=' '>")
            else newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val header = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid32><div class=k_flr_body>旧楼</div></div>"""
        val original = "<img src='attachment/old.png'>"
        val caption = "山顶的日落和傍晚的夜景"
        val notice = "<div id=edit33 style='color:gray'>[ 此帖被甲在2026-03-08 17:32重新编辑 ]</div>"
        fun post(body: String) = """<div class=k_flr id=pid33><div class=k_flr_no data-no=2></div>
            <a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a><div class=k_flr_body>$body</div></div>"""
        val before = header + if (edit) post("山顶原来的文字$original") else ""
        val after = header + post(caption + (if (edit) original else "") + "<img src='attachment/new.png'>" + if (edit) notice else "")
        val success = if (edit) "编辑成功" else "回复成功"
        val attachment = if (issued) "<i data-aid=7></i>" else ""
        val receipt = viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>$success</div>$attachment</div>" + when {
            hint -> "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;page=e#a'>"
            rollover -> "<meta http-equiv=refresh content='0;url=read.php?tid=2#pid33'>"
            else -> ""
        }
        val store = Store()
        var visible = false
        var writes = 0
        var reads = 0
        var forms = 0
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> { writes++; respond(receipt) }
            req.url.encodedPath == "/post.php" -> { forms++; respond(form) }
            else -> {
                assertEquals(HttpMethod.Get, req.method)
                reads++
                val next = rollover && visible && reads == 4
                assertEquals(PageKey.Read(topic, if (next) 2 else 1).address(), req.url.toString())
                respond(when {
                    !visible -> before
                    next -> after.replace("<div class=k_flr id=pid32><div class=k_flr_body>旧楼</div></div>", "")
                    rollover -> before + "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
                    else -> after
                })
            }
        } }
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(nowMillis() + 20_000 + testScheduler.currentTime) }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val session = ReadingSession(Destination(Topic(topic, "游记"), PageKey.Read(topic)), Recording.Normal)
            val jumps = mutableListOf<PostId?>()
            val refreshed = CompletableDeferred<ForumPage.Reading>()
            val editor = Composer(backgroundScope, library, repo, api, { fail() }, { fail() }, readingSession = { session }) { _, link, _, _ ->
                jumps += link?.post
            }
            editor.open(target)
            val draft = editor.ready().draft.copy(body = caption + if (edit) " [attachment=6]" else "", category = "2", files = 1)
            val extras = Extras(listOf(Upload("png", byteArrayOf(1))))
            editor.edit(draft, extras); editor.send(); editor.send(); editor.awaitBackgroundResult()
            val pending = Json.decodeFromString<Attempt>(Json.encodeToString(store.records.operations.single()))
            assertEquals(1, writes)
            assertEquals(if (edit) 2 else 1, forms)
            assertEquals(ResultState.Partial, pending.state)
            assertTrue(if (edit) pending.awaitingEdit else pending.awaitingFloor, "receipt arrived but the page still needs to be located")
            assertTrue(jumps.isEmpty())
            assertEquals(if (edit) 1 else 2, reads)
            assertTrue(pending.blocks(draft, extras))
            visible = true
            OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }, editor::replyResolved) {
                if (it.source?.page == (if (rollover) 2 else 1)) assertTrue(refreshed.complete(it))
            }
            val saved = library.data.first { it.operations.single().let { row -> row.checks > 0 && !row.checkingNow } }.operations.single()
            assertContains(saved.reason, if (edit) "原楼正文已核实" else "缺少本次上传的对应编号")
            assertEquals(ResultState.Partial, saved.state)
            assertEquals(1, saved.checks)
            assertEquals(if (edit) null else "2/33", saved.evidenceId)
            val page = refreshed.await()
            testScheduler.runCurrent()
            assertEquals(if (edit) emptyList() else listOf(PostId.Reply(33)), jumps)
            assertEquals(caption, (page.posts.last().content.first() as Block.Text).value)
            assertEquals(if (issued) listOf(7L) else emptyList(), saved.editCheck?.issued ?: saved.replyCheck?.issued)
            assertEquals(draft, saved.creation)
            assertTrue(saved.blocks(draft, extras))
            assertEquals(1, writes)
            assertEquals(if (edit) 2 else if (rollover) 4 else 3, reads)
            if (!issued || !edit) assertFalse(saved.awaitingEdit || saved.awaitingFloor)
        }
    }

    @Test fun roundFiveSiteOpaqueEditRedirectMustNotEraseThePreparedOriginalFloor() = runTest {
        val target = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val extras = Extras(uploads = listOf(Upload("png", byteArrayOf(1, 2))))
        val form = imageEditExample.replace("<input name=atc_title>", "<input name=atc_title value=' '>")
        val revised = "山顶原来的文字，补上夜景。"
        val page = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>$revised<br><img src='attachment/a.png'><img src='attachment/b.png'></div></div>"""
        val unknown = listOf("read.php?tid=2&page=e#a", "", "read.php?tid=2&sf=abc&fpage=0&page=e#pid33", "missing")
        for (location in unknown + listOf("read.php?tid=2#pid45", "read.php?tid=3&page=e#a", "read.php?tid=2&action=delete#a",
            "read.php?tid=2&page=2#a", "read.php?tid=2&tid=2#a", "https://example.org/read.php?tid=2#a",
            "read.php?tid=2&page=e#pid34", "read.php?tid=2&page=e&page=1", "read.php?tid=2&sf=def&page=e", "multiple")) {
            val store = Store()
            val engine = MockEngine { request -> when {
                request.method == HttpMethod.Post -> respond("", HttpStatusCode.Found, when (location) {
                    "missing" -> Headers.Empty
                    "multiple" -> headersOf(HttpHeaders.Location, listOf("read.php?tid=2&page=e#a", "read.php?tid=3#a"))
                    else -> headersOf(HttpHeaders.Location, location)
                })
                request.url.encodedPath == "/post.php" -> respond(form)
                else -> {
                    assertEquals(HttpMethod.Get, request.method)
                    assertEquals(PageKey.Read(requireNotNull(target.topic)).address(), request.url.toString())
                    respond(page)
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine) { followRedirects = false }).use { api ->
                api.bindOwner(71)
                val editor = backgroundScope.editor(store, api)
                editor.open(target)
                val draft = editor.ready().draft.copy(body = "$revised [attachment=6]", files = 1)
                editor.edit(draft, extras)
                editor.send(); editor.send()
                editor.awaitBackgroundResult()
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
                val saved = store.records.operations.single()
                assertEquals(draft, saved.creation)
                assertTrue(saved.blocks(draft, extras))
                assertEquals(3, engine.requestHistory.size)
                assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
                if (location !in unknown) {
                    assertEquals(ResultState.Unverifiable, saved.state, location)
                    assertTrue(saved.checksStopped)
                    assertFalse(saved.canRead())
                    return@use
                }
                assertEquals(ResultState.Checking, saved.state, location)
                assertEquals(EditCheck(listOf("png")), saved.editCheck)
                val start = nowMillis()
                val clock = object : kotlin.time.Clock {
                    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                    override fun now() = kotlin.time.Instant.fromEpochMilliseconds(start + testScheduler.currentTime)
                }
                val library = Library(backgroundScope, store) { fail() }
                ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { worker ->
                    worker.bindOwner(71)
                    OperationRecovery(backgroundScope, library, worker, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                    val row = library.data.first { it.historyOfActions.isNotEmpty() }.historyOfActions.single()
                    assertEquals(ResultState.Partial, row.state)
                    assertTrue(row.checksStopped && row.blocks(draft, extras))
                    assertEquals(1, row.checks)
                    assertEquals(draft, row.creation)
                    assertNull(row.evidenceId)
                    assertEquals(4, engine.requestHistory.size)
                    assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
                }
            }
        }
    }

    @Test fun roundFiveEditCheckpointsTheReceiptBeforeReadingAndPreservesTheNextDraft() = runTest {
        val target = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val extras = Extras(uploads = listOf(Upload("png", byteArrayOf(1, 2, 3))))
        val revised = "补上山路的照片"
        val html = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>$revised<img data-aid=7 src='attachment/b.png'></div></div>"""
        for (case in listOf("immediate", "delayed", "missing", "pure", "pureWithId", "denied", "conflict")) {
            val store = Store()
            var writes = 0
            var reads = 0
            val issued = case !in setOf("missing", "pure")
            val pure = case.startsWith("pure")
            val image = if (issued) "<i data-aid=7></i>" else ""
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> {
                    writes++
                    val intent = store.records.attempts.single()
                    assertEquals(EditCheck(listOf("png")), intent.editCheck)
                    assertEquals(1L, intent.editOrder)
                    assertEquals(intent.creation!!.intentDigest(extras, intent.id), intent.digest)
                    if (case == "denied") respond("验证码错误") else respond(viewerMenu +
                        "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div>$image</div>" +
                        if (case == "conflict") "<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc#pid45'>" else "")
                }
                req.url.encodedPath == "/post.php" -> respond(editExample)
                else -> {
                    reads++
                    val saved = store.records.operations.single()
                    assertEquals(if (issued) listOf(7L) else emptyList(), saved.editCheck?.issued)
                    assertTrue(saved.editCheck?.receipt == true)
                    assertEquals(when (case) {
                        "pureWithId" -> ResultState.Checking
                        "pure" -> ResultState.Unverifiable
                        else -> ResultState.Partial
                    }, saved.state)
                    respond(when (case) {
                        "delayed" -> html.substringBefore("<img") + "</div></div>"
                        "pure", "pureWithId" -> html.replace(revised, "")
                        else -> html
                    })
                }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val library = Library(backgroundScope, store) { fail() }
                val editor = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), api,
                    { fail() }, { fail() })
                editor.open(target)
                val draft = editor.ready().draft.copy(body = if (pure) "" else revised, files = 1)
                editor.edit(draft, extras); editor.send(); editor.send()
                val active = editor.state.first { it?.sending != true }
                assertEquals(1, writes, case)
                assertEquals(if (case in setOf("conflict", "denied")) 0 else 1, reads)
                if (case == "denied") {
                    assertEquals(draft, active?.draft)
                    assertEquals(draft, store.records.drafts.single())
                    assertEquals(ResultState.Rejected, store.records.operations.single().state)
                    return@use
                }
                assertNull(active)
                val saved = store.records.operations.single()
                assertNull(saved.evidenceId)
                assertEquals(when (case) {
                    "immediate", "pureWithId" -> ResultState.Completed
                    "pure", "conflict" -> ResultState.Unverifiable
                    else -> ResultState.Partial
                }, saved.state, case)
                assertEquals(saved.state != ResultState.Completed, store.records.duplicate(draft, extras) != null)
                assertEquals(case == "delayed", saved.awaitingEdit)
                if (case == "delayed") {
                    assertContains(editor.nextMessage(), "附件")
                    editor.open(target)
                    editor.edit(editor.ready().draft.copy(body = "下一篇要保留的创作"))
                    val matching = ForumParser.parse(PageKey.Read(target.topic!!), html) as ForumPage.Reading
                    val results = matchReading(listOf(saved), matching, 71, html)
                    repeat(2) { library.resolve(results) }
                    assertContains(editor.nextMessage(), "编辑已完成")
                    assertNull(editor.message.value)
                    assertEquals("下一篇要保留的创作", editor.state.value?.draft?.body)
                    assertEquals(1, writes)
                }
            }
        }
    }

    @Test fun roundFiveEditWithNewImageAfterLostReceipt() = editAfterRestart(false)
    @Test fun roundFiveEditWithNewImageAfterPartialReceipt() = editAfterRestart(true)

    private fun editAfterRestart(receipt: Boolean) = runTest {
        val edit = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val form = editExample.replace("</form>", "<input type=checkbox checked name='keep[]' value=6></form>")
        val page = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
            <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>补上山路的照片<img data-aid=6 src='attachment/a.png'><img data-aid=7 src='attachment/b.png'></div></div>"""
        val store = Store()
        var writes = 0
        var reads = 0
        var forms = 0
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> {
                writes++
                if (!receipt) throw IOException("lost")
                respond(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div><i data-aid=7></i></div>")
            }
            req.url.encodedPath == "/post.php" -> { forms++; respond(form) }
            else -> {
                assertEquals("/read.php", req.url.encodedPath)
                if (++reads == 1) throw IOException("offline")
                respond(page)
            }
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val editor = backgroundScope.editor(store, api)
            editor.open(edit)
            val draft = editor.ready().draft.copy(body = "补上山路的照片", files = 1)
            val extras = Extras(uploads = listOf(Upload("png", byteArrayOf(1, 2))))
            editor.edit(draft, extras)
            editor.send(); editor.send()
            editor.awaitBackgroundResult()
            assertEquals(listOf(2, 1, 1), listOf(forms, writes, reads))
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            val row = store.records.operations.single()
            assertEquals(draft, row.creation)
            assertNotNull(store.records.duplicate(draft, extras))
            assertEquals(if (receipt) ResultState.Partial else ResultState.Checking, row.state)
            assertTrue(row.canRead(), "must retain upload evidence after restart")
            val library = Library(backgroundScope, store) { fail() }
            val start = nowMillis()
            val clock = object : kotlin.time.Clock {
                @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                override fun now() = kotlin.time.Instant.fromEpochMilliseconds(start + testScheduler.currentTime)
            }
            ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { worker ->
                worker.bindOwner(71)
                OperationRecovery(backgroundScope, library, worker, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                val saved = library.data.first { it.operations.singleOrNull()?.let { a -> a.checks > 0 && !a.checkingNow } == true }.operations.single()
                assertEquals(if (receipt) ResultState.Completed else ResultState.Partial, saved.state)
                assertNull(saved.evidenceId)
                assertEquals(!receipt, saved.blocks(draft, extras))
                assertEquals(listOf(2, 1, 2), listOf(forms, writes, reads))
            }
        }
    }

    @Test fun roundFourPendingMoveCannotBeDispatchedAgainFromAFreshEditor() = runTest {
        val target = Target(Operation.Move, topic = TopicRef(2, "abc"))
        for (legacy in listOf(false, true)) {
            val move = Draft(target, category = "5")
            val old = Attempt("pending", target, origin = "1.2.1", state = ResultState.Unverifiable, archived = true,
                digest = if (legacy) move.intentDigest(Extras(), "pending") else moveDigest("pending", 5, "摄影"))
            val store = Store().apply { records = AccountData(1, attempts = listOf(old)) }
            val html = viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 1 篇</div><div class=k_fav_cate>
                <a href='profile.php?action=favor&type=5'>摄影</a></div>
                <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>
                <tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>星空</a></td>
                <td><input name='delid[]' value=2></td></tr></table>
                <input type=radio name=job value=change><select name=type><option value=5>摄影</option></select></form></div>"""
            val engine = MockEngine { respond(html) }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val composer = backgroundScope.editor(store, api)
                composer.open(target)
                assertEquals("摄影", composer.ready().defaults?.categories?.get("5"))
                composer.edit(move)
                composer.send(); composer.send()
                composer.state.first { it?.sending != true }
                assertEquals(0, engine.requestHistory.count { it.method == HttpMethod.Post })
                assertEquals(1, engine.requestHistory.size)
                assertEquals(HttpMethod.Get, engine.requestHistory.single().method)
                assertEquals(listOf(old), store.records.operations)
                assertNull(store.records.duplicate(move.copy(category = "0"), Extras(), "默认分类"))
                assertNull(store.records.duplicate(move.copy(target = target.copy(topic = TopicRef(3, "abc"))), Extras(), "摄影"))
                val library = Library(backgroundScope, store) { fail() }
                assertFailsWith<ForumFailure> { library.begin(Attempt("new", target), move, moveLabel = "摄影") }
                assertEquals(listOf(old), store.records.operations)
            }
        }
    }

    @Test fun roundFourFinalCheckReportsOnceWithoutOverwritingAnotherNotice() = runTest {
        val store = Store()
        val a = Attempt("a", target, note, origin = "1.2.1", state = ResultState.Checking, submittedAt = 1,
            checks = 2, mailCheck = MailCheck(71, emptyList(), true))
        val b = a.copy(id = "b", creation = note.copy(body = "不同的私信"))
        store.records = AccountData(1, attempts = listOf(a, b))
        val engine = MockEngine { fail("no new requests") }
        api(engine).use { client ->
            val library = Library(backgroundScope, store) { fail() }
            val editor = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), client, { fail() }, {})
            kotlinx.coroutines.yield()
            val held = library.reserveChecks(listOf(a, b), 10)
            library.startChecks(held, 10)
            kotlinx.coroutines.yield()
            assertNull(editor.message.value)
            library.finishChecks(held, setOf("a", "b"))
            repeat(2) { assertContains(editor.nextMessage(), "暂时无法确认私信是否受理，内容已保留") }
            library.reload(); library.awaitWrites()
            assertNull(editor.message.value)
            assertNull(backgroundScope.editor(store, client).message.value)
            assertTrue(store.records.attempts.all { it.archived && it.checks == 3 && it.creation != null })
            assertTrue(engine.requestHistory.isEmpty())
        }
    }

    @Test fun roundFourImmediateTrackingCannotAssignAsRecordToB() = runTest {
        var writes = 0
        val store = Store()
        val engine = MockEngine { req -> when (req.url.parameters["action"]) {
            "write" -> respond(mailExample)
            "scout" -> respond(if (writes < 2) emptyTracking else trackingRow)
            null -> { assertEquals(HttpMethod.Post, req.method); writes++; throw IOException("lost") }
            else -> fail("不得打开来信或详情")
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val editor = backgroundScope.editor(store, api)
            val drafts = listOf("第一封", "第二封").map { note.copy(title = "星空", body = it) }
            for (draft in drafts) {
                editor.open(target); editor.ready(); editor.edit(draft); editor.send(); editor.send()
                editor.awaitBackgroundResult()
            }
            assertEquals(2, writes)
            assertEquals(4, engine.requestHistory.count { it.url.parameters["action"] == "scout" })
            assertEquals(drafts, store.records.attempts.map { it.creation })
            assertTrue(drafts.all { store.records.duplicate(it, Extras()) != null })
            assertTrue(store.records.historyOfActions.isEmpty())
            assertFalse(editor.message.value.orEmpty().contains("已受理"))
        }
    }

    @Test fun roundFourMissingMailBaselineClosesAndReportsRetainedContentOnce() = runTest {
        var writes = 0
        val store = Store()
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Post) { writes++; throw IOException("lost") }
            respond(mailExample)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val editor = backgroundScope.editor(store, api)
            editor.open(target); editor.ready(); editor.edit(note); editor.send(); editor.send()
            editor.awaitBackgroundResult()
            assertEquals(1, writes)
            assertEquals(note, store.records.attempts.single().creation)
            assertEquals(ResultState.Unverifiable, store.records.attempts.single().state)
            assertContains(editor.message.value.orEmpty(), "无法确认")
            assertContains(editor.message.value.orEmpty(), "已保留")
            editor.dismissMessage()
            val fresh = backgroundScope.editor(store, api)
            fresh.open(target); assertTrue(fresh.ready().draft.body.isBlank())
            assertNull(fresh.message.value)
        }
    }

    @Test fun onlyTheDispatchedGearAcceptsTheCompleteRefreshFragment() = runTest {
        val equip = Target(Operation.Equip, item = 105)
        val notice = "装备完毕<br>请刷新"
        assertEquals(Receipt.Unknown, WriteForms.receipt(Operation.Equip, notice, 71))
        for ((action, html) in listOf(equip to notice, equip to "装备完毕<br />请刷新\n",
            Target(Operation.Smelt, item = 105) to notice, Target(Operation.OpenBox, item = 1) to notice,
            equip to "装备完毕", equip to "操作完成", equip to "no", equip to "", equip to "装备完毕<br>请刷",
            equip to "<blockquote>$notice</blockquote>", equip to "$notice 失败", equip to "$notice$notice",
            equip to "<script></script>$notice", equip to "装备完毕<br hidden>请刷新", equip to "权限不足")) {
            val store = Store()
            val engine = MockEngine { req ->
                if (req.method == HttpMethod.Post) {
                    assertEquals("/kf_fw_ig_mybpdt.php", req.url.encodedPath)
                    val args = parseQueryString((req.body as io.ktor.client.request.forms.FormDataContent).bytes().decodeToString())
                    assertEquals(action.item.toString(), args["id"])
                    assertEquals(when (action.operation) { Operation.Equip -> "4"; Operation.Smelt -> "5"; else -> "3" }, args["do"])
                    respond(html)
                } else {
                    assertEquals("/kf_fw_ig_mybp.php", req.url.encodedPath)
                    respond(inventoryExample)
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val editor = backgroundScope.editor(store, api)
                editor.open(action); editor.ready()
                repeat(2) { editor.send(accepted = true) }
                editor.state.first { it == null || !it.sending }
                val row = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).operations.single()
                val expected = when {
                    action == equip && html in listOf(notice, "装备完毕<br />请刷新\n") -> ResultState.Completed
                    html == "权限不足" -> ResultState.Rejected
                    else -> ResultState.Unverifiable
                }
                assertEquals(expected, row.state)
                if (expected == ResultState.Completed) {
                    assertNull(editor.state.value)
                    assertContains(row.reason.orEmpty(), "装备完毕")
                    assertTrue(store.records.attempts.isEmpty())
                } else if (expected == ResultState.Unverifiable) assertTrue(store.records.riskFor(Draft(action), Extras()))
                assertEquals(listOf(HttpMethod.Get, HttpMethod.Get, HttpMethod.Post), engine.requestHistory.map { it.method })
            }
        }
    }
    @Test fun roundFourLostDailyReceiptChecksTheBarePageAndNeverReplaysTheAction() = runTest {
        val target = Target(Operation.Claim)
        val store = Store()
        val paths = mutableListOf<String>()
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/kf_growup.php", req.url.encodedPath)
            if (req.url.parameters.isEmpty()) {
                paths += "page"
                respond(dailyPage(dailyOffer))
            } else {
                assertEquals(setOf("ok", "safeid"), req.url.parameters.names())
                assertEquals("3", req.url.parameters["ok"])
                paths += "claim"
                throw IOException("lost")
            }
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val editor = backgroundScope.editor(store, api)
            editor.open(target); editor.ready(); editor.send(true); editor.send(true)
            editor.awaitBackgroundResult()
            assertEquals(ResultState.Checking, store.records.attempts.single().state)
            assertTrue(store.records.claimBlocked(target))
            editor.open(target); editor.send(true, newIntent = true)
            assertNull(editor.state.value)
            assertEquals(listOf("page", "page", "claim"), paths)
        }
        val pending = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).attempts.single()
        val old = Attempt("old", target, origin = "1.2.0", archived = true, state = ResultState.Unverifiable)
        for (uid in listOf(72L, 71L)) {
            val saved = Store().apply { records = AccountData(1, attempts = listOf(old, pending.copy(nextAt = 0))) }
            val reads = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/kf_growup.php", req.url.encodedPath)
                assertTrue(req.url.parameters.isEmpty())
                respond(dailyPage())
            }
            val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob())
            try {
                ForumClient(Session(pause = {}), {}, HttpClient(reads)).use { api ->
                    api.bindOwner(uid)
                    val library = Library(scope, saved) { fail() }
                    OperationRecovery(scope, library, api, ForumRepository(scope, saved, { fail() }), { false }, { fail() }) {}
                    val data = library.data.first { state -> state.operations.any { it.id == pending.id && it.state != ResultState.Checking } }
                    assertEquals(old, data.attempts.single { it.id == old.id })
                    val resolved = data.operations.single { it.id == pending.id }
                    assertEquals(if (uid == 71L) ResultState.Satisfied else ResultState.Unverifiable, resolved.state)
                    assertEquals(if (uid == 71L) 1 else 0, reads.requestHistory.size)
                    assertEquals(reads.requestHistory.size, resolved.checks)
                    if (uid == 71L) {
                        assertContains(resolved.reason, "当日已领")
                        assertTrue(data.copy(attempts = emptyList()).riskFor(Draft(target), Extras()))
                    }
                }
            } finally { scope.cancel() }
        }
    }

    @Test fun onlyTheBoundClaimCanUseTheStandaloneRewardNotice() = runTest {
        // R2-007 structure, destinations and affirmative clause. Timing, style and last two characters are synthetic.
        val notice = """<html><head><meta http-equiv=refresh content='2;url=kf_growup.php'></head><body><center><div>提示信息<br><span style='color:red'>领取成功，请明天再来</span><br><a href='kf_growup.php'>如果您的浏览器没有自动跳转,请点击这里</a></div></center></body></html>"""
        val claim = Target(Operation.Claim)
        val other = Target(Operation.NameColor, item = 2)
        for ((target, html) in listOf(claim to notice, other to notice, claim to notice.replaceFirst("kf_growup", "index"),
            claim to notice.replace("href='kf_growup", "href='index"), claim to notice.replace("领取成功", "已经领取"),
            claim to notice.replace("领取成功", "领取失\uFFFD"), claim to notice.replace("领取成功", "领取失败"),
            claim to notice.replace("再来", "扣费"), claim to notice.replace("<span", "<span hidden"),
            claim to notice.replace("<center>", "<blockquote><center>"), claim to notice.substringBefore("</center>"),
            claim to notice.replace("</body>", "<div class=error>失败</div></body>"), claim to "权限不足")) {
            val store = Store()
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/kf_growup.php", req.url.encodedPath)
                respond(if (req.url.parameters["ok"] == null) growthExample else html)
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val composer = backgroundScope.editor(store, api)
                composer.open(target)
                composer.ready()
                composer.send(accepted = true)
                composer.send(accepted = true)
                composer.state.first { it == null || !it.sending }
                val row = store.records.operations.single()
                val expected = when {
                    html == "权限不足" -> ResultState.Rejected
                    target == claim && html == notice -> ResultState.Completed
                    else -> ResultState.Unverifiable
                }
                assertEquals(expected, row.state)
                if (expected == ResultState.Completed) {
                    assertNull(composer.state.value)
                    assertTrue(store.records.attempts.isEmpty())
                    assertContains(composer.message.value.orEmpty(), "领取成功")
                }
                assertEquals(3, engine.requestHistory.size)
                assertEquals(1, engine.requestHistory.count { it.url.parameters["ok"] != null })
            }
        }
    }
    private val target = Target(Operation.Mail)
    private val note = Draft(target, "周末", "周末去爬山吗？", recipient = "小川")
    private class Store : LibraryStore, PageStore {
        var records = AccountData(1)
        var full = false
        var failDispatchSave = false
        var invalidations = 0
        override suspend fun read() = records
        override suspend fun update(transform: (AccountData) -> AccountData): AccountData {
            if (full) throw ForumFailure(Problem.Storage)
            return transform(records).also { updated ->
                if (failDispatchSave && records.attempts.any { it.state == ResultState.Prepared } &&
                    updated.attempts.any { it.state == ResultState.Unknown }) throw ForumFailure(Problem.Storage)
                records = updated
            }
        }
        override suspend fun get(key: String): Snapshot? = null
        override suspend fun put(key: String, value: Snapshot) = Unit
        override suspend fun keys() = emptySet<String>()
        override suspend fun removeTopic(topicId: Long) = Unit
        override suspend fun markStale(topicId: Long?, boardId: Long?, all: Boolean) { invalidations++ }
    }

    private fun api(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).apply { bindOwner(71) }
    @Test fun allocationOnlyMatchesAllEightValuesOnTheSameVerifiedAccountAfterRestart() = runTest {
        val store = Store()
        val target = Target(Operation.Allocate)
        var submissions = 0
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Post) {
                assertEquals("/kf_fw_ig_enter.php", req.url.encodedPath)
                submissions++
                throw IOException("lost")
            }
            respond(pointsForm)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val composer = backgroundScope.editor(store, api)
            composer.open(target)
            val current = composer.ready()
            val changed = current.extras.points + mapOf("s1" to "11", "s2" to "9")
            composer.edit(current.draft, current.extras.copy(points = changed))
            composer.send(accepted = true)
            composer.awaitBackgroundResult()
            assertEquals(1, submissions)
        }
        val row = Json.decodeFromString<Attempt>(Json.encodeToString(store.records.attempts.single()))
        assertEquals(ResultState.Checking, row.state)
        val after = pointsForm.replace("s1 value=10", "s1 value=11").replace("s2 value=10", "s2 value=9").replace("[2]次", "[0]次")
        for ((uid, html) in listOf(71L to pointsForm, 71L to after.replace("p value=10", "p value=12"),
            71L to after.replace("readonly", ""), 71L to after.replace("name=i2", "name=i1"),
            72L to after.replace("uid=71", "uid=72"), 71L to after)) {
            val saved = Store().apply { records = AccountData(1, attempts = listOf(row.copy(nextAt = 0))) }
            val reads = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/kf_fw_ig_index.php", req.url.encodedPath)
                assertTrue(req.url.parameters.isEmpty())
                respond(html)
            }
            val scope = CoroutineScope(backgroundScope.coroutineContext + SupervisorJob())
            val clock = object : kotlin.time.Clock {
                @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
                override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime)
            }
            try {
                ForumClient(Session(clock) {}, {}, HttpClient(reads)).use { api ->
                    api.bindOwner(uid)
                    val library = Library(scope, saved) { fail() }
                    OperationRecovery(scope, library, api, ForumRepository(scope, saved, { fail() }), { false }, { fail() }) {}
                    if (uid == 72L) {
                        library.data.first { it.operations.single().checksStopped }
                        assertTrue(reads.requestHistory.isEmpty())
                    } else {
                        library.data.first { it.operations.single().checks == 1 }
                        if (html == after) library.data.first { it.operations.single().state == ResultState.Satisfied }
                        else library.data.first { it.operations.single().checks > 1 }
                        assertTrue(reads.requestHistory.size in 1..2)
                    }
                    assertEquals(html == after && uid == 71L, saved.records.historyOfActions.isNotEmpty())
                }
            } finally { scope.cancel() }
        }
    }

    private fun CoroutineScope.editor(store: Store, api: ForumClient, expired: () -> Unit = { fail() }): Composer {
        val repo = ForumRepository(this, store, { fail() })
        return Composer(this, Library(this, store) {}, repo, api, expired, {})
    }
    private suspend fun Composer.ready() = state.first { it != null && !it.loading && !it.sending && it.restored }!!
    private suspend fun Composer.awaitBackgroundResult() = assertNull(state.first { it == null || !it.sending })

    @Test fun uncertainReplyReturnsToReadingAndNeverReopensTheSentDraft() = runTest {
        val target = Target(Operation.Reply, 1, TopicRef(2, "abc"))
        val draft = Draft(target, body = "山间的雾散了", category = "2")
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid22><div class=k_flr_body>旧楼</div></div>"
        for (conflict in listOf(true, false)) {
            val store = Store()
            var writes = 0
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> {
                    writes++
                    if (!conflict) throw IOException("lost")
                    respond("<meta http-equiv=refresh content='0;url=read.php?tid=3&amp;sf=abc#a'>")
                }
                req.url.encodedPath == "/post.php" -> respond(form)
                else -> { assertEquals("2", req.url.parameters["tid"]); respond(before) }
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val editor = backgroundScope.editor(store, api)
                editor.open(target); editor.ready(); editor.edit(draft); editor.send(); editor.send()
                assertNull(editor.state.first { it == null || !it.sending })
                assertContains(editor.nextMessage(), "正在确认回复帖子结果")
                assertNull(editor.message.value)
                // MockEngine omits the POST whose handler throws.
                assertEquals(if (conflict) 1 else 2, engine.requestHistory.count { it.url.encodedPath == "/read.php" })
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
                val pending = store.records.attempts.single()
                assertEquals(ResultState.Checking, pending.state)
                assertEquals(PostId.Reply(22), pending.replyCheck?.last)
                assertEquals(draft, pending.creation)
                assertTrue(pending.blocks(draft))
                val restarted = backgroundScope.editor(store, api)
                restarted.open(target)
                val fresh = restarted.ready()
                assertFalse(fresh.draft.pending)
                assertTrue(fresh.draft.body.isBlank())
                restarted.edit(draft); restarted.send()
                assertEquals(1, writes)
                assertEquals(pending, store.records.attempts.single())
            }
        }
    }

    @Test fun delayedProofOnlyNavigatesAnUninterruptedReadingSession() = runTest {
        val topic = Topic(TopicRef(2, "abc"), "小路")
        val target = Target(Operation.Reply, 1, topic.ref)
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid22><div class=k_flr_body>旧楼</div></div>"
        val after = before + """<div class=k_flr id=pid23><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>山间的雾散了</div></div>"""
        for (change in listOf("none", "scroll", "return", "compose", "account")) {
            val store = Store()
            var writes = 0
            var jumps = 0
            var session = ReadingSession(Destination(topic, PageKey.Read(topic.ref)), Recording.Normal)
            val engine = MockEngine { req -> when {
                req.method == HttpMethod.Post -> { writes++; throw IOException("lost") }
                req.url.encodedPath == "/post.php" -> respond(form)
                else -> respond(before)
            } }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val library = Library(backgroundScope, store) { fail() }
                val composer = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), api,
                    { fail() }, { fail() }, readingSession = { session }) { _, link, _, _ ->
                    assertEquals(PostId.Reply(23), link?.post); jumps++
                }
                api.trace.start()
                composer.open(target); composer.edit(composer.ready().draft.copy(body = "山间的雾散了", category = "2"))
                composer.send(); composer.awaitBackgroundResult()
                when (change) {
                    "scroll" -> session.userMoved()
                    "return" -> session = ReadingSession(session.destination, Recording.Returning)
                    "compose" -> { composer.open(target); composer.edit(composer.ready().draft.copy(body = "另一篇新内容")) }
                    "account" -> api.bindOwner(72)
                }
                val page = ForumParser.parse(PageKey.Read(topic.ref), after) as ForumPage.Reading
                val result = matchReading(store.records.attempts, page, 71, after).single()
                library.resolve(listOf(result))
                val saved = store.records.historyOfActions.single()
                repeat(2) { composer.replyResolved(saved, requireNotNull(result.reply)) }
                assertEquals(if (change == "none") 1 else 0, jumps, change)
                if (change == "compose") assertEquals("另一篇新内容", composer.state.value?.draft?.body)
                assertEquals(1, writes)
                if (change == "account") assertNull(api.trace.summary())
                else {
                    val report = assertNotNull(api.trace.summary())
                    assertContains(report, when (change) {
                        "scroll" -> "滚动后抑制定位"
                        "return" -> "离开后抑制定位"
                        "compose" -> "新创作抑制定位"
                        else -> "阅读会话一致"
                    })
                    assertFalse("进入视口" in report)
                }
            }
        }
    }

    @Test fun roundThreeEditsNeverConsumeTheOriginalReplyProof() = runTest {
        val topic = TopicRef(2, "abc")
        val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(33), 2)
        val store = Store()
        val header = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid32><div class=k_flr_body>旧楼</div></div>"
        val versions = listOf("山顶原来的文字", "第一次修正文字", "第二次修正文字", "山顶原来的文字")
        var sent = 0
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> {
                assertEquals("/post.php", req.url.encodedPath)
                when (++sent) {
                    2 -> respond("<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc#pid33'>")
                    4 -> respond(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>编辑成功</div></div>")
                    else -> throw IOException("lost")
                }
            }
            req.url.encodedPath == "/post.php" -> respond(if (sent > 0) editExample.replace(versions.first(), versions[sent - 1])
                else newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2"))
            else -> {
                assertEquals("/read.php", req.url.encodedPath)
                respond(header + if (sent == 0) "" else """<div class=k_flr id=pid33><div class=k_flr_no data-no=2></div>
                    <a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a><div class=k_flr_body>${versions[sent-1]}</div></div>""")
            }
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            for ((index, body) in versions.withIndex()) {
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
                val editor = backgroundScope.editor(store, api)
                editor.open(if (index == 0) Target(Operation.Reply, 1, topic) else edit)
                editor.edit(editor.ready().draft.copy(body = body, category = "2"))
                editor.send(); editor.send()
                editor.state.first { it == null || !it.sending }
                assertEquals(index + 1, sent)
                assertTrue(store.records.attempts.isEmpty(), "pending after version $index")
                assertEquals(index + 1, store.records.historyOfActions.size)
                assertEquals(listOf("2/33"), store.records.historyOfActions.mapNotNull { it.evidenceId })
                assertEquals(if (index in 1..2) ResultState.Satisfied else ResultState.Completed, store.records.historyOfActions.first().state)
            }
        }
    }

    @Test fun roundThreeLostImagesCannotStealTheFirstVisiblePost() = runTest {
        val topic = TopicRef(2, "abc")
        val target = Target(Operation.Reply, 1, topic)
        val draft = Draft(target, body = "补图", category = "2", files = 1)
        val store = Store()
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        fun post(id: Int) = """<div class=k_flr id=pid$id><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>补图<img data-aid=$id src='attachment/$id.png'></div></div>"""
        var sent = 0
        val exchanges = mutableListOf<String>()
        val engine = MockEngine { req ->
            exchanges += req.method.value + req.url.encodedPath
            when {
            req.method == HttpMethod.Post -> { sent++; throw IOException("lost") }
            req.url.encodedPath == "/post.php" -> respond(form)
            else -> respond(if (sent == 2) before + post(82) else before)
        } }
        fun extras(n: Int) = Extras(uploads = listOf(Upload("png", byteArrayOf(n.toByte()))))
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            for (index in 1..2) {
                val library = Library(backgroundScope, store) { fail() }
                api.recoveryRows = { library.data.value.attempts.filter { it.state == ResultState.Checking } }
                val editor = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), api, { fail() }, { fail() })
                editor.open(target); editor.ready(); editor.edit(draft, extras(index)); editor.send(); editor.send()
                editor.awaitBackgroundResult()
                assertEquals(ResultState.Checking, store.records.attempts.last().state)
                library.archive(store.records.attempts); library.awaitWrites(); editor.close()
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
                assertTrue(store.records.historyOfActions.isEmpty())
                assertTrue(store.records.attempts.single { it.blocks(draft, extras(index)) }.archived)
            }
            assertEquals(List(2) { listOf("GET/post.php", "GET/read.php", "POST/post.php", "GET/read.php") }.flatten(),
                exchanges)
            fun matches(rows: List<Attempt>, ids: List<Int>): List<Resolution> {
                val html = before + ids.joinToString("") { post(it) }
                return matchReading(rows, ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading, 71, html)
            }
            val rows = store.records.attempts
            val bound = rows.mapIndexed { i, row -> row.copy(replyCheck = row.replyCheck!!.copy(issued = listOf(82L + i))) }
            for (ids in listOf(listOf(82), listOf(83), listOf(82,83), listOf(83,82))) {
                assertTrue(matches(rows, ids).isEmpty())
                assertEquals(ids.map { "2/$it" }.toSet(), matches(bound, ids).map { it.proof }.toSet())
            }
            assertEquals(ResultState.Partial, matches(rows.take(1), listOf(82)).single().state)
            val partial = rows.first().copy(state = ResultState.Partial, evidenceId = "2/82")
            val saved = AccountData(1, historyOfActions = listOf(partial))
            assertEquals(partial, saved.duplicate(draft, extras(1)))
            assertNull(saved.duplicate(draft, extras(2)))
            assertTrue(matches(rows.takeLast(1) + partial, listOf(82)).isEmpty())
            assertEquals("2/83", matches(rows.takeLast(1) + partial, listOf(82, 83)).single().proof)
            assertTrue(matches(bound.map { it.copy(replyCheck = it.replyCheck!!.copy(issued = listOf(82))) }, listOf(82)).isEmpty())
        }
    }

    @Test fun failedDispatchSaveMustNotLeaveAnUnsentDraftBlockedUntilRestart() = runTest {
        val store = Store().apply { failDispatchSave = true }
        val library = Library(backgroundScope, store) { fail() }
        val row = Attempt("stopped", target, note, origin = "1.2.1")
        assertEquals(Problem.Storage, assertFailsWith<ForumFailure> { library.begin(row, note) }.problem)
        assertEquals(note, store.records.drafts.single())
        assertNull(library.data.value.duplicate(note, Extras()))
        assertEquals(ResultState.NotSent, store.records.historyOfActions.single().state)
        store.failDispatchSave = false
        library.begin(row.copy(id = "sent"), note)
        assertEquals("sent", store.records.attempts.single().id)
        assertTrue(store.records.drafts.isEmpty())
    }

    @Test fun roundThreeClaimPeriodMustSurviveRestartAndRequireFreshEligibility() = runTest {
        fun page(day: String) = growthExample.replace("每日奖励", "每日奖励（领取周期：$day）")
        val store = Store()
        var day = "2026-12-26"
        var writes = 0
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/kf_growup.php", req.url.encodedPath)
            if (req.url.parameters["ok"] == null) respond(page(day)) else { writes++; respond("未知") }
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            fun target() = CommunityPages.parse(CommunityRoute(Section.Growth), page(day), 71).rows.flatMap { it.actions }.single { it.operation == Operation.Claim }
            val first = backgroundScope.editor(store, api)
            first.open(target()); first.ready(); first.send(true); first.awaitBackgroundResult()
            assertEquals(1, writes)
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            assertTrue(store.records.riskFor(Draft(target()), Extras()))
            assertTrue(store.records.claimBlocked(target()))
            val yesterday = target()
            val again = backgroundScope.editor(store, api)
            val requests = engine.requestHistory.size
            again.open(yesterday); again.send(true, newIntent = true)
            assertNull(again.state.value)
            assertEquals(requests, engine.requestHistory.size)
            day = "2026-12-27"
            assertFalse(store.records.riskFor(Draft(target()), Extras()))
            assertFalse(store.records.claimBlocked(target()))
            val legacy = store.records.attempts.single().copy(target = Target(Operation.Claim))
            assertTrue(legacy.risk(Draft(target()), Extras()))
            assertTrue(store.records.riskFor(Draft(target().copy(rewardPeriod = RewardPeriod(72, day))), Extras()))
            for (bad in listOf("2026-02-29", "2026-13-01", "2026-00-00", "明天")) {
                day = bad
                assertNull(target().rewardPeriod)
                assertTrue(store.records.riskFor(Draft(target()), Extras()))
            }
            day = "2026-12-27"
            val next = backgroundScope.editor(store, api)
            next.open(target()); next.ready(); day = "2026-12-28"; next.send(true)
            assertIs<Receipt.Rejected>(next.ready().receipt)
            assertEquals(1, writes)
            assertEquals(ResultState.Unverifiable, store.records.attempts.single().state)
        }
    }

    @Test fun archivedUploadRejectsIdenticalReselectionButSendsDifferentBytesExactlyOnce() = runTest {
        val topic = TopicRef(2, "abc")
        val target = Target(Operation.Reply, 1, topic)
        val draft = Draft(target, body = "补图", category = "2", files = 1)
        val store = Store()
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>" +
            "<div class=k_flr id=pid81><div class=k_flr_body>旧楼</div></div>"
        val posted = """<div class=k_flr id=pid82><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>补图<img data-aid=7 src='attachment/b.png'></div></div>"""
        var writes = 0
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> {
                writes++
                if (writes == 1) respond("未取得回执") else respond(viewerMenu +
                    "<div class=k_msgbox><div class=k_msgbox_txt>回复成功</div><i data-aid=7></i></div>")
            }
            req.url.encodedPath == "/post.php" -> respond(form)
            else -> respond(if (writes == 2) before + posted else before)
        } }
        fun input(n: Byte) = Extras(uploads = listOf(Upload("png", byteArrayOf(1, n))))
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { client ->
            client.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val composer = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), client, { fail() }, { fail() })
            composer.open(target)
            composer.ready()
            composer.edit(draft, input(1))
            composer.send()
            composer.send()
            composer.awaitBackgroundResult()
            assertEquals(ResultState.Checking, store.records.attempts.single().state)
            library.archive(store.records.attempts)
            library.awaitWrites()
            composer.close()
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            val restarted = backgroundScope.editor(store, client)
            restarted.open(target)
            restarted.ready()
            restarted.edit(draft, input(1))
            restarted.send()
            assertFalse(restarted.state.value!!.sending)
            assertEquals(1, writes)
            restarted.edit(draft, input(2))
            restarted.send()
            restarted.send()
            restarted.state.first { it == null || !it.sending }
            assertEquals(2, writes)
            assertEquals(ResultState.Completed, store.records.historyOfActions.single().state)
            assertTrue(store.records.attempts.single().archived)
            assertTrue(store.records.attempts.single().blocks(draft, input(1)))
        }
    }

    @Test fun orderedContentIncludesPureImagesAndOriginalAttachmentDecisions() {
        val draft = Draft(Target(Operation.Edit, 1, TopicRef(2,"abc"), MemberRef(71), PostId.Reply(33)), files = 2, originals = listOf(7, 9))
        val input = Extras(uploads = listOf(Upload("png", byteArrayOf(1)), Upload("png", byteArrayOf(2))))
        val row = Attempt("id", draft.target, draft, digest = draft.intentDigest(input, "id"))
        assertTrue(row.blocks(draft, input))
        assertFalse(row.blocks(draft, input.copy(uploads = input.uploads.reversed())))
        assertFalse(row.blocks(draft.copy(removed = setOf(7)), input))
        assertFalse(row.blocks(draft.copy(target = draft.target.copy(topic = TopicRef(3,"abc"))), input))
        assertTrue(row.copy(digest = null).blocks(draft, input.copy(uploads = input.uploads.reversed())))
        assertFalse(row.copy(digest = null).blocks(draft.copy(files = 1), input.copy(uploads = input.uploads.take(1))))
    }

    @Test fun legacyRoundTripDoesNotLockAnEntireBusiness() = runTest {
        val topic = TopicRef(2, "abc")
        val transfer = Target(Operation.Transfer)
        val buy = Target(Operation.Buy, topic = topic)
        val claim = Target(Operation.Claim)
        val illustrated = Draft(Target(Operation.Reply, 1, topic), body = "山景[img]https://example.org/p.jpg[/img]")
        val old = AccountData(1, drafts = listOf(Draft(transfer), note, Draft(buy), illustrated, Draft(claim)).map { it.copy(pending = true) })
        val store = Store().apply { records = Json.decodeFromString<AccountData>(Json.encodeToString(old)).migrateDrafts() }
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/hack.php", request.url.encodedPath)
            respond(bankExample)
        }
        api(engine).use { client ->
            val first = Library(backgroundScope, store) { fail() }
            first.awaitWrites()
            assertEquals(5, first.data.value.attempts.size)
            assertTrue(engine.requestHistory.isEmpty())
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            val restarted = backgroundScope.editor(store, client)
            restarted.open(transfer)
            assertFalse(restarted.ready().draft.pending)
            assertEquals(5, store.records.operations.size)
            assertTrue(store.records.attempts.all { it.archived })
            val locked = listOf(Draft(transfer, recipient = "另一个人"), Draft(buy.copy(post = PostId.Reply(23), floor = 2)), Draft(claim))
                .filter { draft -> store.records.attempts.any { it.blocks(draft) } }
            assertEquals(emptyList(), locked)
        }
    }

    @Test fun reopeningGuardedFloorsCannotShowAnotherSheetOrSpendRecoveryReads() = runTest {
        val buy = Target(Operation.Buy, topic = TopicRef(2, "abc"), post = PostId.Original, floor = 0)
        for (state in listOf(ResultState.Checking, ResultState.Unverifiable, ResultState.Refresh, ResultState.Completed, ResultState.Satisfied)) {
            val row = Attempt("previous", buy, price = 10, origin = "1.2.1", state = state,
                paid = state == ResultState.Refresh || state == ResultState.Completed, archived = true,
                checks = if (state == ResultState.Checking) 1 else 3)
            val store = Store().apply { records = AccountData(1, attempts = listOf(row)).replaceRecord(row, row) }
            val engine = MockEngine { respond(buyExample) }
            api(engine).use { client ->
                val library = Library(backgroundScope, store) { fail() }
                val editor = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), client, { fail() }, { fail() })
                val same = buy.copy(topic = TopicRef(2, "rotated"), page = 2)
                repeat(2) { editor.open(same); editor.send(true, newIntent = true) }
                assertNull(editor.state.value, state.name)
                assertTrue(engine.requestHistory.isEmpty())
                assertFailsWith<ForumFailure> { library.begin(Attempt("again", same), Draft(same), acknowledged = true) }
                assertEquals(row, store.records.operations.single())
                val other = buy.copy(post = PostId.Reply(50), floor = 2)
                library.begin(Attempt("other", other), Draft(other))
                assertEquals(2, store.records.operations.size)
            }
        }
    }

    @Test fun restoringAnUncertainPurchaseOnlyReadsTheOriginalFloorAndCannotReplayPayment() = runTest {
        val buy = Target(Operation.Buy, topic = TopicRef(2, "abc"), post = PostId.Original, floor = 0)
        val marker = Draft(buy, pending = true)
        val store = Store().apply { records = AccountData(1, drafts = listOf(marker)).migrateDrafts() }
        var html = buyExample
        val engine = MockEngine { request ->
            assertEquals("/read.php", request.url.encodedPath)
            assertEquals(HttpMethod.Get, request.method)
            respond(html)
        }
        val clock = object : kotlin.time.Clock {
            @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
            override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime)
        }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { client ->
            client.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val editor = Composer(backgroundScope, library, repo, client, { fail() }, { fail() })
            val loaded = CompletableDeferred<ForumPage.Reading>()
            OperationRecovery(backgroundScope, library, client, repo, { false }, { fail() }) { loaded.complete(it) }
            library.data.first { it.attempts.any { row -> row.checks == 1 && !row.checkingNow } }
            assertFalse(loaded.isCompleted)
            assertNull(editor.state.value)
            assertEquals(1, engine.requestHistory.size)
            html = buyExample.substringBefore("<input type=button") + "</legend>可读的新段落</fieldset></div></div>"
            val unlocked = loaded.await()
            assertNull(unlocked.posts.single().controls.price)
            assertEquals(ResultState.Satisfied, store.records.historyOfActions.single().state)
            editor.open(buy); editor.send(accepted = true)
            assertNull(editor.state.value)
            assertEquals(2, engine.requestHistory.size)
            assertEquals(unlocked, repo.pages(PageKey.Read(requireNotNull(buy.topic))).first())
            assertTrue(store.records.drafts.isEmpty())
        }
    }

    @Test fun aRestoredEditAndAChangedServerVersionEachRequireTheirOwnComparison() = runTest {
        val edit = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
        val draft = Draft(edit, body = "手机上改过的文字", category = "2")
        val store = Store().apply { records = AccountData(1, drafts = listOf(draft)) }
        var page = editExample
        var submissions = 0
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) { submissions++; respond("已接收") } else respond(page)
        }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            editor.open(edit)
            val first = editor.ready()
            assertTrue(first.checkCurrent)
            assertEquals(draft, first.draft)
            editor.send(); assertEquals(1, engine.requestHistory.size)
            val before = assertNotNull(first.defaults)
            editor.compared(before)
            page = editExample.replace("山顶原来的文字", "另一台设备修改的版本")
            editor.send()
            assertIs<Receipt.Rejected>(editor.ready().receipt)
            assertEquals(0, submissions)
            editor.prepare()
            val after = editor.ready()
            assertEquals(draft, after.draft)
            val latest = assertNotNull(after.defaults)
            assertEquals("另一台设备修改的版本", latest.draft.body)
            editor.compared(before); editor.send()
            assertTrue(editor.ready().checkCurrent)
            assertEquals(0, submissions)
            assertEquals(listOf(draft), store.records.drafts)
            editor.compared(latest); editor.send()
            editor.awaitBackgroundResult()
            assertEquals(ResultState.Checking, store.records.attempts.single().state)
            assertEquals(1, submissions)
        }
    }

    @Test fun searchRetryDistinguishesAnInterruptedNextPageFromARefreshWithOldRows() = runTest {
        val store = Store()
        val query = ForumQuery("星空")
        var posts = 0
        val engine = MockEngine { request -> when {
            request.url.encodedPath == "/index.php" -> respond(searchExample)
            request.method == HttpMethod.Post && ++posts == 1 -> respond(resultExample.replace("sf=abc", "sf=abc&spid=42"))
            request.url.encodedPath == "/read.php" && request.url.parameters["spid"] == "42" -> respond("", HttpStatusCode.Forbidden)
            else -> throw IOException("offline")
        } }
        api(engine).use { client ->
            val frame = CommunityFrame(1, CommunityRoute(Section.Results), Navigation(), backgroundScope,
                ForumRepository(backgroundScope, store, { fail() }), Library(backgroundScope, store) {}, client) { fail() }
            frame.remote(query)
            val rows = assertNotNull(frame.state.first { !it.loading }.page)
            val next = assertNotNull(rows.searchNext)
            suspend fun failedLookup() {
                val original = frame.state.value
                val entry = rows.rows.single()
                var warning: Problem? = null
                frame.resolve(assertNotNull(entry.topic), assertNotNull(entry.reply), { warning = it }) { fail() }
                assertEquals(original, frame.state.first { !it.loading })
                assertEquals(Problem.Denied, warning)
                assertEquals(1, posts)
            }
            failedLookup()
            frame.remote(query, next)
            assertSame(next, frame.state.first { !it.loading }.failedPage)
            failedLookup()
            frame.remote(query)
            val failed = frame.state.first { !it.loading }
            assertSame(rows, failed.page)
            assertEquals(Problem.Offline, failed.issue)
            assertNull(failed.failedPage)
            assertEquals(2, posts)
        }
    }

    @Test fun stoppingASearchNeverOpensAnEditorLocksOrReplays() = runTest {
        val store = Store()
        val gate = CompletableDeferred<Unit>()
        var submissions = 0
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) { submissions++; gate.complete(Unit); awaitCancellation() }
            respond(searchExample)
        }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            val query = Target(Operation.Search)
            editor.open(query)
            assertNull(editor.state.value)
            val request = backgroundScope.launch { client.search(ForumQuery("检索")) }
            gate.await()
            request.cancelAndJoin()
            assertTrue(store.records.drafts.isEmpty())
            assertEquals(1, submissions)
            assertEquals(0, store.invalidations)
        }
    }

    @Test fun delayedFormNeverErasesTypingAndSaveFailureKeepsEditorOpen() = runTest {
        val gate = CompletableDeferred<Unit>()
        val store = Store()
        val engine = MockEngine { gate.await(); respond(mailExample) }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            editor.open(target)
            // The virtual 550 ms timer may run before the response on the real HTTP dispatcher.
            store.full = true
            editor.edit(note.copy(recipient = ""))
            gate.complete(Unit)
            val input = editor.ready().draft
            assertEquals(note, input)
            editor.edit(note.copy(body = "换个地方")); editor.close()
            assertTrue(editor.state.value!!.saveIssue)
            assertTrue(store.records.drafts.isEmpty())
            store.full = false
            editor.close()
            assertNull(editor.state.value)
            assertEquals("换个地方", store.records.drafts.single().body)
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun diskFullBeforeNetworkNeverSendsAndNeverDeletesThePreviousDraft() = runTest {
        val engine = MockEngine { respond(mailExample) }
        val store = Store().apply { records = AccountData(1, drafts = listOf(note)) }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            editor.open(target); assertEquals(note, editor.ready().draft)
            store.full = true
            editor.edit(note.copy(body = "新草稿")); editor.send()
            assertEquals(Problem.Storage, editor.ready().issue)
            assertEquals(note, store.records.drafts.single())
            assertEquals(listOf("write", "scout"), engine.requestHistory.map { it.url.parameters["action"] })
            assertTrue(engine.requestHistory.all { it.method == HttpMethod.Get })
            assertEquals(0, store.invalidations)
        }
    }

    @Test fun timeoutAndDoubleTapLeaveOneDurableLockEvenWhenWritingAnotherMessage() = runTest {
        val store = Store()
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        var posted = 0
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) {
                posted++
                entered.complete(Unit); release.await()
                throw IOException("simulated timeout")
            }
            respond(mailExample)
        }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            editor.open(target); editor.ready(); editor.edit(note); editor.send(); editor.send()
            entered.await()
            assertEquals(note, store.records.attempts.single().creation)
            assertTrue(store.records.drafts.isEmpty())
            editor.close(); editor.edit(note.copy(body = "重复")); editor.flush()
            assertTrue(editor.state.value!!.sending)
            release.complete(Unit)
            editor.awaitBackgroundResult()
            assertEquals(0, store.invalidations)
            editor.close()
            val restored = backgroundScope.editor(store, client)
            restored.send(); restored.prepare(); restored.close(); restored.remove(note)
            assertEquals(note, store.records.attempts.single().creation)
            assertEquals(1, posted)
            restored.open(target)
            assertTrue(restored.ready().draft.body.isEmpty())
            restored.edit(note); restored.send()
            assertEquals(1, posted)
            restored.close(); restored.remove(note); restored.state.first { it == null }
            assertEquals(note, store.records.attempts.single().creation)
            assertTrue(store.records.drafts.isEmpty())
        }
    }

    @Test fun explicitDenialKeepsTextAndRequiresNewFormButExpirationLocksTheAttempt() = runTest {
        val store = Store()
        var posted = 0
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Get) respond(mailExample)
            else if (++posted == 1) respond("操作频繁") else respond("<form name=login></form>")
        }
        val expired = CompletableDeferred<Unit>()
        var time = 10_000L
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(time) }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { client ->
            client.bindOwner(71)
            val editor = backgroundScope.editor(store, client) { expired.complete(Unit) }
            editor.open(target); editor.ready(); editor.edit(note); editor.send()
            assertEquals(Problem.Busy, assertIs<Receipt.Rejected>(editor.ready().receipt).problem)
            assertEquals(note, store.records.drafts.single())
            editor.send(); assertEquals(1, posted)
            editor.prepare(); editor.ready(); editor.send()
            assertEquals(Problem.Busy, assertIs<Receipt.Rejected>(editor.ready().receipt).problem)
            assertEquals(1, posted)
            assertEquals(note, store.records.drafts.single())
            assertTrue(client.cooldown > 0)
            time += client.cooldown
            editor.prepare(); editor.ready(); editor.send(); expired.await()
            assertEquals(2, posted)
            assertEquals(note, store.records.attempts.single().creation)
            assertTrue(store.records.drafts.isEmpty())
            assertEquals(0, store.invalidations)
        }
    }

    @Test fun transferNeedsConsentAndMarkerContainsNoRecipientAmountOrMemo() = runTest {
        val store = Store()
        val engine = MockEngine { request -> if (request.method == HttpMethod.Get) respond(bankExample) else respond("处理中") }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            val transfer = Target(Operation.Transfer)
            editor.open(transfer); editor.ready()
            editor.edit(Draft(transfer, recipient = "小川", body = "示例留言"), Extras(amount = "1.2"))
            editor.send(); editor.flush()
            assertTrue(store.records.drafts.isEmpty()); assertEquals(1, engine.requestHistory.size)
            editor.send(accepted = true)
            editor.awaitBackgroundResult()
            assertContains(editor.message.value.orEmpty(), "转账结果未核实")
            assertTrue(store.records.drafts.isEmpty())
            assertNull(store.records.attempts.single().creation)
            assertEquals(transfer, store.records.attempts.single().target)
            assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
        }
    }

    @Test fun legacyLocksDoNotDisplaceEditableTextOrUnlockMissingPurchaseData() {
        val buy = Target(Operation.Buy, topic = TopicRef(2, "abc"))
        val old = AccountData(1, drafts = listOf(note, note.copy(pending = true, files = 2), Draft(buy, pending = true),
            Draft(Target(Operation.Search), pending = true), Draft(Target(Operation.Profile))))
        val data = old.migrateDrafts()
        assertEquals(data, data.migrateDrafts())
        assertEquals(listOf(note), data.drafts)
        assertEquals(2, data.attempts.size)
        assertEquals(2, data.attempts.first().creation?.files)
        val another = Draft(buy.copy(floor = 2, post = PostId.Reply(42)))
        assertFalse(data.attempts.last().blocks(another))
        assertTrue(data.riskFor(another, Extras()))
        assertFalse(data.attempts.last().covers(buy.copy(topic = TopicRef(5, "abc"))))
        assertNull(data.attempts.last().price)
    }

    @Test fun acceptedMessageWithDiskFailureNeverTurnsIntoARetry() = runTest {
        val store = Store()
        var sent = 0
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Get) respond(mailExample) else {
                sent++; store.full = true
                respond(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>短消息发送成功</div></div>")
            }
        }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            editor.open(target); editor.ready(); editor.edit(note); editor.send()
            editor.state.first { it == null }
            assertTrue(editor.message.value.orEmpty().contains("受理"))
            assertTrue(editor.message.value.orEmpty().contains("本机操作记录未更新"))
            assertTrue(store.records.drafts.isEmpty())
            store.full = false
            editor.open(target); assertFalse(editor.ready().draft.pending); editor.edit(note); editor.send()
            assertEquals(1, sent)
        }
    }

    @Test fun paidReceiptSurvivesFailedReadRestartAndDoubleTapWithoutRepaying() = runTest {
        val target = Target(Operation.Buy, topic = TopicRef(2, "abc"), post = PostId.Original, floor = 0)
        val store = Store()
        var payments = 0
        var reads = 0
        var available = false
        val engine = MockEngine { req -> when (req.url.encodedPath) {
            "/hack.php" -> respond(bankExample)
            "/read.php" -> {
                reads++ // MockEngine omits throwing handlers from requestHistory.
                when {
                    payments == 0 -> respond(buyExample)
                    available -> respond(buyExample.substringBefore("<input type=button") + "</legend>路线已解锁</fieldset></div></div>")
                    else -> throw IOException("simulated interruption")
                }
            }
            "/job.php" -> {
                payments++
                assertEquals(10, store.records.attempts.single().price)
                respond(viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>购买成功！</div></div>")
            }
            else -> fail()
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val editor = backgroundScope.editor(store, api)
            editor.open(target); editor.ready(); editor.send(true); editor.send(true)
            editor.awaitBackgroundResult()
            assertContains(editor.message.value.orEmpty(), "已付款")
            assertEquals(3, reads)
            assertTrue(store.records.attempts.isEmpty())
            assertTrue(store.records.historyOfActions.single().paid)
            assertTrue(store.records.drafts.isEmpty())
            editor.close()
            store.records = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).let {
                it.copy(historyOfActions = it.historyOfActions.map { row -> row.copy(nextAt = 0) })
            }
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val next = Composer(backgroundScope, library, repo, api, { fail() }, { fail() })
            next.open(target); next.send(true)
            assertNull(next.state.value)
            assertEquals(3, reads)
            available = true
            val loaded = CompletableDeferred<ForumPage.Reading>()
            OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }) { loaded.complete(it) }
            assertNull(loaded.await().posts.single().controls.price)
            next.open(target); next.send(true)
            assertNull(next.state.value)
            assertEquals(ResultState.Completed, store.records.historyOfActions.single().state)
            assertTrue(store.records.historyOfActions.single().paid)
            assertEquals(1, payments)
            assertTrue(store.records.attempts.isEmpty())
            assertEquals(4, reads)
        }
    }

    @Test fun replyRecoverySurvivesRestartAndReconnectWithoutAnotherGesture() = runTest {
        val topic = TopicRef(2, "abc")
        val target = Target(Operation.Reply, 1, topic)
        val draft = Draft(target, body = "傍晚的树林。\n[img]https://example.org/tree.png[/img]", category = "2")
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val head = viewerMenu + "<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>"
        val old = head + "<div class=k_flr id=pid40><div class=k_flr_body>旧楼</div></div>"
        val row = """<div class=k_flr id=pid41><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
            <div class=k_flr_body>傍晚的树林。<br><img src='https://example.org/tree.png'></div></div>"""
        val store = Store()
        var writes = 0
        var reads = 0
        var available = false
        val engine = MockEngine { request -> when {
            request.method == HttpMethod.Post -> {
                assertEquals(draft, store.records.attempts.single().creation)
                writes++
                respond("<meta http-equiv=refresh content='0;url=read.php?tid=2&amp;sf=abc#a'>")
            }
            request.url.encodedPath == "/post.php" -> respond(form)
            request.url.encodedPath == "/read.php" -> {
                reads++
                if (writes > 0 && !available) throw IOException("offline")
                respond(if (available) old + row else old)
            }
            else -> fail()
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { client ->
            client.bindOwner(71)
            val editor = backgroundScope.editor(store, client)
            editor.open(target); editor.ready(); editor.edit(draft); editor.send()
            editor.awaitBackgroundResult()
            assertTrue(store.records.drafts.isEmpty())
            val saved = store.records.attempts.single()
            assertEquals(PostId.Reply(40), saved.replyCheck?.last)
            editor.close()
            store.records = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).copy(attempts = listOf(saved.copy(nextAt = 0)))
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val next = Composer(backgroundScope, library, repo, client, { fail() }, { fail() })
            val worker = OperationRecovery(backgroundScope, library, client, repo, { false }, { fail() }, next::replyResolved) {}
            assertEquals(2, reads)
            library.data.first { it.attempts.any { row -> row.checks == 1 && !row.checkingNow } }
            assertNull(next.state.value)
            assertEquals(3, reads)
            assertEquals(draft, store.records.attempts.single().creation)
            client.bindOwner(72)
            assertFailsWith<ForumFailure> { client.checkReply(draft, requireNotNull(saved.replyCheck)) }
            assertEquals(3, reads)
            client.bindOwner(71)
            available = true
            store.records = store.records.copy(attempts = store.records.attempts.map { it.copy(nextAt = 0) })
            library.reload(); library.awaitWrites()
            worker.connected(); worker.connected()
            library.data.first { it.historyOfActions.any { row -> row.evidenceId == "2/41" } }
            assertNull(next.state.value)
            assertEquals(4, reads)
            assertEquals(1, writes)
            assertTrue(store.records.attempts.isEmpty())
            assertTrue(store.records.drafts.isEmpty())
        }
    }
}
