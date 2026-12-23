package app.kf.site

import app.kf.domain.Block
import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.nodes.Node
import com.fleeksoft.ksoup.nodes.TextNode

internal fun bodyBlocks(body: Element): List<Block> = buildList {
    val buffer = StringBuilder()
    val emoticons = mutableListOf<String>()
    fun flush() {
        val text = buffer.toString().trim().replace(extraLines, "\n\n")
        if (text.isNotEmpty()) add(Block.Text(text, emoticons.toList()))
        emoticons.clear()
        buffer.clear()
    }
    fun visit(node: Node, depth: Int) {
        if (node is TextNode) {
            buffer.append(node.getWholeText().replace('\uFFFC', '\uFFFD').replace(whitespace, " "))
            return
        }
        if (node !is Element || node.hasAttr("hidden")) return
        val tag = node.tagName()
        if (tag in ignored) return
        if (depth > 40) {
            buffer.append(node.text())
            return
        }
        when (tag) {
            "br" -> buffer.append('\n')
            "fieldset", "blockquote" -> {
                val caption = node.children().singleOrNull { it.tagName() == "legend" }
                val legend = caption?.text().orEmpty()
                val text = node.text().removePrefix(legend).trim()
                if (text.isNotEmpty()) {
                    flush()
                    if (tag == "blockquote" || legend.startsWith("quote:", true)) {
                        val link = caption?.select("a[href]")?.singleOrNull()?.attr("href")?.postLink()
                        add(Block.Quote(text, link?.takeIf { it.post != null }))
                    } else add(Block.Text(node.text()))
                }
            }
            "img" -> {
                val url = https(node.attr("src"))
                if (url == null || (url.local() && !url.safeImage())) {
                    buffer.append(node.attr("alt").ifBlank { "[图片]" })
                } else if (url.local() && "/post/" in url.encodedPath) {
                    emoticons.add(url.toString())
                    buffer.append('\uFFFC')
                } else {
                    flush()
                    add(Block.Picture(url.toString()))
                }
            }
            "a" -> {
                val href = node.attr("href")
                val destination = https(href)
                val topic = href.postLink()
                val label = node.text()
                if (topic != null && label.isNotBlank()) {
                    flush()
                    add(Block.TopicLink(label, topic))
                } else if (destination != null && !destination.local() && label.isNotBlank()) {
                    flush()
                    add(Block.Link(label, destination.toString()))
                } else node.childNodes().forEach { visit(it, depth + 1) }
            }
            else -> {
                if (tag in paragraphs) buffer.append('\n')
                node.childNodes().forEach { visit(it, depth + 1) }
                if (tag in paragraphs) buffer.append('\n')
            }
        }
    }
    body.childNodes().forEach { visit(it, 0) }
    flush()
}

private fun io.ktor.http.Url.safeImage() = parameters.isEmpty() &&
    encodedPath.substringAfterLast('.').lowercase() in setOf("png", "jpg", "jpeg", "gif", "webp")

private val paragraphs = setOf("p", "div", "li", "pre", "tr")
private val ignored = setOf("script", "style", "iframe", "object", "noscript", "form", "button", "input")
private val whitespace = Regex("[\\t\\r\\n ]+")
private val extraLines = Regex("\\n(?: *\\n){2,}")
