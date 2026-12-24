package app.kf.presentation

import app.kf.data.AccountData
import app.kf.data.LibraryStore
import app.kf.domain.*
import app.kf.site.ForumClient
import app.kf.site.Session
import app.kf.site.viewerMenu
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlin.test.*

class FavoriteSyncTest {
    private class Store : LibraryStore {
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
