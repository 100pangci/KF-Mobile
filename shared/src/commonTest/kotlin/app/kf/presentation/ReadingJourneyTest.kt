package app.kf.presentation

import app.kf.data.*
import app.kf.domain.*
import app.kf.domain.ForumPage.Reading
import app.kf.domain.PageKey.Read
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import kotlinx.serialization.json.Json
import kotlin.test.*

@OptIn(ExperimentalCoroutinesApi::class)
class ReadingJourneyTest {
    private val topic = Topic(TopicRef(22, "old"), "示例主题")
    private val other = Topic(TopicRef(220, "other"), "其他主题")
    private val target = Read(topic.ref, 11, 3, blankToRead = true)
    private val anchor = ReadingPosition(11, 328, 5, 1234, 0, PostId.Reply(77), target, .4f, 8)
    private val home = ForumPage.Home(emptyList(), listOf(topic), emptyList(), emptyList())
    private fun page(key: Read, floor: Int = 328, id: Long = 77) = Reading(null, null,
        listOf(Post(floor, null, null, emptyList(), PostId.Reply(id))), null, source = key)

    private inner class Fixture(scope: CoroutineScope) : LibraryStore, PageStore {
        var data = AccountData(1)
        var writes = 0
        var expired = false
        val disk = mutableMapOf<String, Snapshot>()
        val calls = mutableListOf<Read>()
        val listings = mutableListOf<PageKey.Listing>()
        var fetch: suspend (Read) -> Reading = { throw ForumFailure(Problem.Offline) }
        override suspend fun read() = data
        override suspend fun update(transform: (AccountData) -> AccountData) = transform(data).also { data = it; writes++ }
        override suspend fun get(key: String) = disk[key]
        override suspend fun put(key: String, value: Snapshot) { disk[key] = value }
        override suspend fun keys() = disk.keys.toSet()
        override suspend fun removeTopic(topicId: Long) { disk.keys.removeAll { it.startsWith("r2:$topicId:") } }
        val repo = ForumRepository(scope, this, { key ->
            when (key) {
                PageKey.Home -> home
                is Read -> { calls += key; fetch(key) }
                is PageKey.Listing -> { listings += key; ForumPage.Threads(listOf(other), null) }
            }
        }, { 100 })
        val reader = Reader(scope, repo, this) { expired = true }
        val journey get() = reader.journey
        val state get() = reader.reading.state.value
        val library get() = reader.library
    }

    @Test fun recordsKeepIndependentProgressAndDecodeOlderFields() {
        val old = Json.decodeFromString<AccountData>("""{"version":1,"positions":{"22":{"page":11,"floor":328,"paragraph":5,"offset":1234,"updatedAt":12}}}""")
        assertNull(old.positions.getValue(22).entry)
        val ahead = anchor.copy(fraction = .8f)
        val data = old.record(topic, ahead).record(other, anchor.copy(entry = Read(other.ref, 11)))
            .record(topic, anchor.copy(page = 3, floor = 2, post = null, entry = Read(topic.ref, 3)))
        assertEquals(2, data.positions.getValue(22).floor)
        assertEquals(ahead, data.furthest.getValue(22))
        assertEquals(listOf(topic, other), data.history.map { it.topic })
        assertEquals(data, Json.decodeFromString<AccountData>(Json.encodeToString(data)))
        assertTrue(anchor.copy(floor = 300, paragraph = 6).furtherThan(ahead))
        assertFalse(anchor.furtherThan(ahead))
    }

    @Test fun boardDetourCanVisitAnotherTopicAndRestoreTheOriginalTrail() = runTest {
        val f = Fixture(backgroundScope)
        val board = Board(21, "上级版块", "")
        val listing = PageKey.Listing(15, 3)
        f.fetch = { page(it) }
        f.reader.open(board)
        runCurrent()
        f.reader.open(topic)
        runCurrent()
        f.journey.follow(PostLink(target), "跳页")
        runCurrent()
        f.journey.observe(f.journey.session!!, anchor, true)
        f.reader.followBoard(listing, "示例版块")
        runCurrent()
        assertEquals(listing, f.listings.last())
        assertEquals(3, f.reader.listing.state.value.focus)
        assertNull(f.reader.navigation.value.topic)
        assertEquals(15L, f.reader.navigation.value.board?.id)
        assertTrue(f.state.pages.isEmpty())
        f.reader.open(other)
        runCurrent()
        f.reader.back()
        assertEquals(15L, f.reader.navigation.value.board?.id)
        assertNull(f.reader.navigation.value.topic)
        f.reader.back()
        runCurrent()
        assertEquals(anchor, f.journey.session!!.destination.position)
        assertEquals(board, f.reader.navigation.value.board)
        f.reader.back()
        runCurrent()
        assertEquals(Read(topic.ref), f.journey.session!!.destination.key)
        f.reader.back()
        runCurrent()
        assertEquals(board, f.reader.navigation.value.board)
        assertEquals(PageKey.Listing(board.id), f.reader.listing.state.value.pages.single().key)
        f.reader.back()
        assertEquals(Navigation(), f.reader.navigation.value)
    }

    @Test fun imagePreferencesAreIndependentOfVisitsAndBookmarks() = runTest {
        val f = Fixture(backgroundScope)
        f.library.setRecording(false)
        f.library.toggle(topic)
        f.library.setImages(ImagePolicy.TextOnly)
        runCurrent()
        assertEquals(AccountPreferences(false, ImagePolicy.TextOnly), f.data.preferences)
        f.library.forget(null)
        f.library.reload()
        runCurrent()
        assertEquals(ImagePolicy.TextOnly, f.library.imagePolicy.value)
        assertEquals(listOf(topic), f.library.favorites.value)
    }

    @Test fun stopsAreCoalescedAndPauseForgetAndUnbookmarkAreIndependent() = runTest {
        val f = Fixture(backgroundScope)
        val library = f.library
        library.observed(topic, anchor.copy(floor = 301))
        advanceTimeBy(500)
        library.observed(topic, anchor)
        advanceTimeBy(749)
        assertEquals(0, f.writes)
        advanceTimeBy(2)
        assertEquals(1, f.writes)
        assertTrue(f.data.positions.getValue(22).updatedAt > 0)
        library.toggle(topic)
        library.toggle(topic)
        assertTrue(f.data.bookmarks.isEmpty())
        assertEquals(328, f.data.positions.getValue(22).floor)
        library.observed(topic, anchor.copy(paragraph = 8))
        library.setRecording(false)
        library.observed(topic, anchor.copy(paragraph = 9))
        advanceTimeBy(1_000)
        assertEquals(5, f.data.positions.getValue(22).paragraph)
        library.setRecording(true)
        library.toggle(topic)
        library.observed(other, anchor.copy(entry = Read(other.ref, 11)))
        library.flush()
        library.observed(topic, anchor)
        library.forget(22)
        advanceTimeBy(1_000)
        assertEquals(listOf(other), f.data.history.map { it.topic })
        assertEquals(setOf(220L), f.data.furthest.keys)
        library.forget(null)
        assertTrue(f.data.history.isEmpty() && f.data.positions.isEmpty() && f.data.furthest.isEmpty())
        assertEquals(listOf(topic), f.data.bookmarks)
    }

    @Test fun evenAFreshSnapshotIsShownBeforeValidationAndAfterAnOfflineFailure() = runTest {
        val f = Fixture(backgroundScope)
        f.library.observed(topic, anchor)
        f.library.flush()
        val saved = f.data
        val gate = CompletableDeferred<Unit>()
        f.fetch = { gate.await(); throw ForumFailure(Problem.Offline) }
        f.repo.store(target, page(target))
        f.reader.resume(topic)
        runCurrent()
        assertEquals(page(target), f.state.value)
        assertTrue(f.state.busy)
        assertEquals(listOf(target), f.calls)
        gate.complete(Unit)
        runCurrent()
        assertEquals(page(target), f.state.value)
        assertEquals(Problem.Offline, f.state.problem)
        f.fetch = { page(it, 329) }
        f.reader.recoverOfflinePages()
        runCurrent()
        assertEquals(329, f.state.value!!.posts.single().number)
        assertNull(f.state.problem)
        assertEquals(saved, f.data)
    }

    @Test fun compactReadingChromeAndParagraphGapTravelWithTheSavedStop() = runTest {
        val f = Fixture(backgroundScope)
        f.fetch = { page(it) }
        val stop = anchor.copy(compactBar = true, fraction = 1f, gap = 6)
        f.library.observed(topic, stop)
        f.library.flush()
        val stored = Json.decodeFromString<AccountData>(Json.encodeToString(f.data))
        assertEquals(stop, stored.positions.getValue(22).copy(updatedAt = 0))
        f.reader.resume(topic)
        runCurrent()
        assertTrue(f.journey.session!!.compactBar.value)
        f.journey.follow(PostLink(target, PostId.Reply(88)), topic.title)
        runCurrent()
        assertFalse(f.journey.session!!.compactBar.value)
        f.reader.back()
        runCurrent()
        assertTrue(f.journey.session!!.compactBar.value)
        assertEquals(6, f.journey.session!!.destination.position?.gap)
        f.reader.open(topic)
        runCurrent()
        assertFalse(f.journey.session!!.compactBar.value)
    }

    @Test fun onlyASettledDetourBecomesAVisit() = runTest {
        val f = Fixture(backgroundScope)
        f.library.observed(topic, anchor, Recording.Preview)
        advanceTimeBy(4_900)
        f.library.flush()
        advanceTimeBy(1_000)
        assertTrue(f.data.history.isEmpty())
        f.library.observed(topic, anchor, Recording.Preview)
        advanceTimeBy(5_001)
        assertEquals(328, f.data.positions.getValue(22).floor)
        assertEquals(1, f.writes)
        f.library.observed(topic, anchor.copy(paragraph = 6), Recording.Preview)
        f.library.forget(topic.ref.id)
        advanceTimeBy(5_001)
        assertTrue(f.data.positions.isEmpty())
    }

    @Test fun nestedSettledPreviewsRestoreOnImmediateBackgroundWithoutADrag() = runTest {
        val f = Fixture(backgroundScope)
        f.fetch = { page(it) }
        f.reader.open(topic)
        runCurrent()
        f.journey.follow(PostLink(target, anchor.post), topic.title)
        runCurrent()
        val owner = f.journey.session!!
        f.journey.observe(owner, anchor, false)
        advanceTimeBy(4_999)
        assertEquals(Recording.Preview, owner.recording)
        advanceTimeBy(2)
        assertEquals(Recording.Normal, owner.recording)
        f.journey.follow(PostLink(target, PostId.Reply(88)), topic.title)
        runCurrent()
        f.journey.observe(f.journey.session!!, anchor.copy(floor = 345, post = PostId.Reply(88)), false)
        advanceTimeBy(5_001)
        f.reader.back()
        runCurrent()
        assertEquals(Recording.Returning, f.journey.session!!.recording)
        f.journey.observe(f.journey.session!!, anchor, false)
        f.library.flush()
        assertEquals(328, f.data.positions.getValue(22).floor)
        assertEquals(345, f.data.furthest.getValue(22).floor)
    }

    @Test fun returningFromALongDetourRestoresTheOriginalStopWithoutLosingFurthest() = runTest {
        val f = Fixture(backgroundScope)
        f.fetch = { page(it) }
        f.library.observed(topic, anchor)
        f.library.flush()
        f.reader.resume(topic)
        runCurrent()
        f.journey.observe(f.journey.session!!, anchor, false)
        f.journey.follow(PostLink(target, PostId.Reply(88)), topic.title)
        runCurrent()
        f.journey.observe(f.journey.session!!, anchor.copy(floor = 345, post = PostId.Reply(88)), false)
        advanceTimeBy(6_000)
        assertEquals(345, f.data.positions.getValue(22).floor)
        f.reader.back()
        runCurrent()
        f.journey.observe(f.journey.session!!, anchor, false)
        f.reader.back()
        runCurrent()
        assertEquals(328, f.data.positions.getValue(22).floor)
        assertEquals(345, f.data.furthest.getValue(22).floor)
    }

    @Test fun missingPageOffersOtherCachedContentWithoutOverwritingTheOriginal() = runTest {
        val f = Fixture(backgroundScope)
        val cached = target.copy(page = 9)
        f.repo.store(cached, page(cached, 201, 90))
        f.library.observed(topic, anchor)
        f.library.flush()
        f.reader.resume(topic)
        runCurrent()
        assertEquals(11, f.state.focus)
        assertEquals(Problem.Offline, f.state.problem)
        f.journey.cachedAlternative()
        runCurrent()
        assertEquals(9, f.state.focus)
        f.journey.observe(f.journey.session!!, anchor.copy(floor = 201, page = 9, entry = cached), false)
        advanceTimeBy(6_000)
        assertEquals(328, f.data.positions.getValue(22).floor)
        assertEquals(listOf(target), f.calls)
        f.reader.back()
        runCurrent()
        assertEquals(11, f.state.focus)
        assertEquals(Problem.Offline, f.state.problem)
    }

    @Test fun quotesAndCrossTopicLinksReturnToTheirExactOriginAndIgnoreStaleObservations() = runTest {
        val f = Fixture(backgroundScope)
        val link = Read(other.ref, 7)
        val origin = Read(topic.ref)
        val at = anchor.copy(page = 1, entry = origin)
        f.fetch = { page(it) }
        f.reader.open(topic)
        runCurrent()
        val first = f.journey.session!!
        f.journey.observe(first, at, true)
        f.journey.follow(PostLink(null, at.post), "原楼层")
        runCurrent()
        val second = f.journey.session!!
        assertNotSame(first, second)
        val atQuote = at.copy(paragraph = 0, offset = 0)
        f.journey.observe(second, atQuote, false)
        f.journey.follow(PostLink(link, at.post), other.title)
        runCurrent()
        assertEquals(other, f.reader.navigation.value.topic)
        assertEquals(link, f.journey.session!!.destination.key)
        f.journey.observe(first, at.copy(floor = 7), true)
        f.journey.observe(f.journey.session!!, at.copy(page = 7, entry = link), false)
        f.reader.back()
        assertEquals(atQuote, f.journey.session!!.destination.position)
        f.reader.back()
        assertEquals(at, f.journey.session!!.destination.position)
        f.reader.back()
        runCurrent()
        assertEquals(Navigation(), f.reader.navigation.value)
        assertEquals(listOf(topic), f.data.history.map { it.topic })
        assertEquals(at, f.data.positions.getValue(22).copy(updatedAt = 0))
        assertEquals(listOf(origin, link), f.calls)
    }

    @Test fun onlyKnownPagesAndCachedFloorsCanBeReachedAndTheMaximumLinkIsNotTheEnd() = runTest {
        val f = Fixture(backgroundScope)
        val first = Read(topic.ref)
        f.fetch = { page(it, 0, 1).copy(links = listOf(target)) }
        f.reader.open(topic)
        runCurrent()
        assertEquals(setOf(1, 11), f.journey.knownPages())
        f.journey.page(10)
        runCurrent()
        f.journey.floor(328)
        runCurrent()
        assertEquals(listOf(first), f.calls)
        f.journey.end()
        runCurrent()
        assertEquals("已跳到目前能看到的最后一楼，可能还有下一页", f.journey.session!!.message.value)
        assertTrue(f.journey.session!!.destination.atEnd)
        assertEquals(1, f.state.focus)
        f.repo.store(target, page(target).copy(last = target))
        f.journey.floor(328)
        runCurrent()
        assertEquals(11, f.state.focus)
        assertEquals(anchor.post, f.journey.session!!.destination.position?.post)
        f.journey.end()
        runCurrent()
        assertTrue(f.journey.session!!.destination.atEnd)
        assertEquals(listOf(first), f.calls)
        assertTrue(f.data.positions.isEmpty())
    }

    @Test fun nearestPositionUsesIdentityThenUniqueFloorAndNeverClaimsAReplacementIsExact() = runTest {
        val same = page(target, 332).posts.single()
        val replaced = same.copy(number = 328, id = PostId.Reply(20))
        fun locate(vararg posts: Post) = listOf(LoadedPage(target, page(target).copy(posts = posts.toList()), 1))
            .postRows().rows.locate(anchor)!!
        assertEquals(same, locate(replaced, same).row.item)
        assertTrue(locate(same.copy(number = null)).exact)
        assertTrue(locate(replaced.copy(id = null)).exact)
        assertFalse(locate(replaced).exact)
        assertEquals(327, locate(replaced.copy(number = 327), replaced.copy(number = 333, id = null)).row.item.number)
        val f = Fixture(backgroundScope)
        val moved = target.copy(page = 12)
        f.repo.store(moved, page(moved, 332))
        f.library.observed(topic, anchor)
        f.library.flush()
        f.reader.resume(topic)
        runCurrent()
        val owner = f.journey.session!!
        assertTrue(f.journey.tryNearby(owner, anchor))
        runCurrent()
        assertEquals(12, f.state.focus)
        assertEquals(332, f.journey.session!!.destination.position?.floor)
        f.reader.back()
        assertFalse(f.journey.tryNearby(f.journey.session!!, anchor))
        f.reader.resume(topic)
        runCurrent()
        val next = f.journey.session!!
        f.journey.observe(next, anchor, true)
        assertFalse(f.journey.tryNearby(next, anchor))
        assertSame(next, f.journey.session)
    }

    @Test fun newEntryComesFromSameTopicAndAHiddenPageClearsOnlyItsOwnCache() = runTest {
        val f = Fixture(backgroundScope)
        runCurrent()
        assertEquals(home, f.disk[PageKey.Home.cacheKey]?.page)
        val newTopic = topic.copy(ref = TopicRef(22, "new"))
        val first = Read(newTopic.ref)
        val newKey = target.copy(topic = newTopic.ref)
        val unrelated = Read(other.ref, 11)
        f.repo.store(unrelated, page(unrelated))
        f.repo.store(target, page(target))
        f.library.observed(topic, anchor)
        f.library.flush()
        f.fetch = { throw ForumFailure(Problem.Changed) }
        f.reader.resume(topic)
        runCurrent()
        f.journey.refreshEntry(other)
        runCurrent()
        assertEquals(listOf(target), f.calls)
        f.fetch = { page(it).copy(links = listOf(unrelated)) }
        f.journey.refreshEntry(newTopic)
        runCurrent()
        assertEquals(listOf(target, first), f.calls)
        assertEquals(target, f.journey.session!!.destination.key)
        f.fetch = { page(it).copy(links = listOf(newKey)) }
        f.journey.refreshEntry(newTopic)
        runCurrent()
        assertEquals(listOf(target, first, first, newKey), f.calls)
        assertEquals(newKey, f.journey.session!!.destination.position?.entry)
        f.fetch = { throw ForumFailure(Problem.Denied) }
        f.reader.reading.refresh()
        runCurrent()
        assertEquals(Problem.Denied, f.state.problem)
        assertTrue(f.state.pages.isEmpty())
        assertNull(f.repo.cachedReading(22, 11))
        assertEquals(setOf(PageKey.Home.cacheKey, unrelated.cacheKey), f.disk.keys)
        assertEquals(page(unrelated), f.repo.cachedReading(220, 11))
        assertFalse(f.expired)
        assertEquals(328, f.data.positions.getValue(22).floor)
    }
}
