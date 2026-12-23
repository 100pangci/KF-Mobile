package app.kf.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.kf.domain.Problem

@Composable
internal fun Theme(system: ColorScheme?, content: @Composable () -> Unit) {
    val palette = system ?: if (LocalAppearance.current.isDark()) darkColorScheme(
        primary = Color(0xFFFFACC0), onPrimary = Color(0xFF5E102E),
        primaryContainer = Color(0xFF70283E), onPrimaryContainer = Color(0xFFFFD9E1),
        secondaryContainer = Color(0xFF572C3C), onSecondaryContainer = Color(0xFFFFD9E1),
        surface = Color(0xFF161315), background = Color(0xFF161315),
        surfaceContainer = Color(0xFF241F21), surfaceContainerLow = Color(0xFF201C1E),
        surfaceContainerHigh = Color(0xFF31292D), onSurface = Color(0xFFF3ECED),
        onSurfaceVariant = Color(0xFFCCBFC2), outlineVariant = Color(0xFF433A3E),
    ) else lightColorScheme(
        primary = Color(0xFFAA3456), onPrimary = Color.White,
        primaryContainer = Color(0xFFFFDEE6), onPrimaryContainer = Color(0xFF7D1838),
        secondaryContainer = Color(0xFFFCDCE3), onSecondaryContainer = Color(0xFF7D1838),
        surface = Color(0xFFFFFBFA), background = Color(0xFFFFFBFA),
        surfaceContainer = Color(0xFFF9F0F1), surfaceContainerLow = Color(0xFFFCF4F4),
        surfaceContainerHigh = Color(0xFFF5EBED), onSurface = Color(0xFF241E21),
        onSurfaceVariant = Color(0xFF6B6065), outlineVariant = Color(0xFFE8DEE0),
    )
    MaterialExpressiveTheme(colorScheme = palette, content = content)
}

internal enum class Symbol { Moon, Feed, Grid, Save, Saved, Back, Refresh, Menu, Next, Search, Close, Chat, Picture, Pin, Sort, Select, Add, Minus }

// This icon repeats in every visible post. VectorPainter can reuse its raster between frames.
internal val CopyIcon by lazy {
    ImageVector.Builder("Copy", 19.dp, 19.dp, 24f, 24f).apply {
        path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f,
            strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round) {
            moveTo(10f, 8f)
            horizontalLineTo(18f)
            quadTo(20f, 8f, 20f, 10f)
            verticalLineTo(19f)
            quadTo(20f, 21f, 18f, 21f)
            horizontalLineTo(10f)
            quadTo(8f, 21f, 8f, 19f)
            verticalLineTo(10f)
            quadTo(8f, 8f, 10f, 8f)
            close()
            moveTo(15f, 4f)
            verticalLineTo(3f)
            horizontalLineTo(4f)
            verticalLineTo(16f)
        }
    }.build()
}

@Composable
internal fun Glyph(
    icon: Symbol, description: String? = null, size: Int = 24, tint: Color = LocalContentColor.current,
) {
    Canvas(Modifier.size(size.dp).semantics { if (description != null) contentDescription = description }) {
        val line = Stroke(1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        fun shape(vararg points: Pair<Int, Int>) = Path().apply {
            points.forEachIndexed { i, (x, y) ->
                if (i == 0) moveTo(x.toFloat(), y.toFloat()) else lineTo(x.toFloat(), y.toFloat())
            }
        }
        scale(this.size.width / 24f, Offset.Zero) {
            when (icon) {
                Symbol.Moon -> {
                    drawPath(Path().apply {
                        moveTo(12f, 1.5f)
                        cubicTo(-3f, 2f, -1f, 23f, 12.5f, 22.5f)
                        cubicTo(18f, 22f, 21.5f, 18f, 22.5f, 13.5f)
                        cubicTo(14f, 21f, 4f, 10f, 12f, 1.5f)
                    }, tint)
                    drawPath(shape(18 to 2, 19 to 6, 23 to 7, 19 to 8, 18 to 13, 17 to 8, 13 to 7, 17 to 6), tint)
                }
                Symbol.Feed -> {
                    drawRoundRect(tint, Offset(3f, 4f), Size(18f, 16f), CornerRadius(3f), style = line)
                    for (y in listOf(9, 14)) drawPath(shape(7 to y, (if (y == 9) 17 else 13) to y), tint, style = line)
                }
                Symbol.Grid -> for (x in listOf(3f, 14f)) for (y in listOf(3f, 14f))
                    drawRoundRect(tint, Offset(x, y), Size(7f, 7f), CornerRadius(2f), style = line)
                Symbol.Save, Symbol.Saved -> drawPath(Path().apply {
                    moveTo(5f, 21f); lineTo(5f, 5f); quadraticTo(5f, 3f, 7f, 3f)
                    lineTo(17f, 3f); quadraticTo(19f, 3f, 19f, 5f); lineTo(19f, 21f)
                    lineTo(12f, 16.5f); close()
                }, tint, style = if (icon == Symbol.Saved) Fill else line)
                Symbol.Back -> drawPath(shape(11 to 4, 3 to 12, 11 to 20, 3 to 12, 21 to 12), tint, style = line)
                Symbol.Refresh -> {
                    drawArc(tint, -24f, 322f, false, Offset(4f, 4f), Size(16f, 16f), style = line)
                    drawPath(shape(19 to 3, 20 to 9, 14 to 9), tint, style = line)
                }
                Symbol.Menu -> for (y in listOf(5f, 12f, 19f)) drawCircle(tint, 1.8f, Offset(12f, y))
                Symbol.Pin -> {
                    drawPath(shape(6 to 3, 18 to 3, 16 to 5, 16 to 10, 20 to 14, 4 to 14, 8 to 10, 8 to 5, 6 to 3), tint, style = line)
                    drawPath(shape(12 to 14, 12 to 22), tint, style = line)
                }
                Symbol.Sort -> for (y in listOf(5, 12, 19)) drawPath(shape(3 to y, (24 - y * 3 / 4) to y), tint, style = line)
                Symbol.Select -> {
                    drawRoundRect(tint, Offset(3f, 3f), Size(18f, 18f), CornerRadius(4f), style = line)
                    drawPath(shape(7 to 12, 11 to 16, 17 to 8), tint, style = line)
                }
                Symbol.Add, Symbol.Minus -> {
                    drawPath(shape(5 to 12, 19 to 12), tint, style = line)
                    if (icon == Symbol.Add) drawPath(shape(12 to 5, 12 to 19), tint, style = line)
                }
                Symbol.Next -> drawPath(shape(9 to 6, 15 to 12, 9 to 18), tint, style = line)
                Symbol.Search -> {
                    drawCircle(tint, 7f, Offset(10f, 10f), style = line)
                    drawPath(shape(15 to 15, 21 to 21), tint, style = line)
                }
                Symbol.Close -> {
                    drawPath(shape(6 to 6, 18 to 18), tint, style = line)
                    drawPath(shape(6 to 18, 18 to 6), tint, style = line)
                }
                Symbol.Chat -> drawPath(shape(3 to 4, 21 to 4, 21 to 17, 11 to 17, 6 to 21, 6 to 17, 3 to 17, 3 to 4), tint, style = line)
                Symbol.Picture -> {
                    drawRoundRect(tint, Offset(3f, 4f), Size(18f, 16f), CornerRadius(3f), style = line)
                    drawCircle(tint, 1.7f, Offset(8f, 9f))
                    drawPath(shape(4 to 18, 10 to 13, 13 to 16, 17 to 11, 21 to 16), tint, style = line)
                }
            }
        }
    }
}

internal val Problem.message get() = when (this) {
    Problem.Offline -> "暂时连不上论坛，请检查网络"
    Problem.Busy -> "论坛繁忙，请稍后重试"
    Problem.Denied -> "当前账号无权访问或操作此内容"
    Problem.Verification -> "网站需要人工验证，请先在浏览器中完成"
    Problem.Login -> "登录未成功，请检查账号或网站提示"
    Problem.FormChanged -> "表单或操作条件已变化，请重新读取并核对"
    Problem.Expired -> "登录已过期，请重新登录"
    Problem.Changed -> "页面格式有变化，暂时无法读取"
    Problem.Storage -> "无法读写本机数据，请检查存储空间"
    Problem.UserData -> "本机记录无法读取，原件已保留。请重试或更新应用。若加密密钥已丢失，记录无法恢复。"
    Problem.UnknownOwner -> "无法确认会话所属账号，请重新登录以使用账号功能"
    Problem.Unexpected -> "读取失败，请重试"
}
