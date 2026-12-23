package app.kf.site

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.HttpTimeout

/** Separate transport. No forum session, cookies, referrer or automatic cross-host requests. */
internal fun mediaClient() = HttpClient { mediaDefaults() }

internal fun HttpClientConfig<*>.mediaDefaults() {
    followRedirects = false
    install(HttpTimeout) {
        connectTimeoutMillis = 12_000
        requestTimeoutMillis = 25_000
    }
}
