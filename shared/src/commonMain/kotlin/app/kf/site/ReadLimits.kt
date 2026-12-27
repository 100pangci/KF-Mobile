package app.kf.site

import io.ktor.http.fromHttpToGmtDate
import kotlinx.serialization.Serializable

/** Session scoped. Only the local backoff is capped, never the server's deadline. */
@Serializable
internal data class ReadLimits(val until: Long = 0, val failures: Int = 0, val challenge: Boolean = false) {
    fun delayAt(now: Long) = (until - now).coerceAtLeast(0)

    fun backOff(now: Long, limited: Boolean, header: String?, date: String? = null): ReadLimits {
        val local = ((if (limited) 30_000L else 5_000L) shl failures.coerceIn(0, 6)).coerceAtMost(300_000L)
        val value = header?.trim().orEmpty()
        val wait = when {
            value.isEmpty() -> 0L
            value.all { it in '0'..'9' } -> (value.toLongOrNull() ?: Long.MAX_VALUE).coerceAtMost(Long.MAX_VALUE / 1000) * 1000
            else -> httpDate(value)?.let { it - (httpDate(date) ?: now) } ?: 0L
        }
        val duration = (wait.takeIf { it > 0 } ?: local).coerceAtMost(Long.MAX_VALUE - now.coerceAtLeast(0))
        return copy(until = maxOf(until, now + duration), failures = (failures + 1).coerceAtMost(6))
    }
}

private fun httpDate(value: String?): Long? = if (value == null) null else try {
    value.fromHttpToGmtDate().timestamp
} catch (_: Exception) { null }
