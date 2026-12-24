package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.kf.presentation.AppState

internal enum class LocalAction(val label: String) {
    Cache("清理缓存"), Logout("退出登录"), Delete("删除本机账号数据"),
}

internal fun String.accountLabel() = "本机账号 · ${take(8).uppercase()}"

@Composable
internal fun ConfirmLocalAction(
    action: LocalAction, slot: String?, active: Boolean, dismiss: () -> Unit, confirm: () -> Unit,
) {
    val explanation = when (action) {
        LocalAction.Cache -> "将清除页面和图片缓存，返回首页重新加载。保留登录、收藏、历史、草稿、待核对操作、阅读进度、版块和设置。续读时需要联网。"
        LocalAction.Logout -> if (slot == null) "未能确认账号身份。退出会清除本次会话、缓存、临时收藏、历史、进度、版块和图片偏好，无法恢复。设备外观保留。"
            else "将清除会话和缓存。${slot.accountLabel()} 的收藏、历史、草稿、待核对操作、进度、版块和图片偏好会加密保留，再次登录相同账号后可用。设备外观保留。"
        LocalAction.Delete -> if (slot == null) "永久删除已隔离的旧版数据，包括未迁移的收藏。此操作无法撤销。"
            else (if (active) "将退出登录并清除缓存。" else "") +
                "永久删除${slot.accountLabel()} 的收藏副本、尚未合并的旧版收藏、历史、草稿、待核对操作、进度、固定和最近访问的版块及账号偏好。论坛收藏和设备外观会保留。此操作无法撤销。"
    }
    val destructive = action == LocalAction.Delete
    AlertDialog(onDismissRequest = dismiss, title = { Text("${action.label}？") },
        icon = { Glyph(if (destructive) Symbol.Warning else Symbol.Shield, tint = if (destructive) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary) },
        text = { Text(explanation, Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = {
            Button(confirm, colors = if (destructive) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError) else ButtonDefaults.buttonColors()) {
                if (destructive) Text("永久删除")
                else Text(if (action == LocalAction.Cache) "清理" else "退出")
            }
        }, dismissButton = { TextButton(dismiss) { Text("取消") } })
}

@Composable
internal fun AccountManager(state: AppState.SignIn, delete: (String?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<String?>(null) }
    TextButton({ open = true }, enabled = !state.busy) { Glyph(Symbol.Folder, size = 18); Spacer(Modifier.width(8.dp)); Text("管理本机数据") }
    if (!open) return
    val choice = selected
    if (choice != null) {
        val slot = choice.ifEmpty { null }
        ConfirmLocalAction(LocalAction.Delete, slot, active = false, dismiss = { selected = null }) {
            open = false
            delete(slot)
        }
    } else AlertDialog(onDismissRequest = { open = false }, title = { Text("管理本机数据") }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("选择要删除的本机记录。登录后可在「更多」中核对账号编号。")
            for (slot in state.accounts) OutlinedButton({ selected = slot }, Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.small) {
                Text(slot.accountLabel(), Modifier.weight(1f)); Glyph(Symbol.Next, size = 16)
            }
            if (state.isolated) TextButton({ selected = "" }) { Text("已隔离的旧版数据") }
        }
    }, confirmButton = { TextButton({ open = false }) { Text("关闭") } })
}

@Composable
internal fun MigrationDialog(reason: String, retry: () -> Unit, isolate: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    AlertDialog(onDismissRequest = {}, title = { Text(if (confirm) "隔离旧版数据？" else "旧版收藏尚未迁移") },
        text = { Text(if (confirm) "将移除旧登录凭据，旧数据将与之后登录的账号隔离。失去旧会话后无法自动迁移收藏。"
            else "${reason.trimEnd('。')}。旧版数据仍保留在本机。联网后可用原会话重试验证。") },
        confirmButton = { TextButton(if (confirm) isolate else retry) { Text(if (confirm) "隔离并登录" else "重试验证") } },
        dismissButton = { TextButton({ confirm = !confirm }) { Text(if (confirm) "取消" else "暂不迁移") } })
}
