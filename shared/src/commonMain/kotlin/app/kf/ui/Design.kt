package app.kf.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kf.domain.Problem
import kotlinx.coroutines.flow.MutableSharedFlow

private val day = lightColorScheme(
    primary = Color(0xFFAC274B), onPrimary = Color.White,
    primaryContainer = Color(0xFFFFE7EC), onPrimaryContainer = Color(0xFF861C3B),
    secondary = Color(0xFF475E88), onSecondary = Color.White,
    secondaryContainer = Color(0xFFE6EDFC), onSecondaryContainer = Color(0xFF2A416B),
    tertiary = Color(0xFF226F67), tertiaryContainer = Color(0xFFDBF3ED), onTertiaryContainer = Color(0xFF195D54),
    surface = Color(0xFFFFFDFC), background = Color(0xFFF5F5F8), surfaceContainerLowest = Color.White,
    surfaceContainer = Color(0xFFF1F1F5), surfaceContainerLow = Color(0xFFF6F6F9),
    surfaceContainerHigh = Color(0xFFECECF2), surfaceContainerHighest = Color(0xFFE6E6ED),
    onSurface = Color(0xFF201F2A), onBackground = Color(0xFF201F2A), onSurfaceVariant = Color(0xFF60616F),
    outline = Color(0xFF82828F), outlineVariant = Color(0xFFE4E3E9),
    error = Color(0xFFB22521), errorContainer = Color(0xFFFFECE7), onErrorContainer = Color(0xFF86211A),
    inverseSurface = Color(0xFF2B2934), inverseOnSurface = Color.White, inversePrimary = Color(0xFFFFB1C3),
)
private val night = darkColorScheme(
    primary = Color(0xFFFF9AB2), onPrimary = Color(0xFF530C23),
    primaryContainer = Color(0xFF4C2232), onPrimaryContainer = Color(0xFFFFC4D1),
    secondary = Color(0xFFB0C8F6), onSecondary = Color(0xFF162C4B),
    secondaryContainer = Color(0xFF253451), onSecondaryContainer = Color(0xFFD2E1FF),
    tertiary = Color(0xFF93D8CA), tertiaryContainer = Color(0xFF183D3A), onTertiaryContainer = Color(0xFFAFE6DC),
    surface = Color(0xFF17171E), background = Color(0xFF111117), surfaceContainerLowest = Color(0xFF101015),
    surfaceContainerLow = Color(0xFF1F2029), surfaceContainer = Color(0xFF262732),
    surfaceContainerHigh = Color(0xFF2E303C), surfaceContainerHighest = Color(0xFF383946),
    onSurface = Color(0xFFE9E7EE), onBackground = Color(0xFFE9E7EE), onSurfaceVariant = Color(0xFFBCBCCB),
    outline = Color(0xFF9899A9), outlineVariant = Color(0xFF373742),
    error = Color(0xFFFFB1A4), errorContainer = Color(0xFF4B2320), onErrorContainer = Color(0xFFFFDAD3),
    inverseSurface = Color(0xFFE9E7EF), inverseOnSurface = Color(0xFF201F2A), inversePrimary = Color(0xFF992345),
)

internal val ColorScheme.success get() = if (surface.luminance() > .5f) Color(0xFF176957) else Color(0xFF8BDCC2)
internal val ColorScheme.warning get() = if (surface.luminance() > .5f) Color(0xFF884914) else Color(0xFFFFC481)
internal val ColorScheme.unread get() = primary
internal val ColorScheme.quote get() = surfaceContainerLow

private fun type(size: Int, height: Int, weight: FontWeight = FontWeight.Normal) =
    TextStyle(fontSize = size.sp, lineHeight = height.sp, fontWeight = weight, letterSpacing = 0.sp)

private val typeScale = Typography(
    headlineMedium = type(26, 36, FontWeight.Bold), headlineSmall = type(22, 31, FontWeight.Bold),
    titleLarge = type(20, 28, FontWeight.SemiBold), titleMedium = type(17, 25, FontWeight.SemiBold),
    titleSmall = type(15, 22, FontWeight.SemiBold), bodyLarge = type(16, 26), bodyMedium = type(14, 22),
    bodySmall = type(12, 18), labelLarge = type(14, 20, FontWeight.Medium),
    labelMedium = type(12, 18, FontWeight.Medium), labelSmall = type(11, 16, FontWeight.Medium),
)
private val shapes = Shapes(RoundedCornerShape(4.dp), RoundedCornerShape(7.dp), RoundedCornerShape(11.dp),
    RoundedCornerShape(16.dp), RoundedCornerShape(22.dp))

@Composable
internal fun Theme(system: ColorScheme?, content: @Composable () -> Unit) {
    val initials = rememberTextMeasurer(cacheSize = 48)
    CompositionLocalProvider(LocalInitials provides initials) {
        MaterialExpressiveTheme(colorScheme = system ?: if (LocalAppearance.current.isDark()) night else day,
            typography = typeScale, shapes = shapes, content = content)
    }
}

private val LocalInitials = staticCompositionLocalOf<TextMeasurer> { error("Theme is required") }

// Derived only from the visible label. The tint is decorative and never used as an identity key.
@Composable
internal fun Avatar(name: String?, size: Int = 36, mark: Symbol? = null) {
    val c = MaterialTheme.colorScheme
    val ink = when (name.orEmpty().hashCode().ushr(1) % 5) {
        0 -> c.primary
        1 -> c.tertiary
        2 -> c.secondary
        3 -> c.warning
        else -> if (c.surface.luminance() > .5f) Color(0xFF73508D) else Color(0xFFD8B3F7)
    }
    val initial = if (mark == null) name?.trim()?.firstOrNull()?.takeIf { it.isLetterOrDigit() } else null
    val measurer = LocalInitials.current
    Box(Modifier.size(size.dp).clearAndSetSemantics { }
        .drawWithCache {
            val radius = this.size.width / 2
            val glyph = initial?.let {
                measurer.measure(it.uppercase(), style = TextStyle(fontWeight = FontWeight.Bold, fontSize = (radius * .90f).toSp()), maxLines = 1)
            }
            onDrawBehind {
                drawCircle(ink.copy(.115f), radius)
                drawCircle(ink.copy(.09f), radius * .36f, Offset(radius * 1.35f, radius * .51f))
                drawCircle(ink.copy(.13f), radius * .12f, Offset(radius * .44f, radius * 1.51f))
                if (glyph != null) drawText(glyph, color = ink, topLeft = Offset(radius - glyph.size.width / 2f, radius - glyph.size.height / 2f))
            }
        }, contentAlignment = Alignment.Center) {
        if (mark != null || initial == null) Glyph(mark ?: Symbol.User, size = size / 2, tint = ink)
    }
}

@Composable
internal fun TabLabel(label: String, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val width by androidx.compose.animation.core.animateDpAsState(if (active) 24.dp else 0.dp, tween(170))
    Column(Modifier.selectable(active, role = Role.Tab, onClick = onClick).sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.heightIn(min = 45.dp), contentAlignment = Alignment.Center) {
            Text(label, Modifier.padding(vertical = 7.dp), color = if (active) colors.onSurface else colors.onSurfaceVariant,
                style = MaterialTheme.typography.titleSmall, fontWeight = if (active) FontWeight.Bold else FontWeight.Normal)
        }
        Spacer(Modifier.height(3.dp).width(width).background(colors.primary, CircleShape))
    }
}

internal val LocalReselect = staticCompositionLocalOf { MutableSharedFlow<Unit>(extraBufferCapacity = 1) }

@Composable
internal fun ScrollToTopOnReselect(list: LazyListState) {
    val reselect = LocalReselect.current
    LaunchedEffect(reselect, list) { reselect.collect { list.animateScrollToItem(0) } }
}

// Animate the incoming layer only. Never keep a second live viewport or media loader during a transition.
@Composable
internal fun Modifier.arrive(key: Any?): Modifier {
    val fraction = remember(key) { Animatable(.0f) }
    LaunchedEffect(fraction) { fraction.animateTo(1f, tween(145)) }
    return graphicsLayer {
        alpha = .72f + .28f * fraction.value
        translationX = 10.dp.toPx() * (1f - fraction.value)
    }
}

internal val Problem.message get() = when (this) {
    Problem.Offline -> "暂时连不上论坛，请检查网络"
    Problem.Busy -> "论坛繁忙，请稍后重试"
    Problem.Denied -> "当前账号无权访问或操作此内容"
    Problem.Verification -> "论坛需要人工验证，请先在浏览器中完成"
    Problem.Login -> "登录未成功，请检查账号或网站提示"
    Problem.FormChanged -> "操作条件有变化，请刷新后重新核对"
    Problem.Expired -> "登录已过期，请重新登录"
    Problem.Changed -> "暂时无法显示此页，请刷新或更新客户端"
    Problem.Storage -> "无法读写本机数据，请检查存储空间"
    Problem.UserData -> "本机记录无法读取，原件已保留。请重试或更新应用。若加密密钥已丢失，记录无法恢复。"
    Problem.UnknownOwner -> "无法确认当前账号，请重新登录"
    Problem.Unexpected -> "读取失败，请重试"
    Problem.SearchExpired -> "搜索结果已过期，请重新搜索"
    Problem.SearchFee -> "论坛提示搜索可能收费，已停止查询"
    Problem.SearchInvalid -> "请检查关键词长度或更换关键词"
}
