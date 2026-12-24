package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kf.presentation.AppState

@Composable
internal fun SignIn(state: AppState.SignIn, submit: (String, String) -> Unit, deleteLocal: (String?) -> Unit) {
    var name by remember { mutableStateOf("") }
    val secret = remember { TextFieldState() }
    val focus = LocalFocusManager.current
    val enabled = name.isNotBlank() && secret.text.isNotEmpty() && !state.busy
    fun login() {
        if (!enabled) return
        focus.clearFocus()
        submit(name, secret.text.toString())
        secret.clearText()
    }
    val colors = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(28.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 400.dp).fillMaxWidth()) {
            Box(Modifier.size(72.dp).background(colors.primaryContainer, CircleShape), contentAlignment = Alignment.Center) {
                Glyph(Symbol.Moon, size = 44, tint = colors.primary)
            }
            Spacer(Modifier.height(20.dp))
            Text("登录绯月", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(8.dp))
            Text("使用已有的论坛账号继续阅读", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(20.dp))
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), enabled = !state.busy,
                label = { Text("用户名") }, singleLine = true, shape = MaterialTheme.shapes.medium,
                leadingIcon = { Glyph(Symbol.User, size = 20) },
                trailingIcon = { if (name.isNotEmpty()) IconButton({ name = "" }, enabled = !state.busy) { Glyph(Symbol.Close, "清空用户名", 18) } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Next))
            Spacer(Modifier.height(12.dp))
            OutlinedSecureTextField(secret, Modifier.fillMaxWidth(), enabled = !state.busy,
                label = { Text("密码") }, shape = MaterialTheme.shapes.medium, leadingIcon = { Glyph(Symbol.Lock, size = 20) },
                textObfuscationMode = TextObfuscationMode.Hidden,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                onKeyboardAction = { login() })
            state.problem?.let {
                Row(Modifier.padding(top = 12.dp).fillMaxWidth().background(colors.errorContainer, MaterialTheme.shapes.small).padding(12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Glyph(Symbol.Warning, size = 18, tint = colors.onErrorContainer)
                    Text(it.message, color = colors.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (state.isolated) Text("旧版收藏已隔离，无法自动迁移到新登录的账号。",
                Modifier.padding(top = 12.dp), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(24.dp))
            Button(::login, Modifier.fillMaxWidth().heightIn(min = 52.dp), enabled = enabled, shape = MaterialTheme.shapes.medium) {
                if (state.busy) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (state.busy) "正在登录" else "登录", fontSize = 16.sp)
            }
            Row(Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                Glyph(Symbol.Shield, size = 16, tint = colors.secondary)
                Text("KF Mobile 非官方客户端\n收藏同步到论坛。登录状态和离线副本在本机加密保存，不保存密码。",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
            if (state.accounts.isNotEmpty() || state.isolated) AccountManager(state, deleteLocal)
            Spacer(Modifier.height(48.dp))
        }
    }
}
