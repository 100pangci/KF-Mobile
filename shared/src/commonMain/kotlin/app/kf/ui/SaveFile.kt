package app.kf.ui

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import app.kf.site.DirectFile
import kotlinx.coroutines.*

internal typealias ExportFile = (DirectFile, ByteArray, (Boolean?) -> Unit) -> Unit
internal val LocalExport = staticCompositionLocalOf<ExportFile?> { null }

@Composable
internal fun SaveFile(address: String, gallery: Boolean = false, close: () -> Unit = {}) {
    val export = LocalExport.current ?: return
    val file = remember(address) { DirectFile.from(address) } ?: return
    val client = LocalMediaClient.current
    val scope = rememberCoroutineScope()
    var dialog by remember(file) { mutableStateOf(false) }
    var task by remember(file) { mutableStateOf<Job?>(null) }
    var writing by remember(file) { mutableStateOf(false) }
    var message by remember(file) { mutableStateOf<String?>(null) }
    TextButton({ dialog = true }) { Text(if (gallery) "保存原图" else "保存文件", color = if (gallery) Color.White else Color.Unspecified) }
    if (!dialog) return
    fun dismiss() {
        if (writing) return
        task?.cancel(); task = null
        dialog = false
        if (message != null) close()
        message = null
    }
    AlertDialog(::dismiss, title = { Text("保存 ${file.extension.uppercase()} 文件") },
        text = { Text(message ?: when {
            writing -> "请在系统文件选择器中选择保存位置。"
            task != null -> "正在读取 ${file.host} 的文件…"
            else -> "将直接访问 ${file.host}，对方可以看到你的网络地址。仅保存无需登录的直链，最大 16 MB。文件会保留在所选位置，退出账号时不会删除。请先确认来源可信。"
        }) }, confirmButton = {
            if (message != null) TextButton(::dismiss) { Text("完成") }
            else if (task == null && !writing) Button({
                task = scope.launch {
                    try {
                        val bytes = withContext(Dispatchers.Default) { client().use { file.download(it) } }
                        writing = true
                        export(file, bytes) { result ->
                            writing = false
                            message = when (result) { true -> "文件已保存"; false -> "写入失败，请检查所选位置。"; null -> "已取消保存" }
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { writing = false; message = "无法保存。请检查网络、文件大小与格式。需要登录或跳转的链接不支持直接保存。" }
                }
            }) { Text("读取文件") }
        }, dismissButton = { if (!writing && message == null) TextButton(::dismiss) { Text("取消") } })
}
