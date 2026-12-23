package app.kf.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.Block
import app.kf.domain.Post
import app.kf.domain.PostId
import app.kf.domain.PostLink
import app.kf.domain.Topic
import app.kf.presentation.Reader
import app.kf.presentation.postRows
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest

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
    val ids = remember(rows) { rows.rows.mapNotNull { it.item.id }.toSet() }
    ReadingNotice(reader, topic, session, load)
    if (load.pages.isEmpty()) return
    val heading: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 14.dp)) {
            (page?.board ?: topic.category)?.let {
                Text(it, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(6.dp))
            }
            Text(page?.title ?: topic.title, fontSize = 21.sp, lineHeight = 30.sp, fontWeight = FontWeight.SemiBold)
        }
        DividerInset()
    }
    PagedColumn(reader.reading, load, rows, header = if (load.previous == null) heading else null,
        restoring = { list, keys -> view.track(list, keys, load, rows.rows) }) { row ->
        val metrics = remember(row.item.content) { PostGeometry(row.item.content.size) }
        DisposableEffect(view, row.key, metrics) {
            view.geometry[row.key] = metrics
            onDispose { view.geometry.remove(row.key) }
        }
        PostContent(row.item, reader, metrics, original != null && original == row.item.authorId) {
            it.page != null || it.post in ids
        }
        DividerInset()
    }
}

@Composable
private fun PostContent(post: Post, reader: Reader, metrics: PostGeometry, byOriginal: Boolean, canOpen: (PostLink) -> Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.onGloballyPositioned { metrics.row = it }.padding(horizontal = 18.dp, vertical = 16.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(when (post.number) { 0 -> "楼主"; null -> "楼层"; else -> "${post.number} 楼" },
                fontWeight = FontWeight.SemiBold, fontSize = 13.sp, color = colors.primary)
            if (byOriginal && post.id != PostId.Original) Text("楼主", color = colors.primary, fontSize = 12.sp)
            Text(post.author ?: "佚名", Modifier.weight(1f), fontWeight = FontWeight.Medium,
                maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 14.sp)
            post.time?.let { Text(it, fontSize = 12.sp, color = colors.onSurfaceVariant) }
        }
        Spacer(Modifier.height(9.dp))
        if (post.content.isEmpty()) Text("此楼层暂无可显示的内容", color = colors.onSurfaceVariant)
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            post.content.forEachIndexed { index, block ->
                Box(Modifier.onGloballyPositioned { metrics.blocks[index] = it }) {
                    when (block) {
                        is Block.Text -> Paragraph(block, reader) { metrics.texts[index] = it }
                        is Block.Quote -> Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(colors.surfaceContainerLow)) {
                            Spacer(Modifier.width(3.dp).fillMaxHeight().background(colors.primary))
                            Column(Modifier.padding(12.dp)) {
                                Text(block.value, color = colors.onSurfaceVariant, fontSize = 14.sp, lineHeight = 22.sp)
                                block.target?.takeIf(canOpen)?.let { target ->
                                    TextButton({ reader.journey.follow(target, "引用主题") }) { Text("查看原回复") }
                                }
                            }
                        }
                        is Block.TopicLink -> if (canOpen(block.target)) {
                            Text(block.label, Modifier.clickable { reader.journey.follow(block.target, block.label) }
                                .padding(vertical = 6.dp), color = colors.primary)
                        } else Text(block.label)
                        is Block.Picture -> Picture(block)
                        is Block.Link -> ExternalLink(block)
                    }
                }
            }
        }
    }
}

@Composable
private fun Paragraph(block: Block.Text, reader: Reader, measured: (TextLayoutResult) -> Unit) {
    val annotated = remember(block) {
        buildAnnotatedString {
            val chunks = block.value.split('\uFFFC')
            chunks.forEachIndexed { index, chunk ->
                if (index > 0) appendInlineContent("e${index - 1}", "[表情]")
                append(chunk)
            }
        }
    }
    val context = LocalPlatformContext.current
    val content = remember(block, reader, context) {
        block.emoticons.mapIndexed { index, address ->
            val key = reader.imageKey(address)
            val image = ImageRequest.Builder(context).data(address).memoryCacheKey(key).diskCacheKey(key).build()
            "e$index" to InlineTextContent(Placeholder(25.sp, 23.sp, PlaceholderVerticalAlign.TextCenter)) {
                AsyncImage(image, "表情", modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            }
        }.toMap()
    }
    SelectionContainer {
        Text(annotated, inlineContent = content, fontSize = 16.sp, lineHeight = 26.sp, letterSpacing = 0.sp,
            onTextLayout = measured)
    }
}

@Composable
private fun Picture(block: Block.Picture) {
    var requested by remember(block) { mutableStateOf(false) }
    var failed by remember(block) { mutableStateOf(false) }
    if (!requested || failed) {
        TextButton({ requested = true; failed = false }) { Text(if (failed) "图片加载失败，重试" else "加载原帖图片") }
        return
    }
    val context = LocalPlatformContext.current
    val model = remember(block, context) {
        ImageRequest.Builder(context).data(block.source).diskCachePolicy(CachePolicy.DISABLED)
            .memoryCachePolicy(CachePolicy.DISABLED).build()
    }
    AsyncImage(model, "帖子图片", modifier = Modifier.fillMaxWidth().height(240.dp),
        contentScale = ContentScale.Fit, onError = { failed = true })
}

@Composable
private fun ExternalLink(link: Block.Link) {
    val handler = LocalUriHandler.current
    var confirm by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf(false) }
    Text(link.label, Modifier.clickable { confirm = true }.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.primary)
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("打开外部链接？") },
        text = { Text(if (error) "设备上没有可打开此链接的应用" else link.destination, maxLines = 6, overflow = TextOverflow.Ellipsis) },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } },
        confirmButton = { TextButton({
            try { handler.openUri(link.destination); confirm = false } catch (_: IllegalArgumentException) { error = true }
        }) { Text("打开") } },
    )
}
