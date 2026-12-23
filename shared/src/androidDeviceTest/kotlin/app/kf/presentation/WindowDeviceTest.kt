package app.kf.presentation

import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import app.kf.data.AccountRecords
import app.kf.data.ForumDatabase
import app.kf.data.ForumRepository
import app.kf.data.Snapshot
import app.kf.data.TestFiles
import app.kf.domain.*
import app.kf.ui.Theme
import app.kf.ui.TopicScreen
import coil3.SingletonImageLoader
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import java.io.File
import kotlin.test.*

class WindowDeviceTest {
    @get:Rule val ui = createComposeRule()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val topic = Topic(TopicRef(9, "test"), "离线长帖")
    private fun key(page: Int) = PageKey.Read(topic.ref, page)

    private suspend fun seed(files: TestFiles, icons: List<String> = emptyList()) {
        val db = ForumDatabase(files, "roundtrip")
        try {
            val home = ForumPage.Home(listOf(Board(1, "示例版", "讨论")), listOf(topic), emptyList(), emptyList())
            db.put(PageKey.Home.cacheKey, Snapshot(home, 1))
            for (page in 1..100) {
                val posts = List(10) { index ->
                    val floor = (page - 1) * 10 + index
                    val text = if (icons.isEmpty()) Block.Text("段落 $floor") else
                        Block.Text("段落 $floor \uFFFC\n第二行\n第三行", listOf(icons[floor % icons.size]))
                    Post(floor, null, null, listOf(text), PostId.Reply(floor + 1L))
                }
                db.put(key(page).cacheKey, Snapshot(ForumPage.Reading(null, null, posts,
                    if (page < 100) key(page + 1) else null, if (page > 1) key(page - 1) else null), page.toLong()))
            }
        } finally { db.close() }
    }

    @Test fun offlineRoundTripReadsOneHundredPagesFromReopenedSQLite() = runBlocking<Unit> {
        TestFiles().use { files ->
            seed(files)
            val reopened = ForumDatabase(files, "roundtrip")
            try {
                withTimeout(30_000) {
                    var peakMemory = 0
                    var peakRows = 0
                    val repo = ForumRepository(this, reopened, { fail("Network access during offline replay") }, { 100 })
                    val pager = PageLoader(this, repo, { fail("Unexpected expiration") }) { it as ForumPage.Reading }
                    val trace = mutableListOf<String>()
                    pager.open(key(1))
                    pager.state.first { !it.busy }
                    for (direction in listOf(1..100, 99 downTo 1)) for (number in direction) {
                        pager.viewport(number)
                        repeat(2) {
                            pager.prefetch(backwards = direction.step < 0)
                            pager.state.first { !it.busy }
                        }
                        val state = pager.state.value
                        val rows = state.pages.postRows().rows
                        val start = maxOf(1, number - 2)
                        val end = minOf(100, number + 2)
                        assertEquals(number, state.focus)
                        assertEquals((start..end).toList(), state.pages.map { it.number })
                        assertEquals((start..end).map(Int::toLong), state.pages.map { it.savedAt })
                        assertEquals(((start - 1) * 10 until end * 10).toList(), rows.map { it.item.number })
                        assertTrue(state.failures.isEmpty())
                        peakMemory = maxOf(peakMemory, repo.memoryPageCount())
                        peakRows = maxOf(peakRows, rows.size)
                        trace += "$number:$start-$end"
                    }
                    assertEquals(199, trace.size)
                    assertEquals(24, peakMemory)
                    assertEquals(50, peakRows)
                    println("Synthetic SQLite windows ${trace.joinToString()}")
                    println("Synthetic peak rows $peakRows, repository pages $peakMemory")
                    pager.reset()
                    assertTrue(pager.state.value.pages.isEmpty())
                }
            } finally { reopened.close() }
        }
    }

    @Test fun composeRoundTripUsesOnlyLocalPagesAndFourReusableInlineImages() {
        TestFiles().use { files ->
            val scope = MainScope()
            val db = ForumDatabase(files, "roundtrip")
            val cache = checkNotNull(SingletonImageLoader.get(context).memoryCache)
            val dir = File(files.databasePath("roundtrip")).parentFile!!
            val icons = List(4) { index ->
                val file = File(dir, "icon-$index.png")
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(0xff884455.toInt() + index * 0x1100)
                file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                bitmap.recycle()
                Uri.fromFile(file).toString()
            }
            val initial = cache.size
            runBlocking { seed(files, icons) }
            val repo = ForumRepository(scope, db, { fail("Unexpected network for ${it.cacheKey} during Compose replay") }, { 100 })
            val reader = ui.runOnUiThread {
                Reader(scope, repo, AccountRecords(files, null)) { fail("Unexpected expiration") }
            }
            val imageKeys = icons.map(reader::imageKey).toSet()
            try {
                ui.runOnUiThread { reader.open(topic) }
                ui.setContent { Theme(null) { TopicScreen(reader, topic) } }
                val state = reader.reading.state
                ui.waitUntil(10_000) { state.value.value != null }
                ui.waitUntil(10_000) { cache.keys.map { it.key }.containsAll(imageKeys) }
                var peakImages = cache.size
                var peakPages = 0
                val trace = mutableListOf<String>()
                for (direction in listOf(1..100, 99 downTo 1)) for (n in direction) {
                    val forward = direction.step > 0
                    val floor = (n - 1) * 10 + if (forward) 7 else 1
                    val row = state.value.pages.postRows().rows.indexOfFirst { it.item.number == floor }
                    assertTrue(row >= 0, "Missing $floor at $n")
                    // One heading or previous-page control precedes the rows.
                    ui.onNode(hasScrollToIndexAction()).performScrollToIndex(1 + row)
                    val neighbor = (n + direction.step).coerceIn(1, 100)
                    ui.waitUntil(10_000) {
                        val load = state.value
                        load.focus == n && !load.busy && load.pages.any { it.number == neighbor }
                    }
                    ui.onNodeWithText("$floor 楼").assertIsDisplayed()
                    val pages = state.value.pages
                    assertTrue(state.value.failures.isEmpty())
                    assertTrue(pages.size <= PageLoader.CAPACITY)
                    peakPages = maxOf(peakPages, pages.size)
                    peakImages = maxOf(peakImages, cache.size)
                    trace += "$n:${pages.first().number}-${pages.last().number}"
                }
                val retained = runBlocking { repo.memoryPageCount() }
                assertEquals(199, trace.size)
                assertEquals(24, retained)
                assertTrue(peakImages > initial)
                assertEquals(4, cache.keys.count { it.key in imageKeys })
                println("Synthetic Compose windows ${trace.joinToString()}")
                println("Synthetic Compose peak pages $peakPages, repository pages $retained, Coil bytes $initial to $peakImages")
                ui.runOnIdle { reader.back() }
                ui.waitUntil(10_000) { reader.home.state.value.value?.feed == listOf(topic) }
                assertTrue(state.value.pages.isEmpty())
            } finally {
                runBlocking {
                    scope.coroutineContext.job.cancelAndJoin()
                    db.close()
                }
                cache.keys.filter { it.key in imageKeys }.forEach { cache.remove(it) }
            }
        }
    }
}
