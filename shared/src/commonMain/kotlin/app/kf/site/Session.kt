package app.kf.site

import io.ktor.http.parseServerSetCookieHeader
import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.TimeSource

/** Single HTTPS origin. Never used by the image loader or external links. */
internal class Session(private val clock: Clock = Clock.System, private val pause: suspend (Long) -> Unit = { delay(it) }) {
    @Serializable
    private class Value(val raw: String, val until: Long?)

    private val entries = mutableMapOf<String, Value>()
    private val now get() = clock.now().toEpochMilliseconds()
    private var lastRequest: TimeSource.Monotonic.ValueTimeMark? = null

    // Authentication, browsing and cache replacement may use different clients in one session.
    suspend fun awaitRequestSlot() {
        lastRequest?.let { pause((900L - it.elapsedNow().inWholeMilliseconds).coerceAtLeast(0)) }
        markDispatch()
    }

    fun markDispatch() { lastRequest = TimeSource.Monotonic.markNow() }

    fun receive(headers: List<String>) {
        for (line in headers) {
            val cookie = parseServerSetCookieHeader(line)
            if (cookie.path !in listOf(null, "/") || cookie.domain?.trimStart('.')?.let { it != "bbs.99gal.com" } == true) continue
            val expiry = cookie.maxAge?.let { now + it * 1000L } ?: cookie.expires?.timestamp
            if (cookie.value.isEmpty() || (expiry != null && expiry <= now)) entries.remove(cookie.name)
            else entries[cookie.name] = Value(cookie.value, expiry)
        }
    }

    fun header() = entries.filterValues { it.until == null || it.until > now }.entries
        .joinToString("; ") { (key, value) -> "$key=${value.raw}" }

    fun encode(): ByteArray = Json.encodeToString(entries.filterValues { it.until != null && it.until > now })
        .encodeToByteArray()

    fun restore(bytes: ByteArray) {
        entries.clear()
        entries.putAll(Json.decodeFromString<Map<String, Value>>(bytes.decodeToString()))
    }
}
