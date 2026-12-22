package app.kf.site

import app.kf.domain.PageKey
import app.kf.domain.TopicRef
import io.ktor.http.Url
import io.ktor.http.URLParserException
import io.ktor.http.URLProtocol

internal const val ROOT = "https://bbs.99gal.com/"
internal const val LOGIN = "${ROOT}login.php"
internal const val INDEX = "${ROOT}index.php"

internal fun PageKey.address(): String = when (this) {
    PageKey.Home -> INDEX
    is PageKey.Listing -> "${ROOT}thread.php?fid=$boardId" + if (page > 1) "&page=$page" else ""
    is PageKey.Read -> buildString {
        append("${ROOT}read.php?tid=${topic.id}&sf=${topic.locator}")
        if (origin != null) append("&fpage=$origin")
        if (page > 1) append("&page=$page")
    }
}

internal fun https(raw: String): Url? {
    val value = raw.trim()
    if (value.isEmpty() || value.any { it < ' ' || it == '\\' } || value.startsWith('#')) return null
    val absolute = when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("https://", ignoreCase = true) -> value
        ':' in value.substringBefore('/') -> return null
        else -> ROOT + value.removePrefix("/")
    }
    val url = try {
        Url(absolute)
    } catch (_: URLParserException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    return url.takeIf {
        it.protocol == URLProtocol.HTTPS && it.user == null && it.password == null && it.port == 443 && it.host.isNotEmpty()
    }
}

internal fun Url.local() = host.equals("bbs.99gal.com", ignoreCase = true)

internal fun String.route(path: String) = https(this)?.takeIf { it.local() && it.encodedPath == "/$path" }

internal fun Url.number(name: String) = parameters[name]?.toLongOrNull()?.takeIf { it > 0 }

internal fun Url.topicRef(): TopicRef? {
    val id = number("tid") ?: return null
    val locator = parameters["sf"]?.takeIf { it.matches(locatorPattern) } ?: return null
    return TopicRef(id, locator)
}

private val locatorPattern = Regex("[a-zA-Z0-9_-]{1,64}")
