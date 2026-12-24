package app.kf.ui

import android.content.ContentResolver
import android.content.Intent
import android.app.Activity
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts.OpenDocument
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import app.kf.domain.Upload
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.*

@Composable
internal fun WithAttachmentPicker(content: @Composable () -> Unit) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Pair<Boolean, (Upload?) -> Unit>?>(null) }
    val launcher = rememberLauncherForActivityResult(OpenDocument()) { uri ->
        val request = pending
        pending = null
        if (uri != null && request != null) scope.launch {
            val upload = withContext(Dispatchers.IO) { runCatching { resolver.upload(uri, request.first) }.getOrNull() }
            request.second(upload)
        }
    }
    val picker: (Boolean, (Upload?) -> Unit) -> Unit = remember(launcher) {
        { avatar, receive ->
            if (pending == null) {
                pending = avatar to receive
                try { launcher.launch(if (avatar) arrayOf("image/*") else arrayOf("image/*", "application/x-bittorrent", "application/octet-stream")) }
                catch (_: Exception) { pending = null; receive(null) }
            }
        }
    }
    var save by remember { mutableStateOf<Pair<ByteArray, (Boolean?) -> Unit>?>(null) }
    val destination = rememberLauncherForActivityResult(StartActivityForResult()) { result ->
        val current = save ?: return@rememberLauncherForActivityResult
        save = null
        val uri = result.data?.data
        if (result.resultCode != Activity.RESULT_OK || uri == null) current.second(null)
        else scope.launch {
            val ok = withContext(Dispatchers.IO) {
                uri.scheme == "content" && runCatching {
                    requireNotNull(resolver.openOutputStream(uri, "wt")).use { it.write(current.first) }
                }.isSuccess
            }
            current.second(ok)
        }
    }
    val export: ExportFile = { file, bytes, report ->
        if (save != null) report(false) else {
            save = bytes to report
            try {
                destination.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = file.mime
                    putExtra(Intent.EXTRA_TITLE, "KF-Mobile.${file.extension}")
                })
            } catch (_: Exception) { save = null; report(false) }
        }
    }
    CompositionLocalProvider(LocalPicker provides picker, LocalExport provides export, content = content)
}

private fun ContentResolver.upload(uri: Uri, avatar: Boolean): Upload? {
    if (uri.scheme != "content") return null
    val bytes = openInputStream(uri)?.use { stream ->
        val max = if (avatar) 256 * 1024 else 1024 * 1024
        val buffer = ByteArray(8192)
        val output = ByteArrayOutputStream()
        while (true) {
            val count = stream.read(buffer)
            if (count < 0) break
            if (count == 0 || output.size() + count > max) return null
            output.write(buffer, 0, count)
        }
        output.toByteArray()
    } ?: return null
    fun starts(vararg codes: Int) = bytes.size >= codes.size && codes.indices.all { bytes[it] == codes[it].toByte() }
    val extension = when {
        starts(255, 216, 255) -> "jpg"
        starts(137, 80, 78, 71, 13, 10, 26, 10) -> "png"
        starts(71, 73, 70, 56) -> "gif"
        !avatar && starts(100) && getType(uri) == "application/x-bittorrent" -> "torrent"
        else -> return null
    }
    return Upload(extension, bytes)
}
