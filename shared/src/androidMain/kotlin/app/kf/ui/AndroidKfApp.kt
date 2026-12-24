package app.kf.ui

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.edit
import androidx.core.view.WindowCompat
import app.kf.presentation.ForumModel

internal class AndroidAppearance(context: Context) {
    private val prefs = context.getSharedPreferences("appearance", Context.MODE_PRIVATE)

    fun read() = Appearance(
        mode = ThemeMode.entries.firstOrNull { it.name == prefs.getString("mode", null) } ?: ThemeMode.System,
        dynamic = prefs.getBoolean("dynamic", false),
        font = prefs.getInt("font", 16),
        spacing = prefs.getInt("spacing", 0),
    ).normalized()

    fun write(value: Appearance) {
        prefs.edit {
            putString("mode", value.mode.name)
            putBoolean("dynamic", value.dynamic)
            putInt("font", value.font)
            putInt("spacing", value.spacing)
        }
    }
}

@Composable
fun AndroidKfApp(
    model: ForumModel,
    onDarkChanged: (Boolean) -> Unit = {},
    handleBack: @Composable (Boolean, () -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val store = remember(context) { AndroidAppearance(context) }
    var appearance by remember(store) { mutableStateOf(store.read()) }
    val dark = appearance.isDark()
    LaunchedEffect(dark) { onDarkChanged(dark) }
    val palette = if (Build.VERSION.SDK_INT >= 31 && appearance.dynamic) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else null
    val share: (String) -> Unit = remember(context) {
        { text ->
            val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
            context.startActivity(Intent.createChooser(intent, "分享本楼文字"))
        }
    }
    val dialog = remember { DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false) }
    CompositionLocalProvider(LocalShare provides share, LocalEditorDialog provides dialog,
        LocalEditorBars provides { compact -> EditorSystemBars(compact) }) { WithAttachmentPicker {
        KfApp(model, palette, appearance, { appearance = it; store.write(it) }, Build.VERSION.SDK_INT >= 31, handleBack)
    } }
}

@Composable
private fun EditorSystemBars(compact: Boolean) {
    // This window owns its own insets. Above the reply sheet the status bar sits on the dimmed reader.
    val view = LocalView.current
    val window = (view.parent as? DialogWindowProvider)?.window ?: return
    val dark = LocalAppearance.current.isDark()
    SideEffect {
        val bars = WindowCompat.getInsetsController(window, view)
        bars.isAppearanceLightStatusBars = !compact && !dark
        bars.isAppearanceLightNavigationBars = !dark
    }
}
