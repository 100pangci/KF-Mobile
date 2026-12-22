package app.kf.presentation

import app.kf.domain.Problem
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import kotlin.test.*

class AccountDeviceTest {
    private fun scenario(block: suspend OfflineForum.() -> Unit) = runBlocking {
        OfflineForum().use { forum ->
            withTimeout(20_000) { withContext(Dispatchers.Main) { forum.block() } }
        }
    }

    @Test fun expirationClearsSavedTopicsAndDoesNotRestoreTheOldAccount() = scenario {
        val reader = signIn()
        reader.toggle(topic)
        reader.favorites.first { it.isNotEmpty() }
        reader.open(topic)
        reader.reading.state.first { it.value != null && !it.busy }
        val restored = assertIs<AppState.Active>(recreate()).reader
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
        assertIs<AppState.SignIn>(recreate())
    }

    @Test fun logoutWaitsForInFlightRequestBeforeClearing() = scenario {
        val reader = signIn()
        reader.toggle(topic)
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
        val next = signIn("另一示例")
        assertFalse(previousTicket.contentEquals(files.readSession()))
        val different = topic.copy(ref = topic.ref.copy(id = 3))
        next.toggle(different)
        assertEquals(listOf(different), next.favorites.first { it.isNotEmpty() })
    }

    // v0.1 failure case: the platform throws before removing either the key or the ticket.
    @Test fun failedClearCurrentlyAllowsOldTicketToReopen() = scenario {
        signIn()
        files.failBeforeClear = true
        model.logout()
        val state = model.state.first { it is AppState.SignIn }
        assertEquals(Problem.Storage, assertIs<AppState.SignIn>(state).problem)
        assertNotNull(files.readSession())
        assertIs<AppState.Active>(recreate())
    }
}
