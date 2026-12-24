package app.kf.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import app.kf.data.ImagePolicy
import app.kf.domain.Block
import app.kf.domain.Post
import app.kf.presentation.PageRow
import app.kf.presentation.Reader
import app.kf.site.emoticon
import app.kf.site.imageSource
import app.kf.site.mediaClient
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.network.ktor3.KtorNetworkFetcherFactory
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import io.ktor.client.HttpClient
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val LocalMediaClient = staticCompositionLocalOf<() -> HttpClient> { ::mediaClient }

internal class Preview(val pictures: List<Block.Picture>, val start: Int, val painter: Painter) {
    private val recent = linkedMapOf<Int, Painter>()

    fun loaded(index: Int): Painter? = if (index == start) painter else recent[index]
    fun retain(index: Int, image: Painter) {
        recent[index] = image
        if (recent.size > 2) recent.remove(recent.keys.first())
    }
}

internal class ReadingMedia(val reader: Reader, client: Lazy<HttpClient>, val policy: ImagePolicy) {
    @OptIn(coil3.annotation.ExperimentalCoilApi::class)
    val fetcher = KtorNetworkFetcherFactory(httpClient = { client.value })
    var preview by mutableStateOf<Preview?>(null)
    private val changes = mutableStateListOf<Block.Fold>()
    private val displayed = mutableListOf<Pair<Block.Picture, Painter>>()
    private var posts = emptyList<PageRow<Post>>()

    fun expanded(fold: Block.Fold) = fold.open != changes.any { it === fold }
    fun displayed(picture: Block.Picture) = displayed.firstOrNull { it.first === picture }?.second
    fun register(picture: Block.Picture, painter: Painter): () -> Unit {
        val entry = picture to painter
        displayed.add(entry)
        return { displayed.remove(entry) }
    }
    fun toggle(fold: Block.Fold) {
        val index = changes.indexOfFirst { it === fold }
        if (index < 0) changes.add(fold) else changes.removeAt(index)
    }

    private fun walk(blocks: List<Block>, visibleOnly: Boolean, visit: (Block) -> Unit) {
        for (block in blocks) {
            visit(block)
            when (block) {
                is Block.Quote -> walk(block.content, visibleOnly, visit)
                is Block.Fold -> if (!visibleOnly || expanded(block)) walk(block.content, visibleOnly, visit)
                else -> Unit
            }
        }
    }

    fun update(rows: List<PageRow<Post>>) {
        if (posts === rows) return
        posts = rows
        if (changes.isEmpty() && preview == null) return
        val folds = mutableListOf<Block.Fold>()
        val pictures = mutableListOf<Block.Picture>()
        for (row in rows) walk(row.item.content, false) {
            if (it is Block.Fold) folds.add(it)
            if (it is Block.Picture) pictures.add(it)
        }
        changes.removeAll { old -> folds.none { it === old } }
        if (preview?.pictures?.any { it !in pictures } == true) preview = null
    }

    fun show(picture: Block.Picture, painter: Painter) {
        val list = buildList {
            for (row in posts) walk(row.item.content, true) { if (it is Block.Picture) add(it) }
        }
        val index = list.indexOfFirst { it === picture }
        if (index >= 0) preview = Preview(list, index, painter)
    }
}

@Composable
internal fun rememberMedia(reader: Reader, rows: List<PageRow<Post>>): ReadingMedia {
    val factory = LocalMediaClient.current
    val client = remember(reader, factory) { lazy(factory) }
    DisposableEffect(client) { onDispose { if (client.isInitialized()) client.value.close() } }
    val policy by reader.library.imagePolicy.collectAsStateWithLifecycle()
    val media = remember(reader, client, policy) { ReadingMedia(reader, client, policy) }
    // Cache validation can deliver equal content in a new object graph. The gallery and
    // fold state distinguish duplicate URLs by block identity, so commit the rendered rows.
    SideEffect { media.update(rows) }
    return media
}

@Composable
internal fun Emoticon(address: String, media: ReadingMedia) {
    val context = LocalPlatformContext.current
    val model = remember(address, media, context) {
        val key = media.reader.imageKey(address)
        val url = address.imageSource()?.takeIf { it.emoticon() } ?: return@remember null
        ImageRequest.Builder(context).data(url.toString()).fetcherFactory(media.fetcher)
            .memoryCacheKey(key).diskCacheKey(key).build()
    }
    var failed by remember(model) { mutableStateOf(false) }
    if (model == null || failed || media.policy == ImagePolicy.TextOnly) Text("表情", fontSize = 10.sp, maxLines = 1)
    else InlineImage(model, "表情") { failed = true }
}

/** AsyncImage releases the drawable when it leaves composition. Transfer playback to the visible surface. */
@Composable
private fun Playback(painter: Painter) {
    val observer = painter as? RememberObserver ?: return
    LifecycleStartEffect(observer) {
        observer.onRemembered()
        onStopOrDispose { observer.onForgotten() }
    }
}

@Composable
internal fun InlineImage(model: ImageRequest, label: String, error: () -> Unit) {
    var loaded by remember(model) { mutableStateOf<Painter?>(null) }
    val painter = loaded
    if (painter == null) AsyncImage(model, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit,
        onError = { error() }, onSuccess = { loaded = it.painter })
    else {
        Playback(painter)
        Image(painter, label, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
    }
}

@Composable
internal fun Picture(picture: Block.Picture, media: ReadingMedia) {
    val colors = MaterialTheme.colorScheme
    if (media.policy == ImagePolicy.TextOnly) {
        Text("[图片]", color = colors.onSurfaceVariant)
        return
    }
    var requested by remember(picture, media) { mutableStateOf(media.policy == ImagePolicy.Automatic) }
    val frame = Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium).background(colors.surfaceContainerLow)
    if (!requested) {
        LoadButton(picture, frame) { requested = true }
    } else Box(frame.height(240.dp), contentAlignment = Alignment.Center) {
        LoadImage(picture, media) { painter ->
            DisposableEffect(media, picture, painter) {
                val remove = media.register(picture, painter)
                onDispose { remove() }
            }
            if (media.preview == null) Playback(painter)
            Image(painter, "预览图片", Modifier.fillMaxSize().clickable { media.show(picture, painter) }, contentScale = ContentScale.Fit)
        }
    }
}

@Composable
private fun LoadButton(picture: Block.Picture, modifier: Modifier, load: () -> Unit) {
    val host = remember(picture) { picture.source.imageSource()?.host }
    if (host == null) Text("图片地址无效")
    else Row(modifier.clickable(onClick = load).heightIn(min = 58.dp).padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(Symbol.Picture, size = 21, tint = MaterialTheme.colorScheme.primary)
        if (LocalDensity.current.fontScale >= 1.5f) Column(Modifier.weight(1f)) {
            Text("加载图片", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text(host, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        } else {
            Text("加载图片", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelLarge)
            Text(host, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun LoadImage(picture: Block.Picture, media: ReadingMedia, display: @Composable (Painter) -> Unit) {
    val context = LocalPlatformContext.current
    val model = remember(picture, media, context) {
        val source = picture.source.imageSource() ?: return@remember null
        ImageRequest.Builder(context).data(source.toString()).fetcherFactory(media.fetcher).size(1600)
            .memoryCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.DISABLED).build()
    }
    if (model == null) {
        Text("图片地址无效")
        return
    }
    var failed by remember(model) { mutableStateOf(false) }
    var result by remember(model) { mutableStateOf<Painter?>(null) }
    val painter = result
    when {
        failed -> FilledTonalButton({ failed = false }) { Text("图片加载失败，重试") }
        painter != null -> display(painter)
        else -> {
            CircularProgressIndicator(Modifier.size(30.dp))
            AsyncImage(model, null, Modifier.fillMaxSize(), onError = { failed = true }, onSuccess = { result = it.painter })
        }
    }
}

@Composable
internal fun Gallery(preview: Preview, media: ReadingMedia, close: () -> Unit) {
    var closing by remember { mutableStateOf(false) }
    Dialog(onDismissRequest = { closing = true }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val pager = rememberPagerState(initialPage = preview.start) { preview.pictures.size }
        val scope = rememberCoroutineScope()
        val current = pager.settledPage
        var zoom by remember(current) { mutableFloatStateOf(1f) }
        var ready by remember(current) { mutableStateOf(false) }
        val reveal = remember { Animatable(0f) }
        fun exit() { closing = true }
        LaunchedEffect(closing) {
            reveal.animateTo(if (closing) 0f else 1f, tween(if (closing) 135 else 185))
            if (closing) close()
        }
        val threshold = with(LocalDensity.current) { 112.dp.toPx() }
        var drag by remember { mutableFloatStateOf(0f) }
        var dragging by remember { mutableStateOf(false) }
        val distance by animateFloatAsState(drag, tween(if (dragging) 0 else 160))
        Box(Modifier.fillMaxSize().graphicsLayer {
            val fraction = (distance / (threshold * 2)).coerceIn(0f, 1f)
            alpha = (1f - fraction * .5f) * reveal.value
            scaleX = .92f + .08f * reveal.value - fraction * .12f
            scaleY = scaleX
            translationY = distance
        }.background(Color.Black).safeDrawingPadding().pointerInput(zoom == 1f, threshold) {
            if (zoom == 1f) detectVerticalDragGestures(
                onDragStart = { dragging = true },
                onDragCancel = { dragging = false; drag = 0f },
                onDragEnd = { dragging = false; if (drag > threshold) exit() else drag = 0f },
            ) { change, dy ->
                if (!pager.isScrollInProgress) {
                    change.consume()
                    drag = (drag + dy).coerceAtLeast(0f)
                }
            }
        }) {
            HorizontalPager(pager, Modifier.fillMaxSize(), userScrollEnabled = zoom == 1f) { index ->
                // Pager can compose both neighbors before a swipe settles. Only the selected
                // page may construct an image request, with its own explicit grant.
                if (index == current) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    val picture = preview.pictures[index]
                    var requested by remember(index) { mutableStateOf(media.policy == ImagePolicy.Automatic) }
                    val display: @Composable (Painter) -> Unit = { painter ->
                        SideEffect { ready = true }
                        Playback(painter)
                        ZoomImage(painter, zoom) { zoom = it }
                    }
                    val loaded = preview.loaded(index) ?: media.displayed(picture)
                    when {
                        loaded != null -> display(loaded)
                        requested -> LoadImage(picture, media) { painter ->
                            SideEffect { preview.retain(index, painter) }
                            display(painter)
                        }
                        else -> LoadButton(picture, Modifier.padding(24.dp).widthIn(max = 360.dp)
                            .clip(MaterialTheme.shapes.medium).background(MaterialTheme.colorScheme.surface)) { requested = true }
                    }
                } else {
                    val image = preview.loaded(index) ?: media.displayed(preview.pictures[index])
                    if (image != null) Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                    else Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Glyph(Symbol.Picture, size = 36, tint = Color.Gray) }
                }
            }
            Row(Modifier.fillMaxWidth().background(Color.Black.copy(alpha = .55f)).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(::exit) { Glyph(Symbol.Close, "关闭预览", tint = Color.White) }
                Text("${current + 1} / ${preview.pictures.size}", Modifier.weight(1f), color = Color.White)
                if (ready) SaveFile(preview.pictures[current].source, gallery = true)
                if (ready) TextButton({ zoom = if (zoom > 1f) 1f else 2f }) {
                    Text("${(zoom * 100).roundToInt()}%", color = Color.White)
                }
            }
            if (preview.pictures.size > 1) Row(Modifier.align(Alignment.BottomCenter).padding(12.dp)
                .clip(MaterialTheme.shapes.large).background(Color(0xCC262630))) {
                for (delta in listOf(-1, 1)) {
                    val target = current + delta
                    val enabled = target in preview.pictures.indices
                    IconButton({ scope.launch { pager.animateScrollToPage(target) } }, enabled = enabled) {
                        Glyph(if (delta < 0) Symbol.Back else Symbol.Next, if (delta < 0) "上一张" else "下一张",
                            tint = if (enabled) Color.White else Color.Gray)
                    }
                }
            }
        }
    }
}

@Composable
private fun ZoomImage(painter: Painter, zoom: Float, change: (Float) -> Unit) {
    var size by remember { mutableStateOf(IntSize.Zero) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    val image = painter.intrinsicSize
    val fit = if (size.width <= 0 || size.height <= 0) 1f else minOf(size.width / image.width, size.height / image.height)
    val fillWidth = (size.width / (image.width * fit)).coerceIn(1f, 16f)
    fun transformTo(next: Float, centroid: Offset, pan: Offset) {
        val origin = if (centroid.isSpecified) centroid - Offset(size.width / 2f, size.height / 2f) else Offset.Zero
        val shifted = origin + (offset - origin) * (next / zoom) + pan
        val x = (image.width * fit * next - size.width).coerceAtLeast(0f) / 2f
        val y = (image.height * fit * next - size.height).coerceAtLeast(0f) / 2f
        offset = Offset(shifted.x.coerceIn(-x, x), shifted.y.coerceIn(-y, y))
        change(next)
    }
    val transform = rememberTransformableState { centroid, factor, pan, _ ->
        transformTo((zoom * factor).coerceIn(1f, maxOf(5f, fillWidth)), centroid, pan)
    }
    LaunchedEffect(zoom, size) { if (zoom == 1f) offset = Offset.Zero }
    Image(painter, "大图", Modifier.fillMaxSize().onSizeChanged { size = it }
        .pointerInput(zoom, size) { detectTapGestures(onDoubleTap = {
            transformTo(if (zoom > 1f) 1f else maxOf(2f, fillWidth), it, Offset.Zero)
        }) }
        .transformable(transform, canPan = { zoom > 1f })
        .graphicsLayer(scaleX = zoom, scaleY = zoom, translationX = offset.x, translationY = offset.y),
        contentScale = ContentScale.Fit)
}

internal val ImagePolicy.label: String get() = when (this) {
    ImagePolicy.OnDemand -> "按需加载"
    ImagePolicy.TextOnly -> "纯文字"
    ImagePolicy.Automatic -> "自动加载"
}

@Composable
internal fun ImageSettings(reader: Reader, dismiss: () -> Unit) {
    val selected by reader.library.imagePolicy.collectAsStateWithLifecycle()
    AlertDialog(onDismissRequest = dismiss, title = { Text("图片加载") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for ((item, description) in listOf(
                ImagePolicy.OnDemand to "自动显示站内表情，点按后加载其他图片。",
                ImagePolicy.TextOnly to "表情与图片都显示为文字，不请求图片。",
                ImagePolicy.Automatic to "阅读时会直接连接外部图床，消耗流量并向图床暴露网络地址。",
            )) Row(Modifier.fillMaxWidth().selectable(item == selected, role = Role.RadioButton) {
                reader.library.setImages(item)
                dismiss()
            }.padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                RadioButton(item == selected, null)
                Column {
                    Text(item.label, style = MaterialTheme.typography.titleSmall)
                    Text(description, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }, confirmButton = { TextButton(dismiss) { Text("关闭") } })
}
