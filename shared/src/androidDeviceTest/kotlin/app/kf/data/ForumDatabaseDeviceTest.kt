package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Topic
import app.kf.domain.TopicRef
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ForumDatabaseDeviceTest {
    private fun topic(id: Int) = Topic(TopicRef(id.toLong(), "sample"), "示例 $id")

    @Test fun bookmarksAndHomeAreOutsideThe240PageLimit() = runBlocking<Unit> {
        TestFiles().use { files ->
            val db = ForumDatabase(files, "first")
            fun key(id: Int, page: Int = 1) = PageKey.Read(topic(id).ref, page).cacheKey
            val home = Snapshot(ForumPage.Home(emptyList(), emptyList(), emptyList(), emptyList()), 0)
            val reading = ForumPage.Reading(null, null, emptyList(), null)
            try {
                db.put(PageKey.Home.cacheKey, home)
                for (id in 1..250) {
                    db.set(topic(id), true)
                    db.put(key(id), Snapshot(reading, id.toLong()))
                }
                for (id in 1..241) db.put(key(id, 2), Snapshot(reading, 250L + id))
            } finally {
                db.close()
            }
            val reopened = ForumDatabase(files, "first")
            val other = ForumDatabase(files, "second")
            try {
                assertEquals(home, reopened.get(PageKey.Home.cacheKey))
                assertEquals((250 downTo 1).map(::topic), reopened.all())
                assertEquals(250, (1..250).count { reopened.get(key(it)) != null })
                assertNull(reopened.get(key(1, 2)))
                assertEquals(240, (2..241).count { reopened.get(key(it, 2)) != null })
                assertTrue(other.all().isEmpty())
                assertNull(other.get(key(1)))
                reopened.set(topic(1), false)
                assertNotNull(reopened.get(key(1)))
                reopened.put(key(242, 2), Snapshot(reading, 492L))
                assertNull(reopened.get(key(1)))
                assertNotNull(reopened.get(key(2)))
            } finally {
                other.close()
                reopened.close()
            }
        }
    }
}
