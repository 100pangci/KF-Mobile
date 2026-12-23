package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.Problem
import io.ktor.client.HttpClient
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.*
import io.ktor.utils.io.readBuffer
import kotlinx.io.readByteArray

private const val MAX_FILE = 16L * 1024 * 1024
private val staticFile = Regex("""/(?:[a-zA-Z0-9_-]+/)*[a-zA-Z0-9_-]+\.(gif|jpe?g|png|webp|torrent)""", RegexOption.IGNORE_CASE)

/** The address must occur verbatim in a visible link or picture. Never construct an attachment action. */
internal class DirectFile private constructor(val address: String, val host: String, val extension: String, val mime: String) {
    companion object {
        fun from(address: String): DirectFile? {
            val url = https(address) ?: return null
            if (!url.parameters.isEmpty() || url.fragment.isNotEmpty() || url.emoticon()) return null
            val extension = staticFile.matchEntire(url.encodedPath)?.groupValues?.get(1)?.lowercase() ?: return null
            val type = when (extension) {
                "jpg", "jpeg" -> "image/jpeg"
                "torrent" -> "application/x-bittorrent"
                else -> "image/$extension"
            }
            return DirectFile(url.toString(), url.host, extension, type)
        }
    }

    suspend fun download(client: HttpClient): ByteArray = client.prepareGet(address).execute { response ->
        fun invalid(): Nothing = throw ForumFailure(Problem.Changed)
        val length = response.contentLength()
        val type = response.contentType()?.withoutParameters()?.toString()?.lowercase()
        if (response.status != HttpStatusCode.OK || type !in setOf(mime, "application/octet-stream") ||
            length != null && length !in 1L..MAX_FILE) invalid()
        val bytes = response.bodyAsChannel().readBuffer(MAX_FILE + 1).readByteArray()
        if (bytes.size !in 1..MAX_FILE || length != null && bytes.size.toLong() != length) invalid()
        fun header(vararg values: Int) = bytes.size >= values.size && values.indices.all { bytes[it] == values[it].toByte() }
        val valid = when (extension) {
            "jpg", "jpeg" -> header(255, 216, 255)
            "png" -> header(137, 80, 78, 71, 13, 10, 26, 10)
            "gif" -> header(71, 73, 70, 56)
            "webp" -> header(82, 73, 70, 70) && bytes.size >= 12 && bytes.decodeToString(8, 12) == "WEBP"
            "torrent" -> header(100) && bytes.last() == 'e'.code.toByte() && bytes.getOrNull(1)?.toInt() in 48..57
            else -> false
        }
        if (!valid) invalid()
        bytes
    }
}
