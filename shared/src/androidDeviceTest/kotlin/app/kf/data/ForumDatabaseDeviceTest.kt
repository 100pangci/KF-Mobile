package app.kf.data

import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Topic
import app.kf.domain.TopicRef
import kotlinx.coroutines.runBlocking
import kotlin.test.*

class ForumDatabaseDeviceTest {
    private fun topic(id: Int) = Topic(TopicRef(id.toLong(), "sample"), "示例 $id")

    @Test fun writesInvalidateAllFiltersForTheTargetOnlyAndKeepOfflineSnapshots() = runBlocking<Unit> {
        TestFiles().use { files ->
            val db = ForumDatabase(files, "invalidation")
            val body = ForumPage.Reading(null, null, emptyList(), null)
            val stale = listOf(PageKey.Home, PageKey.Listing(1), PageKey.Listing(1, 2, filter = app.kf.domain.BoardFilter(3)),
                PageKey.Read(topic(5).ref), PageKey.Read(topic(5).ref, 2))
            val untouched = listOf(PageKey.Listing(11), PageKey.Read(topic(55).ref))
            try {
                for (key in stale + untouched) db.put(key.cacheKey, Snapshot(body, 91))
                db.markStale(5, 1, false)
                for (key in stale) assertEquals(Snapshot(body, 0), db.get(key.cacheKey))
                for (key in untouched) assertEquals(Snapshot(body, 91), db.get(key.cacheKey))
                db.markStale(null, null, true)
                for (key in untouched) assertEquals(Snapshot(body, 0), db.get(key.cacheKey))
            } finally { db.close() }
        }
    }

    @Test fun resumePriorityIsBoundedAndTopicRemovalSurvivesReopening() = runBlocking<Unit> {
        TestFiles().use { files ->
            val records = AccountRecords(files, "profile")
            val db = ForumDatabase(files, "profile", records::preferredPages)
            fun key(id: Int, number: Int = 11) = PageKey.Read(topic(id).ref, number)
            val reading = ForumPage.Reading(null, null, emptyList(), null)
            records.update { data ->
                (1..17).fold(data.withBookmarks((30..60).map(::topic))) { current, id ->
                    current.record(topic(id), ReadingPosition(11, 328, 5, 1200, id.toLong(), entry = key(id)))
                }
            }
            assertEquals(40, records.preferredPages().size)
            try {
                for (id in 1..260) db.put(key(id).cacheKey, Snapshot(reading, id.toLong()))
                db.put(key(2, 1).cacheKey, Snapshot(reading, 300))
                assertEquals(240, db.keys().size)
                assertNull(db.get(key(1).cacheKey))
                for (id in 2..17) assertNotNull(db.get(key(id).cacheKey))
                db.removeTopic(2)
            } finally { db.close() }
            val reopened = ForumDatabase(files, "profile")
            try {
                assertEquals(238, reopened.keys().size)
                assertNull(reopened.get(key(2, 1).cacheKey))
                assertNull(reopened.get(key(2).cacheKey))
                assertNotNull(reopened.get(key(220).cacheKey))
                assertEquals(17, records.read().positions.size)
            } finally { reopened.close() }
        }
    }

    @Test fun recentBookmarksHavePriorityWithinThe240PageLimit() = runBlocking<Unit> {
        TestFiles().use { files ->
            val records = AccountRecords(files, "first")
            val db = ForumDatabase(files, "first", records::preferredPages)
            fun key(id: Int, page: Int = 1) = PageKey.Read(topic(id).ref, page).cacheKey
            val home = Snapshot(ForumPage.Home(emptyList(), emptyList(), emptyList(), emptyList()), 0)
            val reading = ForumPage.Reading(null, null, emptyList(), null)
            try {
                db.put(PageKey.Home.cacheKey, home)
                records.update { it.withBookmarks((250 downTo 1).map(::topic)) }
                for (id in 1..250) {
                    db.put(key(id), Snapshot(reading, id.toLong()))
                }
                for (id in 1..241) db.put(key(id, 2), Snapshot(reading, 250L + id))
            } finally {
                db.close()
            }
            val reopened = ForumDatabase(files, "first", records::preferredPages)
            val other = ForumDatabase(files, "second")
            try {
                assertEquals(home, reopened.get(PageKey.Home.cacheKey))
                assertEquals((250 downTo 1).map(::topic), AccountRecords(files, "first").all())
                assertEquals(24, (1..250).count { reopened.get(key(it)) != null })
                assertNull(reopened.get(key(1, 2)))
                assertEquals(216, (2..241).count { reopened.get(key(it, 2)) != null })
                assertTrue(AccountRecords(files, "second").all().isEmpty())
                assertNull(other.get(key(250)))
                records.set(topic(250), false)
                assertNotNull(reopened.get(key(250)))
                reopened.put(key(242, 2), Snapshot(reading, 492L))
                assertNull(reopened.get(key(250)))
                assertNotNull(reopened.get(key(249)))
                files.badPage = true
                assertNull(reopened.get(key(249)))
                assertEquals(249, records.all().size)
            } finally {
                other.close()
                reopened.close()
            }
        }
    }
}
