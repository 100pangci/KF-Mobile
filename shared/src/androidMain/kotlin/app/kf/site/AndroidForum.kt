package app.kf.site

import app.kf.data.SecureFiles
import app.kf.presentation.ForumModel
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import kotlinx.coroutines.CoroutineScope

fun androidForum(scope: CoroutineScope, files: SecureFiles) = ForumModel(scope, files) { session, persist ->
    ForumClient(session, persist, androidForumClient())
}

/** One network exchange per call, including GET endpoints that change forum state. */
internal fun androidForumClient() = HttpClient(OkHttp) {
    followRedirects = false
    engine {
        config {
            retryOnConnectionFailure(false)
            followRedirects(false)
            followSslRedirects(false)
            addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // OkHttp handles a zero delay 503 separately from retryOnConnectionFailure.
                if (response.code == 503 && response.header("Retry-After")?.toLongOrNull() == 0L) {
                    response.newBuilder().removeHeader("Retry-After").build()
                } else response
            }
        }
    }
    install(HttpTimeout) { connectTimeoutMillis = 12_000; requestTimeoutMillis = 25_000 }
}
