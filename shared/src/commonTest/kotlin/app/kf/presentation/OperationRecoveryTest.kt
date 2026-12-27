package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.serialization.json.Json
import kotlin.test.*
import kotlin.time.Duration.Companion.seconds

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class OperationRecoveryTest {
    private val editTarget = Target(Operation.Edit, 1, TopicRef(2, "abc"), MemberRef(71), PostId.Reply(33), 2)
    private val edited = Draft(editTarget, body = "补上山路的照片", originals = listOf(5, 6), removed = setOf(5), files = 2)
    private val uploadProof = EditCheck(listOf("png", "jpg"), listOf(7L, 8L), receipt = true)
    private fun image(id: Int, extension: String = "png") = "<img data-aid=$id src='attachment/photo.$extension'>"
    private fun editedPage(content: String) = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
        <div class=k_flr id=pid33><div class=k_flr_no data-no=2></div><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
        <div class=k_flr_body>$content</div></div>"""

    private val editNote = "[ 此帖被甲在2026-03-08 17:32重新编辑 ]"
    private val editFooter = "<div id=edit33 style='color:gray'>$editNote</div>"

    @Test fun roundSixKeepOriginalsIgnoreOnlyTheAuthorsSeparateFooter() {
        val words = "山顶现在能看清了"
        val draft = Draft(editTarget, " ", "$words [attachment=6] [attachment=8]", originals = listOf(6, 8))
        val a = "<img src='attachment/a.png'>"
        val b = "<img src='attachment/b.png'>"
        fun match(body: String, footer: String = editFooter, value: Draft = draft) =
            (ForumParser.parse(PageKey.Read(topic), editedPage(body + footer)) as ForumPage.Reading).matchEdit(value, 71, emptyMap())
        val found = assertNotNull(match(words + a + b))
        assertEquals(Block.Text(editNote), found.post.content.last())
        assertFalse(found.body.bound)
        assertContains(assertNotNull(found.partial(0, edit = true)), "原附件")
        assertTrue(assertNotNull(match(words + image(6) + image(8).replace("photo.", "other."))).body.bound)
        assertNull(match(words + image(6) + image(8)), "one source must not occupy two original slots")
        for (bad in listOf(a + a, b, a + image(8), image(6) + b, image(8) + image(6), image(6) + image(7),
            a + b.replace("<img", "<img data-aid=0"), a + b.replace("attachment/", "https://example.org/"))) {
            assertNull(match(words + bad), bad)
        }
        assertNull(match(words + a + b, editFooter.replace("甲", "乙")))
        assertNull(match(words + a + b, editFooter + "附言"))
        assertNull(match(words + a + b, value = draft.copy(removed = setOf(6))))
        assertNull(match(words + a + b, value = draft.copy(target = editTarget.copy(floor = 3))))
        assertNull(match(words + a + b, value = draft.copy(target = editTarget.copy(member = MemberRef(72)))))
        assertNull(match("旧正文$a$b"))
    }

    @Test fun roundSixKeepLateChecksCannotReplaceANewerPartialEditOrOwnTheReply() = runTest {
        val draft = Draft(editTarget, body = "旧版文字 [attachment=6]", originals = listOf(6))
        val first = Attempt("earlier", editTarget, draft, origin = "1.2.1", state = ResultState.Checking, editOrder = 1,
            editCheck = EditCheck(emptyList()))
        val current = first.copy(id = "latest", creation = draft.copy(body = "后来的文字 [attachment=6]"), editOrder = 2,
            state = ResultState.Partial, checksStopped = true)
        val proof = old.copy(id = "owner", evidenceId = "2/33", state = ResultState.Completed)
        val store = Store(AccountData(1, attempts = listOf(first), historyOfActions = listOf(current, proof)))
        val library = Library(backgroundScope, store) { fail() }
        library.awaitWrites()
        library.resolve(listOf(Resolution(first, ResultState.Satisfied, "旧文迟到")))
        val saved = store.records
        assertEquals(first, saved.attempts.singleOrNull())
        assertEquals(current, saved.historyOfActions.first())
        assertEquals(proof, saved.operations.single { it.ownsProof("2/33") })
        assertTrue(current.blocks(current.creation!!))
    }

    @Test fun roundSixKeepRestartHonorsOneRemainingRead() = lastEditRead(keepOnly = true)
    @Test fun locateEditedTextAfterRestartUsesOnlyTheRemainingReadForTheOriginalAccount() = lastEditRead(keepOnly = false)

    private fun lastEditRead(keepOnly: Boolean) = runTest {
        val draft = Draft(editTarget, " ", "晚霞中的村庄 [attachment=6]", originals = listOf(6), files = if (keepOnly) 0 else 1)
        val check = EditCheck(if (keepOnly) emptyList() else listOf("png"), receipt = true, awaitingBody = true)
        assertTrue(check.validFor(draft))
        val pending = Attempt("edit", editTarget, draft, state = ResultState.Partial, origin = "1.2.1", submittedAt = 1,
            editOrder = 1, checks = 2, editCheck = check)
        val legacy = Json.decodeFromString<EditCheck>("""{"extensions":["png"],"receipt":true}""")
        assertFalse(pending.copy(editCheck = legacy).awaitingEdit)
        assertFalse(pending.copy(editCheck = check.copy(receipt = false)).awaitingEdit)
        val store = Store(AccountData(1, historyOfActions = listOf(pending)))
        var reads = 0
        val updated = kotlinx.coroutines.CompletableDeferred<Unit>()
        for (owner in listOf(72L, 71L, 71L)) {
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
            val engine = MockEngine { req ->
                assertEquals(71L, owner)
                assertEquals(HttpMethod.Get, req.method)
                assertEquals(PageKey.Read(topic).address(), req.url.toString())
                reads++
                val extra = if (keepOnly) "" else "<img src='attachment/b.png'>"
                respond(editedPage("晚霞中的村庄<img src='attachment/a.png'>$extra$editFooter"))
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(owner)
                val library = Library(scope, store) { fail() }
                OperationRecovery(scope, library, api, ForumRepository(scope, store, { fail() }), { false }, { fail() },
                    { _, _ -> fail("edit must not navigate") }) { assertTrue(updated.complete(Unit)) }
                if (owner == 71L) updated.await()
                advanceTimeBy(600_000)
                scope.cancel()
                if (owner == 72L) assertEquals(pending, store.records.operations.single())
            }
        }
        val saved = store.records.operations.single()
        assertEquals(1, reads)
        assertEquals(3, saved.checks)
        assertContains(saved.reason, "原楼正文已核实")
        assertEquals(ResultState.Partial, saved.state)
        assertFalse(saved.editCheck!!.awaitingBody)
        assertTrue(saved.blocks(draft))
    }

    @Test fun locateEditedTextNeverTreatsMalformedOrRepeatedAttachmentsAsMissingIds() {
        val caption = "日落后的夜色"
        val draft = Draft(editTarget, " ", "$caption [attachment=6]", files = 1, originals = listOf(6))
        val original = "<img src='attachment/old.png'>"
        val photo = "<img src='attachment/new.png'>"
        for (issued in listOf(listOf(7L), emptyList())) {
            for (extra in listOf("data-aid=0", "data-aid=-1", "data-aid=''", "data-aid=abc", "duplicate")) {
                val second = if (extra == "duplicate") original else photo.replace("<img ", "<img $extra ")
                val page = ForumParser.parse(PageKey.Read(topic), editedPage(caption + original + second)) as ForumPage.Reading
                assertNull(page.matchEdit(draft, 71, emptyMap(), listOf("png"), issued), extra)
                assertEquals(2, page.posts.single().content.filterIsInstance<Block.Picture>().size)
            }
        }
    }

    @Test fun locateReplyAndEditUsingTextOnlyWhenEveryPhotoNumberIsAbsent() {
        val caption = "山间的落日"
        val first = "<img src='attachment/old.png'>"
        val second = "<img src='attachment/new.png'>"
        val draft = Draft(editTarget, " ", "$caption [attachment=6]", files = 1, originals = listOf(6))
        fun edit(body: String, content: Draft = draft) = (ForumParser.parse(PageKey.Read(topic), editedPage(body + editFooter))
            as ForumPage.Reading).matchEdit(content, 71, emptyMap(), listOf("png"), listOf(7))
        val match = assertNotNull(edit(caption + first + second))
        assertFalse(match.body.bound)
        assertContains(assertNotNull(match.partial(1, edit = true)), "原附件")
        for (body in listOf(first + second, caption + first + first, caption + first + image(8), caption + image(7) + second,
            caption + first + second.replace("png", "gif"), caption + first + second.replace("attachment/", "https://example.org/"),
            caption + first, caption + first + second + "补充")) assertNull(edit(body), body)
        assertNull(edit(first + second, draft.copy(body = "[attachment=6]")))
        assertNull(edit(caption + second, draft.copy(removed = setOf(6))))

        val photo = reply.copy(body = caption, files = 1)
        val row = old.copy(creation = photo, replyCheck = old.replyCheck!!.copy(extensions = listOf("png"), issued = listOf(7)))
        fun locate(body: String, current: Attempt = row, others: List<Attempt> = emptyList()): Resolution? {
            val html = text.substringBeforeLast("<div class=k_flr_body>") + "<div class=k_flr_body>$body</div></div>"
            return matchReading(listOf(current), ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading, 71, html,
                contenders = listOf(current) + others).singleOrNull()
        }
        assertEquals(ResultState.Partial, locate(caption + second)?.state)
        assertNull(locate(second, row.copy(creation = photo.copy(body = ""))))
        assertNull(locate(caption + image(8)))
        assertNull(locate(caption + second, others = listOf(row.copy(id = "other"))))
        assertEquals(ResultState.Completed, locate(caption + image(7))?.state)
    }

    @Test fun roundFiveSiteVisibleEditFooterIsNotPartOfTheSubmittedCaption() {
        val text = "山间的晚霞"
        val draft = Draft(editTarget, " ", "$text [attachment=6]", files = 1, originals = listOf(6))
        val photos = "<b></b><br><img src='attachment/old.png'><b></b><br><img src='attachment/new.png'>"
        fun page(footer: String) = ForumParser.parse(PageKey.Read(topic), editedPage("$text $photos$footer")) as ForumPage.Reading
        fun match(footer: String) = page(footer).matchEdit(draft, 71, emptyMap(), listOf("png"))
        val found = assertNotNull(match(editFooter))
        assertContains(assertNotNull(found.partial(1, edit = true)), "原楼正文已核实")
        assertFalse(found.body.bound)
        assertEquals(Block.Text(editNote), found.post.content.last())
        val reply = Draft(Target(Operation.Reply, 1, topic), body = text, files = 2)
        assertNull(found.post.matchBody(reply, emptyMap(), listOf("png", "png")))
        for (bad in listOf(editNote, editFooter.replace("甲", "乙"), editFooter.replace("17:32", "25:94"),
            editFooter.replace("03-08", "13-35"), editFooter.replace("id=edit33", ""), editFooter.replace("style=", "title="),
            editFooter.replace(editNote, "<span>$editNote</span>"), editFooter.replace(" ]", " 附言 ]"),
            "<div>$editFooter</div>", "$editFooter$editFooter", "附言$editFooter", "${editFooter}附言")) {
            assertNull(match(bad), bad)
        }
    }

    @Test fun roundFiveSiteArchivedEditCanOnlyRecoverTextAgainstItsProvenReply() = runTest {
        val target = Target(Operation.Reply, 1, topic)
        val old = Draft(target, "none", "山路上的新照片", files = 1)
        val proof = ReplyCheck(71, PageKey.Read(topic), PostId.Reply(32), extensions = listOf("png"))
        val reply = Attempt("r", target, old, state = ResultState.Partial, submittedAt = 1, origin = "1.2.1",
            checks = 3, archived = true, replyCheck = proof, evidenceId = "2/33")
        val text = old.body + "，也拍了一张晚霞。"
        val draft = Draft(editTarget, " ", "$text [attachment=6]", files = 1, originals = listOf(6))
        val extras = Extras(listOf(Upload("png", byteArrayOf(1, 2))))
        val row = Attempt("e", editTarget, draft, state = ResultState.Unverifiable, archived = true,
            editOrder = 1, origin = "1.2.1", submittedAt = 2, checkedAt = 3, checks = 2, digest = draft.intentDigest(extras, "e"))
        val before = AccountData(1, attempts = listOf(row), historyOfActions = listOf(reply))
        fun restart(data: AccountData) = Json.decodeFromString<AccountData>(Json.encodeToString(data)).migrateDrafts()
        val migrated = restart(before)
        val pending = migrated.attempts.single()
        assertEquals(ResultState.Checking, pending.state)
        assertEquals(2, pending.checks)
        assertTrue(pending.canRead() && pending.blocks(draft, extras))
        assertEquals(migrated, restart(migrated))
        for (bad in listOf(row.copy(checks = 3), row.copy(submittedAt = null), row.copy(editOrder = 0),
            row.copy(checksStopped = true), row.copy(superseded = true), row.copy(digest = null),
            row.copy(creation = draft.copy(body = "[attachment=6]")), row.copy(creation = draft.copy(removed = setOf(6))),
            row.copy(creation = draft.copy(body = old.body + " [attachment=6]")))) {
            assertEquals(bad, restart(before.copy(attempts = listOf(bad))).attempts.single())
        }
        for (bad in listOf(emptyList(), listOf(reply.copy(evidenceId = "2/34")), listOf(reply.copy(replyCheck = proof.copy(viewer = 72))),
            listOf(reply, reply.copy(id = "other")), listOf(reply, row.copy(id = "later", editOrder = 2, state = ResultState.Partial)))) {
            assertEquals(row, restart(before.copy(historyOfActions = bad)).attempts.single())
        }
        val first = "<b></b><br><img src='attachment/a.png'>"
        val second = "<b></b><br><img src='attachment/b.png'>"
        val html = editedPage("$text $first$second<div id=edit style='display:none'>本帖最后编辑时间</div>")
        fun match(source: String, uid: Long = 71, account: AccountData = migrated) = matchReading(listOf(pending),
            ForumParser.parse(PageKey.Read(topic), source) as ForumPage.Reading, uid, source, contenders = account.operations)
        assertTrue(match(html, 72).isEmpty())
        assertTrue(match(html, account = migrated.copy(historyOfActions = emptyList())).isEmpty())
        assertEquals(ResultState.Partial, match(html).single().state)
        val visible = editedPage("$text $first$second$editFooter")
        assertEquals(ResultState.Partial, match(visible).singleOrNull()?.state)
        assertTrue(match(visible.replace(editNote, "其他文字")).isEmpty())
        for (bad in listOf(html.replace("uid=71", "uid=72"), html.replace("pid33", "pid32"), html.replace("data-no=2", "data-no=3"),
            html.replace("display:none", "display:block"), html.replace(text, old.body), html.replace(second, first),
            html.replace(second, ""), html.replace(second, image(7)), html.replace("attachment/b.png", "https://example.org/b.png"))) {
            assertTrue(match(bad).isEmpty())
        }
        val store = Store(migrated)
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals(PageKey.Read(topic).address(), req.url.toString())
            respond(visible)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            val data = library.data.first { it.historyOfActions.size == 2 }
            assertEquals(reply, data.historyOfActions.last())
            val recovered = data.historyOfActions.first()
            assertEquals(ResultState.Partial, recovered.state)
            assertContains(recovered.reason, "原楼正文已核实")
            assertContains(recovered.reason, "未核实")
            assertNull(recovered.evidenceId)
            assertNull(recovered.editCheck)
            assertEquals(3, recovered.checks)
            assertTrue(recovered.checksStopped && recovered.blocks(draft, extras))
            assertEquals(data, restart(data))
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun roundFiveSiteImagesWithoutNumbersCanOnlyLocateIndependentReplyText() {
        val target = Target(Operation.Reply, 1, topic)
        val draft = Draft(target, "none", "山路上的新照片", files = 1)
        val boundary = ReplyCheck(71, PageKey.Read(topic), PostId.Reply(32), extensions = listOf("png"))
        val row = Attempt("r", target, draft, state = ResultState.Unverifiable, checks = 3, archived = true, replyCheck = boundary)
        val image = "<img src='attachment/sky.png' border=0>"
        val body = draft.body + "<br>" + image
        val before = "<div class=k_flr id=pid32><div class=k_flr_body>旧楼</div></div>"
        fun match(content: String, other: List<Attempt> = emptyList(), record: Attempt = row): Resolution? {
            val html = editedPage(content).replace("<div class=k_flr id=pid33>", before + "<div class=k_flr id=pid33>")
            val page = ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading
            return matchReading(listOf(record), page, 71, html, contenders = listOf(record) + other).singleOrNull()
        }
        val located = assertNotNull(match(body))
        assertEquals(ResultState.Partial, located.state)
        assertEquals("2/33", located.proof)
        assertContains(located.reason, "缺少本次上传的对应编号")
        assertNull(match(body, listOf(row.copy(id = "another"))))
        assertNull(match(image, record = row.copy(creation = draft.copy(body = ""))))
        assertNull(match(body, record = row.copy(replyCheck = boundary.copy(viewer = 72))))
        for (bad in listOf(body + image, body.replace("png", "gif"), body.replace("attachment/", "https://example.org/"),
            "<blockquote>$body</blockquote>", image + draft.body, "另一条正文$image")) assertNull(match(bad))
    }

    @Test fun roundFiveSiteInlineOriginalAndNewImageCannotProveEachOther() {
        val draft = Draft(editTarget, title = "Re:", body = "补上山路的照片 [attachment=6]", originals = listOf(6), files = 1)
        val row = Attempt("e", editTarget, draft, state = ResultState.Checking, editCheck = EditCheck(listOf("png")))
        val old = "<img src='attachment/old.png'>"
        val addition = "<img src='attachment/new.png'>"
        val revised = "补上山路的照片<br>"
        fun match(body: String, record: Attempt = row): Resolution? {
            val html = editedPage(body)
            val page = ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading
            return matchReading(listOf(record), page, 71, html).singleOrNull()
        }
        val found = assertNotNull(match(revised + old + addition))
        assertEquals(ResultState.Partial, found.state)
        assertNull(found.proof)
        assertContains(found.reason, "原附件")
        assertContains(found.reason, "未核实")
        assertNull(match(revised + image(5) + addition))
        assertNull(match(old + addition, row.copy(creation = draft.copy(body = "[attachment=6]"))))
        assertNull(match(revised + old + addition, row.copy(creation = draft.copy(removed = setOf(6)))))
        val numbered = row.copy(creation = draft.copy(title = ""), editCheck = EditCheck(listOf("png"), listOf(7), true))
        assertEquals(ResultState.Completed, match(revised + image(6) + image(7), numbered)?.state)
        assertNull(match(revised + image(7) + image(6), numbered))
    }

    @Test fun roundFiveEditEvidenceSeparatesBodyFromIssuedImages() {
        val photos = image(6) + image(7) + image(8, "jpg")
        val html = editedPage(edited.body + photos)
        val row = Attempt("e", editTarget, edited, state = ResultState.Checking, editCheck = uploadProof)
        fun match(text: String = html, record: Attempt = row, uid: Long = 71): Resolution? {
            val page = ForumParser.parse(PageKey.Read(topic), text) as ForumPage.Reading
            return matchReading(listOf(record), page, uid, text).singleOrNull()
        }
        assertEquals(ResultState.Completed, match()?.state)
        assertNull(match()?.proof)
        assertEquals(ResultState.Satisfied, match(record = row.copy(editCheck = uploadProof.copy(receipt = false)))?.state)
        assertEquals(ResultState.Partial, match(editedPage(edited.body + image(6)))?.state)
        val unbound = row.copy(editCheck = uploadProof.copy(issued = emptyList(), receipt = false))
        assertEquals(ResultState.Partial, match(record = unbound)?.state)
        val pure = edited.copy(body = "")
        assertEquals(ResultState.Completed, match(editedPage(photos), row.copy(creation = pure))?.state)
        assertFalse(unbound.copy(creation = pure).canRead())
        assertNull(match(editedPage(photos), unbound.copy(creation = pure)))
        assertNull(match(editedPage(image(6) + image(7)), row.copy(creation = pure)))
        assertNull(match(uid = 72))
        for (bad in listOf(html.replace("fid=1", "fid=3"), html.replace("uid=71", "uid=72"), html.replace("pid33", "pid32"),
            html.replace("data-no=2", "data-no=1"), html.replace("data-no=2", ""), html.replace(edited.body, "另一条正文"),
            html.replace(image(6), ""), html.replace(image(6), image(5) + image(6)), html.replace("aid=7", "aid=9"),
            html.replace("aid=7", "aid=8"), html.replace(photos, image(6) + image(8, "jpg") + image(7)),
            html.replace("photo.jpg", "photo.gif"), html.replace("aid=7", "title=7"))) assertNull(match(bad))
        for (bad in listOf(null, uploadProof.copy(issued = listOf(7, 7)), uploadProof.copy(issued = listOf(5, 7)),
            uploadProof.copy(issued = listOf(7)), uploadProof.copy(extensions = listOf("png")))) {
            assertNull(match(record = row.copy(editCheck = bad)))
        }
    }

    @Test fun roundFivePartialEditKeepsThreeRoundsAcrossOfflineThrottleAndRestart() = runTest {
        val first = Attempt("e", editTarget, edited, origin = "1.2.1", editCheck = uploadProof, state = ResultState.Partial,
            submittedAt = 1, editOrder = 1, reason = "待核实新增图片")
        val store = Store(AccountData(1, historyOfActions = listOf(first)))
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val reads = mutableListOf<Long>()
        var limits = ReadLimits()
        for (pass in 0..3) {
            val scope = CoroutineScope(backgroundScope.coroutineContext + Job())
            val library = Library(scope, store) { fail() }
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/read.php", req.url.encodedPath)
                reads += testScheduler.currentTime
                when (reads.size) {
                    1 -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "90"))
                    2 -> throw kotlinx.io.IOException("offline")
                    else -> respond(editedPage(edited.body + image(6)))
                }
            }
            ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
                api.bindOwner(if (pass == 0) 72 else 71)
                api.limits.value = limits
                val repo = ForumRepository(scope, store, { fail() })
                val composer = Composer(scope, library, repo, api, { fail() }, { fail() })
                OperationRecovery(scope, library, api, repo, { false }, { fail() }) { fail("unverified page refreshed") }
                if (pass == 0) advanceTimeBy(200_000) else {
                    if (pass == 2) { advanceTimeBy(89_000); assertEquals(1, reads.size) }
                    library.data.first { it.operations.singleOrNull()?.let { row -> row.checks == pass && !row.checkingNow } == true }
                }
                if (pass == 3) advanceTimeBy(600_000)
                assertEquals(pass, reads.size)
                assertNull(composer.message.value)
                limits = api.limits.value
                scope.cancel()
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
            }
        }
        assertTrue(reads[1] - reads[0] >= 90_000 && reads[2] - reads[1] >= 300_000)
        val pending = store.records.historyOfActions.single()
        assertTrue(pending.checksStopped && pending.blocks(edited))
        assertEquals(ResultState.Partial, pending.state)
        val library = Library(backgroundScope, store) { fail() }
        val replacement = edited.copy(body = "另一版山路照片", files = 0)
        val next = Attempt("next", editTarget, replacement, origin = "1.2.1")
        library.begin(next, replacement)
        library.finish(next)
        val done = store.records
        library.resolve(listOf(Resolution(first, ResultState.Completed, "旧回调")))
        library.finish(first)
        assertEquals(done, store.records)
        assertNull(done.duplicate(edited, Extras()))
    }

    @Test fun roundFiveReturnAfterLostMoveAndConfirmedReplacement() = runTest {
        val target = Target(Operation.Move, topic = topic)
        val store = Store(AccountData(1))
        var writes = 0
        var visible = false
        val reads = mutableListOf<Long?>()
        val engine = MockEngine { req ->
            assertEquals("/profile.php", req.url.encodedPath)
            if (req.method == HttpMethod.Post) {
                if (++writes == 1) throw kotlinx.io.IOException("lost")
                respond("操作完成")
            } else {
                val id = req.url.parameters["type"]?.toLong()
                reads += id
                val inFirst = visible && writes % 2 == 1
                val members = when (id) {
                    null -> listOf(2, 3)
                    0L -> if (inFirst) listOf(3) else listOf(2, 3)
                    else -> if (inFirst) listOf(2) else emptyList()
                }
                respond(favoritePage(2, null, members))
            }
        }
        val start = nowMillis()
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(start + testScheduler.currentTime) }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            suspend fun move(to: String, source: Library = library) {
                val editor = Composer(backgroundScope, source, repo, api, { fail() }, { fail() })
                editor.open(target)
                val ready = editor.state.first { it?.defaults != null }!!
                editor.edit(ready.draft.copy(category = to))
                editor.send(); editor.send()
                editor.state.first { it?.sending != true }
            }
            move("1")
            assertEquals(1, writes)
            OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }) {}
            val prior = library.data.first { it.attempts.singleOrNull()?.archived == true }.attempts.single()
            assertEquals(3, prior.checks)
            assertEquals(listOf(null, 1L, null, 1L, null, 1L), reads.takeLast(6))
            move("1")
            assertEquals(1, writes)
            visible = true
            move("0")
            assertEquals(ResultState.Satisfied, store.records.historyOfActions.single().state)
            store.records = Json.decodeFromString(Json.encodeToString(store.records))
            move("1", Library(backgroundScope, store) { fail() })
            assertEquals(3, writes, "A → B → A, reads=$reads")
            assertEquals(23, reads.size, "all category and form GETs: $reads")
            assertEquals(listOf(null, null, 1L, 1L, null, 0L), reads.takeLast(6))
            assertEquals(2, store.records.historyOfActions.count { it.state == ResultState.Satisfied })
            val history = store.records.operations.single { it.id == prior.id }
            assertEquals(ResultState.Unverifiable, history.state)
            assertTrue(history.checksStopped && history.superseded)
            assertEquals(prior.digest, history.digest)
        }
    }

    @Test fun roundFiveOnlyAProvenLaterMoveCanRetireTheGuard() = runTest {
        val target = Target(Operation.Move, topic = topic)
        val a = Draft(target, category = "1")
        val b = Draft(target, category = "0")
        val choices = mapOf(0L to "默认", 1L to "摄影")
        val proof = VerifiedMove(71, 0, choices)
        for (legacy in listOf(false, true)) {
            val first = Attempt("a", target, origin = "1.2.1", state = ResultState.Unverifiable, archived = true,
                checks = 3, submittedAt = 100, checkedAt = 120,
                digest = if (legacy) a.intentDigest(Extras(), "a") else moveDigest("a", 1, "摄影"))
            val second = Attempt("b", target, origin = "1.2.1", moveOwner = 71, submittedAt = 1, digest = moveDigest("b", 0, "默认"))
            val store = Store(AccountData(1, attempts = listOf(first)))
            val library = Library(backgroundScope, store) { fail() }
            library.begin(second, b, moveLabel = "默认")
            val pending = store.records.attempts.single { it.id == "b" }
            val done = pending.copy(state = ResultState.Satisfied)
            val data = store.records
            fun blocked(after: Attempt, evidence: VerifiedMove? = proof) {
                val updated = data.replaceRecord(pending, after, evidence)
                assertEquals(first, updated.duplicate(a, Extras(), "摄影"))
            }
            for (state in listOf(ResultState.Prepared, ResultState.Unknown, ResultState.Checking, ResultState.Rejected))
                blocked(pending.copy(state = state))
            blocked(done, null)
            blocked(done, VerifiedMove(72, 0, choices))
            blocked(done, VerifiedMove(71, 0, choices - 1L))
            blocked(done, VerifiedMove(71, 0, (choices - 1L) + (2L to "摄影")))
            blocked(done.copy(moveOrder = 0))
            blocked(done.copy(priorMoves = emptySet()))
            val other = first.copy(target = target.copy(topic = TopicRef(3, "abc")))
            assertFalse(proof.replaces(other, done))
            assertFalse(proof.replaces(first.copy(moveOwner = 72), done))
            assertFalse(proof.replaces(first.copy(moveOrder = done.moveOrder + 1), done))
            assertFailsWith<ForumFailure> { library.begin(Attempt("blocked", target), a, moveLabel = "摄影") }
            library.finish(second, Receipt.Unknown)
            val checking = store.records.attempts.single { it.id == "b" }
            library.resolve(listOf(Resolution(checking, ResultState.Satisfied, "已核实", move = proof)))
            assertNull(store.records.duplicate(a, Extras(), "摄影"))
            val saved = store.records
            library.finish(first, Receipt.Confirmed, currentOnly = true)
            library.resolve(listOf(Resolution(first, ResultState.Satisfied, "迟到")))
            assertEquals(saved, store.records)
        }
    }

    @Test fun roundFourLostNetworkAndRepeatedResetsCannotResetTheBudget() = runTest(timeout = 15.seconds) {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val row = old.copy(origin = "1.2.1", state = ResultState.Checking)
        val store = Store(AccountData(1, attempts = listOf(row)))
        val library = Library(backgroundScope, store) { fail() }
        val calls = mutableListOf<Long>()
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/read.php", req.url.encodedPath)
            calls += testScheduler.currentTime
            throw kotlinx.io.IOException("reset")
        }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.disconnected.value = true
            val worker = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            advanceTimeBy(120_000)
            assertTrue(calls.isEmpty())
            repeat(10) { worker.connected() }
            library.data.first { it.attempts.singleOrNull()?.let { a -> a.checks == 1 && !a.checkingNow } == true }
            assertTrue(api.transportRetryAt.value > api.now)
            repeat(10) { worker.connected() }
            val done = library.data.first { it.attempts.singleOrNull()?.archived == true }.attempts.single()
            repeat(10) { worker.connected() }
            advanceTimeBy(600_000)
            assertEquals(3, calls.size)
            assertTrue(calls[1] - calls[0] >= 30_000 && calls[2] - calls[1] >= 300_000)
            assertEquals(ResultState.Unverifiable, done.state)
            assertTrue(done.blocks(reply))
        }
    }

    @Test fun roundFourAuthenticatedReadLiftsOnlyTheTransportPause() = runTest {
        val engine = MockEngine { respond(viewerMenu + Samples.Home) }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.transportRetryAt.value = api.now + 30_000
            api.limits.value = ReadLimits(challenge = true)
            api.fetch(PageKey.Home)
            assertTrue(api.limits.value.challenge)
            assertTrue(api.transportRetryAt.value > api.now)
            api.limits.value = ReadLimits()
            api.fetch(PageKey.Home)
            assertEquals(0, api.transportRetryAt.value)
            assertEquals(List(2) { HttpMethod.Get }, engine.requestHistory.map { it.method })
        }
    }

    @Test fun roundFourSameWifiResetRecoversWithoutAConnectivityEvent() = runTest(timeout = 12.seconds) {
        val base = nowMillis() + 20_000
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(base + testScheduler.currentTime) }
        val row = old.copy(origin = "1.2.1", state = ResultState.Checking)
        val store = Store(AccountData(1, attempts = listOf(row)))
        val library = Library(backgroundScope, store) { fail() }
        val calls = mutableListOf<String>()
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            calls += req.url.encodedPath
            if (calls.size == 1) throw kotlinx.io.IOException("reset")
            respond(text)
        }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            library.data.first { it.attempts.singleOrNull()?.let { a -> a.checks == 1 && !a.checkingNow } == true }
            val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
            val later = Attempt("later", edit, reply.copy(target = edit), origin = "1.2.1")
            library.begin(later, later.creation!!)
            library.finish(later, Receipt.Unknown)
            val done = library.data.first { it.historyOfActions.size == 2 }
            assertEquals("2/41", done.historyOfActions.single { it.id == row.id }.evidenceId)
            assertEquals(ResultState.Satisfied, done.historyOfActions.single { it.id == later.id }.state)
            assertEquals(List(2) { "/read.php" }, calls)
        }
    }

    @Test fun roundFourPartialEditOnlyYieldsAfterAConfirmedReplacement() = runTest {
        val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
        val a = reply.copy(target = edit, originals = listOf(7L, 8L), removed = setOf(8L))
        val b = a.copy(body = "确认的新正文")
        fun row(id: String, draft: Draft) = Attempt(id, edit, draft, origin = "1.2.1", digest = draft.intentDigest(Extras(), id))
        val store = Store(AccountData(1))
        val library = Library(backgroundScope, store) { fail() }
        val first = row("first", a)
        library.begin(first, a)
        library.finish(first, partial = "正文已确认，原附件未核实")
        val next = row("next", b)
        library.begin(next, b)
        assertNotNull(store.records.duplicate(a, Extras()))
        library.finish(next)
        store.records = Json.decodeFromString(Json.encodeToString(store.records))
        assertNull(store.records.duplicate(a, Extras()))
        val again = Library(backgroundScope, store) { fail() }
        val last = row("last", a)
        again.begin(last, a)
        assertFailsWith<ForumFailure> { again.begin(row("duplicate", a), a) }
        again.finish(first)
        again.finish(last, currentOnly = true)
        assertEquals(3, store.records.historyOfActions.size)
        assertEquals(a, store.records.historyOfActions.single { it.state == ResultState.Partial }.creation)
    }

    @Test fun roundFourUnconfirmedEditCannotReleaseAnOldGuard() = runTest {
        val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
        val a = reply.copy(target = edit)
        val b = a.copy(body = "另一版")
        for (result in listOf(Receipt.Unknown, Receipt.Rejected(Problem.Denied))) {
            val previous = Attempt("old", edit, a, origin = "1.2.1", state = ResultState.Checking)
            val store = Store(AccountData(1, attempts = listOf(previous)))
            val library = Library(backgroundScope, store) { fail() }
            val next = Attempt("new", edit, b, origin = "1.2.1")
            library.begin(next, b)
            library.finish(next, result)
            assertNotNull(store.records.duplicate(a, Extras()))
        }
    }

    @Test fun roundFourOldPartialNeedsANewerConfirmedEditOfTheSameFloor() {
        val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
        val a = reply.copy(target = edit, files = 2, originals = listOf(7, 8), removed = setOf(8))
        val partial = Attempt("a", edit, a, origin = "1.2.1", state = ResultState.Partial, submittedAt = 10, checkedAt = 20)
        val later = Attempt("b", edit, origin = "1.2.1", state = ResultState.Satisfied, submittedAt = 21, checkedAt = 30)
        val extras = Extras(uploads = listOf(Upload("png", byteArrayOf(1)), Upload("png", byteArrayOf(2))))
        for (other in listOf(later, later.copy(submittedAt = null), later.copy(submittedAt = 20),
            later.copy(state = ResultState.Rejected), later.copy(state = ResultState.Partial),
            later.copy(target = edit.copy(member = MemberRef(72))), later.copy(target = edit.copy(post = PostId.Reply(42))))) {
            val saved = AccountData(1, historyOfActions = listOf(other, partial)).migrateDrafts()
            assertEquals(other != later, saved.duplicate(a, extras) != null)
            assertEquals(saved, saved.migrateDrafts())
            assertEquals(a, saved.historyOfActions.last().creation)
        }
    }

    @Test fun roundFourStaleRewardPageDoesNotAuthorizeAnEarlierCycle() {
        fun claim(day: String) = Target(Operation.Claim, rewardPeriod = RewardPeriod(71, day))
        val done = Attempt("r", claim("2026-12-26"), origin = "1.2.1", state = ResultState.Completed)
        val data = AccountData(1, historyOfActions = listOf(done))
        assertTrue(data.claimBlocked(claim("2026-12-25")))
        assertTrue(data.claimBlocked(claim("2026-12-26")))
        assertFalse(data.claimBlocked(claim("2026-12-27")))
        assertTrue(data.claimBlocked(Target(Operation.Claim)))
        assertTrue(data.claimBlocked(Target(Operation.Claim, rewardPeriod = RewardPeriod(72, "2026-12-27"))))
        val legacy = AccountData(1, historyOfActions = listOf(done.copy(target = Target(Operation.Claim))))
        assertTrue(legacy.riskFor(Draft(claim("2026-12-27")), Extras()))
        for (ticket in listOf("today", "tomorrow")) {
            val undated = CommunityPages.parse(CommunityRoute(Section.Growth), growthExample.replace("safeid=example", "safeid=$ticket"), 71)
            val action = undated.rows.flatMap { it.actions }.single { it.operation == Operation.Claim }
            assertNull(action.rewardPeriod)
            assertTrue(data.claimBlocked(action))
        }
    }

    private fun favoritePage(count: Int, type: Long?, members: List<Int> = listOf(2, 3), label: String = "类"): String {
        val ids = members.filter { type == null || type == (it - 1).toLong() }
        val tabs = (0 until count).joinToString("") { "<a class=k_fav_catea href='profile.php?action=favor&type=$it'>$label$it</a>" }
        val options = (0 until count).joinToString("") { "<option value=$it>$label$it</option>" }
        val rows = ids.joinToString("") { """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>星空</a></td>
            <td><input type=checkbox name='delid[]' value=$it></td></tr>""" }
        return viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${ids.size} 篇</div><div class=k_fav_cate>$tabs</div>
            <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$rows</table>
            <input type=radio name=job value=change><select name=type>$options</select></form></div>"""
    }

    @Test fun roundFourCompletePartitionSurvivesMoreThanThreeCategories() = runTest(timeout = 20.seconds) {
        for (count in listOf(3, 4, 6, 7)) {
            val row = Attempt("move", Target(Operation.Move, topic = topic), origin = "1.2.1",
                digest = moveDigest("move", 1, "类1"), state = ResultState.Checking)
            val store = Store(AccountData(1, attempts = listOf(row)))
            val library = Library(backgroundScope, store) { fail() }
            val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("favor", req.url.parameters["action"])
                respond(favoritePage(count, req.url.parameters["type"]?.toLong()))
            }
            ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val worker = CoroutineScope(backgroundScope.coroutineContext + Job())
                try {
                    OperationRecovery(worker, library, api, ForumRepository(worker, store, { fail() }), { false }, { fail() }) {}
                    val done = library.data.first { it.operations.singleOrNull()?.state in setOf(ResultState.Unverifiable, ResultState.Satisfied) }
                    assertEquals(ResultState.Satisfied, done.operations.single().state)
                    assertTrue(engine.requestHistory.size <= 12)
                    assertEquals((0 until count).toSet(), engine.requestHistory.mapNotNull { it.url.parameters["type"]?.toInt() }.toSet())
                    assertEquals(count - 1, engine.requestHistory.count { it.url.parameters["type"]?.let { id -> id != "1" } == true })
                } finally { worker.cancel() }
            }
        }
    }

    @Test fun roundFourCategoryCheckpointAcrossRestartRejectsInconsistentSnapshots() = runTest {
        fun page(type: Long?, count: Int = 6, members: List<Int> = listOf(2, 3), edit: (String) -> String = { it }) =
            CommunityPages.parse(CommunityRoute(Section.Favorites, id = type), edit(favoritePage(count, type, members)), 71)
        val all = page(null)
        val binding = requireNotNull(all.inventoryBinding(71, "move", 2, 1))
        var progress: CategoryProgress? = null
        val calls = mutableListOf<Long>()
        assertNull(all.continuePartition(binding, 1, page(1), false, null, { progress = it }) { id ->
            calls += id
            page(id).takeUnless { id == 3L }
        })
        val saved = Json.decodeFromString<CategoryProgress>(Json.encodeToString(requireNotNull(progress)))
        assertEquals(2, saved.siblings)
        assertEquals(listOf(0L, 2L, 3L), calls)
        for (bad in listOf(all.inventoryBinding(72, "move", 2, 1), all.inventoryBinding(71, "another", 2, 1),
            page(null, 5).inventoryBinding(71, "move", 2, 1), page(null, members = listOf(2)).inventoryBinding(71, "move", 2, 1),
            page(null) { it.replace("类3", "改名") }.inventoryBinding(71, "move", 2, 1))) {
            assertEquals(false, all.continuePartition(requireNotNull(bad), 1, page(1), false, saved, { fail() }) { fail() })
        }
        val invalid = listOf(page(3, 5), page(3) { it.replace("类3", "类2") }, page(3) { it.replace("类3", "改名") },
            page(3) { it.replace("<form", "<div class=pages></div><form") }, page(3) { favoritePage(6, null) },
            page(3) { favoritePage(6, 2) })
        for (bad in invalid) assertEquals(false, all.continuePartition(binding, 1, page(1), false, saved, { fail() }) { bad })
        for (count in listOf(1, 8)) assertEquals(false, page(null, count).continuePartition(binding, 1, page(1, count), false, null, { fail() }) { fail() })
        assertEquals(false, all.continuePartition(binding, 1, page(1) { favoritePage(6, null) }, false, saved, { fail() }) { fail() })
        assertEquals(true, all.continuePartition(binding, 1, page(1), false, saved, {}) { id -> calls += id; page(id) })
        assertEquals(listOf(3L, 4L, 5L), calls.takeLast(3))
    }

    @Test fun roundFourThrottledCategoryResumesAfterRestartWithoutRepeatingCompletedSiblings() = runTest(timeout = 20.seconds) {
        val row = Attempt("move", Target(Operation.Move, topic = topic), origin = "1.2.1",
            digest = moveDigest("move", 1, "类1"), state = ResultState.Checking)
        val store = Store(AccountData(1, attempts = listOf(row)))
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val calls = mutableListOf<Long?>()
        var limits = ReadLimits()
        repeat(2) { pass ->
            val worker = CoroutineScope(backgroundScope.coroutineContext + Job())
            val library = Library(worker, store) { fail() }
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                val id = req.url.parameters["type"]?.toLong()
                calls += id
                if (pass == 0 && id == 2L) respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "90"))
                else respond(favoritePage(4, id))
            }
            ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
                api.bindOwner(71); api.limits.value = limits
                OperationRecovery(worker, library, api, ForumRepository(worker, store, { fail() }), { false }, { fail() }) {}
                if (pass == 0) {
                    library.data.first { it.attempts.singleOrNull()?.let { a -> a.checks == 1 && !a.checkingNow } == true }
                    assertEquals(1, store.records.attempts.single().partition?.siblings)
                    limits = api.limits.value
                    assertTrue(limits.until > api.now)
                } else {
                    advanceTimeBy(89_000)
                    assertTrue(engine.requestHistory.isEmpty())
                    val final = library.data.first { it.historyOfActions.isNotEmpty() }.historyOfActions.single()
                    assertEquals(ResultState.Satisfied, final.state)
                    assertEquals(2, final.checks)
                }
                worker.cancel()
                store.records = Json.decodeFromString(Json.encodeToString(store.records))
            }
        }
        assertEquals(listOf(null, 1L, 0L, 2L, null, 1L, 2L, 3L), calls)
    }

    @Test fun roundFourReturnToPopulatedDefaultRequiresBeforeAndAfterPartitions() = runTest {
        for (case in listOf("returned", "lost", "unchanged", "overlap", "fallback", "changed")) {
            val target = Target(Operation.Move, topic = topic)
            val earlier = Attempt("prior", target, state = ResultState.Satisfied, digest = moveDigest("prior", 1, "类1"))
            val calls = mutableListOf<Long?>()
            var writes = 0
            val engine = MockEngine { req ->
                assertEquals("/profile.php", req.url.encodedPath)
                if (req.method == HttpMethod.Post) {
                    writes++
                    respond("操作完成")
                } else {
                    val id = req.url.parameters["type"]?.toLong()
                    calls += id
                    val moved = writes > 0 && case != "unchanged"
                    val members = when {
                        id == null -> if (moved && case == "changed") listOf(2, 3, 4) else listOf(2, 3)
                        case == "fallback" -> listOf(2, 3)
                        id == 0L -> if (moved) listOf(2, 3) else listOf(3)
                        !moved || case == "overlap" -> listOf(2)
                        else -> emptyList()
                    }
                    respond(if (moved && case == "lost" && calls.size == 5) "" else favoritePage(2, null, members))
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                api.publicationRows = { listOf(earlier) }
                val form = api.prepare(target).apply { attemptId = "back" }
                val result = api.submit(form, Draft(target, category = "0"), Extras())
                if (case == "returned") {
                    assertEquals(Receipt.Confirmed, result)
                    assertTrue(form.currentOnly)
                    assertEquals(listOf(null, null, 0L, 1L, 0L, null, 1L), calls)
                } else assertNotEquals(Receipt.Confirmed, result, case)
                assertEquals(if (case == "fallback") 0 else 1, writes)
                if (case != "lost") return@use
                val row = Attempt("back", target, origin = "1.2.1", digest = moveDigest("back", 0, "类0"),
                    state = ResultState.Checking, moveBefore = assertNotNull(form.moveBefore), moveInventory = assertNotNull(form.moveBinding))
                val restored = Json.decodeFromString<Attempt>(Json.encodeToString(row))
                val store = Store(AccountData(1, attempts = listOf(restored), historyOfActions = listOf(earlier)))
                val library = Library(backgroundScope, store) { fail() }
                OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                val done = library.data.first { it.attempts.isEmpty() || it.attempts.single().checks > 0 && !it.attempts.single().checkingNow }
                assertEquals(ResultState.Satisfied, done.operations.single { it.id == "back" }.state)
                assertEquals(listOf(null, 0L, 1L), calls.takeLast(3))
                assertEquals(1, writes)
            }
        }
    }

    @Test fun roundFourSingleTopicCanReturnToDefaultAfterVerifiedMoveAcrossSixTabs() = runTest {
        val target = Target(Operation.Move, topic = topic)
        val earlier = Attempt("prior", target, origin = "1.2.1", state = ResultState.Satisfied, digest = moveDigest("prior", 1, "类1"))
        val calls = mutableListOf<Long?>()
        var writes = 0
        val engine = MockEngine { req ->
            if (req.method == HttpMethod.Post) {
                writes++
                respond("操作完成")
            } else {
                val id = req.url.parameters["type"]?.toLong()
                calls += id
                respond(favoritePage(6, if (id == null) null else if (id == (1 - writes).toLong()) 1 else 4, listOf(2)))
            }
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.publicationRows = { listOf(earlier) }
            val form = api.prepare(target).apply { attemptId = "back" }
            assertEquals(Receipt.Unknown, api.submit(form, Draft(target, category = "0"), Extras()))
            assertNotNull(form.moveBefore)
            assertEquals(listOf(null, null, 0L, 1L, 0L, null), calls)
            assertEquals(1, writes)
            val row = Attempt("back", target, origin = "1.2.1", digest = moveDigest("back", 0, "类0"),
                state = ResultState.Checking, moveBefore = form.moveBefore, moveInventory = form.moveBinding)
            val store = Store(AccountData(1, attempts = listOf(row), historyOfActions = listOf(earlier)))
            val library = Library(backgroundScope, store) { fail() }
            val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
            ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { worker ->
                worker.bindOwner(71)
                OperationRecovery(backgroundScope, library, worker, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                val done = library.data.first { it.operations.size == 2 && it.attempts.all { a -> a.archived } }
                assertEquals(ResultState.Satisfied, done.operations.single { it.id == "back" }.state)
                assertEquals(listOf(null, 0L, 1L, 2L, null, 0L, 3L, 4L, null, 0L, 5L), calls.drop(6))
                assertEquals(1, writes)
            }
        }
    }

    @Test fun maskedAndUnboundRoundTwoFragmentsRemainUnknown() {
        val fragments = mapOf(
            Operation.Claim to "领取成功，请明天??",
            Operation.Transfer to "??转给{目标}{额}贡献",
            Operation.Promote to "<span style='color:red'>12</span>",
            Operation.NameColor to "等级颜色修改??",
            Operation.Battle to "<table><tr><td>生命值 10 伤害 1</td><td>胜利</td></tr></table>",
            Operation.Aura to "<span>随机 9，原有 8，??</span>",
            Operation.Allocate to "属性分配??",
            Operation.Equip to "装备完毕<br>请刷新",
            Operation.Buy to "操作完成",
            Operation.Mail to "操作完成",
        )
        for ((op, fragment) in fragments) {
            for (body in listOf(fragment, viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>$fragment</div></div>",
                "<script>$fragment</script>", "<blockquote>$fragment</blockquote>", "$fragment 失败")) {
                assertEquals(Receipt.Unknown, WriteForms.receipt(op, body, 71), op.name)
            }
        }
    }

    @Test fun lostFavoriteInventoriesCannotLoopOrConsumeAnotherMovesLastRead() = runTest {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val rows = listOf("0", "5").map { id ->
            val draft = Draft(Target(Operation.Move, topic = topic), category = id)
            Attempt(id, draft.target, origin = "1.2.1", digest = draft.intentDigest(Extras(), id), checks = 2, state = ResultState.Checking)
        }
        val store = Store(AccountData(1, attempts = rows))
        val library = Library(backgroundScope, store) { fail() }
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/profile.php", req.url.encodedPath)
            assertNull(req.url.parameters["type"])
            respond("", HttpStatusCode.ServiceUnavailable)
        }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            val first = library.data.first { it.attempts.any { row -> row.archived } }
            assertEquals(rows.last(), first.attempts.last())
            library.data.first { it.attempts.all { row -> row.archived } }
            assertEquals(2, engine.requestHistory.size)
            assertTrue(store.records.attempts.all { it.checks == 3 && !it.checkingNow })
        }
    }

    @Test fun transientStorageFailureResumesTheLastReadWithoutOpeningAnyScreen() = runTest(timeout = 15.seconds) {
        val row = old.copy(origin = "1.2.1", checks = 2, state = ResultState.Checking)
        val store = Store(AccountData(1, attempts = listOf(row)))
        val library = Library(backgroundScope, store) { fail() }
        val refused = CompletableDeferred<Unit>()
        store.onSave = { data ->
            if (data.attempts.any { it.checkingNow } && refused.complete(Unit)) throw ForumFailure(Problem.Storage)
        }
        val engine = MockEngine { request ->
            assertEquals(HttpMethod.Get, request.method)
            assertEquals("/read.php", request.url.encodedPath)
            respond(text)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            refused.await()
            assertEquals(row, store.records.attempts.single())
            assertTrue(engine.requestHistory.isEmpty())
            library.data.first { it.historyOfActions.isNotEmpty() }
            assertEquals("2/41", store.records.historyOfActions.single().evidenceId)
            assertEquals(3, store.records.historyOfActions.single().checks)
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun persistentStorageFaultStopsAfterTwoLocalRetriesWithNoTransport() = runTest(timeout = 15.seconds) {
        val row = old.copy(origin = "1.2.1", checks = 2, state = ResultState.Checking)
        val store = Store(AccountData(1, attempts = listOf(row)))
        val library = Library(backgroundScope, store) { fail() }
        val stopped = CompletableDeferred<Unit>()
        var attempts = 0
        store.onSave = {
            if (++attempts == 3) stopped.complete(Unit)
            throw ForumFailure(Problem.Storage)
        }
        val engine = MockEngine { fail("no request permitted") }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val worker = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            stopped.await()
            repeat(3) { worker.connected(); advanceTimeBy(300_000) }
            assertEquals(3, attempts)
            assertEquals(row, store.records.attempts.single())
            assertTrue(engine.requestHistory.isEmpty())
        }
    }

    @Test fun storageRecoverySettlesOnlyOrphansAndPreservesTheDispatchDecision() = runTest {
        for (sent in listOf(false, true)) {
            val row = old.copy(origin = "1.2.1", checks = 2, state = ResultState.Checking)
            val store = Store(AccountData(1, attempts = listOf(row)))
            val library = Library(backgroundScope, store) { fail() }
            val held = library.reserveChecks(listOf(row), 1)
            library.startChecks(held, 1)
            library.reload(); library.awaitWrites()
            assertTrue(library.data.value.attempts.single().checkingNow)
            store.onSave = { throw ForumFailure(Problem.Storage) }
            assertFailsWith<ForumFailure> { library.finishChecks(held, if (sent) setOf(row.id) else emptySet()) }
            store.onSave = {}
            library.reload(); library.awaitWrites()
            val saved = store.records.attempts.single()
            assertFalse(saved.checkingNow)
            if (sent) {
                assertEquals(3, saved.checks)
                assertEquals(ResultState.Unverifiable, saved.state)
            } else assertEquals(row, saved)
        }
    }

    @Test fun dispatchGateRefundsOnlyUnsentReadsAndTheThirdReadCanResolveDirectly() = runTest {
        for (used in listOf(0, 2)) for (fault in listOf("owner", "challenge", "cooldown", "cancel", "storage", "timeout")) {
            val row = old.copy(origin = "1.2.1", checks = used, state = ResultState.Checking)
            val store = Store(AccountData(1, attempts = listOf(row)))
            val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
            val library = Library(scope, store) { fail() }
            val changed = CompletableDeferred<Unit>()
            val requests = mutableListOf<String>()
            val engine = MockEngine { request ->
                requests += request.method.value + request.url.encodedPath
                assertEquals("2", request.url.parameters["tid"])
                assertFalse(store.records.attempts.single().archived)
                throw kotlinx.io.IOException("timeout")
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                store.onSave = { data ->
                    if (data.attempts.single().checkingNow) {
                        when (fault) {
                            "owner" -> api.bindOwner(72)
                            "challenge" -> api.limits.value = ReadLimits(challenge = true)
                            "cooldown" -> api.limits.value = ReadLimits(until = api.now + 30_000)
                            "cancel" -> scope.cancel()
                            "storage" -> { changed.complete(Unit); throw ForumFailure(Problem.Storage) }
                        }
                    } else changed.complete(Unit)
                }
                OperationRecovery(scope, library, api, ForumRepository(scope, store, { fail() }), { false }, { fail() }) {}
                changed.await()
                scope.cancel()
                scope.coroutineContext[Job]!!.join()
            }
            store.onSave = {}
            store.records = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).recoverInterrupted()
            if (fault == "timeout") {
                assertEquals(listOf("GET/read.php"), requests)
                assertEquals(used + 1, store.records.attempts.single().checks)
                assertEquals(used == 2, store.records.attempts.single().archived)
                continue
            }
            assertTrue(requests.isEmpty(), fault)
            assertEquals(RecoveryWindow(), store.records.recoveryWindow, fault)
            assertEquals(row, store.records.attempts.single(), fault)
            val restored = Library(backgroundScope, store) { fail() }
            val retry = MockEngine { request ->
                assertEquals(HttpMethod.Get, request.method)
                assertEquals("/read.php", request.url.encodedPath)
                val inFlight = store.records.attempts.single()
                assertTrue(inFlight.checkingNow && !inFlight.archived && inFlight.state == ResultState.Checking)
                assertEquals(used + 1, store.records.recoverInterrupted().attempts.single().checks)
                respond(text)
            }
            ForumClient(Session(pause = {}), {}, HttpClient(retry)).use { api ->
                api.bindOwner(71)
                OperationRecovery(backgroundScope, restored, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                val saved = restored.data.first { it.historyOfActions.isNotEmpty() }.historyOfActions.single()
                assertEquals(used + 1, saved.checks)
                assertEquals(ResultState.Completed, saved.state)
                assertFalse(saved.archived || saved.checkingNow)
                assertEquals(1, retry.requestHistory.size)
            }
        }
    }
    @Test fun newerEditStopsStaleReadsAndOldEditAnchorsDoNotOwnReplyProofs() = runTest {
        val edit = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
        val draft = reply.copy(target = edit)
        val earlier = Attempt("edit", edit, draft, origin = "1.2.1", state = ResultState.Checking)
        val legacy = earlier.copy(id = "legacy", state = ResultState.Completed, evidenceId = "2/41")
        val store = Store(AccountData(1, attempts = listOf(earlier), historyOfActions = listOf(legacy)))
        val library = Library(backgroundScope, store) { fail() }
        val later = earlier.copy(id = "new", creation = draft.copy(body = "新版正文"), state = ResultState.Unknown)
        library.begin(later, later.creation!!)
        library.resolve(listOf(Resolution(earlier, ResultState.Satisfied, "旧回读")))
        assertEquals(earlier, store.records.attempts.single { it.id == earlier.id })
        library.finish(later)
        assertTrue(store.records.attempts.single { it.id == earlier.id }.superseded)
        val publication = old.copy(origin = "1.2.1")
        library.begin(publication, reply)
        library.finish(publication, evidence = "2/41")
        assertTrue(legacy in store.records.historyOfActions)
        assertEquals(1, store.records.operations.count { it.ownsProof("2/41") })
        val page = ForumParser.parse(PageKey.Read(topic), text) as ForumPage.Reading
        val originals = draft.copy(originals = listOf(7,8), removed = setOf(8L))
        assertNull(page.matchEdit(originals, 71, emptyMap()))
        fun withFile(n: Int) = ForumParser.parse(PageKey.Read(topic), text.replace("a.png'>", "a.png'><img data-aid=$n src='attachment/original.png'>")) as ForumPage.Reading
        assertNotNull(withFile(7).matchEdit(originals, 71, emptyMap()))
        assertNull(withFile(8).matchEdit(originals, 71, emptyMap()))
        assertNull(withFile(7).matchEdit(originals, 72, emptyMap()))
    }
    @Test fun roundThreeUndispatchedReservationDoesNotConsumeTheLastCheck() = runTest {
        for (used in listOf(0, 2)) {
            val row = old.copy(origin = "1.2.1", state = ResultState.Checking, checks = used)
            val store = Store(AccountData(1, attempts = listOf(row)))
            val library = Library(backgroundScope, store) { fail() }
            val engine = MockEngine { fail("dispatched") }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                assertFailsWith<ForumFailure> {
                    api.recoverReading(PageKey.Read(topic)) {
                        assertEquals(1, library.reserveChecks(listOf(row), 10).size)
                        api.bindOwner(72)
                    }
                }
                assertTrue(engine.requestHistory.isEmpty())
                val restarted = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).recoverInterrupted()
                assertEquals(row, restarted.attempts.single())
            }
        }
    }

    @Test fun roundThreeUnmarkedFavoriteCategoriesNeedDisjointCompleteMembership() = runTest {
        for (destination in listOf(5L, 0L)) for (case in listOf("partition", "renamed", "single", "wrongOwner", "noPrior")) {
            val renamed = case == "renamed"
            val single = case !in listOf("partition", "renamed")
            val draft = Draft(Target(Operation.Move, topic = topic), category = destination.toString())
            val label = if (renamed) "旧分类" else if (destination == 0L) "默认" else "摄影"
            val owner = if (case == "wrongOwner") 72 else 71
            val source = if (destination == 0L) "摄影" else "默认"
            val binding = moveDigest(moveDigest("move/$owner/2", 5L - destination, source), destination, label)
            val row = Attempt("move", draft.target, origin = "1.2.1", digest = moveDigest("move", destination, label), state = ResultState.Checking,
                moveBefore = binding.takeIf { single && case != "noPrior" })
            val store = Store(Json.decodeFromString<AccountData>(Json.encodeToString(AccountData(1, attempts = listOf(row)))))
            val library = Library(backgroundScope, store) { fail() }
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/profile.php", req.url.encodedPath)
                assertEquals("favor", req.url.parameters["action"])
                val category = req.url.parameters["type"]?.toLong()
                val ids = (if (single) listOf(2) else listOf(2,3)).filter { category == null || (it == 2) == (category == destination) }
                val rows = ids.joinToString("") { """<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>星空</a></td>
                    <td><input type=checkbox name='delid[]' value=$it></td></tr>""" }
                respond(viewerMenu + """<div class=k_fav><div class=k_fav_sub>收藏主题 ${ids.size} 篇</div><div class=k_fav_cate>
                    <a class=k_fav_catea href='profile.php?action=favor&type=0'>默认</a><a class=k_fav_catea href='profile.php?action=favor&type=5'>摄影</a></div>
                    <form method=post action='profile.php?action=favor'><table class=k_fav_tbl>$rows</table>
                    <input type=radio name=job value=change><select name=type><option value=0>默认</option><option value=5>摄影</option></select></form></div>""")
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
                val result = library.data.first { it.operations.singleOrNull()?.let { r -> !r.checkingNow && r.checks > 0 } == true }
                val missing = case in listOf("noPrior", "wrongOwner")
                assertEquals(when { renamed -> ResultState.Unverifiable; missing -> ResultState.Checking; else -> ResultState.Satisfied }, result.operations.single().state)
                assertEquals(if (single) setOf(2L) else setOf(2L, 3L), result.confirmedBookmarks)
                val expected = when { renamed -> listOf(null); missing -> listOf(null, destination); else -> listOf(null, destination, 5L - destination) }
                assertEquals(expected, engine.requestHistory.map { it.url.parameters["type"]?.toLong() })
            }
        }
    }
    @Test fun automaticCategoryReadsRejectOtherSelectorsAndExpiredLimits() = runTest {
        val engine = MockEngine { fail("no automatic dispatch") }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val category = CommunityRoute(Section.Favorites, id = 5)
            for (invalid in listOf(category.copy(selector = "clear"), category.copy(page = 2), category.copy(id = -1),
                CommunityRoute(Section.Message, selector = "read", id = 3), CommunityRoute(Section.Inbox))) {
                assertEquals(Problem.Busy, assertFailsWith<ForumFailure> { api.community(invalid, automatic = true) }.problem)
            }
            api.limits.value = ReadLimits(challenge = true)
            assertFailsWith<ForumFailure> { api.community(category, automatic = true) }
            assertFailsWith<ForumFailure> { api.checkReply(reply, requireNotNull(old.replyCheck)) }
            assertFailsWith<ForumFailure> { api.checkPurchase(Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0)) }
            assertTrue(engine.requestHistory.isEmpty())
        }
    }

    @Test fun folderAndMoveRecoverFromTheRightListOnlyWithNoUserAction() = runTest {
        val table = """<table class=k_fav_tbl><tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=2&sf=abc'>星空</a></td>
            <td><input type=checkbox name='delid[]' value=2></td></tr></table>"""
        val tab = """<a href='profile.php?action=favor&type=5'>摄影</a>"""
        val html = viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 1 篇</div><div class=k_fav_cate>$tab</div>$table</div>"
        val folder = Draft(Target(Operation.Folder), title = "摄影")
        val move = Draft(Target(Operation.Move, topic = topic), category = "5")
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/profile.php", req.url.encodedPath)
            assertEquals("favor", req.url.parameters["action"])
            val category = req.url.parameters["type"]
            if (category != null) assertEquals("5", category)
            respond(if (category == null) html else html.replace("<a href='profile", "<a aria-current=page href='profile"))
        }
        val store = Store(AccountData(1))
        val library = Library(backgroundScope, store) { fail() }
        for (draft in listOf(folder, move)) {
            val id = draft.target.operation.name
            val row = Attempt(id, draft.target, origin = "1.2.1", digest = draft.intentDigest(Extras(), id))
            library.begin(row, draft)
            assertEquals(ResultState.Checking, library.finish(row, Receipt.Unknown).state)
        }
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(nowMillis() + 20_000 + testScheduler.currentTime) }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            val done = library.data.first { it.historyOfActions.size == 2 }
            assertTrue(done.operations.all { it.state == ResultState.Satisfied && it.checks == 1 })
            assertEquals(2, engine.requestHistory.size)
        }
    }

    @Test fun retryAfterOnAValidFirstPageStopsTheNextAutomaticRead() = runTest {
        var sent = 0
        var reads = 0
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val first = text.substringBefore("<div class=k_flr id=pid41>")
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> { sent++; respond("操作完成") }
            req.url.encodedPath == "/post.php" -> respond(form)
            else -> {
                reads++
                if (sent == 0) respond(first) else respond(first +
                    "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>",
                    headers = headersOf(HttpHeaders.RetryAfter, "60"))
            }
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            assertEquals(Receipt.Unknown, api.submit(api.prepare(reply.target), reply.copy(category = "2"), Extras()))
            assertTrue(api.automaticPaused)
            assertEquals(1, sent)
            assertEquals(2, reads)
        }
    }

    @Test fun aReservationCannotDispatchForAnotherOwnerOrDuringANewChallenge() = runTest {
        for (switch in listOf(true, false)) {
            val engine = MockEngine { respond(text) }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                var reservations = 0
                assertFailsWith<ForumFailure> {
                    api.recoverReading(PageKey.Read(topic)) {
                        reservations++
                        if (switch) api.bindOwner(72) else api.limits.value = ReadLimits(challenge = true)
                    }
                }
                assertEquals(1, reservations)
                assertTrue(engine.requestHistory.isEmpty())
            }
        }
    }

    @Test fun retryDeadlinesRespectHttpDatesBadHeadersAndLocalBackoff() {
        val initial = ReadLimits()
        assertEquals(30_000L, initial.backOff(0, true, "bad").until)
        assertEquals(5_000L, initial.backOff(0, false, null).until)
        assertEquals(5_000L, initial.backOff(0, false, "0").until)
        assertEquals(605_000L, initial.backOff(5000, true, "600").until)
        assertEquals(65_000L, initial.backOff(5000, true, "Sun, 06 Nov 1994 08:50:37 GMT", "Sun, 06 Nov 1994 08:49:37 GMT").until)
        assertEquals(300_000L, ReadLimits(failures = 6).backOff(0, false, null).until)
    }

    @Test fun throttledPaidReadKeepsItsBudgetAcrossReconnectAndRestart() = runTest {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val buy = Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0)
        val row = Attempt("paid", buy, price = 10, paid = true, origin = "1.2.1", state = ResultState.Refresh)
        val store = Store(AccountData(1, historyOfActions = listOf(row)))
        val library = Library(backgroundScope, store) { fail() }
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            when (req.url.encodedPath) {
                "/index.php" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "12"))
                "/read.php" -> respond(buyExample.substringBefore("<input type=button") + "</legend>示例正文</fieldset></div></div>")
                else -> fail("payment replay")
            }
        }
        var saved = byteArrayOf()
        ForumClient(Session(clock) {}, { saved = it }, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }
            val restored = Session(clock).apply { restore(saved) }
            assertEquals(12_000L, restored.limits.value.until)
            val worker = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }),
                { false }, { fail() }) {}
            repeat(10) { worker.connected() }
            advanceTimeBy(11999); runCurrent()
            assertEquals(1, engine.requestHistory.size)
            assertEquals(0, store.records.operations.single().checks)
            repeat(5) { worker.connected() }
            advanceTimeBy(1); runCurrent()
            val done = library.data.first { it.operations.single().state == ResultState.Completed }.operations.single()
            assertEquals(1, done.checks)
            assertTrue(done.paid)
            assertEquals(2, engine.requestHistory.size)
            assertEquals(done, store.records.historyOfActions.single())
        }
    }

    @Test fun challengeNeedsANewVerifiedLoginEvenAfterAnOrdinaryHomePage() = runTest {
        var first = true
        val engine = MockEngine { req -> when {
            first -> { first = false; respond("<p>安全验证</p>") }
            req.url.encodedPath == "/index.php" -> respond(viewerMenu + Samples.Home)
            req.method == HttpMethod.Post -> respond("<meta http-equiv=refresh content='0;url=index.php'><a href='index.php'>跳转</a>")
            else -> respond(Samples.Login)
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            assertEquals(Problem.Verification, assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }.problem)
            api.fetch(PageKey.Home)
            assertTrue(api.automaticPaused)
            assertFailsWith<ForumFailure> { api.recoverReading(PageKey.Read(topic)) }
            assertEquals(2, engine.requestHistory.size)
            api.login("synthetic", "example")
            assertFalse(api.automaticPaused)
            assertEquals(5, engine.requestHistory.size)
        }
    }

    @Test fun laterRedirectOnlyReplyOnSameClientConfirmsAfter503() = runTest {
        var now = 0L
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(now) }
        var sent = 0
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val engine = MockEngine { req -> when {
            req.url.encodedPath == "/index.php" -> respond("", HttpStatusCode.ServiceUnavailable)
            req.method == HttpMethod.Post -> { sent++; respond("", HttpStatusCode.Found, headersOf(HttpHeaders.Location, "read.php?tid=2&sf=abc#pid41")) }
            req.url.encodedPath == "/post.php" -> respond(form)
            else -> respond(if (sent > 0) text else text.substringBefore("<div class=k_flr id=pid41>"))
        } }
        ForumClient(Session(clock) {}, {}, HttpClient(engine) { followRedirects = false }).use { api ->
            api.bindOwner(71)
            assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }
            now = 4999
            assertTrue(api.automaticPaused)
            now++
            val prepared = api.prepare(reply.target)
            assertEquals(Receipt.Confirmed, api.submit(prepared, reply.copy(category = "2"), Extras()))
            assertEquals("2/41", prepared.verifiedPost?.evidenceId())
            assertEquals(1, sent)
            assertEquals(2, engine.requestHistory.count { it.url.encodedPath == "/read.php" })
        }
    }
    @Test fun freshDirectResultsNeverClaimToBeHistorical() = runTest {
        val store = Store(AccountData(1))
        val library = Library(backgroundScope, store) { fail() }
        val direct = Operation.entries.filter { it.evidence == Evidence.DirectOnly }
        assertEquals(15, direct.size)
        for (op in direct) {
            val row = Attempt(op.name, Target(op), origin = "1.2.1", submittedAt = nowMillis())
            library.begin(row, Draft(row.target))
            library.finish(row, WriteForms.receipt(op, "操作完成", 71))
        }
        assertEquals(15, store.records.attempts.size)
        assertTrue(store.records.attempts.none { "历史" in it.state.label })
    }

    @Test fun sameClientRecoversAfterServiceUnavailable() = runTest {
        var now = kotlin.time.Instant.fromEpochMilliseconds(0)
        val clock = object : kotlin.time.Clock { override fun now() = now }
        val engine = MockEngine { respond("", io.ktor.http.HttpStatusCode.ServiceUnavailable) }
        ForumClient(Session(clock) {}, {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            assertFailsWith<ForumFailure> { api.fetch(PageKey.Home) }
            assertTrue(api.automaticPaused)
            now = kotlin.time.Instant.fromEpochMilliseconds(300_000)
            assertFalse(api.automaticPaused)
            assertEquals(1, engine.requestHistory.size)
        }
    }

    @Test fun cachedFaceMappingIsUsedWhenTheTopicReopens() = runTest {
        val root = "0000000000"
        val mapping = "face[10]=['em/em01.gif',''];"
        val icon = parseEmoticons(root, mapping).getValue(10)
        val draft = reply.copy(body = "远山和树。\n[s:10]")
        val row = old.copy(creation = draft, replyCheck = old.replyCheck!!.copy(smileRoot = root))
        val engine = MockEngine { if (it.url.encodedPath.endsWith("face.js")) respond(mapping) else respond(text.replace("https://example.org/a.png", icon)) }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            api.emoticons(root)
            api.recoveryRows = { listOf(row) }
            var matches = emptyList<Resolution>()
            api.observedReading = { matches = it }
            api.fetch(PageKey.Read(topic))
            assertEquals(listOf("2/41"), matches.map { it.proof })
            assertEquals(2, engine.requestHistory.size)
        }
    }

    @Test fun invalidRedirectCannotEraseTheIndependentPreSendBoundary() = runTest {
        checkDelayedPublication(direct = false)
    }

    @Test fun positiveReceiptStillLocatesTheDelayedFloorWithoutAnotherGesture() = runTest {
        checkDelayedPublication(direct = true)
    }

    @Test fun ambiguousFloorsCannotDowngradeAReceiptOrExceedItsRemainingBudget() = runTest {
        val accepted = old.copy(origin = "1.2.1", state = ResultState.Completed, checks = 2)
        val store = Store(Json.decodeFromString<AccountData>(Json.encodeToString(AccountData(1, historyOfActions = listOf(accepted)))))
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/read.php", req.url.encodedPath)
            respond(text + "<div class=k_flr id=pid42>" + text.substringAfter("<div class=k_flr id=pid41>"))
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val worker = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }),
                { false }, { fail() }, { _, _ -> fail("ambiguous floor") }) { fail("unverified refresh") }
            val settled = library.data.first { it.operations.any { row -> row.checks == 3 && !row.checkingNow } }
            val row = settled.historyOfActions.single()
            assertEquals(ResultState.Completed, row.state)
            assertNull(row.evidenceId)
            assertEquals(reply, row.creation)
            assertEquals(row, settled.duplicate(reply, Extras()))
            worker.connected(); advanceTimeBy(600_000); runCurrent()
            assertEquals(1, engine.requestHistory.size)
        }
    }

    private suspend fun kotlinx.coroutines.test.TestScope.checkDelayedPublication(direct: Boolean) {
        val draft = reply.copy(category = "2")
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val before = text.substringBefore("<div class=k_flr id=pid41>")
        val store = Store(AccountData(1))
        var posts = 0
        var reads = 0
        var visible = false
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> {
                posts++
                respond(if (direct) viewerMenu + "<div class=k_msgbox><div class=k_msgbox_txt>回复成功</div></div>"
                    else "<meta http-equiv=refresh content='0;url=read.php?tid=9&amp;sf=xyz#a'>")
            }
            req.url.encodedPath == "/post.php" -> respond(form)
            else -> {
                assertEquals(HttpMethod.Get, req.method)
                assertEquals("/read.php", req.url.encodedPath)
                assertEquals("2", req.url.parameters["tid"])
                assertEquals("abc", req.url.parameters["sf"])
                reads++
                respond(if (visible) text else before)
            }
        } }
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(nowMillis() + 20_000 + testScheduler.currentTime) }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val session = ReadingSession(Destination(Topic(topic, "山景"), PageKey.Read(topic)), Recording.Normal)
            val jump = CompletableDeferred<PostId?>()
            val composer = Composer(backgroundScope, library, repo, api, { fail() }, { fail() }, readingSession = { session }) { _, link, _, _ ->
                assertTrue(jump.complete(link?.post))
            }
            composer.open(draft.target)
            composer.state.first { it?.defaults != null }
            composer.edit(draft); composer.send(); composer.send()
            assertNull(composer.state.first { it == null || !it.sending })
            assertFalse(jump.isCompleted)
            val pending = store.records.operations.single()
            assertEquals(if (direct) ResultState.Completed else ResultState.Checking, pending.state)
            assertEquals(PostId.Reply(40), pending.replyCheck?.last)
            assertNull(pending.evidenceId)
            assertNotNull(store.records.duplicate(draft, Extras()))
            assertEquals(if (direct) 2 else 1, reads)
            visible = true
            OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }, composer::replyResolved) {}
            assertEquals(PostId.Reply(41), jump.await())
            val resolved = store.records.historyOfActions.single()
            assertEquals("2/41", resolved.evidenceId)
            assertEquals(1, resolved.checks)
            assertEquals(if (direct) 3 else 2, reads)
            assertEquals(1, posts)
        }
    }

    @Test fun roundSixReserveBothPagesBeforeTheLastRound() = lastRound(false)
    @Test fun roundSixTraceDistinguishesDeliveryAndResolutionFromViewport() = lastRound(true)

    private fun lastRound(trace: Boolean) = runTest(timeout = 20.seconds) {
        val draft = reply.copy(category = "2")
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
        val edge = text.substringBefore("<div class=k_flr id=pid41>")
        val link = "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
        val store = Store(AccountData(1))
        val calls = mutableListOf<String>()
        val times = mutableListOf<Long>()
        val base = nowMillis() + 20_000
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(base + testScheduler.currentTime) }
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> { calls += "submit"; respond(viewerMenu) }
            req.url.encodedPath == "/post.php" -> { calls += "form"; respond(form) }
            else -> {
                val page = req.url.parameters["page"]?.toInt() ?: 1
                assertEquals(PageKey.Read(topic, page).address(), req.url.toString())
                val n = store.records.operations.singleOrNull()?.checks ?: 0
                calls += "$n:$page"
                if (n > 0) times += testScheduler.currentTime
                respond(when {
                    page == 2 && n == 3 -> text.replace("pid40", "pid42")
                    page == 2 -> edge.replace("pid40", "pid42")
                    n >= 2 -> edge + link
                    else -> edge
                })
            }
        } }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            if (trace) api.trace.start()
            val library = Library(backgroundScope, store) { fail() }
            val repo = ForumRepository(backgroundScope, store, { fail() })
            val session = ReadingSession(Destination(Topic(topic, "山景"), PageKey.Read(topic)), Recording.Normal)
            val jumps = mutableListOf<PostId?>()
            val composer = Composer(backgroundScope, library, repo, api, { fail() }, { fail() }, readingSession = { session }) { _, link, _, _ -> jumps += link?.post }
            composer.open(draft.target); composer.state.first { it?.defaults != null }
            composer.edit(draft); composer.send(); composer.send()
            assertNull(composer.state.first { it == null || !it.sending })
            val start = listOf("form", "0:1", "submit", "0:1")
            assertEquals(start, calls)
            val recovery = OperationRecovery(backgroundScope, library, api, repo, { false }, { fail() }, composer::replyResolved) {}
            suspend fun done(n: Int) = library.data.first { it.operations.single().let { row -> row.checks == n && !row.checkingNow } }.operations.single()
            assertEquals(ResultState.Checking, done(1).state)
            assertEquals(start + "1:1", calls)
            val second = done(2)
            assertEquals(ResultState.Checking, second.state)
            assertEquals(start + listOf("1:1", "2:1", "2:2"), calls)
            assertEquals(listOf(2_000L, 32_000L, 32_000L), times)
            repeat(3) { recovery.connected() }
            val saved = done(3)
            runCurrent()
            assertEquals(start + listOf("1:1", "2:1", "2:2", "3:1", "3:2"), calls, "${saved.state}, archived=${saved.archived}, times=$times")
            assertEquals(listOf(632_000L, 632_000L), times.takeLast(2))
            assertEquals(ResultState.Completed, saved.state)
            assertEquals("2/41", saved.evidenceId)
            assertEquals(PostId.Reply(41), jumps.single())
            assertEquals(1, calls.count { it == "submit" })
            if (trace) {
                val report = assertNotNull(api.trace.summary())
                for (event in listOf("提交手势", "表单读取", "提交前边界读取", "回复提交", "即时回读", "编辑器收起", "等待补充额度",
                    "批次最多需要 GET 2", "剩余 GET 1", "核对相邻页", "正文已见", "落盘后 已完成")) assertContains(report, event)
                assertEquals(5, report.lines().count { "后台核验读取" in it })
                assertFalse("进入视口" in report || "页面已应用" in report)
            } else assertNull(api.trace.summary())
        }
    }

    @Test fun roundSixEmptyWindowDoesNotStartTheThirdCheck() = reserveTail(remaining = 0)
    @Test fun roundSixOneGetCanServeAnExplicitPageWhileTheTailWaits() = reserveTail(remaining = 1, explicit = true)
    @Test fun roundSixTwoGetsServeBothRecordsOnTheSameTail() = reserveTail(remaining = 2)
    @Test fun roundSixTwoGetsWithCachedFacesNeedNoExtraWindow() = reserveTail(remaining = 2, faces = true, cached = true)
    @Test fun roundSixTwoGetsCannotStartAnUncachedThreeGetRound() = reserveTail(remaining = 2, faces = true)

    @Test fun roundSixPlainNeighborSharesFaceBatchWithoutRoot() = reserveTail(2, faces = true, plain = true)
    @Test fun roundSixExplicitFirstSharesThreeAvailableReads() = reserveTail(3, faces = true, explicitFirst = true)

    private fun reserveTail(remaining: Int, explicit: Boolean = false, faces: Boolean = false, cached: Boolean = false,
                            plain: Boolean = false, explicitFirst: Boolean = false) = runTest(timeout = 20.seconds) {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val root = "0000000000"
        val script = "face[10]=['em/em01.gif',''];\nface[11]=['em/em02.gif',''];"
        val icon = if (faces) "<img src='${parseEmoticons(root, script).getValue(10)}'>" else ""
        val edge = text.substringBefore("<div class=k_flr id=pid41>")
        val link = "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
        val draft = if (faces) reply.copy(body = "远山和树。\n[s:10]") else reply
        val tail = old.copy(creation = draft, state = ResultState.Checking, checks = 2, origin = "1.2.0", nextAt = 1,
            replyCheck = old.replyCheck!!.copy(smileRoot = root.takeIf { faces }))
        val neighbor = tail.copy(id = "neighbor", creation = draft.copy(body = "另一条回复"),
            replyCheck = if (plain) old.replyCheck else tail.replyCheck)
        val first = if (!explicitFirst) emptyList() else listOf(tail.copy(id = "first", creation = reply.copy(body = "明确的回复"),
            replyCheck = ReplyCheck(71, PageKey.Read(topic), PostId.Reply(38), expected = PostId.Reply(39))))
        fun single(n: Int): Attempt {
            val ref = TopicRef(n.toLong(), "abc")
            val target = reply.target.copy(topic = ref)
            return tail.copy(id = "single-$n", target = target, creation = reply.copy(target = target), nextAt = 0,
                replyCheck = ReplyCheck(71, PageKey.Read(ref), PostId.Reply(40), expected = PostId.Reply(41)))
        }
        val spent = List(4 - remaining) { single(10 + it) }
        val extra = if (explicit) listOf(single(20).copy(nextAt = 1)) else emptyList()
        val store = Store(AccountData(1, attempts = spent + first + tail + neighbor + extra))
        val paths = mutableListOf<Pair<Long, String>>()
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            if (req.url.encodedPath.endsWith("face.js")) {
                paths += testScheduler.currentTime to "faces"
                respond(script)
            } else {
                val id = req.url.parameters["tid"]!!.toInt()
                val page = req.url.parameters["page"]?.toInt() ?: 1
                assertEquals(PageKey.Read(TopicRef(id.toLong(), "abc"), page).address(), req.url.toString())
                paths += testScheduler.currentTime to "$id:$page"
                respond(when {
                    id != 2 -> text.replace("tid=2&", "tid=$id&")
                    page == 1 -> if (!explicitFirst) edge + link else edge.replace("<div class=k_flr id=pid40>",
                        """<div class=k_flr id=pid39><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
                        <div class=k_flr_body>明确的回复</div></div><div class=k_flr id=pid40>""") + link
                    else -> {
                        val last = text.replace("pid40", "pid42")
                        (if (faces) last.replace("<img src='https://example.org/a.png'>", icon) else last) +
                            """<div class=k_flr id=pid43><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
                            <div class=k_flr_body>另一条回复</div></div>"""
                    }
                })
            }
        }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            if (cached) { api.emoticons(root); assertEquals(listOf(0L to "faces"), paths); paths.clear() }
            val library = Library(backgroundScope, store) { fail() }
            // The final GET can set refillAt before the batch has returned from Default.
            // Observe the next planning pass after its cooldown before advancing virtual time.
            val replanned = CompletableDeferred<Unit>()
            val recovery = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), {
                if (library.data.value.recoveryWindow.remaining == 0 && paths.isNotEmpty() &&
                    testScheduler.currentTime >= paths.last().first + 10_000) replanned.complete(Unit)
                false
            }, { fail() }) {}
            val prefix = spent.indices.map { 2_000L + it * 10_000L to "${10 + it}:1" }
            library.data.first { data -> spent.all { row -> data.historyOfActions.any { it.id == row.id } } }
            assertEquals(prefix, paths)
            val readyAt = 2_000L + spent.size * 10_000L
            val availableAt = when {
                remaining == 0 -> prefix.last().first + 300_000
                explicit || faces && !cached && remaining < 3 -> readyAt + 300_000
                else -> readyAt
            }
            val before = if (explicit) prefix + (readyAt to "20:1") else prefix
            if (explicit) {
                library.data.first { data -> data.operations.count { !it.checkingNow && it.checks == 3 } > spent.size }
                assertEquals(before, paths, "a single-page task must not wait for the adjacent page budget")
            }
            // The history emission happens on Default before recoverReading returns. Advancing the
            // test clock there can move the start of the consumer's 10 s delay by 9,999 ms.
            // For a runnable batch, let runTest reach the next dispatch itself. For a blocked
            // batch, wait for the durable deadline before jumping to one millisecond before it.
            if (availableAt != readyAt) {
                library.data.first { it.recoveryWindow.refillAt > 0 }
                if (explicit || remaining == 0) replanned.await()
                repeat(3) { recovery.connected() }
                advanceTimeBy(availableAt - testScheduler.currentTime - 1)
                runCurrent()
            }
            assertEquals(before, paths)
            val waiting = store.records.recoveryWindow
            assertEquals(if (explicit) 0 else remaining, waiting.remaining)
            assertEquals(if (readyAt == availableAt) 0L else availableAt, waiting.refillAt)
            assertEquals(tail, store.records.attempts.single { it.id == tail.id })
            assertEquals(neighbor, store.records.attempts.single { it.id == neighbor.id })
            val done = library.data.first { data -> data.operations.all { it.checks == 3 && !it.checkingNow } }
            val required = if (faces && !cached) listOf("faces", "2:1", "2:2") else listOf("2:1", "2:2")
            assertEquals(before + required.map { availableAt to it }, paths)
            assertEquals("2/41", done.historyOfActions.single { it.id == tail.id }.evidenceId)
            assertEquals("2/43", done.historyOfActions.single { it.id == neighbor.id }.evidenceId)
            if (explicitFirst) assertEquals("2/39", done.historyOfActions.single { it.id == "first" }.evidenceId)
            assertTrue(done.attempts.isEmpty())
            assertEquals(1, engine.requestHistory.count { it.url.parameters["tid"] == "2" && it.url.parameters["page"] == "2" })
        }
    }

    @Test fun roundSixThrottleAndLostTransportSpendOnlyTheDeliveredGet() = runTest(timeout = 20.seconds) {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val first = old.copy(state = ResultState.Checking, origin = "1.2.1")
        val store = Store(AccountData(1, attempts = listOf(first)))
        val library = Library(backgroundScope, store) { fail() }
        val reads = mutableListOf<Long>()
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals(PageKey.Read(topic).address(), req.url.toString())
            reads += testScheduler.currentTime
            when (reads.size) {
                1 -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "90"))
                2 -> throw kotlinx.io.IOException("offline")
                else -> respond(text)
            }
        }
        ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val worker = OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            for (n in 1..3) {
                val saved = library.data.first { it.operations.single().let { row -> row.checks == n && !row.checkingNow } }
                assertEquals(4 - n, saved.recoveryWindow.remaining)
                assertEquals(n, reads.size)
                repeat(3) { worker.connected() }
            }
            assertEquals(listOf(2_000L, 92_000L, 392_000L), reads)
            assertEquals("2/41", store.records.historyOfActions.single().evidenceId)
        }
    }

    @Test fun roundSixWaitingForRefillSurvivesAReaderRestart() = runTest(timeout = 20.seconds) {
        val clock = object : kotlin.time.Clock { override fun now() = kotlin.time.Instant.fromEpochMilliseconds(testScheduler.currentTime) }
        val edge = text.substringBefore("<div class=k_flr id=pid41>")
        val link = "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
        val first = old.copy(state = ResultState.Checking, origin = "1.2.1")
        val store = Store(AccountData(1, attempts = listOf(first)))
        val paths = mutableListOf<Pair<Long, Int>>()
        for (restart in listOf(false, true)) {
            val scope = CoroutineScope(backgroundScope.coroutineContext + Job(backgroundScope.coroutineContext[Job]))
            val library = Library(scope, store) { fail() }
            val engine = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                val page = req.url.parameters["page"]?.toInt() ?: 1
                paths += testScheduler.currentTime to page
                respond(when {
                    page == 2 && restart -> text.replace("pid40", "pid42")
                    page == 2 -> edge.replace("pid40", "pid42")
                    paths.size == 1 -> edge
                    else -> edge + link
                })
            }
            try {
                ForumClient(Session(clock, pause = {}), {}, HttpClient(engine)).use { api ->
                    api.bindOwner(71)
                    val worker = OperationRecovery(scope, library, api, ForumRepository(scope, store, { fail() }), { false }, { fail() }) {}
                    if (!restart) {
                        library.data.first { it.attempts.singleOrNull()?.let { row -> row.checks == 2 && !row.checkingNow } == true }
                        advanceTimeBy(350_000); runCurrent()
                        assertEquals(listOf(2_000L to 1, 32_000L to 1, 32_000L to 2), paths)
                        assertEquals(2, store.records.attempts.single().checks)
                    } else {
                        repeat(4) { worker.connected() }
                        val saved = library.data.first { it.historyOfActions.isNotEmpty() }.historyOfActions.single()
                        assertEquals(listOf(632_000L to 1, 632_000L to 2), paths.takeLast(2))
                        assertEquals(3, saved.checks)
                        assertEquals("2/41", saved.evidenceId)
                    }
                }
            } finally { scope.cancel(); scope.coroutineContext[Job]!!.join() }
            store.records = Json.decodeFromString<AccountData>(Json.encodeToString(store.records)).recoverInterrupted()
        }
    }

    @Test fun lostFaceReplySurvivesRestartAndCrossesTheTailOnlyOnce() = runTest {
        val root = "0000000000"
        val script = "face[10]=['em/em01.gif',''];\nface[11]=['em/em02.gif',''];\nface[12]=['em/em03.gif',''];"
        val table = parseEmoticons(root, script)
        val draft = reply.copy(body = "远山和树。\n[s:10][s:10][s:11]", category = "2")
        val form = newExample.replace("value=new", "value=reply").replace("name=tid value=0", "name=tid value=2")
            .replace("</form>", "<div class=ped_facebox><div id=smiliebox></div></div></form>") +
            "<script src='data/bbscache/face.js'></script><script>var imgpath = '$root';</script>"
        val before = text.substringBefore("<div class=k_flr id=pid41>")
        val store = Store(AccountData(1))
        var sent = 0
        val engine = MockEngine { req -> when {
            req.method == HttpMethod.Post -> { sent++; throw kotlinx.io.IOException("lost") }
            req.url.encodedPath == "/post.php" -> respond(form)
            req.url.encodedPath.endsWith("face.js") -> respond(script)
            sent == 0 -> respond(before)
            else -> throw kotlinx.io.IOException("offline")
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val library = Library(backgroundScope, store) { fail() }
            val composer = Composer(backgroundScope, library, ForumRepository(backgroundScope, store, { fail() }), api, { fail() }, { fail() })
            composer.open(draft.target)
            composer.state.first { it?.defaults != null }
            composer.emoticons()
            composer.edit(draft)
            composer.send()
            assertNull(composer.state.first { it == null || !it.sending })
            assertEquals(ResultState.Checking, store.records.attempts.single().state)
            assertEquals(1, sent)
            assertEquals(1, engine.requestHistory.count { it.url.encodedPath.endsWith("face.js") })
        }
        val row = Json.decodeFromString<Attempt>(Json.encodeToString(store.records.attempts.single())).copy(nextAt = 0)
        assertEquals(setOf(10,11), row.faces?.used?.keys)
        val icons = listOf(10,10,11).joinToString("") { "<img src='${table.getValue(it)}'>" }
        val after = text.replace("<img src='https://example.org/a.png'>", icons)
        fun match(value: Attempt, html: String) = matchReading(listOf(value), ForumParser.parse(PageKey.Read(topic), html) as ForumPage.Reading, 71, html)
        assertEquals(1, match(row, after).size)
        assertTrue(match(row, after.replace(root, "1111111111")).isEmpty())
        assertTrue(match(row, after.replaceFirst("em01", "em02")).isEmpty())
        assertTrue(match(row, after.replace("pid41><a", "pid41><a").replace("uid=71'>甲", "uid=72'>甲")).isEmpty())
        assertTrue(match(row, after + after.substringAfter(before).replace("pid41", "pid42")).isEmpty())
        assertTrue(match(row.copy(faces = null), after).isEmpty())
        val editTarget = Target(Operation.Edit, 1, topic, MemberRef(71), PostId.Reply(41))
        val edit = row.copy(target = editTarget, creation = draft.copy(target = editTarget), replyCheck = null)
        assertEquals(ResultState.Satisfied, match(edit, after).single().state)
        assertTrue(edit.copy(faces = null).missingFaces())
        for (legacy in listOf(false, true)) {
            val persisted = if (legacy) row.copy(faces = null, origin = "1.2.0") else row
            val restored = Store(AccountData(1, attempts = listOf(persisted)))
            val reads = MockEngine { req ->
                assertEquals(HttpMethod.Get, req.method)
                when {
                    req.url.encodedPath.endsWith("face.js") -> { assertTrue(legacy); respond(script) }
                    req.url.encodedPath != "/read.php" -> fail("unexpected read")
                    req.url.parameters["page"] == "2" -> respond(after.replace("pid40", "pid42"))
                    else -> respond(before + "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>")
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(reads)).use { api ->
                api.bindOwner(71)
                val library = Library(backgroundScope, restored) { fail() }
                OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, restored, { fail() }), { false }, { fail() }) {}
                library.data.first { it.historyOfActions.isNotEmpty() }
                assertEquals("2/41", restored.records.historyOfActions.single().evidenceId)
                assertEquals(if (legacy) 3 else 2, reads.requestHistory.size)
                assertEquals(1, restored.records.historyOfActions.single().checks)
            }
        }
        assertEquals(1, sent)
    }

    @Test fun differentBytesCanEnterTheSecondTransaction() = runTest {
        val draft = reply.copy(body = "补图", files = 1)
        val store = Store(AccountData(1))
        val library = Library(backgroundScope, store) { fail() }
        suspend fun begin(id: String, value: Byte) {
            val extras = Extras(uploads = listOf(Upload("png", byteArrayOf(value))))
            val row = Attempt(id, draft.target, draft, origin = "1.2.1", digest = draft.intentDigest(extras, id))
            library.begin(row, draft, extras)
            library.finish(row, Receipt.Unknown)
        }
        begin("one", 1)
        assertTrue(store.records.attempts.single().archived)
        assertFailsWith<ForumFailure> { begin("same", 1) }
        begin("two", 2)
        assertEquals(2, store.records.attempts.size)
    }

    private val topic = TopicRef(2, "abc")
    private val reply = Draft(Target(Operation.Reply, 1, topic), body = "远山和树。\n[img]https://example.org/a.png[/img]")
    private val old = Attempt("29", reply.target, reply, replyCheck = ReplyCheck(71, PageKey.Read(topic), PostId.Reply(40)))
    private val text = viewerMenu + """<div class=k_head_acts><a href='post.php?action=reply&tid=2&fid=1'>回复</a></div>
        <div class=k_flr id=pid40><div class=k_flr_body>旧楼</div></div>
        <div class=k_flr id=pid41><a class=k_flr_name href='profile.php?action=show&uid=71'>甲</a>
        <div class=k_flr_body>远山和树。<br><img src='https://example.org/a.png'></div></div>"""

    @Test fun everyOperationHasAnExplicitEvidenceSourceAndNeverAcceptsGenericSuccess() {
        assertEquals(31, Operation.entries.size)
        for (op in Operation.entries) {
            assertEquals(op.search, op.evidence == Evidence.Query)
            for (fragment in listOf("操作完成", "成功", "1", "no", "<script>alert('购买成功')</script>", "{\"ok\":true}")) {
                assertEquals(Receipt.Unknown, WriteForms.receipt(op, fragment, 71), op.name)
            }
            assertIs<Receipt.Rejected>(WriteForms.receipt(op, "权限不足", 71))
        }
    }

    @Test fun scopedNoticesRequireOneVisibleMatchingAction() {
        for ((op, message) in listOf(Operation.New to "发帖成功", Operation.Reply to "回复成功", Operation.Quote to "回复成功",
            Operation.Edit to "编辑成功", Operation.Buy to "购买成功", Operation.Mail to "消息发送成功")) {
            val notice = "<div class=k_msgbox><div class=k_msgbox_txt>$message</div></div>"
            assertEquals(when (op) { Operation.Buy -> Receipt.Paid; Operation.Mail -> Receipt.Accepted; else -> Receipt.Confirmed },
                WriteForms.receipt(op, viewerMenu + notice, 71))
            for (outer in listOf(".k_flr_body", ".k_msg_read_body", ".nickname", ".signature", ".rightboxa", ".ad", "blockquote", "aside")) {
                val tag = if (outer.startsWith('.')) "div" else outer
                val html = viewerMenu + "<$tag class=${outer.drop(1)}>$notice</$tag>"
                assertEquals(Receipt.Unknown, WriteForms.receipt(op, html, 71), outer)
            }
            for (bad in listOf(notice + notice, "<div hidden>$notice</div>", notice + "<div class=error>余额不足</div>",
                notice.replace(message, "转账成功"), notice.replace(message, "$message，失败"))) {
                assertEquals(Receipt.Unknown, WriteForms.receipt(op, viewerMenu + bad, 71))
            }
        }
    }

    @Test fun serializedLegacyBatchesBalanceAcrossRepeatedUpgrades() {
        for (n in listOf(0, 1, 35, 140)) {
            val raw = (0 until n).joinToString { i -> """{"id":"old-$i","target":{"operation":"${listOf("Transfer", "Claim", "Mail", "Search", "Buy")[i % 5]}"}}""" }
            val data = Json.decodeFromString<AccountData>("""{"version":1,"attempts":[$raw]}""").migrateDrafts()
            assertEquals(n, data.operations.size)
            assertEquals(n, data.operations.distinctBy { it.id }.size)
            assertTrue(data.operations.all { it.createdAt == null && it.archived })
            assertEquals(n / 5, data.historyOfActions.size)
            assertEquals(data, Json.decodeFromString<AccountData>(Json.encodeToString(data)).migrateDrafts())
        }
        val pending = reply.copy(pending = true)
        val migrated = AccountData(1, drafts = listOf(pending, reply)).migrateDrafts()
        val combined = migrated.copy(drafts = listOf(pending, reply)).migrateDrafts()
        assertEquals(migrated, combined)
        assertEquals(reply, combined.attempts.single().creation)
        assertEquals(reply, combined.drafts.single())
        assertFails { combined.copy(attempts = combined.attempts + combined.attempts.single().copy(creation = null)).copy(drafts = listOf(pending)).migrateDrafts() }
    }

    @Test fun transferUsesRecipientAndNormalizedAmountButNeverTheMemo() {
        val draft = Draft(Target(Operation.Transfer), recipient = "甲", body = "留言")
        val input = Extras(amount = "1.50")
        val row = Attempt("one", draft.target, digest = draft.intentDigest(input, "one"), archived = true)
        assertTrue(row.risk(draft.copy(body = "另一个附言"), input.copy(amount = "1.5")))
        assertFalse(row.risk(draft.copy(recipient = "乙"), input))
        assertFalse(row.risk(draft, input.copy(amount = "2")))
        val json = Json.encodeToString(row)
        assertFalse(listOf("甲", "留言", "1.50").any { it in json })
        val packet = Attempt("old", Target(Operation.New, 1), Draft(Target(Operation.New, 1), title = "一", body = "原稿"), packet = true)
        assertTrue(packet.blocks(packet.creation!!.copy(keywords = "另一个关键词")))
        assertFalse(packet.blocks(packet.creation.copy(title = "二", body = "另一篇")))
        assertTrue(packet.risk(packet.creation.copy(title = "二"), Extras(packet = "2")))
    }

    @Test fun receipt24CannotRelease06Or20AndOneRowCannotSatisfyTwoIntents() {
        val mail = Draft(Target(Operation.Mail), "星空", "旧消息", recipient = "小川")
        val legacy = listOf("06", "20").map { Attempt(it, mail.target, mail) }
        val recent = Attempt("24", mail.target, mail.copy(body = "新消息"), mailCheck = MailCheck(71, listOf(10), true))
        val page = CommunityPages.parse(CommunityRoute(Section.Tracking), trackingRow, 71)
        assertTrue(matchTracking(legacy + recent, page, 71).isEmpty())
        val result = matchTracking(listOf(recent), page, 71).single()
        assertEquals("24", result.row.id)
        assertEquals(ResultState.Accepted, result.state)
        assertTrue(matchTracking(legacy + recent, page, 72).isEmpty())
        assertTrue(matchTracking(listOf(recent, recent.copy(id = "another")), page, 71).isEmpty())
    }

    @Test fun roundFourTrackingRechecksContendersAndOccupiedIdsInsideTheTransaction() = runTest {
        val a = Draft(Target(Operation.Mail), "星空", "第一封", recipient = "小川")
        val b = a.copy(body = "第二封")
        val first = Attempt("a", a.target, a, origin = "1.2.1", state = ResultState.Checking, mailCheck = MailCheck(71, listOf(10), true))
        val second = first.copy(id = "b", creation = b)
        val page = CommunityPages.parse(CommunityRoute(Section.Tracking), trackingRow, 71)
        val result = matchTracking(listOf(first), page, 71).single()
        for (ids in listOf(listOf(14L), listOf(15L), listOf(15L, 14L), listOf(14L, 15L), listOf(14L, 14L))) {
            val source = trackingRow.substringAfter("<table class=k_msg_tbl>").substringBefore("</table>")
            val html = trackingRow.replace(source, ids.joinToString("") { source.replace("14", it.toString()) })
            val list = CommunityPages.parse(CommunityRoute(Section.Tracking), html, 71)
            assertTrue(matchTracking(listOf(first, second), list, 71).isEmpty())
        }
        for (other in listOf(second.copy(archived = true), second.copy(mailCheck = null),
            second.copy(state = ResultState.Accepted, creation = null, digest = b.intentDigest(Extras(), second.id)),
            second.copy(state = ResultState.Accepted, creation = null, evidenceId = "tracking/14"))) {
            val store = Store(Json.decodeFromString(Json.encodeToString(AccountData(1, attempts = listOf(first), historyOfActions = listOf(other)))))
            val library = Library(backgroundScope, store) { fail() }
            library.resolve(listOf(result))
            assertEquals(first, store.records.attempts.single())
            store.records = store.records.copy(attempts = listOf(first.copy(state = ResultState.Unknown)))
            val actual = library.finish(first, Receipt.Accepted, evidence = "tracking/14")
            assertEquals(ResultState.Checking, actual.state)
            assertTrue(actual.blocks(a))
            assertNull(actual.evidenceId)
        }
        for (excluded in listOf(second.copy(state = ResultState.Rejected), second.copy(mailCheck = MailCheck(72, emptyList(), true)),
            second.copy(creation = b.copy(recipient = "其他人")), second.copy(mailCheck = MailCheck(71, listOf(14), true)))) {
            assertEquals(first, matchTracking(listOf(first, excluded), page, 71).single().row)
        }
    }

    @Test fun interruptedLifecyclePreservesPreparedDraftAndGuardsPossibleSend() {
        val prepared = old.copy(state = ResultState.Prepared, origin = "1.2.1")
        val data = AccountData(1, drafts = listOf(reply), attempts = listOf(prepared, prepared.copy(id = "sent", state = ResultState.Unknown)))
            .recoverInterrupted()
        assertEquals(ResultState.NotSent, data.historyOfActions.single().state)
        assertEquals(reply, data.drafts.single())
        assertTrue(data.attempts.single().blocks(reply))
        assertEquals(ResultState.Checking, data.attempts.single().state)
        assertEquals(data, data.recoverInterrupted())
    }

    private class Store(var records: AccountData) : LibraryStore, PageStore {
        var onSave: (AccountData) -> Unit = {}
        override suspend fun read() = records
        override suspend fun update(transform: (AccountData) -> AccountData) = transform(records).also { onSave(it); records = it }
        override suspend fun get(key: String): Snapshot? = null
        override suspend fun put(key: String, value: Snapshot) = Unit
        override suspend fun keys() = emptySet<String>()
        override suspend fun removeTopic(topicId: Long) = Unit
    }

    @Test fun onlyConsecutivePagesWithTheSameOwnerAndUniqueBodyCanResolveTheReply() {
        val boundary = text.substringBefore("<div class=k_flr id=pid41>")
        val next = "<div class=pages><a href='read.php?tid=2&sf=abc&page=2'>下一页</a></div>"
        fun parse(n: Int, html: String) = ForumParser.parse(PageKey.Read(topic, n), html) as ForumPage.Reading
        val first = parse(1, boundary + next)
        val last = parse(2, text.replace("pid40", "pid42"))
        val row = old.copy(replyCheck = old.replyCheck!!.copy(requireNext = true))
        assertEquals("2/41", matchReply(row, listOf(first, last), 71)?.proof)
        assertNull(matchReply(row, listOf(first), 71))
        assertNull(matchReply(row, listOf(first, last), 72))
        assertNull(matchReply(row, listOf(parse(1, text + next), last), 71))
        assertNull(matchReply(row, listOf(first, parse(3, text)), 71))
    }

    @Test fun delayedRowsKeepTheirBudgetAndArchiveDoesNotDiscardConcurrentEvidence() = runTest {
        val ready = old.copy(state = ResultState.Checking, origin = "1.2.0", checks = 2)
        val waiting = ready.copy(id = "later", nextAt = nowMillis() + 100_000)
        val store = Store(AccountData(1, attempts = listOf(ready, waiting)))
        val library = Library(backgroundScope, store) { fail() }
        val reserved = library.reserveChecks(listOf(ready, waiting)).single()
        assertEquals(ready, reserved)
        assertTrue(library.reserveChecks(listOf(reserved, waiting)).isEmpty())
        val dispatched = library.startChecks(listOf(reserved), nowMillis()).single()
        assertEquals(ResultState.Checking, dispatched.state)
        assertEquals(3, dispatched.checks)
        assertFalse(dispatched.archived)
        library.finishChecks(listOf(reserved), setOf(reserved.id))
        val exhausted = store.records.attempts.first { it.id == ready.id }
        assertEquals(ResultState.Unverifiable, exhausted.state)
        assertTrue(exhausted.archived)
        assertTrue(waiting in store.records.attempts)
        library.archive(listOf(waiting))
        library.awaitWrites()
        library.resolve(listOf(Resolution(waiting, ResultState.Completed, "本人新楼", "2/41")))
        assertTrue(store.records.historyOfActions.single().archived)
        library.resolve(listOf(Resolution(exhausted, ResultState.Completed, "同一楼", "2/41")))
        assertEquals(exhausted, store.records.attempts.single())
        library.finish(waiting, Receipt.Unknown)
        assertEquals(ResultState.Completed, store.records.historyOfActions.single().state)
    }

    @Test fun paidReceiptSurvivesLateFailureAndSuccessfulReread() = runTest {
        val buy = Target(Operation.Buy, topic = topic, post = PostId.Original, floor = 0)
        val pending = Attempt("payment", buy, origin = "1.2.1")
        val store = Store(AccountData(1))
        val library = Library(backgroundScope, store) { fail() }
        library.begin(pending, Draft(buy))
        library.finish(pending, Receipt.Paid)
        library.finish(pending, Receipt.Unknown)
        assertEquals(ResultState.Refresh, store.records.historyOfActions.single().state)
        assertFailsWith<ForumFailure> { library.begin(pending.copy(id = "again"), Draft(buy), acknowledged = true) }
        library.finish(pending)
        val done = store.records.historyOfActions.single()
        assertTrue(done.paid)
        assertEquals(ResultState.Completed, done.state)
    }

    @Test fun oneReadRecovers29WithoutReplayingOrTakingAnAmbiguousPost() = runTest {
        val data = AccountData(1, attempts = listOf(old, old.copy(id = "other", creation = reply.copy(body = "后来另一篇")))).migrateDrafts()
        val store = Store(data)
        val library = Library(backgroundScope, store) { fail() }
        val engine = MockEngine { req ->
            assertEquals(HttpMethod.Get, req.method)
            assertEquals("/read.php", req.url.encodedPath)
            assertEquals(setOf("tid", "sf"), req.url.parameters.names())
            respond(text)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val repository = ForumRepository(backgroundScope, store, { fail() })
            OperationRecovery(backgroundScope, library, api, repository, { false }, { fail() }) {}
            val updated = library.data.first { it.historyOfActions.any { row -> row.id == "29" } }
            assertEquals(1, engine.requestHistory.size)
            assertEquals(ResultState.Completed, updated.historyOfActions.single().state)
            assertEquals(reply, updated.historyOfActions.single().creation)
            assertEquals("other", updated.attempts.single().id)
            val parsed = ForumParser.parse(PageKey.Read(topic), text) as ForumPage.Reading
            assertTrue(matchReading(listOf(old, old.copy(id = "same")), parsed, 71, text).isEmpty())
            assertTrue(matchReading(listOf(old), parsed, 72, text).isEmpty())
            library.archive(updated.operations)
            library.awaitWrites()
            assertTrue(library.data.value.operations.all { it.archived })
            assertEquals(1, engine.requestHistory.size)
        }
    }
}
