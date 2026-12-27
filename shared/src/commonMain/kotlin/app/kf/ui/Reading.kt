package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.data.ImagePolicy
import app.kf.data.ResultState
import app.kf.data.purchaseFor
import app.kf.domain.*
import app.kf.domain.Target
import app.kf.presentation.Reader
import app.kf.presentation.postRows
import app.kf.site.bodyLink

internal val LocalShare = staticCompositionLocalOf<((String) -> Unit)?> { null }

@Composable
internal fun TopicScreen(reader: Reader, topic: Topic) {
    val load by reader.reading.state.collectAsStateWithLifecycle()
    val page = load.pages.firstOrNull()?.data
    val parsed = remember(load.pages) { load.pages.postRows() }
    // Retain the same blocks when revalidation only changes the cache timestamp.
    val rows = remember(parsed) { parsed }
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
        Column(Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 2.dp)) {
            Text(page?.title ?: topic.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
            val context = listOfNotNull(topic.category?.takeIf { page?.board != null && it != page.board },
                "置顶".takeIf { topic.pinned }, topic.replies?.let { "$it 条回复" })
            if (context.isNotEmpty()) Text(context.joinToString("  ·  "), Modifier.padding(top = 6.dp),
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.secondary)
        }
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
        PostContent(row.item, body, metrics, original != null && original == row.item.authorId, view.highlighted == row.key, topic, row.page,
            load.pages.firstOrNull { it.number == row.page }?.data?.controls?.replyBoard)
        DividerInset()
    }
}

@Composable
internal fun CommunityContent(reader: Reader, blocks: List<Block>) {
    val rows = remember(blocks) { listOf(app.kf.presentation.PageRow("content", 1, Post(null, null, null, blocks))) }
    val media = rememberMedia(reader, rows)
    var external by remember { mutableStateOf<BodyLink?>(null) }
    val actions = remember(reader, media) { PostActions(reader, emptySet(), media) { external = it } }
    external?.let { ExternalLink(it) { external = null } }
    media.preview?.let { Gallery(it, media) { media.preview = null } }
    Box(Modifier.padding(horizontal = 18.dp, vertical = 8.dp)) { Blocks(blocks, actions) }
}

private class PostActions(
    val reader: Reader, private val ids: Set<PostId>, val media: ReadingMedia, val confirm: (BodyLink) -> Unit,
) {
    fun canOpen(target: PostLink) = target.page != null || target.post in ids

    fun follow(link: BodyLink, label: String) {
        when (link) {
            is BodyLink.Forum -> if (reader.journey.session != null) reader.followBoard(link.target, label)
            is BodyLink.Member -> if (reader.viewer != null) reader.show(CommunityRoute(Section.Member, link.target))
                else reader.warn(Problem.UnknownOwner)
            is BodyLink.Discussion -> if (reader.journey.session == null) {
                link.target.page?.let { key ->
                    val topic = Topic(key.topic, label)
                    link.target.post?.let { reader.openReply(topic, it) } ?: reader.open(topic)
                }
            } else if (canOpen(link.target)) reader.journey.follow(link.target, label)
            is BodyLink.External -> if (link.address.bodyLink() == link) confirm(link)
            is BodyLink.File -> if (link.address.bodyLink() == link) confirm(link)
        }
    }
}

@Suppress("DEPRECATION") // Common Compose clipboard API for plain text on both targets.
@Composable
private fun PostContent(post: Post, body: PostActions, metrics: PostGeometry, byOriginal: Boolean, highlighted: Boolean,
                        topic: Topic, page: Int, board: Long?) {
    val colors = MaterialTheme.colorScheme
    val clipboard = LocalClipboardManager.current
    val reader = body.reader
    val share = LocalShare.current
    var menu by remember(post.id) { mutableStateOf(false) }
    fun copy() = clipboard.setText(AnnotatedString(post.content.plainText(body.media::expanded)))
    fun quote() = reader.composer.open(Target(Operation.Quote, board, topic.ref, post.member, post.id, post.number, page = page))
    val member = post.member?.takeIf { reader.viewer != null }
    val actions = reader.viewer != null && post.controls.let { it.author || it.quote || it.edit && post.authorId == reader.viewer || it.recommend }
    val marker = if (!highlighted) Modifier else Modifier.drawBehind {
        drawRect(colors.primary.copy(alpha = .065f))
        drawRect(colors.primary, size = Size(3.dp.toPx(), size.height))
    }
    Column(Modifier.fillMaxWidth().then(marker).onGloballyPositioned { metrics.row = it }.padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f).combinedClickable(onLongClickLabel = "楼层操作", onLongClick = { menu = true },
                onClickLabel = if (member != null) "查看用户主页" else "楼层操作", onClick = {
                    if (member != null) reader.show(CommunityRoute(Section.Member, member)) else menu = true
                }).then(if (highlighted) Modifier.semantics { stateDescription = "定位到的楼层" } else Modifier)
                .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                val showAvatar = LocalDensity.current.fontScale < 1.7f
                if (showAvatar) Avatar(post.author, 36)
                Column(Modifier.padding(start = if (showAvatar) 10.dp else 0.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(7.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(post.author ?: "佚名", Modifier.weight(1f, fill = false).semantics { heading() }, style = MaterialTheme.typography.titleSmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (byOriginal || post.id == PostId.Original || post.number == 0) Text("楼主",
                            Modifier.background(colors.primaryContainer, MaterialTheme.shapes.extraSmall).padding(horizontal = 5.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelSmall, color = colors.onPrimaryContainer)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        post.number?.takeIf { it > 0 }?.let { Text("$it 楼", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall) }
                        post.time?.let { Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                            maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    }
                }
            }
            if (actions && post.controls.quote && LocalDensity.current.fontScale < 1.5f) {
                IconButton(::quote) { Glyph(Symbol.Quote, "快速引用", 19, colors.secondary) }
            }
            if (post.content.isNotEmpty()) IconButton(::copy, Modifier.size(48.dp)) { Glyph(Symbol.Copy, "复制本楼正文", 18, colors.onSurfaceVariant) }
            if (actions && (!post.controls.quote || LocalDensity.current.fontScale >= 1.5f || post.controls.author ||
                post.controls.edit || post.controls.recommend)) {
                IconButton({ menu = true }) { Glyph(Symbol.Menu, "楼层操作", 20, colors.onSurfaceVariant) }
            }
        }
        if (menu) FloorMenu(reader, post, topic, page, board, ::copy, share?.let { send ->
            { send(topic.title + "\n" + post.content.plainText(body.media::expanded)) }
        }) { menu = false }
        Spacer(Modifier.height(9.dp))
        if (post.content.isEmpty()) Text("此楼层暂无可显示的内容", color = colors.onSurfaceVariant)
        Blocks(post.content, body, metrics)
        post.controls.price?.let { price ->
            val target = Target(Operation.Buy, board, topic.ref, post.member, post.id, post.number, page = page)
            val records by reader.library.data.collectAsStateWithLifecycle()
            val purchase = records.purchaseFor(target)
            if (purchase == null) {
                OutlinedButton({ reader.composer.open(target) }, enabled = reader.viewer != null) { Text("购买前核对 · $price KFB") }
            } else {
                Text(when {
                    purchase.paid -> "已付款，正文暂未显示，不会再次扣款。"
                    purchase.state == ResultState.Satisfied -> "本楼曾经可读，不会再次购买。"
                    purchase.state == ResultState.Checking -> "正在加载本楼，不会重复购买。"
                    else -> "已保留购买记录，不会重复购买。"
                }, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun FloorMenu(reader: Reader, post: Post, topic: Topic, page: Int, board: Long?, copy: () -> Unit,
                      share: (() -> Unit)?, dismiss: () -> Unit) {
    fun begin(op: Operation) {
        dismiss()
        reader.composer.open(Target(op, board, topic.ref, post.member, post.id, post.number, page = page))
    }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(listOfNotNull(post.author, post.number?.let { if (it == 0) "楼主" else "$it 楼" }).joinToString(" · "),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.titleMedium)
            if (post.content.isNotEmpty()) {
                DropdownMenuItem({ Text("复制正文") }, { copy(); dismiss() }, leadingIcon = { Glyph(Symbol.Copy, size = 20) })
                if (share != null) DropdownMenuItem({ Text("分享本楼文字") }, { dismiss(); share() }, leadingIcon = { Glyph(Symbol.Share, size = 20) })
            }
            if (reader.viewer == null) return@Column
            if (board != null) DropdownMenuItem({ Text("回复主题") }, {
                dismiss(); reader.composer.open(Target(Operation.Reply, board, topic.ref))
            }, leadingIcon = { Glyph(Symbol.Chat, size = 20) })
            if (post.controls.quote) DropdownMenuItem({ Text("引用回复") }, { begin(Operation.Quote) }, leadingIcon = { Glyph(Symbol.Quote, size = 20) })
            if (post.controls.edit && post.authorId == reader.viewer) DropdownMenuItem({ Text("编辑帖子") }, { begin(Operation.Edit) })
            if (post.controls.author) DropdownMenuItem({ Text("只看该作者") }, {
                dismiss(); reader.show(CommunityRoute(Section.Author, post.member, topic))
            }, leadingIcon = { Glyph(Symbol.User, size = 20) })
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
            Box(if (block is Block.Text && block.preformatted) box.fillMaxWidth().background(colors.surfaceContainer, MaterialTheme.shapes.small) else box) {
                when (block) {
                    is Block.Text -> Paragraph(block, body, depth > 0) { metrics?.texts?.set(index, it) }
                    is Block.Quote -> Column(Modifier.fillMaxWidth().background(if (depth % 2 == 0) colors.quote else colors.surfaceContainerHigh, MaterialTheme.shapes.small)
                        .drawBehind { drawRect(if (depth == 0) colors.secondary else colors.outline, size = Size(2.dp.toPx(), size.height)) }
                        .padding(start = 12.dp, top = 10.dp, bottom = 10.dp, end = 8.dp)) {
                        Blocks(block.blocks, body, depth = depth + 1)
                        block.target?.takeIf(body::canOpen)?.let { target ->
                            TextButton({ body.reader.journey.follow(target, "引用主题") }) { Glyph(Symbol.Quote, size = 15); Spacer(Modifier.width(6.dp)); Text("查看原回复") }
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
                    is Block.Notice -> Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, MaterialTheme.shapes.small).padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Glyph(Symbol.Lock, size = 16, tint = colors.warning)
                        Text(block.message, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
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
                if (span.bold) pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                if (span.italic) pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                if (span.code) pushStyle(SpanStyle(fontFamily = FontFamily.Monospace, background = colors.surfaceContainer))
                if (link != null) {
                    val label = block.value.substring(span.start, span.end)
                    val decoration = if (span.strike) TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
                        else TextDecoration.Underline
                    pushLink(LinkAnnotation.Clickable("link-${span.start}", TextLinkStyles(SpanStyle(color = colors.primary,
                        textDecoration = decoration))) { body.follow(link, label) })
                }
                segment(span.start, span.end)
                if (link != null) pop()
                if (span.code) pop()
                if (span.italic) pop()
                if (span.bold) pop()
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
        Text(annotated, modifier = if (block.preformatted) Modifier.padding(horizontal = 10.dp) else Modifier,
            fontFamily = if (block.preformatted) FontFamily.Monospace else null,
            inlineContent = content, fontSize = style.size(quoted || block.preformatted).sp,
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
