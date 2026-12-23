package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.site.*
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.io.IOException
import kotlin.test.*

class ComposerTest {
    private val target = Target(Operation.Mail)
    private val note = Draft(target, "周末", "周末去爬山吗？", recipient = "小川")
    private class Store : LibraryStore, PageStore {
        var records = AccountData(1)
        var full = false
        var invalidations = 0
        override suspend fun read() = records
        override suspend fun update(transform: (AccountData) -> AccountData): AccountData {
            if (full) throw ForumFailure(Problem.Storage)
            return transform(records).also { records = it }
        }
        override suspend fun get(key: String): Snapshot? = null
        override suspend fun put(key: String, value: Snapshot) = Unit
        override suspend fun keys() = emptySet<String>()
        override suspend fun removeTopic(topicId: Long) = Unit
        override suspend fun markStale(topicId: Long?, boardId: Long?, all: Boolean) { invalidations++ }
    }

    private fun api(engine: MockEngine) = ForumClient(Session(), {}, HttpClient(engine) { followRedirects = false }).apply { bindOwner(71) }
    private fun CoroutineScope.editor(store: Store, api: ForumClient, expired: () -> Unit = { fail() }): Composer {
        val repo = ForumRepository(this, store, { fail() })
        return Composer(this, Library(this, store) {}, repo, api, expired, {})
    }
    private suspend fun Composer.ready() = state.first { it != null && !it.loading && !it.sending && it.restored }!!

    @Test fun stoppingASearchKeepsTheLockWithoutPersistingKeywordsOrReplaying() = runTest {
        val store = Store()
        val gate = CompletableDeferred<Unit>()
        val engine = MockEngine { request ->
            if (request.method == HttpMethod.Post) { gate.complete(Unit); awaitCancellation() }
            respond(searchExample)
        }
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client)
            val query = Target(Operation.Search)
            editor.open(query); editor.ready(); editor.edit(Draft(query, title = "敏感检索")); editor.send(accepted = true)
            gate.await(); assertTrue(editor.state.value!!.waitingForSearch)
            editor.stopWaiting()
            assertEquals(Receipt.Unknown, editor.ready().receipt)
            assertEquals(Draft(query, pending = true), store.records.drafts.single())
            editor.send(accepted = true); editor.close()
            editor.open(query); assertTrue(editor.ready().draft.pending)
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
            assertEquals(1, engine.requestHistory.size)
            assertEquals(0, store.invalidations)
        }
    }

    @Test fun timeoutAndDoubleTapLeaveOneDurableLockUntilExplicitReview() = runTest {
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
            assertEquals(note.copy(pending = true), store.records.drafts.single())
            editor.close(); editor.edit(note.copy(body = "重复")); editor.flush()
            assertTrue(editor.state.value!!.sending)
            release.complete(Unit)
            assertEquals(Receipt.Unknown, editor.ready().receipt)
            assertEquals(1, store.invalidations)
            editor.close()
            val restored = backgroundScope.editor(store, client)
            restored.open(target); val lock = restored.ready().draft
            assertTrue(lock.pending)
            restored.send(); restored.prepare(); restored.close(); restored.remove(lock.copy(pending = false))
            assertTrue(store.records.drafts.single().pending)
            assertEquals(1, posted)
            restored.open(target); restored.ready(); restored.reviewed()
            assertEquals(note, restored.ready().draft)
            assertEquals(1, posted)
            restored.close(); restored.remove(note)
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
        api(engine).use { client ->
            val editor = backgroundScope.editor(store, client) { expired.complete(Unit) }
            editor.open(target); editor.ready(); editor.edit(note); editor.send()
            assertEquals(Problem.Busy, assertIs<Receipt.Rejected>(editor.ready().receipt).problem)
            assertEquals(note, store.records.drafts.single())
            editor.send(); assertEquals(1, posted)
            editor.prepare(); editor.ready(); editor.send(); expired.await()
            assertEquals(2, posted)
            assertEquals(note.copy(pending = true), store.records.drafts.single())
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
            assertEquals(Receipt.Unknown, editor.ready().receipt)
            assertEquals(listOf(Draft(transfer, pending = true)), store.records.drafts)
            assertEquals(1, engine.requestHistory.count { it.method == HttpMethod.Post })
        }
    }
}
