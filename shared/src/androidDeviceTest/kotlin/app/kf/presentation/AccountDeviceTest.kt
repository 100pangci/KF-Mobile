package app.kf.presentation

import app.kf.data.*
import app.kf.data.TestFiles.Failure
import app.kf.domain.*
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*

class AccountDeviceTest {
    private fun scenario(block: suspend OfflineForum.() -> Unit) = runBlocking {
        OfflineForum().use { forum ->
            withTimeout(30_000) { withContext(Dispatchers.Main) { forum.block() } }
        }
    }

    @Test fun offlineThenLimitedChallengedAndDeniedOnlyRetriesWithConsent() = scenario {
        val reader = signIn()
        val state = reader.reading.state
        val ticket = files.readSession()
        reader.open(topic)
        val original = state.first { it.value != null && !it.busy }.value
        reader.library.toggle(topic)
        reader.library.awaitWrites()
        val checkpoint = readRequests.size
        onRead = { throw kotlinx.io.IOException("offline fixture") }
        reader.reading.refresh()
        assertEquals(original, state.first { it.problem == Problem.Offline && !it.busy }.value)

        val pending = CompletableDeferred<Unit>()
        onRead = { pending.await() }
        readStatus = HttpStatusCode.TooManyRequests
        repeat(6) { model.onConnected() }
        state.first { it.busy }
        assertEquals(original, state.value.value)
        pending.complete(Unit)
        assertEquals(original, state.first { it.problem == Problem.Busy && !it.busy }.value)
        fun checkBlocked() {
            repeat(6) { model.onConnected(); reader.reading.prefetch(false) }
            assertFalse(state.value.busy)
            assertTrue(reader.cached.value.includes(topic.ref.id, 1))
        }
        checkBlocked()
        readStatus = HttpStatusCode.OK
        customPage = { _, _ -> "<p>安全验证</p>" }
        reader.reading.retry()
        assertEquals(original, state.first { it.problem == Problem.Verification && !it.busy }.value)
        checkBlocked()
        readStatus = HttpStatusCode.Forbidden
        reader.reading.retry()
        assertTrue(state.first { it.problem == Problem.Denied && !it.busy }.pages.isEmpty())
        repeat(6) { model.onConnected() }
        assertFalse(reader.cached.value.includes(topic.ref.id, 1))
        assertEquals(List(4) { 1 }, readRequests.drop(checkpoint))
        assertEquals(2, loginRequests.get())
        assertContentEquals(ticket, files.readSession())
        assertEquals(listOf(topic), reader.favorites.value)
        assertSame(reader, assertIs<AppState.Active>(model.state.value).reader)
        val saved = AccountRecords(files, files.accountSlot(71)).read().readLimits
        assertTrue(saved.challenge && saved.until > 0)
        val next = assertIs<AppState.Active>(recreate()).reader
        next.library.awaitWrites()
        assertEquals(saved, next.library.data.value.readLimits)
        assertContentEquals(ticket, files.readSession())
        model.logout()
        val fresh = signIn()
        fresh.library.awaitWrites()
        assertFalse(fresh.library.data.value.readLimits.challenge)
        assertEquals(saved.until, fresh.library.data.value.readLimits.until)
    }

    @Test fun separateCacheActionsRetainQueuedPreferencesAndAccountRecords() = scenario {
        val reader = signIn()
        val ticket = files.readSession()
        reader.open(topic)
        reader.reading.state.first { it.value != null && !it.busy }
        reader.back()
        reader.library.pin(board, true)
        reader.library.visit(board)
        reader.library.toggle(topic)
        reader.library.observed(topic, ReadingPosition(1, 1, 0, 0, 1))
        reader.library.flush()
        files.imageBytes = 500
        val original = model.cacheUsage()
        assertTrue(original.pages > 0L)
        assertEquals(500L, original.imageDisk)
        model.clearCache(CacheTarget.Images)!!.join()
        assertEquals(original.copy(imageDisk = 0L), model.cacheUsage())
        assertSame(reader, assertIs<AppState.Active>(model.state.value).reader)
        assertTrue(reader.cached.value.includes(topic.ref.id, 1))
        files.imageBytes = 1024
        reader.library.setImages(ImagePolicy.TextOnly)
        model.clearCache(CacheTarget.Pages)!!.join()
        val next = assertIs<AppState.Active>(model.state.value).reader
        assertFalse(next.cached.value.includes(topic.ref.id, 1))
        assertContentEquals(ticket, files.readSession())
        assertEquals(1024L, model.cacheUsage().imageDisk)
        val data = next.library.data.first { it.bookmarks.isNotEmpty() }
        assertEquals(ImagePolicy.TextOnly, data.preferences.images)
        assertEquals(listOf(topic), data.bookmarks)
        assertEquals(1, data.positions[2]?.floor)
        assertEquals(listOf(board), data.boards)
        assertEquals(data.boards, data.recentBoards)
        model.logout()
        model.state.first { it is AppState.SignIn }
        assertEquals(CacheUsage(0, 0, 0), files.cacheUsage())
        uid = 82
        val other = signIn()
        other.library.awaitWrites()
        assertEquals(AccountData(1), other.library.data.value)
        model.logout()
        model.state.first { it is AppState.SignIn }
        uid = 71
        val restored = signIn()
        restored.library.awaitWrites()
        assertEquals(data, restored.library.data.value)
    }

    @Test fun expirationLocksRecordsUntilSameOwnerReturnsAndDeletionIsScoped() = scenario {
        val reader = signIn()
        val first = files.accountSlot(71)
        val position = ReadingPosition(3, 35, 1, 7, 100)
        AccountRecords(files, first).update {
            AccountData(1, positions = mapOf(2L to position), history = listOf(Visit(topic, 100)),
                boards = listOf(board), preferences = AccountPreferences(false))
        }
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        reader.open(topic)
        reader.reading.state.first { it.value != null && !it.busy }
        val restored = assertIs<AppState.Active>(recreate()).reader
        assertEquals(reader.imageKey("example"), restored.imageKey("example"))
        assertEquals(Navigation(), restored.navigation.value)
        assertEquals(listOf(topic), restored.favorites.first { it.isNotEmpty() })
        assertTrue(files.hasDatabase)
        restored.open(topic)
        restored.reading.state.first { it.value != null && !it.busy }
        expire = true
        restored.reading.refresh()
        val state = model.state.first { it is AppState.SignIn }
        assertEquals(Problem.Expired, assertIs<AppState.SignIn>(state).problem)
        assertNull(files.readSession())
        assertFalse(files.hasDatabase)
        assertEquals(listOf(first), assertIs<AppState.SignIn>(recreate()).accounts)
        expire = false
        uid = 82
        val second = signIn()
        assertNotEquals(restored.imageKey("example"), second.imageKey("example"))
        val other = topic.copy(ref = topic.ref.copy(id = 3), title = "另一条记录")
        second.library.toggle(other)
        assertEquals(listOf(other), second.favorites.first { it.isNotEmpty() })
        val secondData = AccountRecords(files, files.accountSlot(82)).read()
        assertTrue(secondData.history.isEmpty() && secondData.positions.isEmpty() && secondData.boards.isEmpty())
        assertTrue(secondData.preferences.recordHistory)
        model.logout()
        model.state.first { it is AppState.SignIn }
        uid = 71
        val original = signIn("改名后的示例")
        assertEquals(listOf(topic), original.favorites.first { it.isNotEmpty() })
        val data = AccountRecords(files, first).read()
        assertEquals(position, data.positions[2L])
        assertEquals(topic, data.history.single().topic)
        assertEquals(board, data.boards.single())
        assertFalse(data.preferences.recordHistory)
        model.logout(deleteRecords = true)
        model.state.first { it is AppState.SignIn }
        assertEquals(listOf(files.accountSlot(82)), assertIs<AppState.SignIn>(recreate()).accounts)
        assertNull(files.readRecords(first))
        uid = 82
        assertEquals(listOf(other), signIn().favorites.first { it.isNotEmpty() })
    }

    @Test fun logoutWaitsForInFlightRequestBeforeClearing() = scenario {
        val reader = signIn()
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        val previousTicket = assertNotNull(files.readSession())
        val started = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        onRead = {
            started.complete(Unit)
            try { awaitCancellation() } finally { cancelled.complete(Unit) }
        }
        reader.open(topic)
        started.await()
        model.logout()
        model.state.first { it is AppState.SignIn }
        cancelled.await()
        assertNull(files.readSession())
        assertFalse(files.hasDatabase)
        assertIs<AppState.SignIn>(recreate())
        uid = 82
        val next = signIn("另一示例")
        assertFalse(previousTicket.contentEquals(files.readSession()))
        val different = topic.copy(ref = topic.ref.copy(id = 3))
        next.library.toggle(different)
        assertEquals(listOf(different), next.favorites.first { it.isNotEmpty() })
    }

    @Test fun failedClearCannotReopenTicketAndRetriesBeforeLogin() = scenario {
        signIn()
        files.failAt = Failure.BeforeClear
        model.logout()
        model.state.first { it is AppState.CleanupFailed }
        assertNotNull(files.pendingCleanup())
        assertNull(files.readSession())
        assertIs<AppState.CleanupFailed>(recreate())
        files.failAt = null
        model.retryCleanup()
        model.state.first { it is AppState.SignIn }
        assertNull(files.pendingCleanup())
        assertIs<AppState.SignIn>(recreate())
    }

    @Test fun failingToWriteMarkerStillRemovesTheTicket() = scenario {
        signIn()
        files.failAt = Failure.Revoke
        model.logout()
        model.state.first { it is AppState.CleanupFailed }
        assertNull(files.readSession())
        assertFalse(files.hasSessionData())
        assertIs<AppState.SignIn>(recreate())
    }

    @Test fun interruptedDeletionReplaysOnlyTheConfirmedAccountAcrossRestarts() = scenario {
        val target = files.accountSlot(71)
        val other = files.accountSlot(82)
        AccountRecords(files, other).set(topic, true)
        for (failure in listOf(Failure.BeforeClear, Failure.ClearPages, Failure.DeleteAccount, Failure.Complete)) {
            val reader = signIn()
            reader.library.toggle(topic)
            reader.favorites.first { it.isNotEmpty() }
            files.failAt = failure
            model.logout(deleteRecords = true)
            model.state.first { it is AppState.CleanupFailed }
            assertEquals(target, files.pendingCleanup()?.deleteSlot)
            assertNull(files.readSession())
            assertFails { files.writeSession(byteArrayOf(1)) }
            files.failAt = null
            assertEquals(listOf(other), assertIs<AppState.SignIn>(recreate()).accounts)
            assertNull(files.pendingCleanup())
            assertFalse(files.hasSessionData())
            assertEquals(listOf(topic), AccountRecords(files, other).all())
        }
    }

    @Test fun failedCacheRemovalAndUnidentifiedRefreshDoNotDestroyRecordsOrCredentials() = scenario {
        val reader = signIn()
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        val ticket = files.readSession()
        files.failAt = Failure.ClearPages
        model.clearCache()
        val next = assertIs<AppState.Active>(model.state.first { it is AppState.Active }).reader
        next.notice.first { it == Problem.Storage }
        next.home.state.first { !it.busy && it.value != null }
        files.failAt = null
        uid = null
        next.home.refresh()
        next.home.state.first { it.problem == Problem.Changed }
        assertContentEquals(ticket, files.readSession())
        assertEquals(listOf(topic), next.favorites.value)
        assertIs<AppState.Active>(recreate())
    }

    @Test fun clearCacheKeepsLoginAndRecordsButNotTopicSnapshots() = scenario {
        val reader = signIn()
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        reader.open(topic)
        reader.reading.state.first { it.value != null && !it.busy }
        homeStatus = HttpStatusCode.TooManyRequests
        model.clearCache()
        val active = model.state.first { it is AppState.Active } as AppState.Active
        assertEquals(listOf(topic), active.reader.favorites.first { it.isNotEmpty() })
        active.reader.home.state.first { it.problem == Problem.Busy }
        assertNotNull(files.readSession())
        val requested = CompletableDeferred<Unit>()
        onRead = { requested.complete(Unit) }
        active.reader.open(topic)
        requested.await()
    }

    @Test fun changedIdentityEndsTheSessionWithoutReassigningItsRecords() = scenario {
        val reader = signIn()
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        reader.home.state.first { !it.busy && it.value != null }
        uid = 82
        reader.home.refresh()
        model.state.first { it is AppState.SignIn }
        assertEquals(listOf(files.accountSlot(71)), files.listAccounts())
        model.deleteLocal(files.accountSlot(71))
        model.state.first { it is AppState.SignIn && it.accounts.isEmpty() }
        assertNull(files.readRecords(files.accountSlot(71)))
    }

    @Test fun missingOwnerNeverOpensDurableRecords() = scenario {
        AccountRecords(files, null).set(topic, true)
        assertIs<AppState.SignIn>(recreate())
        assertNull(files.readRecords(null))
        uid = null
        val reader = signIn()
        assertNull(assertIs<AppState.Active>(model.state.value).slot)
        reader.library.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        assertTrue(files.listAccounts().isEmpty())
        val restored = assertIs<AppState.Active>(recreate())
        assertNull(restored.slot)
        assertEquals(listOf(topic), restored.reader.favorites.first { it.isNotEmpty() })
        model.logout()
        model.state.first { it is AppState.SignIn }
        assertNull(files.readRecords(null))
    }

    @Test fun unknownRecordVersionRemainsUntouched() = scenario {
        val slot = files.accountSlot(71)
        val original = """{"version":999}""".encodeToByteArray()
        files.writeRecords(slot, original)
        val reader = signIn()
        reader.notice.first { it == Problem.UserData }
        val issue = assertFailsWith<ForumFailure> { AccountRecords(files, slot).set(topic, true) }
        assertEquals(Problem.UserData, issue.problem)
        assertContentEquals(original, files.readRecords(slot))
        assertEquals(Problem.UserData, reader.bookmarkProblem.value)
        files.writeRecords(slot, """{"version":1}""".encodeToByteArray())
        reader.retryBookmarks()
        reader.bookmarkProblem.first { it == null }
    }
}
