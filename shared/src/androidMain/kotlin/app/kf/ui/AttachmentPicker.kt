package app.kf.ui

import android.content.ContentResolver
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
            pending = avatar to receive
            launcher.launch(if (avatar) arrayOf("image/*") else arrayOf("image/*", "application/x-bittorrent", "application/octet-stream"))
        }
    }
    CompositionLocalProvider(LocalPicker provides picker, content = content)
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
