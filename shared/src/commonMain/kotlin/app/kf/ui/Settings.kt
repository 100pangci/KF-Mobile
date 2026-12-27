package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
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
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min).background(colors.surfaceContainerHigh, MaterialTheme.shapes.small)) {
                Spacer(Modifier.width(2.dp).fillMaxHeight().background(colors.secondary))
                Text("抬头看，第一颗星星出来了。", Modifier.padding(10.dp), fontSize = style.size(true).sp,
                    lineHeight = style.height(true).sp, letterSpacing = 0.sp, color = colors.onSurfaceVariant)
            }
        }
    }
    Stepper("字号", "${style.font} sp", style.font > 14, style.font < 24) { save(style.copy(font = style.font + it)) }
    Stepper("行距", "${style.height(false)} sp", style.spacing > -2, style.spacing < 3) {
        save(style.copy(spacing = style.spacing + it))
    }
    Text("行距显示整行高度。文字随系统字号缩放。", style = MaterialTheme.typography.bodySmall,
        color = colors.onSurfaceVariant)
}

@Composable
internal fun SettingsScreen(model: ForumModel, reader: Reader, supportsDynamic: Boolean, save: (Appearance) -> Unit) {
    val style = LocalAppearance.current
    val colors = MaterialTheme.colorScheme
    var images by remember { mutableStateOf(false) }
    var reset by remember { mutableStateOf(false) }
    var diagnostics by remember(reader) { mutableStateOf(false) }
    val policy by reader.library.imagePolicy.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 12.dp)) {
        TypeControls(save)
        Section("设备外观")
        Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            for (mode in ThemeMode.entries) Column(Modifier.weight(1f).selectable(
                style.mode == mode, role = Role.RadioButton, onClick = { save(style.copy(mode = mode)) },
            ).heightIn(min = 60.dp).padding(vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                val active = style.mode == mode
                val dark = mode == ThemeMode.Dark
                val ink = if (dark) androidx.compose.ui.graphics.Color(0xFFE9E7EE) else androidx.compose.ui.graphics.Color(0xFF201F2A)
                val paper = if (dark) androidx.compose.ui.graphics.Color(0xFF262732) else androidx.compose.ui.graphics.Color(0xFFF1F1F5)
                Box(Modifier.fillMaxWidth().height(58.dp).background(if (mode == ThemeMode.System) colors.surfaceContainer else paper,
                    MaterialTheme.shapes.small).padding(10.dp)) {
                    if (mode == ThemeMode.System) Glyph(Symbol.Monitor, size = 21, tint = colors.onSurface)
                    else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Spacer(Modifier.width(22.dp).height(5.dp).background(ink, MaterialTheme.shapes.small))
                        Spacer(Modifier.fillMaxWidth(.75f).height(4.dp).background(ink.copy(.55f), MaterialTheme.shapes.small))
                        Spacer(Modifier.fillMaxWidth(.55f).height(4.dp).background(ink.copy(.55f), MaterialTheme.shapes.small))
                    }
                    if (active) Box(Modifier.align(Alignment.BottomEnd).background(colors.primary, MaterialTheme.shapes.extraSmall).padding(2.dp)) {
                        Glyph(Symbol.Check, size = 15, tint = colors.onPrimary)
                    }
                }
                Text(mode.label, Modifier.padding(top = 6.dp), style = MaterialTheme.typography.labelLarge, color = if (active) colors.primary else colors.onSurface)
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
                Glyph(Symbol.Picture, size = 20, tint = colors.secondary)
                Spacer(Modifier.width(10.dp))
                Text("图片加载", Modifier.weight(1f))
                Text(policy.label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                Glyph(Symbol.Next, size = 18)
            }
        }
        if (reader.trace != null) TextButton({ diagnostics = true }, Modifier.fillMaxWidth()) { Text("回执诊断") }
        Section("本机缓存")
        CacheControls(model, reader)
        OutlinedButton({ reset = true }, Modifier.fillMaxWidth().padding(vertical = 20.dp)) { Text("恢复默认设置") }
    }
    if (diagnostics) ReceiptSummary(reader) { diagnostics = false }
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

@Composable
private fun ReceiptSummary(reader: Reader, dismiss: () -> Unit) {
    val trace = reader.trace ?: return
    var summary by remember(trace) { mutableStateOf(trace.summary()) }
    // Only while the local dialog is visible. No polling of the forum or the account store.
    LaunchedEffect(trace, summary != null) {
        while (summary != null) {
            kotlinx.coroutines.delay(1_000)
            summary = trace.summary()
        }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("回执诊断") }, text = {
        Text(summary ?: "仅在本机内存中记录请求类别、相对耗时和核验步骤。20 分钟后自动清除，最多保留 192 项。关闭此窗口后继续记录，切换账号或退出应用进程后清除。",
            Modifier.verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
    }, dismissButton = { TextButton(dismiss) { Text("关闭") } }, confirmButton = {
        TextButton({
            if (summary == null) reader.enableTrace() else trace.clear()
            summary = trace.summary()
        }) { Text(if (summary == null) "开启诊断" else "停止并清除") }
    })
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
            text = { Text(if (pages) "将删除离线页面并返回首页重新加载。保留图片缓存、登录、收藏、历史、进度、草稿、操作记录、版块和设置。"
                else "将删除内存和磁盘中的图片缓存。表情可能需要重新下载。保留离线页面、登录、收藏、历史、进度、草稿、操作记录、版块和设置。") },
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
