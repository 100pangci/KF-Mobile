package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.Session
import app.kf.site.viewerMenu
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FavoriteSyncTest {
    @Test fun delayedBookmarkMembershipAcrossRestartNeverRepeatsTheWrite() = runTest {
        val topic = Topic(TopicRef(1, "abc"), "游记")
        val store = Store()
        var writes = 0
        var visible = false
        val engine = MockEngine { req -> when (req.url.encodedPath) {
            "/profile.php" -> {
                val rows = if (visible) "<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=1&sf=abc'>游记</a></td><td><input name='delid[]' value=1></td></tr>" else ""
                respond(viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (visible) 1 else 0} 篇</div><table class=k_fav_tbl>$rows</table></div>")
            }
            "/read.php" -> respond(viewerMenu + "<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=1&sf=abc'>收藏</a></div>")
            "/kf_tidfavor.php" -> { writes++; respond("操作完成") }
            else -> fail()
        } }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val notices = mutableListOf<Problem>()
            repeat(2) {
                val library = Library(backgroundScope, store) { fail() }
                val sync = FavoriteSync(backgroundScope, library, api, { fail() }, { notices += it })
                sync.change(listOf(topic), true)
                sync.state.first { !it.busy }
            }
            assertEquals(1, writes)
            assertTrue(notices.isEmpty())
            assertEquals(ResultState.Checking, store.data.attempts.single().state)
            assertEquals(2, engine.requestHistory.count { it.url.encodedPath == "/profile.php" })
            assertTrue(store.data.confirmedBookmarks.isEmpty())
            visible = true
            store.data = store.data.copy(attempts = store.data.attempts.map { it.copy(nextAt = 0) })
            val library = Library(backgroundScope, store) { fail() }
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            library.data.first { it.confirmedBookmarks == setOf(1L) }
            assertEquals(setOf(1L), store.data.confirmedBookmarks)
            assertEquals(ResultState.Satisfied, store.data.historyOfActions.single().state)
            assertEquals(1, store.data.historyOfActions.single().checks)
            assertEquals(1, writes)
        }
    }

    @Test fun delayedRemovalDoesNotSendAnotherFormOrDeleteTheLocalCopyEarly() = runTest {
        val topic = Topic(TopicRef(1, "abc"), "游记")
        val store = Store().apply { data = data.syncBookmarks(listOf(topic), true) }
        var writes = 0
        var visible = true
        var inventories = 0
        val engine = MockEngine { req ->
            assertEquals("/profile.php", req.url.encodedPath)
            if (req.method == io.ktor.http.HttpMethod.Post) {
                writes++
                throw kotlinx.io.IOException("lost removal receipt")
            }
            inventories++
            val row = if (visible) "<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=1&sf=abc'>游记</a></td><td><input name='delid[]' value=1></td></tr>" else ""
            respond(viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 ${if (visible) 1 else 0} 篇</div>" +
                "<form method=post action='profile.php?action=favor&'><input type=radio name=job value=clear><table class=k_fav_tbl>$row</table></form></div>")
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            repeat(2) {
                val sync = FavoriteSync(backgroundScope, Library(backgroundScope, store) { fail() }, api, { fail() }, { fail() })
                sync.change(listOf(topic), false)
                assertNull(sync.state.first { !it.busy }.problem)
            }
            assertEquals(1, writes)
            assertEquals(1, inventories)
            assertEquals(1L, store.data.bookmarks.single().ref.id)
            visible = false
            store.data = store.data.copy(attempts = listOf(store.data.attempts.single().copy(nextAt = 0)))
            val library = Library(backgroundScope, store) { fail() }
            OperationRecovery(backgroundScope, library, api, ForumRepository(backgroundScope, store, { fail() }), { false }, { fail() }) {}
            library.data.first { it.historyOfActions.isNotEmpty() }
            assertTrue(store.data.bookmarks.isEmpty())
            assertEquals(ResultState.Satisfied, store.data.historyOfActions.single().state)
            assertEquals(2, inventories)
            assertEquals(1, writes)
        }
    }

    @Test fun busyInventoryOrMutationStopsBatchWithoutAutomaticFollowUps() = runTest {
        for (limitOn in listOf("/profile.php", "/read.php", "/kf_tidfavor.php")) {
            val engine = MockEngine { req ->
                val path = req.url.encodedPath
                val body = when (path) {
                    "/profile.php" -> viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 0 篇</div><table class=k_fav_tbl></table></div>"
                    "/read.php" -> viewerMenu + "<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=1&sf=abc'>收藏</a></div>"
                    "/kf_tidfavor.php" -> "收藏成功"
                    else -> fail()
                }
                if (path == limitOn) respond(body, headers = io.ktor.http.headersOf("Retry-After", "30")) else respond(body)
            }
            val store = Store()
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val sync = FavoriteSync(backgroundScope, Library(backgroundScope, store) { fail() }, api, { fail() }, {})
                sync.change((1L..2L).map { Topic(TopicRef(it, "abc"), "游记") }, true)
                assertEquals(Problem.Busy, sync.state.first { !it.busy }.problem)
                assertEquals(limitOn, engine.requestHistory.last().url.encodedPath)
                assertEquals(1, engine.requestHistory.count { it.url.encodedPath == limitOn })
                assertEquals(if (limitOn == "/kf_tidfavor.php") 1 else 0, store.data.attempts.size)
            }
        }
    }

    @Test fun standaloneBookmarkNoticeAllowsBatchingButTheFinalInventoryDecidesMembership() = runTest {
        val notice = """<head><meta http-equiv=refresh content="3;url=profile.php?action=favor"></head>
            <body><center><div>提示信息<br><span style="color:red">帖子收藏成功</span><br><a href="profile.php?action=favor">如果您的浏览器没有自动跳转,请点击这里</a></div></center></body>"""
        for (reply in listOf(notice, notice.replace("帖子收藏成功", "操作完成"), notice.replaceFirst("favor", "modify"),
            notice.replace("3;url", "1;url"), notice.replace("<span", "<span hidden"), "$notice 失败")) {
            val topics = (1L..2L).map { Topic(TopicRef(it, "abc"), "游记") }
            val store = Store()
            var lists = 0
            val actions = mutableListOf<Long>()
            val engine = MockEngine { req ->
                val id = req.url.parameters["tid"]
                when (req.url.encodedPath) {
                    "/profile.php" -> {
                        lists++
                        respond(viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 0 篇</div><table class=k_fav_tbl></table></div>")
                    }
                    "/read.php" -> respond(viewerMenu + "<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=$id&sf=abc'>收藏</a></div>")
                    "/kf_tidfavor.php" -> { actions += checkNotNull(id).toLong(); respond(reply) }
                    else -> fail()
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val sync = FavoriteSync(backgroundScope, Library(backgroundScope, store) { fail() }, api, { fail() }, {})
                sync.change(topics, true)
                assertNull(sync.state.first { !it.busy }.problem)
                assertTrue(store.data.attempts.all { it.state == ResultState.Checking })
                assertEquals(if (reply == notice) listOf(1L, 2L) else listOf(1L), actions)
                assertEquals(2, lists)
                assertTrue(store.data.confirmedBookmarks.isEmpty())
            }
        }
    }
    @Test fun queuedRemovalStopsWhenTheInFlightInventoryIsRateLimited() = runTest {
        val topic = Topic(TopicRef(1, "abc"), "夜景")
        val store = Store().apply { data = data.syncBookmarks(listOf(topic), true) }
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val engine = MockEngine {
            started.complete(Unit)
            release.await()
            respond("", HttpStatusCode.TooManyRequests)
        }
        ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
            api.bindOwner(71)
            val sync = FavoriteSync(backgroundScope, Library(backgroundScope, store) { fail() }, api, { fail() }, {})
            sync.refresh()
            started.await()
            sync.change(listOf(topic), false)
            release.complete(Unit)
            assertEquals(Problem.Busy, sync.state.first { !it.busy }.problem)
            assertEquals(1, engine.requestHistory.size)
            assertEquals(setOf(1L), store.data.confirmedBookmarks)
        }
    }

    @Test fun stoppingDuringRateWaitDoesNotDispatchAndA429CannotReplayActions() = runTest {
        for (limit in listOf(false, true)) {
            val topics = (1L..3L).map { Topic(TopicRef(it, "abc"), "夜景") }
            val store = Store().apply { data = data.withBookmarks(topics) }
            val saved = mutableListOf<Long>()
            val attempts = mutableListOf<Long>()
            var reads = 0
            val waiting = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var slot = 0
            val session = Session(pause = { if (!limit && ++slot == 2) { waiting.complete(Unit); resume.await() } })
            val engine = MockEngine { req ->
                val tid = req.url.parameters["tid"]
                when (req.url.encodedPath) {
                    "/profile.php" -> {
                        reads++
                        val rows = saved.joinToString("") { "<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>夜景</a></td><td><input name='delid[]' value=$it></td></tr>" }
                        respond(viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 ${saved.size} 篇</div><table class=k_fav_tbl>$rows</table></div>")
                    }
                    "/read.php" -> respond(viewerMenu + "<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=$tid&sf=abc'>收藏</a></div>")
                    "/kf_tidfavor.php" -> {
                        attempts += checkNotNull(tid).toLong()
                        if (attempts.size == 2) respond("", HttpStatusCode.TooManyRequests)
                        else { saved += tid.toLong(); respond("收藏成功") }
                    }
                    else -> fail()
                }
            }
            ForumClient(session, {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val sync = FavoriteSync(backgroundScope, Library(backgroundScope, store) { fail() }, api, { fail() }, {})
                sync.change(topics, true)
                if (!limit) { waiting.await(); sync.stop(); resume.complete(Unit) }
                val done = sync.state.first { !it.busy }
                if (limit) {
                    assertEquals(Problem.Busy, done.problem)
                    assertEquals(1, done.processed)
                    assertEquals(1, reads)
                    assertEquals(listOf(1L, 2L), attempts)
                    sync.refresh()
                    assertNull(sync.state.first { !it.busy }.problem)
                    assertEquals(setOf(1L), store.data.confirmedBookmarks)
                    assertEquals(listOf(1L, 2L), attempts)
                } else assertTrue(attempts.isEmpty())
            }
        }
    }
    private class Store : LibraryStore, PageStore {
        override suspend fun get(key: String): Snapshot? = null
        override suspend fun put(key: String, value: Snapshot) = Unit
        override suspend fun keys() = emptySet<String>()
        override suspend fun removeTopic(topicId: Long) = Unit
        var data = AccountData(1)
        override suspend fun read() = data
        override suspend fun update(transform: (AccountData) -> AccountData) = transform(data).also { data = it }
    }

    @Test fun oneTenAndOneHundredItemsUseTwoInventoriesAndNeverReplayAfterStopping() = runTest {
        for (size in listOf(1, 10, 100, 12)) {
            val topics = (1..size).map { Topic(TopicRef(it.toLong(), "abc"), "示例 $it") }
            val store = Store().apply { data = data.withBookmarks(topics) }
            val saved = mutableSetOf<Long>()
            val written = mutableListOf<Long>()
            val entered = CompletableDeferred<Unit>()
            val resume = CompletableDeferred<Unit>()
            var lists = 0
            var incomplete = false
            val engine = MockEngine { req ->
                val id = req.url.parameters["tid"]?.toLong()
                when (req.url.encodedPath) {
                    "/profile.php" -> {
                        lists++
                        val rows = saved.joinToString("") { "<tr class=k_fav_r><td class=k_fav_title><a href='read.php?tid=$it&sf=abc'>示例</a></td><td><input name='delid[]' value=$it></td></tr>" }
                        respond(viewerMenu + "<div class=k_fav><div class=k_fav_sub>收藏主题 ${saved.size + if (incomplete) 1 else 0} 篇</div><table class=k_fav_tbl>$rows</table></div>")
                    }
                    "/read.php" -> respond(viewerMenu + "<div class=k_head_acts><a href='kf_tidfavor.php?action=favor&tid=$id&sf=abc'>收藏</a></div>")
                    "/kf_tidfavor.php" -> {
                        written += checkNotNull(id)
                        saved += id
                        if (size == 12 && written.size == 3) { entered.complete(Unit); resume.await() }
                        respond("收藏成功")
                    }
                    else -> fail()
                }
            }
            ForumClient(Session(pause = {}), {}, HttpClient(engine)).use { api ->
                api.bindOwner(71)
                val library = Library(backgroundScope, store) { fail() }
                val sync = FavoriteSync(backgroundScope, library, api, { fail() }, {})
                sync.change(topics, true)
                sync.change(topics, true)
                if (size == 12) {
                    entered.await(); sync.stop(); resume.complete(Unit)
                    sync.state.first { !it.busy }
                    assertEquals(setOf(1L, 2L, 3L), store.data.confirmedBookmarks)
                    saved += 4L // The fourth item was added elsewhere.
                    sync.change(topics, true)
                }
                assertNull(sync.state.first { !it.busy }.problem)
                assertEquals(if (size == 12) 4 else 2, lists)
                assertEquals(topics.map { it.ref.id }.filterNot { size == 12 && it == 4L }, written)
                assertEquals(saved, store.data.confirmedBookmarks)
                incomplete = true
                saved.clear()
                sync.change(topics, false)
                assertEquals(Problem.Changed, sync.state.first { !it.busy }.problem)
                assertEquals(size, store.data.confirmedBookmarks.size)
            }
        }
    }
}
