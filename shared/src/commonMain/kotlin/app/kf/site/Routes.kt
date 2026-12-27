package app.kf.site

import app.kf.domain.BodyLink
import app.kf.domain.BoardFilter
import app.kf.domain.BoardOrder
import app.kf.domain.MemberRef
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
    is PageKey.Listing -> buildString {
        append("${ROOT}thread.php?fid=$boardId")
        filter.category?.let { append("&type=$it") }
        filter.order?.let { append(if (it == BoardOrder.Published) "&orderway=postdate" else "&orderway=lastpost") }
        if (page > 1 || explicitFirst) append("&page=$page")
    }
    is PageKey.Read -> buildString {
        append("${ROOT}read.php?tid=${topic.id}&sf=${topic.locator}")
        if (origin != null) append("&fpage=$origin")
        if (blankToRead) append("&toread=")
        if (page > 1 || explicitFirst) append("&page=$page")
    }
}

internal fun https(raw: String): Url? {
    val value = raw.trim()
    if (value.isEmpty() || value.any { it <= ' ' || it == '\\' || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' } ||
        value.startsWith('#') || badEscape.containsMatchIn(value)) return null
    val absolute = when {
        value.startsWith("//") -> "https:$value"
        value.startsWith("https://", ignoreCase = true) -> value
        ':' in value.substringBefore('/') -> return null
        else -> ROOT + value.removePrefix("/")
    }
    val authority = absolute.substring(8).substringBefore('/').substringBefore('?').substringBefore('#')
    if (authority.length > 257 || !authorityPattern.matches(authority)) return null
    val url = try {
        Url(absolute)
    } catch (_: URLParserException) {
        return null
    } catch (_: IllegalArgumentException) {
        return null
    }
    return url.takeIf {
        it.protocol == URLProtocol.HTTPS && it.user == null && it.password == null && it.port == 443 &&
            it.host.isNotEmpty() && (it.local() || !it.host.contains("bbs.99gal.com", ignoreCase = true))
    }
}

private val badEscape = Regex("%(?![0-9a-fA-F]{2})")
private const val HOST_LABEL = "[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?"
private val authorityPattern = Regex("$HOST_LABEL(?:\\.$HOST_LABEL)*(?::443)?")

internal fun Url.local() = host.equals("bbs.99gal.com", ignoreCase = true)

internal fun String.route(path: String) = https(this)?.takeIf { it.local() && it.encodedPath == "/$path" }

internal fun Url.number(name: String) = parameters[name]?.takeIf { it.all { c -> c in '0'..'9' } }
    ?.toLongOrNull()?.takeIf { it > 0 }

internal fun Url.topicRef(): TopicRef? {
    val id = number("tid") ?: return null
    val locator = parameters["sf"]?.takeIf { it.matches(locatorPattern) } ?: return null
    return TopicRef(id, locator)
}

internal val locatorPattern = Regex("[a-zA-Z0-9_-]{1,64}")

/** Only a complete first-page link can replace a title search. Never drop a page or floor. */
internal fun String.pastedTopic(): TopicRef? {
    if (length > 256) return null
    val link = trim()
    if (!link.startsWith("${ROOT}read.php?", ignoreCase = true)) return null
    val fields = link.substringAfter('?').split('&')
    if (fields.size != 2 || fields.any { !it.startsWith("tid=") && !it.startsWith("sf=") } ||
        link.any { it == '%' || it == '#' }) return null
    return link.route("read.php")?.takeIf { it.only("tid", "sf") }?.topicRef()
}

internal fun Url.only(vararg names: String) = fragment.isEmpty() && parameters.names().all {
    it in names && parameters.getAll(it)?.size == 1
}

internal fun Url.boardFilter(board: Long): BoardFilter? {
    if (!only("fid", "type", "orderway", "page") || number("fid") != board) return null
    val category = parameters["type"]?.let { number("type") ?: return null }
    val order = when (parameters["orderway"]) {
        null -> null
        "lastpost" -> BoardOrder.Replied
        "postdate" -> BoardOrder.Published
        else -> return null
    }
    return BoardFilter(category, order)
}

/** A page number alone cannot extend a different query. */
internal fun Url.neighbor(of: PageKey): PageKey? {
    val fields = parameters.names()
    if (fields.any { parameters.getAll(it)?.size != 1 }) return null
    val page = parameters["page"]?.decimal() ?: return null
    if (page < 1 || kotlin.math.abs(page - of.page) != 1) return null
    return when (of) {
        PageKey.Home -> null
        is PageKey.Listing -> {
            if (boardFilter(of.boardId) != of.filter) return null
            of.copy(page = page, explicitFirst = page == 1)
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

internal fun String.bodyLink(): BodyLink? {
    postLink()?.let { return BodyLink.Discussion(it) }
    val url = https(this) ?: return null
    if (!url.local()) return BodyLink.External(url.toString())
    if (url.encodedPath == "/profile.php") return memberRef()?.let { BodyLink.Member(it) }
    DirectFile.from(url.toString())?.let { return BodyLink.File(it.address) }
    if (url.encodedPath != "/thread.php" || url.fragment.isNotEmpty()) return null
    val fields = url.parameters.names()
    if (fields.any { it !in setOf("fid", "page") || url.parameters.getAll(it)?.size != 1 }) return null
    val board = url.number("fid") ?: return null
    val page = url.parameters["page"]?.let { it.decimal()?.takeIf { n -> n > 0 } ?: return null } ?: 1
    return BodyLink.Forum(PageKey.Listing(board, page, explicitFirst = page == 1 && "page" in fields))
}

private val staticImage = Regex("/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+\\.(?:gif|png|jpe?g|webp)", RegexOption.IGNORE_CASE)
internal fun String.imageSource(): Url? = https(this)?.takeIf {
    !it.local() || (it.parameters.isEmpty() && it.fragment.isEmpty() && staticImage.matches(it.encodedPath))
}

private val smilePath = Regex("/[0-9]{10}/post/smile/em/em[0-9]{2}\\.gif")
internal fun Url.emoticon() = local() && parameters.isEmpty() && fragment.isEmpty() &&
    (encodedPath.startsWith("/000/post/") || smilePath.matches(encodedPath))

internal fun String.memberRef(): MemberRef? {
    val url = route("profile.php") ?: return null
    val fields = url.parameters.names()
    if (url.fragment.isNotEmpty() || fields.any { it !in setOf("uid", "sf", "action") || url.parameters.getAll(it)?.size != 1 }) return null
    if (url.parameters["action"] != "show" || url.parameters["sf"]?.matches(locatorPattern) == false) return null
    return MemberRef(url.number("uid") ?: return null, url.parameters["sf"])
}
