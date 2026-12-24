package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.data.ImagePolicy
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.presentation.Reader
import app.kf.presentation.postRows
import app.kf.site.bodyLink

@Composable
internal fun TopicScreen(reader: Reader, topic: Topic) {
    val load by reader.reading.state.collectAsStateWithLifecycle()
    val page = load.pages.firstOrNull()?.data
    val rows = remember(load.pages) { load.pages.postRows() }
    val session = reader.journey.session ?: return
    val view = remember(session) { ReadingViewport(reader, session) }
    val original by session.original.collectAsStateWithLifecycle()
    LaunchedEffect(rows) {
        if (load.pages.any { it.number == 1 }) session.original.value = rows.rows.singleOrNull {
            it.page == 1 && it.item.id == PostId.Original
        }?.item?.authorId
    }
    ReadingNotice(reader, topic, session, load)
    if (load.pages.isEmpty()) {
        if (load.busy) LoadingSkeleton()
        return
    }
    val ids = remember(rows) { rows.rows.mapNotNull { it.item.id }.toSet() }
    val media = rememberMedia(reader, rows.rows)
    var external by remember(session) { mutableStateOf<BodyLink?>(null) }
    val body = remember(reader, ids, media) { PostActions(reader, ids, media) { external = it } }
    external?.let { ExternalLink(it) { external = null } }
    media.preview?.let { Gallery(it, media) { media.preview = null } }
    val heading: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            (page?.board ?: topic.category)?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
            }
            Text(page?.title ?: topic.title, Modifier.semantics { heading() }, fontSize = 21.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
        }
        DividerInset()
    }
    val threshold = with(LocalDensity.current) { 24.dp.toPx() }
    val bar = remember(session, threshold) {
        object : NestedScrollConnection {
            var distance = 0f
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    if (distance * consumed.y < 0f) distance = 0f
                    distance += consumed.y
                    if (distance <= -threshold) session.compactBar.value = true
                    if (distance >= threshold || available.y > 0f) session.compactBar.value = false
                }
                return Offset.Zero
            }
        }
    }
    PagedColumn(reader.reading, load, rows, modifier = Modifier.nestedScroll(bar), header = if (load.previous == null) heading else null,
        restoring = { list, keys -> view.track(list, keys, load, rows.rows) }) { row ->
        val metrics = remember(row.item.content) { PostGeometry(row.item.content.size) }
        DisposableEffect(view, row.key, metrics) {
            view.geometry[row.key] = metrics
            onDispose { view.geometry.remove(row.key) }
        }
        PostContent(row.item, body, metrics, original != null && original == row.item.authorId, topic, row.page,
            load.pages.firstOrNull { it.number == row.page }?.data?.controls?.replyBoard)
        DividerInset()
    }
}

private class PostActions(
    val reader: Reader, private val ids: Set<PostId>, val media: ReadingMedia, val confirm: (BodyLink) -> Unit,
) {
    fun canOpen(target: PostLink) = target.page != null || target.post in ids

    fun follow(link: BodyLink, label: String) {
        when (link) {
            is BodyLink.Forum -> reader.followBoard(link.target, label)
            is BodyLink.Member -> if (reader.viewer != null) reader.show(CommunityRoute(Section.Member, link.target))
                else reader.warn(Problem.UnknownOwner)
            is BodyLink.Discussion -> if (canOpen(link.target)) reader.journey.follow(link.target, label)
            is BodyLink.External -> if (link.address.bodyLink() == link) confirm(link)
            is BodyLink.File -> if (link.address.bodyLink() == link) confirm(link)
        }
    }
}

@Suppress("DEPRECATION") // Common Compose clipboard API for plain text on both targets.
@Composable
private fun PostContent(post: Post, body: PostActions, metrics: PostGeometry, byOriginal: Boolean,
                        topic: Topic, page: Int, board: Long?) {
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    Column(Modifier.onGloballyPositioned { metrics.row = it }.padding(start = 18.dp, end = 18.dp, top = 8.dp, bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(when (post.number) { 0 -> "楼主"; null -> "楼层"; else -> "${post.number} 楼" },
                        Modifier.background(colors.primaryContainer, MaterialTheme.shapes.small)
                            .padding(horizontal = 8.dp, vertical = 2.dp).semantics { heading() },
                        fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelLarge, color = colors.onPrimaryContainer)
                    if (byOriginal && post.id != PostId.Original) Text("楼主", color = colors.primary, fontSize = 12.sp)
                    Text(post.author ?: "佚名", if (post.member == null) Modifier else Modifier.clickable(onClickLabel = "查看用户主页") {
                        body.reader.show(CommunityRoute(Section.Member, post.member))
                    }, color = if (post.member == null) colors.onSurface else colors.primary, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
                }
                post.time?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
            }
            if (body.reader.viewer != null && post.controls.let { it.author || it.quote || it.edit && post.authorId == body.reader.viewer || it.recommend }) {
                FloorMenu(body.reader, post, topic, page, board)
            }
            if (post.content.isNotEmpty()) IconButton({
                clipboard.setText(AnnotatedString(post.content.plainText(body.media::expanded)))
            }, Modifier.size(48.dp)) { Icon(CopyIcon, "复制本楼正文", tint = colors.onSurfaceVariant) }
        }
        Spacer(Modifier.height(4.dp))
        if (post.content.isEmpty()) Text("此楼层暂无可显示的内容", color = colors.onSurfaceVariant)
        Blocks(post.content, body, metrics)
        post.controls.price?.let { price ->
            OutlinedButton({ body.reader.composer.open(Target(Operation.Buy, board, topic.ref, post.member, post.id, post.number, page = page)) },
                enabled = body.reader.viewer != null) { Text("购买前核对 · $price KFB") }
        }
    }
}

@Composable
private fun FloorMenu(reader: Reader, post: Post, topic: Topic, page: Int, board: Long?) {
    var expanded by remember { mutableStateOf(false) }
    fun begin(op: Operation) {
        expanded = false
        reader.composer.open(Target(op, board, topic.ref, post.member, post.id, post.number, page = page))
    }
    Box {
        IconButton({ expanded = true }) { Glyph(Symbol.Chat, "楼层操作", 20) }
        DropdownMenu(expanded, { expanded = false }) {
            if (board != null) DropdownMenuItem({ Text("回复主题") }, {
                expanded = false; reader.composer.open(Target(Operation.Reply, board, topic.ref))
            })
            if (post.controls.quote) DropdownMenuItem({ Text("引用回复") }, { begin(Operation.Quote) })
            if (post.controls.edit && post.authorId == reader.viewer) DropdownMenuItem({ Text("编辑帖子") }, { begin(Operation.Edit) })
            if (post.controls.author) DropdownMenuItem({ Text("只看该作者") }, {
                expanded = false; reader.show(CommunityRoute(Section.Author, post.member, topic))
            })
            if (post.controls.recommend) DropdownMenuItem({ Text("提交优秀") }, { begin(Operation.Recommend) })
        }
    }
}

@Composable
private fun Blocks(blocks: List<Block>, body: PostActions, metrics: PostGeometry? = null, depth: Int = 0) {
    val colors = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        blocks.forEachIndexed { index, block ->
            val box = if (metrics == null) Modifier else Modifier.onGloballyPositioned { metrics.blocks[index] = it }
            Box(box) {
                when (block) {
                    is Block.Text -> Paragraph(block, body, depth > 0) { metrics?.texts?.set(index, it) }
                    is Block.Quote -> Column(Modifier.fillMaxWidth().background(if (depth % 2 == 0) colors.surfaceContainerLow else colors.surfaceContainerHigh)
                        .drawBehind { drawRect(if (depth == 0) colors.primary else colors.outline, size = Size(3.dp.toPx(), size.height)) }
                        .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 8.dp)) {
                        Blocks(block.blocks, body, depth = depth + 1)
                        block.target?.takeIf(body::canOpen)?.let { target ->
                            TextButton({ body.reader.journey.follow(target, "引用主题") }) { Text("查看原回复") }
                        }
                    }
                    is Block.Fold -> Column(Modifier.fillMaxWidth()) {
                        val expanded = body.media.expanded(block)
                        Row(Modifier.fillMaxWidth().clickable { body.media.toggle(block) }.heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(block.title, Modifier.weight(1f), fontWeight = FontWeight.Medium)
                            Text(if (expanded) "收起" else "展开", color = colors.primary)
                        }
                        if (expanded) Blocks(block.content, body, depth = depth)
                    }
                    is Block.Notice -> Text(block.message, Modifier.fillMaxWidth()
                        .background(colors.surfaceContainerHigh, MaterialTheme.shapes.small).padding(12.dp),
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    is Block.Picture -> Picture(block, body.media)
                    is Block.TopicLink -> LegacyLink(block.label, BodyLink.Discussion(block.target), body)
                    is Block.Link -> LegacyLink(block.label, block.destination.bodyLink() as? BodyLink.External, body)
                }
            }
        }
    }
}

@Composable
private fun LegacyLink(label: String, link: BodyLink?, body: PostActions) {
    if (link == null || link is BodyLink.Discussion && !body.canOpen(link.target)) Text(label)
    else Text(label, Modifier.clickable { body.follow(link, label) }.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Paragraph(block: Block.Text, body: PostActions, quoted: Boolean, measured: (TextLayoutResult) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val icons = body.media.policy != ImagePolicy.TextOnly
    val annotated = remember(block, body, colors.primary, icons) {
        buildAnnotatedString {
            var icon = 0
            fun segment(start: Int, end: Int) {
                var offset = start
                for (i in start until end) if (block.value[i] == '\uFFFC') {
                    append(block.value, offset, i)
                    if (icons) appendInlineContent("e${icon++}", "[表情]") else append("[表情]")
                    offset = i + 1
                }
                append(block.value, offset, end)
            }
            var position = 0
            for (span in block.spans) {
                if (span.start < position || span.end <= span.start || span.end > block.value.length) continue
                segment(position, span.start)
                val link = span.link?.takeUnless { it is BodyLink.Discussion && !body.canOpen(it.target) }
                if (span.strike) pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough))
                if (link != null) {
                    val label = block.value.substring(span.start, span.end)
                    val decoration = if (span.strike) TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                        else TextDecoration.Underline
                    pushLink(LinkAnnotation.Clickable("link-${span.start}", TextLinkStyles(SpanStyle(color = colors.primary,
                        textDecoration = decoration))) { body.follow(link, label) })
                }
                segment(span.start, span.end)
                if (link != null) pop()
                if (span.strike) pop()
                position = span.end
            }
            segment(position, block.value.length)
        }
    }
    val content = remember(block, body, icons) {
        if (!icons) emptyMap() else block.emoticons.mapIndexed { index, address ->
            "e$index" to InlineTextContent(Placeholder(25.sp, 23.sp, PlaceholderVerticalAlign.TextCenter)) {
                Emoticon(address, body.media)
            }
        }.toMap()
    }
    val style = LocalAppearance.current
    SelectionContainer {
        Text(annotated, inlineContent = content, fontSize = style.size(quoted).sp,
            lineHeight = style.height(quoted).sp, color = if (quoted) colors.onSurfaceVariant else colors.onSurface,
            letterSpacing = 0.sp, onTextLayout = measured)
    }
}

@Composable
private fun ExternalLink(link: BodyLink, dismiss: () -> Unit) {
    val address = when (link) {
        is BodyLink.External -> link.address
        is BodyLink.File -> link.address
        else -> return
    }
    val handler = LocalUriHandler.current
    var error by remember(link) { mutableStateOf(false) }
    AlertDialog(onDismissRequest = dismiss, title = { Text(if (link is BodyLink.File) "站内文件直链" else "打开外部链接？") },
        text = { Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(if (error) "设备上没有可打开此链接的应用" else address)
            SaveFile(address, close = dismiss)
        } },
        dismissButton = { TextButton(dismiss) { Text("取消") } },
        confirmButton = { TextButton({
            try { handler.openUri(address); dismiss() } catch (_: IllegalArgumentException) { error = true }
        }) { Text("打开") } },
    )
}
