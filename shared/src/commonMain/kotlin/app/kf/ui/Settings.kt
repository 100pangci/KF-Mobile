package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.data.CacheTarget
import app.kf.data.CacheUsage
import app.kf.data.ImagePolicy
import app.kf.presentation.ForumModel
import app.kf.presentation.Reader
import app.kf.presentation.problem
import kotlinx.coroutines.launch

@Composable
internal fun SettingsBar(back: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(back) { Glyph(Symbol.Back, "返回") }
        Text("阅读设置", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Section(text: String) {
    Text(text, Modifier.padding(top = 20.dp, bottom = 6.dp).semantics { heading() },
        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

@Composable
private fun Stepper(label: String, value: String, less: Boolean, more: Boolean, change: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        IconButton({ change(-1) }, enabled = less) { Glyph(Symbol.Minus, "减小$label", 20) }
        Box(Modifier.widthIn(min = 64.dp), contentAlignment = Alignment.Center) {
            Text(value, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium)
        }
        IconButton({ change(1) }, enabled = more) { Glyph(Symbol.Add, "增大$label", 20) }
    }
}

@Composable
internal fun TypeControls(save: (Appearance) -> Unit) {
    val style = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    Surface(shape = MaterialTheme.shapes.large, color = colors.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("阅读预览", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            Text("山谷渐渐安静下来。月亮升起时，晚风正穿过林间的小路。", fontSize = style.font.sp,
                lineHeight = style.height(false).sp, letterSpacing = 0.sp)
            Text("“抬头看，第一颗星星出来了。”", fontSize = style.size(true).sp,
                lineHeight = style.height(true).sp, letterSpacing = 0.sp, color = colors.onSurfaceVariant)
        }
    }
    Stepper("字号", "${style.font} sp", style.font > 14, style.font < 24) { save(style.copy(font = style.font + it)) }
    Stepper("行距", "${style.height(false)} sp", style.spacing > -2, style.spacing < 3) {
        save(style.copy(spacing = style.spacing + it))
    }
    Text("行距显示正文总行高。文字会随系统字号一起缩放。", style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant)
}

@Composable
internal fun SettingsScreen(model: ForumModel, reader: Reader, supportsDynamic: Boolean, save: (Appearance) -> Unit) {
    val style = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    var images by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    val policy by reader.library.imagePolicy.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
        TypeControls(save)
        Section("设备外观")
        Column(Modifier.selectableGroup()) {
            for (mode in ThemeMode.entries) Row(Modifier.fillMaxWidth().selectable(
                style.mode == mode, role = Role.RadioButton, onClick = { save(style.copy(mode = mode)) },
            ).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(mode.label, Modifier.weight(1f))
                RadioButton(style.mode == mode, null)
            }
        }
        if (supportsDynamic) Row(Modifier.fillMaxWidth().toggleable(style.dynamic, role = Role.Switch) {
            save(style.copy(dynamic = it))
        }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("系统动态色", Modifier.weight(1f))
            Switch(style.dynamic, null)
        }
        Section("当前账号")
        Surface({ images = true }) {
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("图片加载", Modifier.weight(1f))
                Text(policy.label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Glyph(Symbol.Next, size = 18)
            }
        }
        Section("本机缓存")
        CacheControls(model, reader)
        OutlinedButton({ reset = true }, Modifier.fillMaxWidth().padding(vertical = 20.dp)) { Text("恢复默认设置") }
    }
    if (images) ImageSettings(reader) { images = false }
    if (reset) AlertDialog(onDismissRequest = { reset = false }, title = { Text("恢复默认设置？") },
        text = { Text("设备恢复跟随系统、绯月配色、16 sp 字号和 26 sp 行高。当前账号改为按需加载图片，自动显示站内表情。历史记录开关保持不变。") },
        dismissButton = { TextButton({ reset = false }) { Text("取消") } },
        confirmButton = { TextButton({
            reset = false
            save(Appearance())
            reader.library.setImages(ImagePolicy.OnDemand)
        }) { Text("确认恢复") } })
}

internal fun Long.byteSize(): String {
    if (this < 1024) return "$this B"
    val (unit, divisor) = when {
        this < 1L.shl(20) -> "KiB" to 1024L
        this < 1L.shl(30) -> "MiB" to 1L.shl(20)
        else -> "GiB" to 1L.shl(30)
    }
    val tenths = (this % divisor * 10 + divisor / 2) / divisor + this / divisor * 10
    return "${tenths / 10}.${tenths % 10} $unit"
}

@Composable
private fun CacheControls(model: ForumModel, reader: Reader) {
    var usage by remember { mutableStateOf<CacheUsage?>(null) }
    var failed by remember { mutableStateOf(false) }
    var target by remember { mutableStateOf<CacheTarget?>(null) }
    var clearing by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val cached by reader.cached.collectAsStateWithLifecycle()
    LaunchedEffect(cached, refresh) {
        try {
            usage = model.cacheUsage()
            failed = false
        } catch (e: Exception) {
            failed = true
            reader.warn(e.problem())
        }
    }
    val missing = if (failed) "暂时无法统计" else "正在统计…"
    @Composable fun Entry(type: CacheTarget, label: String, vararg descriptions: String) {
        Row(Modifier.fillMaxWidth().heightIn(min = 64.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(label)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    for (description in descriptions) Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            TextButton({ target = type }, Modifier.semantics { contentDescription = "清理$label" }, enabled = !clearing) { Text("清理") }
        }
    }
    val bytes = usage
    Entry(CacheTarget.Pages, "页面缓存", bytes?.let { "磁盘 ${it.pages.byteSize()}" } ?: missing)
    if (bytes == null) Entry(CacheTarget.Images, "图片缓存", missing)
    else Entry(CacheTarget.Images, "图片缓存", "磁盘 ${bytes.imageDisk.byteSize()}", "内存 ${bytes.imageMemory.byteSize()}")
    target?.let { choice ->
        val pages = choice == CacheTarget.Pages
        AlertDialog(onDismissRequest = { target = null }, title = { Text(if (pages) "清理页面缓存？" else "清理图片缓存？") },
            text = { Text(if (pages) "将删除离线页面并返回首页重新加载。保留图片缓存、登录、收藏、历史、进度、草稿、待核对操作、版块和设置。"
                else "将删除内存和磁盘中的图片缓存。表情可能需要重新下载。保留离线页面、登录、收藏、历史、进度、草稿、待核对操作、版块和设置。") },
            dismissButton = { TextButton({ target = null }) { Text("取消") } },
            confirmButton = { TextButton({
                target = null
                clearing = true
                val job = model.clearCache(choice)
                scope.launch {
                    job?.join()
                    // A fast clear can start and finish before the next composition.
                    refresh++
                    clearing = false
                }
            }) { Text("确认清理") } })
    }
}
