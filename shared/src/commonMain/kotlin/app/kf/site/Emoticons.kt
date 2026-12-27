package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.Problem
import app.kf.domain.FaceProof
import app.kf.domain.Draft
import com.fleeksoft.ksoup.nodes.Document

internal const val FACE_INDEX = "data/bbscache/face.js"
private val imageDirectory = Regex("""\bvar\s+imgpath\s*=\s*['"]([0-9]{10})['"]\s*;""")
private val faceRecord = Regex("""^face\[([1-9][0-9]{0,2})]=\['(em/em[0-9]{2}\.gif)',''\];$""")
private val faceTag = Regex("""\[s:([0-9]+)]""", RegexOption.IGNORE_CASE)
internal fun Draft.faceIds() = faceTag.findAll(body).mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()

internal fun FaceProof.validated(root: String?): Map<Int, String> {
    if (root != this.root || !root.matches(Regex("[0-9]{10}")) || used.size > 120) return emptyMap()
    val path = Regex("em[0-9]{2}\\.gif")
    val prefix = "$ROOT$root/post/smile/em/"
    return used.takeIf { table -> table.all { (id, url) ->
        id in 1..999 && url.startsWith(prefix) && path.matches(url.removePrefix(prefix))
    } }.orEmpty()
}

internal fun Document.smileRoot(): String? {
    if (select("script[src]").count { it.attr("src").route(FACE_INDEX)?.only() == true } != 1 ||
        selectFirst("form[name=FORM] .ped_facebox #smiliebox") == null) return null
    return select("script:not([src])").filter { it.closest(".k_flr,.k_msg_read_body") == null }
        .flatMap { imageDirectory.findAll(it.data()).map { match -> match.groupValues[1] } }.singleOrNull()
}

/** Parse static table entries only. No script engine or forum credentials are used by the image loader. */
internal fun parseEmoticons(folder: String, script: String): Map<Int, String> {
    if (!folder.matches(Regex("[0-9]{10}")) || script.length > 64_000) throw ForumFailure(Problem.Changed)
    val icons = mutableMapOf<Int, String>()
    for (line in script.lineSequence()) {
        val (_, key, name) = faceRecord.matchEntire(line.trim())?.groupValues ?: continue
        val address = "$ROOT$folder/post/smile/$name"
        if (address.imageSource()?.emoticon() != true || icons.put(key.toInt(), address) != null || icons.size > 120)
            throw ForumFailure(Problem.Changed)
    }
    if (icons.isEmpty()) throw ForumFailure(Problem.Changed)
    return icons.entries.sortedBy { it.key }.associate { it.key to it.value }
}
