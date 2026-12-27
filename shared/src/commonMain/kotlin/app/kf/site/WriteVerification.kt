package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import com.fleeksoft.ksoup.nodes.Element

internal fun Element.matchesPurchase(target: Target): Boolean {
    if (closest(".k_flr_body,.rightboxa,.k_msg_read_body,[hidden]") != null || attr("id").postId() != target.post) return false
    val number = selectFirst(".k_flr_no")?.attr("data-no")?.toIntOrNull() ?: return false
    if (number != target.floor || (number == 0) != (target.post == PostId.Original)) return false
    val member = select("a.k_flr_name[href]").singleOrNull { it.closest(".k_flr_body") == null }?.attr("href")?.memberRef()
    return target.member == null || target.member.uid == member?.uid
}

internal fun unlocked(html: String, uid: Long, target: Target, price: Int?): Boolean {
    val doc = verifiedDocument(html, uid)
    val floor = doc.select(".k_flr").singleOrNull { it.attr("id").postId() == target.post } ?: return false
    val topic = target.topic ?: return false
    if (!floor.matchesPurchase(target)) return false
    val replyLinks = doc.select(".k_head_acts a[href]").filter { it.closest(".k_flr") == null }
        .mapNotNull { it.attr("href").route("post.php") }.filter { it.parameters["action"] == "reply" }
    if (replyLinks.any { it.number("tid") != topic.id } ||
        target.board != null && doc.topicControls(topic).replyBoard != target.board) return false
    val area = floor.select(".k_flr_body > fieldset").singleOrNull { it.selectFirst("legend")?.priceLabel() != null } ?: return false
    val observed = area.unlockedPrice() ?: return false
    return price == null || price == observed
}

internal fun purchasedPage(html: String, uid: Long, target: Target, price: Int?): ForumPage.Reading? {
    if (!unlocked(html, uid, target, price)) return null
    val key = PageKey.Read(target.topic ?: return null, target.page)
    val page = ForumParser.parse(key, html) as ForumPage.Reading
    val floor = page.posts.singleOrNull { it.id == target.post && it.number == target.floor } ?: return null
    return page.takeIf { floor.controls.price == null && floor.content.isNotEmpty() }
}

private val tags = Regex("""\[(/?)(b|i|u|s|strike|font|color|backcolor|size|url|align|center|code|quote|img|list|li|fold|hide|sell|upload|attachment|hr|s:\d+)(?:=([^\[\]\r\n]{1,2048}))?]""", RegexOption.IGNORE_CASE)
private val spaces = Regex("[\\s\\u00a0]+")
private fun String.normal() = replace(spaces, " ").trim()

/** Structural markers cannot be injected as plain text. Formatting may change, targets and order may not. */
private data class Piece(val kind: String, val value: Any? = null)
private class Semantics {
    val pieces = mutableListOf<Piece>()
    private val text = StringBuilder()
    fun append(s: String) { text.append(s) }
    fun flush() {
        val value = text.toString().normal()
        if (value.isNotEmpty()) pieces += Piece("text", value)
        text.clear()
    }
    fun mark(kind: String, value: Any? = null) { flush(); pieces += Piece(kind, value) }
    fun code(value: String) = mark("code", value.replace("\r\n", "\n").trim('\n'))

    fun expected(raw: String, faces: Map<Int, String>, files: Int): Boolean {
        var offset = 0
        for (m in tags.findAll(raw)) {
            if (m.range.first < offset) continue
            append(raw.substring(offset, m.range.first))
            offset = m.range.last + 1
            val (slash, name, argument) = m.destructured
            val tag = name.lowercase()
            when (tag) {
                "code", "img", "url" -> {
                    val end = raw.indexOf("[/$tag]", offset, ignoreCase = true)
                    if (slash.isNotEmpty() || end < 0) return false
                    val inner = raw.substring(offset, end)
                    offset = end + tag.length + 3
                    when (tag) {
                        "code" -> code(inner)
                        "img" -> mark("image", inner.trim().imageSource()?.toString() ?: return false)
                        else -> {
                            mark("link", argument.ifEmpty { inner }.trim().bodyLink() ?: return false)
                            append(inner); mark("/link")
                        }
                    }
                }
                "upload" -> {
                    val number = argument.toIntOrNull()?.takeIf { it in 1..files } ?: return false
                    mark("upload", number)
                }
                "attachment" -> {
                    if (slash.isNotEmpty()) return false
                    mark("original", argument.toLongOrNull()?.takeIf { it > 0 } ?: return false)
                }
                "quote" -> mark(slash + tag)
                "fold", "hide" -> if (slash.isEmpty()) mark("fold", argument.ifEmpty { "折叠内容" }) else mark("/fold")
                "sell" -> if (slash.isEmpty()) mark("sell", argument.toIntOrNull() ?: return false) else mark("/sell")
                "li", "list", "hr" -> append(" ")
                else -> if (tag.startsWith("s:")) mark("face", faces[tag.drop(2).toIntOrNull()] ?: return false)
            }
        }
        append(raw.substring(offset)); flush()
        return pieces.isNotEmpty()
    }

    fun rendered(blocks: List<Block>) {
        for (block in blocks) when (block) {
            is Block.Picture -> mark("image", block)
            is Block.Fold -> { mark("fold", block.title); rendered(block.content); mark("/fold") }
            is Block.Quote -> { mark("quote"); rendered(block.blocks); mark("/quote") }
            is Block.Text -> {
                if (block.preformatted) { code(block.value); continue }
                var pos = 0
                var icon = 0
                fun range(end: Int) {
                    for (i in pos until end) if (block.value[i] == '\uFFFC') {
                        append(block.value.substring(pos, i)); mark("face", block.emoticons.getOrNull(icon++)); pos = i + 1
                    }
                    append(block.value.substring(pos, end)); pos = end
                }
                for (span in block.spans) if (span.link != null || span.code) {
                    range(span.start)
                    if (span.link is BodyLink.File && span.link.attachmentId != null) {
                        mark("file", span.link)
                        pos = span.end
                    } else if (span.link != null) { mark("link", span.link); range(span.end); mark("/link") }
                    else { code(block.value.substring(span.start, span.end)); pos = span.end }
                }
                range(block.value.length)
                if (block.emoticons.size != icon) mark("invalid")
                flush()
            }
            else -> mark("unsupported")
        }
    }
}

internal data class BodyMatch(val attachments: Int, val bound: Boolean, val unverifiedOriginal: Boolean = false)

internal fun Draft.independentEditBody(faces: Map<Int, String>): Boolean {
    val semantics = Semantics()
    if (!semantics.expected(submittedBody(), faces, files)) return false
    var depth = 0
    return semantics.pieces.any {
        if (it.kind == "quote") depth++
        if (it.kind == "/quote") depth--
        depth == 0 && it.kind in setOf("text", "image", "face", "code")
    }
}

internal fun ForumPage.Reading.matchEdit(draft: Draft, uid: Long, faces: Map<Int, String>,
                                        extensions: List<String> = emptyList(), issued: List<Long> = emptyList(),
                                        trace: ReceiptTrace? = null): MatchedPost? {
    trace?.record(Signal.Original)
    val target = draft.target
    val post = target.post ?: return trace.refuse(Signal.WrongFloor)
    if (target.operation != Operation.Edit || target.member?.uid != uid || target.topic == null || target.topic.id != source?.topic?.id ||
        source.page != target.page || target.board == null || target.board != controls.replyBoard ||
        (draft.files > 0 || draft.keepsOriginalsOnly) && (target.floor == null || !EditCheck(extensions, issued).validFor(draft)) ||
        draft.originals.distinct().size != draft.originals.size || !draft.originals.containsAll(draft.removed) ||
        posts.count { it.id == post } != 1) return trace.refuse(Signal.WrongTarget)
    if (post == PostId.Original && title != draft.title) return trace.refuse(Signal.WrongTitle)
    trace?.record(Signal.Target)
    val match = listOf(this).uniquePost(draft, uid, post, null, faces, extensions, issued, trace) ?: return null
    if (target.floor != null && match.post.number != target.floor) return trace.refuse(Signal.WrongFloor)
    if (post != PostId.Original && draft.title.isNotBlank() && !match.body.unverifiedOriginal) return trace.refuse(Signal.WrongTitle)
    if (!match.body.bound && !draft.independentEditBody(faces)) return trace.refuse(Signal.OldBody)
    match.observed(draft, trace)
    return match
}

internal fun ReceiptTrace?.refuse(signal: Signal): Nothing? {
    this?.record(signal)
    return null
}

internal class MatchedPost(val page: ForumPage.Reading, val post: Post, val body: BodyMatch) {
    val link get() = PostLink(page.source, post.id)

    fun observed(draft: Draft, trace: ReceiptTrace?) {
        val window = trace?.token ?: return
        trace.record(Signal.Body)
        if (draft.originals.isNotEmpty()) trace.record(if (body.unverifiedOriginal) Signal.OriginalsUnknown else Signal.OriginalsBound)
        if (draft.files > 0) trace.record(if (body.bound) Signal.Bound else Signal.Unbound)
        post.visibility = Post.Visibility(window, draft.target.operation == Operation.Edit)
    }

    fun partial(files: Int, packet: Boolean = false, edit: Boolean = false): String? {
        val notes = buildList {
            if (body.unverifiedOriginal) add("原附件和标题未核实")
            if (body.attachments != files) add("仅找到 ${body.attachments} / $files 个附件")
            else if (files > 0 && !body.bound) add("附件数量一致，但缺少本次上传的对应编号")
            if (packet) add("红包是否发放尚不确定")
        }
        return if (notes.isEmpty()) null else (if (edit) "原楼正文已核实，" else "正文已发表，") + notes.joinToString("，") + "。"
    }
}

/** A delayed read uses the same author, post identity and body rules as the first verification. */
internal fun List<ForumPage.Reading>.uniquePost(
    draft: Draft, uid: Long, expected: PostId?, after: Long?, faces: Map<Int, String>,
    extensions: List<String> = emptyList(), issued: List<Long> = emptyList(),
    trace: ReceiptTrace? = null, belongs: (MatchedPost) -> Boolean = { true },
): MatchedPost? = flatMap { page ->
    page.posts.mapNotNull { candidate ->
        val id = candidate.id ?: return@mapNotNull null
        if (expected != null && id != expected ||
            draft.target.operation == Operation.Edit && id != draft.target.post ||
            after != null && (id !is PostId.Reply || id.id <= after)) return@mapNotNull null
        if (candidate.authorId != uid) return@mapNotNull trace.refuse(Signal.WrongAuthor)
        if (candidate.hasEditNotice && draft.target.operation == Operation.Edit) trace?.record(Signal.Footer)
        val match = candidate.matchBody(draft, faces, extensions, issued, trace) ?: return@mapNotNull trace.refuse(Signal.OldBody)
        MatchedPost(page, candidate, match).takeIf(belongs) ?: trace.refuse(Signal.Competing)
    }
}.also {
    trace?.record(Signal.Candidates, it.size)
    if (it.size > 1) trace?.record(Signal.Ambiguous)
}.singleOrNull()

internal val Post.editedImageContent get() = if (hasEditNotice) content.dropLast(1) else content

internal fun Post.matchBody(draft: Draft, faces: Map<Int, String>, extensions: List<String> = emptyList(),
                            issued: List<Long> = emptyList(), trace: ReceiptTrace? = null): BodyMatch? {
    val blocks = if (draft.target.operation == Operation.Edit && (draft.files > 0 || draft.keepsOriginalsOnly))
        editedImageContent else content
    if (blocks.isEmpty() || issued.size > draft.files || issued.distinct().size != issued.size) return null
    var raw = draft.submittedBody()
    var parts = blocks
    if (draft.target.operation == Operation.Quote) {
        val link = (parts.firstOrNull() as? Block.Quote)?.target ?: return null
        if (link.post == null || link.post != draft.target.post || link.page?.let { it.topic.id != draft.target.topic?.id } == true) return null
        var depth = 0
        var end = -1
        for (tag in tags.findAll(raw)) {
            if (tag.groupValues[2].lowercase() != "quote") continue
            if (depth == 0 && raw.take(tag.range.first).isNotBlank()) return null
            depth += if (tag.groupValues[1].isEmpty()) 1 else -1
            if (depth == 0) { end = tag.range.last; break }
        }
        if (end < 0) return null
        raw = raw.drop(end + 1)
        parts = parts.drop(1)
    }
    val expected = Semantics()
    if (!expected.expected(raw, faces, draft.files)) return null
    val actual = Semantics().apply {
        var start = blocks.size - parts.size
        for (sale in sales) {
            if (sale.start < start || sale.endExclusive !in (sale.start + 1)..blocks.size) return null
            rendered(blocks.subList(start, sale.start))
            mark("sell", sale.price)
            rendered(blocks.subList(sale.start, sale.endExclusive))
            mark("/sell")
            start = sale.endExclusive
        }
        rendered(blocks.subList(start, blocks.size))
    }.pieces
    if (draft.keepsOriginalsOnly && draft.originals.size > 1) {
        val sources = mutableSetOf<String>()
        for (piece in actual) {
            val picture = piece.value as? Block.Picture ?: continue
            if (picture.attachmentId in draft.originals && !sources.add(picture.source)) return trace.refuse(Signal.Duplicate)
        }
    }
    val inline = expected.pieces.filter { it.kind == "original" }.map { it.value as Long }
    if (inline.isNotEmpty()) {
        if (draft.target.operation != Operation.Edit || inline != draft.originals.filterNot { it in draft.removed }) return null
    } else if (draft.target.operation == Operation.Edit && draft.originals.isNotEmpty()) {
        // Only count actual inline attachment IDs. A thumbnail or a missing keep[] cannot prove retention.
        val kept = mutableListOf<Long>()
        val iterator = actual.iterator()
        while (iterator.hasNext()) {
            val asset = iterator.next().value
            val id = when (asset) {
                is Block.Picture -> asset.attachmentId
                is BodyLink.File -> asset.attachmentId
                else -> null
            } ?: continue
            if (id in draft.originals) {
                if (id in draft.removed || id in issued) return null
                kept += id
                iterator.remove()
            }
        }
        if (kept != draft.originals.filterNot { it in draft.removed }) return null
    }
    val matched = mutableMapOf<Int, Long?>()
    val unnumbered = mutableSetOf<String>()
    // Some pages omit every data-aid even when the receipt lists the uploads. In that
    // case only an independent caption can be located. A mixed or conflicting set of
    // numbers, a repeated image or a missing slot must not fall back to this rule.
    val captionOnly = issued.isNotEmpty() && issued.size == draft.files && issued.all { it > 0 && it !in draft.originals } &&
        sales.isEmpty() && inline == draft.originals && actual.firstOrNull()?.kind == "text" &&
        actual.size == 1 + draft.originals.size + draft.files && actual.drop(1).all {
            it.value is Block.Picture && it.value.attachmentId == null && it.value.source.imageSource()?.local() == true
        }
    val allowUnnumbered = (draft.files > 0 || draft.keepsOriginalsOnly && inline == draft.originals) &&
        draft.removed.isEmpty() && (issued.isEmpty() || captionOnly) &&
        draft.target.operation in setOf(Operation.Reply, Operation.Quote, Operation.Edit) &&
        actual.none { (it.value as? Block.Picture)?.attachmentId != null || it.value is BodyLink.File }
    var unverifiedOriginal = false
    var position = 0
    var depth = 0
    var independent = false
    for (piece in expected.pieces) {
        val next = actual.getOrNull(position)
        if (piece.kind == "quote") depth++
        if (piece.kind == "/quote") depth--
        when (piece.kind) {
            "image" -> if ((next?.value as? Block.Picture)?.source != piece.value) return null
            "original" -> {
                val original = next?.value as? Block.Picture ?: return null
                if (original.invalidAttachmentId || original.source.imageSource()?.local() != true) return trace.refuse(Signal.BadAsset)
                if (original.attachmentId == null) {
                    if (!allowUnnumbered || !unnumbered.add(original.source)) return trace.refuse(Signal.Duplicate)
                    unverifiedOriginal = true
                } else if (original.attachmentId != piece.value) return trace.refuse(Signal.BadAsset)
            }
            "upload" -> {
                val index = piece.value as Int
                val extension = extensions.getOrNull(index - 1)?.lowercase() ?: return null
                val (url, id) = when (val asset = next?.value) {
                    is Block.Picture -> {
                        if (asset.invalidAttachmentId) return trace.refuse(Signal.BadAsset)
                        (asset.source.imageSource() ?: return null) to asset.attachmentId
                    }
                    is BodyLink.File -> (https(asset.address) ?: return null) to (asset.attachmentId ?: return null)
                    else -> continue
                }
                if (!url.local() || url.encodedPath.substringAfterLast('.').lowercase().replace("jpeg", "jpg") != extension.replace("jpeg", "jpg")) return null
                // A local image without a number can occupy an upload slot alongside
                // independent text. It can never bind an upload or override an issued ID.
                if (id == null) {
                    if (!allowUnnumbered || index in matched || !unnumbered.add(url.toString())) return trace.refuse(Signal.Duplicate)
                } else {
                    if (issued.isNotEmpty() && issued.getOrNull(index - 1) != id || id in draft.originals ||
                        matched.any { (n, seen) -> (n == index) != (seen == id) }) return trace.refuse(Signal.BadAsset)
                    if (depth == 0 && issued.isNotEmpty()) independent = true
                }
                matched[index] = id
            }
            else -> if (piece != next) return null
        }
        if (depth == 0 && piece.kind in setOf("text", "image", "face", "code")) independent = true
        position++
    }
    return BodyMatch(matched.size, unnumbered.isEmpty() && issued.size == draft.files && matched.size == draft.files, unverifiedOriginal)
        .takeIf { independent && position == actual.size && depth == 0 }
}

internal fun Post.matchesBody(draft: Draft, faces: Map<Int, String>) = matchBody(draft, faces)?.attachments == draft.files
