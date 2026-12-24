package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.*
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.kf.data.ImagePolicy
import app.kf.domain.Draft
import app.kf.presentation.Reader
import app.kf.presentation.problem
import app.kf.site.https

internal fun TextFieldValue.insertAddress(tag: String, address: String): TextFieldValue? {
    if (tag !in setOf("url", "img") || !address.startsWith("https://", ignoreCase = true) ||
        address.length > 512 || address != address.trim() || address.any { it in "[]\"'" } || https(address) == null) return null
    val label = text.substring(selection.min, selection.max).ifBlank { address }
    val replacement = if (tag == "img") "[img]$address[/img]" else "[url=$address]$label[/url]"
    return TextFieldValue(text.replaceRange(selection.min, selection.max, replacement), TextRange(selection.min + replacement.length))
}

internal fun TextFieldValue.applyTag(tag: String): TextFieldValue {
    val selected = text.substring(selection.min, selection.max)
    val (replacement, position) = when {
        tag == "hr" -> "[hr]\n" to 5
        tag.startsWith("s:") -> " [$tag] " to tag.length + 4
        tag == "list" -> {
            val lines = selected.lines().joinToString("\n") { "[li]$it[/li]" }
            val list = "[list]\n$lines\n[/list]"
            list to if (selection.collapsed) "[list]\n[li]".length else list.length
        }
        else -> {
            val wrapped = "[$tag]$selected[/${tag.substringBefore('=')}]"
            wrapped to if (selection.collapsed) tag.length + 2 else wrapped.length
        }
    }
    return TextFieldValue(text.replaceRange(selection.min, selection.max, replacement), TextRange(selection.min + position))
}

private val tools = listOf("粗体" to "b", "斜体" to "i", "下划线" to "u", "引用" to "quote", "链接" to "url",
    "图片" to "img", "代码" to "code", "删除线" to "strike", "居中" to "align=center", "列表" to "list",
    "出售" to "sell", "等级限制" to "hide", "字号" to "size", "文字颜色" to "color", "背景色" to "backcolor", "水平线" to "hr")
private val palette = listOf("000000", "555555", "FFFFFF", "FF0000", "FF6600", "FFCC00", "008000", "008080", "0000FF", "800080")
private val marks = mapOf("b" to Symbol.Bold, "i" to Symbol.Italic, "u" to Symbol.Underline, "quote" to Symbol.Quote,
    "url" to Symbol.Link, "img" to Symbol.Picture, "code" to Symbol.Code, "strike" to Symbol.Strike, "align=center" to Symbol.Center,
    "list" to Symbol.List, "sell" to Symbol.Coin, "hide" to Symbol.Lock, "size" to Symbol.Size, "color" to Symbol.Color,
    "backcolor" to Symbol.Paint, "hr" to Symbol.Minus)

@Composable
internal fun EditorTools(reader: Reader, faces: Boolean, attach: (() -> Unit)?, insert: (String) -> Unit) {
    var group by remember { mutableStateOf<String?>(null) }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 6.dp, vertical = 3.dp)) {
        if (faces) IconButton({ group = "faces" }) { Glyph(Symbol.Smile, "表情", 22, MaterialTheme.colorScheme.primary) }
        if (attach != null) IconButton(attach) { Glyph(Symbol.Attach, "管理附件", 20) }
        for ((label, tag) in tools) IconButton({
            if (tag in listOf("size", "color", "backcolor")) group = tag else insert(tag)
        }) { Glyph(marks.getValue(tag), label, 20, if (tag == "sell" || tag == "hide") MaterialTheme.colorScheme.warning else MaterialTheme.colorScheme.onSurface) }
    }
    val tag = group ?: return
    fun choose(value: String) { group = null; insert(value) }
    AlertDialog({ group = null }, title = { Text(tools.firstOrNull { it.second == tag }?.first ?: "站内表情") }, text = {
        if (tag == "faces") FaceGrid(reader) { choose("s:$it") }
        else FlowRow(Modifier.verticalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (tag == "size") for (n in 1..7) OutlinedButton({ choose("size=$n") }) { Text(n.toString()) }
            else for (rgb in palette) OutlinedButton({ choose("$tag=#$rgb") }) {
                Box(Modifier.size(18.dp).background(Color(0xff000000 or rgb.toLong(16)), CircleShape))
                Text(" #$rgb")
            }
        }
    }, confirmButton = { TextButton({ group = null }) { Text("取消") } })
}

@Composable
private fun FaceGrid(reader: Reader, choose: (Int) -> Unit) {
    val media = rememberMedia(reader, emptyList())
    var icons by remember { mutableStateOf<Map<Int, String>?>(null) }
    var issue by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(reader) {
        try { icons = reader.composer.emoticons() } catch (e: Exception) { issue = e.problem().message }
    }
    val faces = icons
    if (faces == null) {
        if (issue != null) Text(issue.orEmpty()) else LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    LazyVerticalGrid(GridCells.Adaptive(52.dp), Modifier.heightIn(max = 340.dp)) {
        items(faces.keys.toList()) { id -> IconButton({ choose(id) }, Modifier.size(52.dp).semantics { contentDescription = "插入表情 $id" }) {
            if (media.policy == ImagePolicy.TextOnly) Text(id.toString())
            else Box(Modifier.size(36.dp)) { Emoticon(faces.getValue(id), media) }
        } }
    }
}

private val tags = Regex("""\[(/?)(b|i|u|s|strike|quote|url|img|code|sell|hide|align|list|li|size|color|backcolor|hr)(?:=([^\[\]\n]{1,512}))?]""", RegexOption.IGNORE_CASE)
private val faceTag = Regex("""\[s:\d+]""", RegexOption.IGNORE_CASE)
private val excerptSpaces = Regex("[\\s\u3000]+")

@Composable
internal fun DraftText(reader: Reader, input: String) {
    val formatted = remember(input) { previewText(input) }
    val media = rememberMedia(reader, emptyList())
    var faces by remember(reader) { mutableStateOf(emptyMap<Int, String>()) }
    LaunchedEffect(reader, media.policy, input) {
        if (media.policy != ImagePolicy.TextOnly && faceTag.containsMatchIn(input)) {
            try { faces = reader.composer.emoticons() } catch (e: Exception) { e.problem() }
        }
    }
    val icons = remember(media, faces) {
        if (media.policy == ImagePolicy.TextOnly) emptyMap() else faces.entries.associate { (id, url) ->
            id.toString() to InlineTextContent(Placeholder(1.45.em, 1.4.em, PlaceholderVerticalAlign.TextCenter)) { Emoticon(url, media) }
        }
    }
    val annotated = remember(formatted, icons) { buildAnnotatedString {
        var start = 0
        for (match in faceTag.findAll(formatted).take(120)) {
            val id = match.value.drop(3).dropLast(1)
            if (id !in icons) continue
            append(formatted.subSequence(start, match.range.first))
            appendInlineContent(id, "[表情]")
            start = match.range.last + 1
        }
        append(formatted.subSequence(start, formatted.length))
    } }
    Text(annotated, inlineContent = icons, style = MaterialTheme.typography.bodyLarge)
}

/** Keep list excerpts short even for a long, formatted draft. Never change the editing buffer. */
internal fun Draft.excerpt(): String {
    val prefix = body.take(if (body.getOrNull(511)?.isHighSurrogate() == true) 511 else 512)
    val raw = when {
        title.isNotBlank() -> title
        target.operation.post -> previewText(prefix).text.replace(faceTag, "[表情]")
        else -> prefix
    }.replace(excerptSpaces, " ").trim()
    if (raw.length <= 66) return raw
    return raw.take(if (raw[65].isHighSurrogate()) 65 else 66) + "…"
}

private fun String.rgb() = if (matches(Regex("#[0-9A-Fa-f]{6}"))) Color(0xff000000 or drop(1).toLong(16)) else Color.Unspecified

/** Bounded nesting with literal code blocks. Preview never follows a link or fetches a resource. */
internal fun previewText(input: String) = buildAnnotatedString {
    val stack = ArrayDeque<String>()
    var start = 0
    for (part in tags.findAll(input)) {
        val (_, slash, name, value) = part.groupValues
        val tag = name.lowercase()
        if (stack.lastOrNull() == "code" && !(slash == "/" && tag == "code")) continue
        if (slash.isNotEmpty() && stack.lastOrNull() != tag || slash.isEmpty() && stack.size >= 24) continue
        append(input.substring(start, part.range.first))
        start = part.range.last + 1
        if (slash.isNotEmpty()) { stack.removeLast(); pop(); continue }
        if (tag == "hr") { append("────────"); continue }
        val style = when (tag) {
            "b" -> SpanStyle(fontWeight = FontWeight.Bold)
            "i", "quote" -> SpanStyle(fontStyle = FontStyle.Italic)
            "u", "url" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "s", "strike" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            "code" -> SpanStyle(fontFamily = FontFamily.Monospace)
            "color" -> SpanStyle(color = value.rgb())
            "backcolor" -> SpanStyle(background = value.rgb())
            "size" -> SpanStyle(fontSize = (0.7f + (value.toIntOrNull()?.coerceIn(1, 7) ?: 3) * .1f).em)
            else -> SpanStyle()
        }
        when (tag) {
            "sell" -> append("【售价 $value KFB】")
            "hide" -> append("【神秘等级 $value】")
            "li" -> append("• ")
            "quote" -> append("引用　")
        }
        stack.addLast(tag)
        pushStyle(style)
    }
    append(input.substring(start))
    repeat(stack.size) { pop() }
}
