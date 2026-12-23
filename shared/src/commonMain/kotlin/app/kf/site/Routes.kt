package app.kf.site

import app.kf.domain.PageKey
import app.kf.domain.PostId
import app.kf.domain.PostLink
import app.kf.domain.TopicRef
import io.ktor.http.Url
import io.ktor.http.URLParserException
import io.ktor.http.URLProtocol

internal const val ROOT = "https://bbs.99gal.com/"
internal const val LOGIN = "${ROOT}login.php"
internal const val INDEX = "${ROOT}index.php"

internal fun PageKey.address(): String = when (this) {
    PageKey.Home -> INDEX
    is PageKey.Listing -> "${ROOT}thread.php?fid=$boardId" + if (page > 1 || explicitFirst) "&page=$page" else ""
    is PageKey.Read -> buildString {
        append("${ROOT}read.php?tid=${topic.id}&sf=${topic.locator}")
        if (origin != null) append("&fpage=$origin")
        if (blankToRead) append("&toread=")
        if (page > 1 || explicitFirst) append("&page=$page")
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

/** Only observed parameters of an adjacent, unfiltered page are safe to follow. */
internal fun Url.neighbor(of: PageKey): PageKey? {
    val fields = parameters.names()
    if (fields.any { parameters.getAll(it)?.size != 1 }) return null
    val page = parameters["page"]?.decimal() ?: return null
    if (page < 1 || kotlin.math.abs(page - of.page) != 1) return null
    return when (of) {
        PageKey.Home -> null
        is PageKey.Listing -> {
            if (fields != setOf("fid", "page") || number("fid") != of.boardId) return null
            PageKey.Listing(of.boardId, page, explicitFirst = page == 1)
        }
        is PageKey.Read -> readKey()?.takeIf { it.topic.id == of.topic.id }
    }
}

private val readingFields = setOf("tid", "sf", "fpage", "toread", "page")
private fun String.decimal() = takeIf { it.all { c -> c in '0'..'9' } }?.toIntOrNull()

private val replyId = Regex("pid([1-9][0-9]*)")
internal fun String.postId(): PostId? = if (this == "pidtpc") PostId.Original
    else replyId.matchEntire(this)?.groupValues?.get(1)?.toLongOrNull()?.let(PostId::Reply)

internal fun Url.readKey(): PageKey.Read? {
    val fields = parameters.names()
    if (!readingFields.containsAll(fields) || fields.any { parameters.getAll(it)?.size != 1 }) return null
    val ref = topicRef() ?: return null
    val page = parameters["page"]?.let { it.decimal()?.takeIf { n -> n > 0 } ?: return null } ?: 1
    val origin = parameters["fpage"]?.let { it.decimal() ?: return null }
    val toRead = parameters["toread"]
    if (!toRead.isNullOrEmpty()) return null
    return PageKey.Read(ref, page, origin, blankToRead = toRead != null, explicitFirst = page == 1 && "page" in fields)
}

internal fun String.postLink(): PostLink? {
    if (startsWith('#')) return substring(1).postId()?.let { PostLink(null, it) }
    val url = route("read.php") ?: return null
    val post = if (url.fragment.isEmpty()) null else url.fragment.postId() ?: return null
    return PostLink(url.readKey() ?: return null, post)
}

internal fun String.authorId(): Long? {
    val url = route("profile.php") ?: return null
    val fields = url.parameters.names()
    if (url.fragment.isNotEmpty() || fields.any { it !in setOf("uid", "sf", "action") || url.parameters.getAll(it)?.size != 1 }) return null
    if (url.parameters["action"] != "show" || url.parameters["sf"]?.matches(locatorPattern) == false) return null
    return url.parameters["uid"]?.takeIf { it.all { c -> c in '0'..'9' } }?.toLongOrNull()?.takeIf { it > 0 }
}
