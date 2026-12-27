package app.kf.site

import app.kf.domain.Block
import app.kf.domain.BodyLink
import app.kf.domain.InlineSpan
import app.kf.domain.Post
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode

internal fun bodyBlocks(body: Element, sales: MutableList<Post.Sale>? = null): List<Block> =
    if (body.excluded() || body.parents().any { it.invisible() }) emptyList() else Body(0, sales).read(body)

private val editTime = Regex("""20[0-9]{2}-[0-9]{2}-[0-9]{2} (?:[01][0-9]|2[0-3]):[0-5][0-9]""")

// Keep the notice in the rendered post. Only the site's separate final line after
// an image can be excluded when comparing the author's own submitted edit.
internal fun Element.hasEditNotice(author: String?, blocks: List<Block>): Boolean {
    if (author.isNullOrBlank() || blocks.size < 2 || blocks[blocks.lastIndex - 1] !is Block.Picture) return false
    val line = blocks.last() as? Block.Text ?: return false
    val prefix = "[ 此帖被${author}在"
    val suffix = "重新编辑 ]"
    if (!line.value.startsWith(prefix) || !line.value.endsWith(suffix)) return false
    val stamp = line.value.removePrefix(prefix).removeSuffix(suffix)
    if (!editTime.matches(stamp)) return false
    try { kotlin.time.Instant.parse(stamp.replace(' ', 'T') + ":00Z") } catch (_: IllegalArgumentException) { return false }
    val tail = childNodes().asReversed().asSequence().filterNot { it is TextNode && it.getWholeText().isBlank() }.take(2).toList()
    val note = tail.firstOrNull() as? Element ?: return false
    return (tail.getOrNull(1) as? Element)?.tagName() == "img" && note.tagName() == "div" &&
        note.attr("id").isNotBlank() && note.hasAttr("style") && !note.excluded() &&
        note.childNodes().singleOrNull() is TextNode && note.text() == line.value && line == Block.Text(line.value)
}

/** The site keeps the price and purchaser list after unlocking. Never include that list in a snapshot. */
internal fun Element.unlockedPrice(): Int? = unlockedSale()?.first

private fun Element.unlockedSale(): Pair<Int, List<Block>>? {
    if (tagName() != "fieldset" || parent()?.hasClass("k_flr_body") != true || excluded() || parents().any { it.invisible() }) return null
    val legend = children().singleOrNull { it.tagName() == "legend" } ?: return null
    if (legend.excluded()) return null
    val price = legend.priceLabel() ?: return null
    if (legend.selectFirst("select") == null || selectFirst("input,button,fieldset fieldset,form,[hidden],.hidden") != null ||
        gated.containsMatchIn(text()) || "购买后可见本内容" in text()) return null
    val content = Body(1).read(this, legend)
    return (price to content).takeIf { content.any { it is Block.Text && it.value.isNotBlank() || it is Block.Picture } }
}

private const val MAX_CONTAINERS = 3
private const val MAX_DOM_DEPTH = 40
private val paragraphs = setOf("p", "div", "li", "pre", "tr", "fieldset", "legend", "summary", "blockquote", "details")
private val ignored = setOf("script", "style", "iframe", "object", "noscript", "form", "button", "input", "select",
    "textarea", "template", "svg", "canvas", "embed", "audio", "video")
private val excludedClasses = setOf("k_flr_foot", "k_floormenu", "k_selftip", "k_remindip", "signature", "hidden", "k_flr")
private val whitespace = Regex("[\\t\\r\\n ]+")
private val hiddenStyle = Regex("(?:^|;)\\s*(?:display\\s*:\\s*none|visibility\\s*:\\s*(?:hidden|collapse)|" +
    "content-visibility\\s*:\\s*hidden|opacity\\s*:\\s*0(?:\\.0+)?)\\s*(?:!\\s*important\\s*)?(?:;|$)", RegexOption.IGNORE_CASE)
private val strikeStyle = Regex("(?:^|;)\\s*text-decoration(?:-line)?\\s*:[^;]*\\bline-through\\b", RegexOption.IGNORE_CASE)
private val gated = Regex("权限不足|无权(?:查看|访问|阅读)|需要权限|需(?:要)?(?:登录|回复|购买|付费)|付费内容|购买后|隐藏内容|阅读权限")

internal fun Element.invisible() = hasAttr("hidden") || attr("aria-hidden").trim().equals("true", true) ||
    hasClass("hidden") || hiddenStyle.containsMatchIn(attr("style"))

private fun Element.excluded() = tagName() in ignored || invisible() || classNames().any { it in excludedClasses }

/** Never use Element.text() as a fallback. It also descends into hidden elements and controls. */
private fun Element.visibleLabel(preformatted: Boolean = false): String {
    val nodes = ArrayDeque<Node>()
    nodes.add(this)
    return buildString {
        while (nodes.isNotEmpty()) {
            when (val node = nodes.removeLast()) {
                is TextNode -> append(node.getWholeText())
                is Element -> if (!node.excluded()) {
                    when (node.tagName()) {
                        "br" -> append(if (preformatted) '\n' else ' ')
                        // At the DOM limit, a caption is the only safe fallback for a container.
                        "fieldset", "details" -> node.children().firstOrNull {
                            it.tagName() == "legend" || it.tagName() == "summary"
                        }?.let(nodes::add)
                        else -> nodes.addAll(node.childNodes().asReversed())
                    }
                }
            }
        }
    }.let { if (preformatted) it.replace('\uFFFC', '\uFFFD').trim('\n', '\r') else it.replace(whitespace, " ").trim() }
}

private data class Format(val strike: Boolean = false, val link: BodyLink? = null,
                          val bold: Boolean = false, val italic: Boolean = false, val code: Boolean = false)

private class Body(private val level: Int, private val sales: MutableList<Post.Sale>? = null) {
    private val blocks = mutableListOf<Block>()
    private val text = StringBuilder()
    private val icons = mutableListOf<String>()
    private val spans = mutableListOf<InlineSpan>()
    private var space = false
    private var breaks = 0

    fun read(root: Element, caption: Element? = null): List<Block> {
        for (node in root.childNodes()) if (node !== caption) visit(node, 0, Format())
        flush()
        return blocks
    }

    private fun flush() {
        if (text.isNotEmpty()) blocks.add(Block.Text(text.toString(), icons.toList(), spans.toList()))
        text.clear()
        icons.clear()
        spans.clear()
        space = false
        breaks = 0
    }

    private fun append(value: String, format: Format) {
        if (value.isEmpty()) return
        val part = value.trim(' ')
        if (part.isEmpty()) {
            space = true
            return
        }
        if (text.isNotEmpty()) {
            if (breaks > 0) repeat(breaks) { text.append('\n') }
            else if (space || value.startsWith(' ')) text.append(' ')
        }
        space = value.endsWith(' ')
        breaks = 0
        val start = text.length
        text.append(part)
        if (format.strike || format.link != null || format.bold || format.italic || format.code) {
            val previous = spans.lastOrNull()
            if (previous != null && previous.end == start && previous.strike == format.strike && previous.link == format.link &&
                previous.bold == format.bold && previous.italic == format.italic && previous.code == format.code) {
                spans[spans.lastIndex] = previous.copy(end = text.length)
            } else spans.add(InlineSpan(start, text.length, format.strike, format.link, format.bold, format.italic, format.code))
        }
    }

    private fun characters(value: String, format: Format) = append(value.replace('\uFFFC', '\uFFFD').replace(whitespace, " "), format)

    private fun visit(node: Node, depth: Int, parent: Format) {
        if (node is TextNode) return characters(node.getWholeText(), parent)
        if (node !is Element || node.excluded()) return
        val tag = node.tagName()
        if (depth >= MAX_DOM_DEPTH) {
            characters(node.visibleLabel(), Format())
            return
        }
        if (tag == "pre" && node.select("fieldset,details,img,a").isEmpty()) {
            flush()
            val code = node.visibleLabel(preformatted = true)
            if (code.isNotBlank()) blocks.add(Block.Text(code, preformatted = true))
            return
        }
        if (tag == "br") {
            breaks = (breaks + 1).coerceAtMost(2)
            return
        }
        if (tag == "img") {
            val url = node.attr("src").imageSource()
            when {
                url == null -> characters(node.attr("alt").ifBlank { "[图片]" }, parent)
                url.emoticon() -> {
                    icons.add(url.toString())
                    append("\uFFFC", parent)
                }
                else -> {
                    flush()
                    val numbered = url.local() && node.hasAttr("data-aid")
                    val attachment = if (numbered) node.attr("data-aid").toLongOrNull()?.takeIf { it > 0 } else null
                    blocks.add(Block.Picture(url.toString(), attachment, invalidAttachmentId = numbered && attachment == null))
                }
            }
            return
        }
        if ((tag == "fieldset" || tag == "blockquote" || tag == "details") && container(node)) return

        val format = when {
            tag == "a" -> {
                val link = node.attr("href").trim().bodyLink()
                val id = node.attr("data-aid").toLongOrNull()?.takeIf { it > 0 }
                parent.copy(link = if (link is BodyLink.File && id != null) link.copy(attachmentId = id) else link)
            }
            tag == "strong" || tag == "b" -> parent.copy(bold = true)
            tag == "em" || tag == "i" -> parent.copy(italic = true)
            tag == "code" -> parent.copy(code = true)
            tag == "del" || tag == "s" || tag == "strike" || strikeStyle.containsMatchIn(node.attr("style")) ->
                parent.copy(strike = true)
            else -> parent
        }
        if (tag in paragraphs) breaks = maxOf(1, breaks)
        for (child in node.childNodes()) visit(child, depth + 1, format)
        if (tag in paragraphs) breaks = maxOf(1, breaks)
    }

    private fun container(node: Element): Boolean {
        val fold = node.tagName() == "details"
        val captionTag = if (fold) "summary" else "legend"
        val caption = node.children().firstOrNull { it.tagName() == captionTag }
        val label = caption?.visibleLabel().orEmpty()
        val quote = node.tagName() == "blockquote" || label.startsWith("Quote:", ignoreCase = true)
        // A malformed/hidden caption must never make a locked fieldset look like normal body text.
        val sale = !fold && node.children().any { it.tagName() == "legend" &&
            ("此帖售价" in it.text() || it.selectFirst("input[onclick]") != null) }
        if (sale) node.unlockedSale()?.let { (price, content) ->
            flush()
            sales?.add(Post.Sale(price, blocks.size, blocks.size + content.size))
            blocks.addAll(content)
            return true
        }
        if (sale || !quote && (gated.containsMatchIn(label) || gated.containsMatchIn(node.ownText().take(96)) || "此帖售价" in label)) {
            flush()
            blocks.add(Block.Notice(if (sale || "此帖售价" in label) "购买后可见本内容" else label.takeIf { gated.containsMatchIn(it) } ?: "此处有访问限制"))
            return true
        }
        if (!fold && !quote) return false
        if (level >= MAX_CONTAINERS) {
            if (!fold) return false // Flatten deeper quotes through the same filtered traversal.
            characters(label.ifBlank { "折叠内容" }, Format())
            return true
        }
        val content = Body(level + 1).read(node, caption)
        if (content.isEmpty()) return true
        flush()
        if (fold) blocks.add(Block.Fold(label.ifBlank { "折叠内容" }, content, node.hasAttr("open")))
        else {
            val link = caption?.select("a[href]")?.singleOrNull()?.takeIf { anchor ->
                anchor.visibleLabel().isNotEmpty() && anchor.parents().takeWhile { it !== node }.none { it.excluded() }
            }?.attr("href")?.postLink()?.takeIf { it.post != null }
            blocks.add(Block.Quote(target = link, content = content))
        }
        return true
    }
}
