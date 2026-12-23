package app.kf.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

internal enum class ThemeMode(val label: String) { System("跟随系统"), Light("浅色"), Dark("深色") }

/** Device preferences are independent of the current account and of Android's own font scale. */
internal data class Appearance(
    val mode: ThemeMode = ThemeMode.System,
    val dynamic: Boolean = false,
    val font: Int = 16,
    val spacing: Int = 0,
) {
    fun normalized() = copy(font = font.coerceIn(14, 24), spacing = spacing.coerceIn(-2, 3))
    fun size(quote: Boolean) = if (quote) font - 2 else font
    fun height(quote: Boolean) = size(quote) * 3 / 2 + (if (quote) 1 else 2) + spacing * 2

    @Composable fun isDark() = when (mode) {
        ThemeMode.System -> isSystemInDarkTheme()
        ThemeMode.Light -> false
        ThemeMode.Dark -> true
    }
}

internal val LocalAppearance = compositionLocalOf { Appearance() }
