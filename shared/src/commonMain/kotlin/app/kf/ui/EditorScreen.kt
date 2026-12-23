package app.kf.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import app.kf.domain.*
import app.kf.domain.Operation.*
import app.kf.presentation.Editing
import app.kf.presentation.Reader

internal val LocalPicker = staticCompositionLocalOf<((Boolean, (Upload?) -> Unit) -> Unit)?> { null }

@Composable
internal fun EditorScreen(reader: Reader, edit: Editing) {
    val composer = reader.composer
    val draft = edit.draft
    val op = draft.target.operation
    val form = edit.defaults
    val extras = edit.extras
    var confirm by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf(false) }
    val locked = edit.sending || draft.pending || edit.receipt == Receipt.Confirmed
    val issue = edit.validation()
    val action = if (draft.pending) "已核对，解除锁定" else if (op.search) "提交查询" else "确认提交"
    fun close() { if (preview) preview = false else composer.close() }
    Dialog(::close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().widthIn(max = 760.dp).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(::close, enabled = !edit.sending) { Glyph(Symbol.Back, "返回") }
                    Text(if (preview) "本机预览" else op.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (op.post) TextButton({ preview = !preview }) { Text(if (preview) "继续编辑" else "预览") }
                    if (!locked && edit.receipt !is Receipt.Results && edit.receipt !is Receipt.Rejected) {
                        Button({ confirm = true }, enabled = !edit.loading && form != null && issue == null && edit.issue == null) {
                            Text(if (op.search) "查询" else "提交")
                        }
                    }
                }
                if (edit.loading || edit.sending) LinearProgressIndicator(Modifier.fillMaxWidth())
                val failure = edit.issue
                if (failure != null) Failure(failure, composer::prepare)
                val scroll = rememberScrollState()
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (preview) {
                        Text(draft.title, style = MaterialTheme.typography.titleLarge)
                        Text(previewText(draft.body), style = MaterialTheme.typography.bodyLarge)
                        Text("仅预览基础排版，图片和附件不会在此加载。", style = MaterialTheme.typography.bodySmall)
                        return@Column
                    }
                    if (edit.sending) Text("正在提交，请勿重复操作")
                    val receipt = edit.receipt
                    when (receipt) {
                        Receipt.Unknown -> {
                            Text("结果尚未确认", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                            Text("请求可能已送达。请先核对站内记录，避免重复发送或扣费。此操作已锁定，可在草稿箱找回。")
                            Button({ reader.review(draft) }) { Text("去核对结果") }
                            OutlinedButton({ confirm = true }) { Text(action) }
                        }
                        Receipt.Confirmed -> Text("已重新读取并核对站内状态", color = MaterialTheme.colorScheme.primary)
                        is Receipt.Rejected -> {
                            Text(receipt.reason ?: receipt.problem.message, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(composer::prepare) { Text("重新读取表单") }
                        }
                        is Receipt.Results -> {
                            if (receipt.result.rows.isEmpty()) Hint("没有匹配的主题")
                            for (row in receipt.result.rows) row.topic?.let { topic ->
                                TextButton({ composer.close(); reader.open(topic) }) { Text(topic.title) }
                            }
                            return@Column
                        }
                        null -> Unit
                    }
                    if (op.writing && edit.saved) Text("已保存到当前账号的本机草稿箱", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    if (!form?.notice.isNullOrBlank()) Text(form.notice, style = MaterialTheme.typography.bodySmall)
                    if (op.search) Text("全站查询和用户主题都经过论坛搜索。扣费、配额及频率尚未确认，可能消耗积分。只在明确授权后提交一次。")
                    if (op == Mail || op == Search) Field(if (op == Mail) "收件人" else "用户名", draft.recipient, !locked) {
                        composer.edit(draft.copy(recipient = it))
                    }
                    if (form != null && form.categories.isNotEmpty()) ChoiceRow("分类", form.categories, draft.category, !locked) {
                        composer.edit(draft.copy(category = it))
                    }
                    if (op.writing || op == Folder || op == Search) {
                        Field(when (op) { Folder -> "分类名"; Search -> "标题关键词"; else -> "标题" }, draft.title, !locked) {
                            composer.edit(draft.copy(title = it))
                        }
                    }
                    if (op.writing || op == Block || op == Profile) {
                        BodyInput(draft.body, op, !locked) { composer.edit(draft.copy(body = it)) }
                    }
                    if (op == Mail) CheckRow("保存到站内发件箱", draft.saveCopy, !locked) {
                        composer.edit(draft.copy(saveCopy = it))
                    }
                    if (op.post) {
                        Field("关键词或 @ 用户", draft.keywords, !locked) { composer.edit(draft.copy(keywords = it)) }
                        Text("英文逗号分隔，最多 5 个，每个 16 字节。填写用户名可能通知对方。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (op == Profile && form != null && !locked) ProfileFields(form, extras) { composer.edit(draft, it) }
                    if (form?.attachments == true && !locked) Attachments(reader, edit)
                    if (form?.packet == true && !locked) {
                        var packet by remember { mutableStateOf(false) }
                        CheckRow("附带贡献红包", packet) {
                            packet = it
                            if (!it) composer.edit(draft, extras.copy(packet = "", count = ""))
                        }
                        if (packet) {
                            Text("发帖一次扣除全部贡献，未领不退，30 天失效。", color = MaterialTheme.colorScheme.error)
                            Field("贡献总额", extras.packet) { composer.edit(draft, extras.copy(packet = it)) }
                            Field("红包个数（1–500）", extras.count) { composer.edit(draft, extras.copy(count = it)) }
                            CheckRow("随机奖励（关闭时固定数量）", extras.random) { composer.edit(draft, extras.copy(random = it)) }
                        }
                    }
                    if (op == Profile || op == Block) Text("此处修改论坛账号设置。离开后不会保存密码或所选文件。")
                    if (!op.writing && !op.search && op != Profile && op != Block) Text("此操作将更改站内记录，请核对目标后再提交。")
                    if (!locked && issue != null) Text(issue, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(if (draft.pending) action else op.label + "？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(when {
                    draft.pending -> "请确认已检查站内结果。解除锁定只允许手动编辑，不会自动重发。"
                    op.search -> "费用和间隔未知。只有已核实并接受可能的积分或配额消耗，才可确认。"
                    op == Mail -> "发给 ${draft.recipient}，发送后对方将能看到内容。"
                    op == DeleteMail || op == Unfavorite -> "将从论坛移除选定记录，可能无法撤销。本机收藏不受影响。"
                    op == Profile -> "将更新论坛资料和偏好。修改密码可能导致当前会话失效。"
                    op.post -> "内容将提交到论坛，其他有权限的用户可以看到。"
                    else -> "只提交一次。如果结果不明，请到论坛记录中核对。"
                })
                if (draft.title.isNotBlank()) Text(draft.title, fontWeight = FontWeight.SemiBold)
                if (extras.packet.isNotBlank()) Text("一次扣除 ${extras.packet} 贡献，共 ${extras.count} 个红包，未领不退。", color = MaterialTheme.colorScheme.error)
                if (draft.files > 0) Text("将上传 ${draft.files} 个文件，可能包含位置等元数据。")
            } },
            confirmButton = { Button({ confirm = false; if (draft.pending) composer.reviewed() else composer.send() }) { Text(action) } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}

private fun Editing.validation(): String? {
    val op = draft.target.operation
    return when {
        defaults == null -> null
        op == Mail && draft.recipient.isBlank() -> "请填写收件人"
        op in setOf(Mail, New, Folder) && draft.title.isBlank() -> "请填写标题或分类名"
        op.writing && draft.body.isBlank() -> "请填写内容"
        defaults.categories.isNotEmpty() && draft.category !in defaults.categories -> "请选择分类"
        draft.files != extras.uploads.size -> "请重新选择草稿中的附件或移除附件记录"
        op == Search && draft.title.isBlank() && draft.recipient.isBlank() -> "请填写关键词或用户名"
        extras.newPassword != extras.confirmPassword -> "两次密码不一致"
        extras.newPassword.isNotBlank() && (extras.oldPassword.isBlank() || extras.newPassword.encodeToByteArray().size > 16) -> "请填写原密码，新密码不超过 16 字节"
        (extras.packet.isNotBlank() || extras.count.isNotBlank()) && ((extras.packet.toDoubleOrNull() ?: 0.0) <= 0 || extras.count.toIntOrNull() !in 1..500) -> "请核对贡献总额和个数"
        else -> null
    }
}

@Composable
private fun BodyInput(value: String, op: Operation, enabled: Boolean, update: (String) -> Unit) {
    var editor by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val actual = if (editor.text == value) editor else TextFieldValue(value, TextRange(value.length))
    fun change(new: TextFieldValue) { editor = new; if (new.text != value) update(new.text) }
    if (op.post) Row(Modifier.horizontalScroll(rememberScrollState())) {
        for ((label, tag) in listOf("粗体" to "b", "斜体" to "i", "下划线" to "u", "引用" to "quote", "链接" to "url",
            "图片" to "img", "代码" to "code", "删除线" to "s")) {
            TextButton({
                val range = actual.selection
                val content = value.substring(range.min, range.max)
                val replacement = "[$tag]$content[/$tag]"
                val caret = range.min + if (range.collapsed) tag.length + 2 else replacement.length
                change(TextFieldValue(value.replaceRange(range.min, range.max, replacement), TextRange(caret)))
            }, enabled = enabled) { Text(label) }
        }
    }
    OutlinedTextField(actual, ::change, Modifier.fillMaxWidth(), enabled = enabled, minLines = if (op == Profile) 2 else 6,
        label = { Text(when (op) { Block -> "屏蔽名单"; Profile -> "个性签名"; else -> "正文" }) },
        supportingText = { Text("${value.encodeToByteArray().size} 字节") })
}

private val tags = Regex("\\[(b|i|u|s|quote|url|img|code)]([\\s\\S]*?)\\[/\\1]")
internal fun previewText(input: String) = buildAnnotatedString {
    var start = 0
    for (part in tags.findAll(input)) {
        append(input.substring(start, part.range.first))
        val style = when (part.groupValues[1]) {
            "b" -> SpanStyle(fontWeight = FontWeight.Bold)
            "i", "quote" -> SpanStyle(fontStyle = FontStyle.Italic)
            "u", "url" -> SpanStyle(textDecoration = TextDecoration.Underline)
            "s" -> SpanStyle(textDecoration = TextDecoration.LineThrough)
            else -> SpanStyle()
        }
        pushStyle(style); append(part.groupValues[2]); pop()
        start = part.range.last + 1
    }
    append(input.substring(start))
}

@Composable
private fun Field(label: String, value: String, enabled: Boolean = true, secret: Boolean = false, update: (String) -> Unit) {
    if (secret) {
        val state = remember { TextFieldState(value) }
        val latest by rememberUpdatedState(update)
        val current by rememberUpdatedState(value)
        LaunchedEffect(state) { snapshotFlow { state.text.toString() }.collect { if (it != current) latest(it) } }
        OutlinedSecureTextField(state, Modifier.fillMaxWidth(), enabled = enabled, label = { Text(label) },
            textObfuscationMode = TextObfuscationMode.Hidden)
    } else OutlinedTextField(value, update, Modifier.fillMaxWidth(), enabled = enabled, singleLine = true, label = { Text(label) })
}

@Composable
private fun CheckRow(label: String, value: Boolean, enabled: Boolean = true, update: (Boolean) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) { Checkbox(value, update, enabled = enabled); Text(label) }
}

@Composable
private fun ChoiceRow(label: String, options: Map<String, String>, current: String, enabled: Boolean = true, choose: (String) -> Unit) {
    Text(label, style = MaterialTheme.typography.titleSmall)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((value, name) in options) FilterChip(current == value, { choose(value) }, { Text(name) }, enabled = enabled)
    }
}

@Composable
private fun ProfileFields(form: EditorDefaults, extras: Extras, change: (Extras) -> Unit) {
    ChoiceRow("每页主题", form.topics, extras.topics) { change(extras.copy(topics = it)) }
    ChoiceRow("每页楼层", form.posts, extras.posts) { change(extras.copy(posts = it)) }
    Field("邮箱", extras.email) { change(extras.copy(email = it)) }
    Field("头像宽度（最多 140）", extras.width) { change(extras.copy(width = it)) }
    Field("头像高度（最多 200）", extras.height) { change(extras.copy(height = it)) }
    Text("修改密码时才需填写以下三项。", style = MaterialTheme.typography.labelLarge)
    Field("原密码", extras.oldPassword, secret = true) { change(extras.copy(oldPassword = it)) }
    Field("新密码", extras.newPassword, secret = true) { change(extras.copy(newPassword = it)) }
    Field("确认新密码", extras.confirmPassword, secret = true) { change(extras.copy(confirmPassword = it)) }
}

@Composable
private fun Attachments(reader: Reader, edit: Editing) {
    val pick = LocalPicker.current ?: return
    val avatar = edit.draft.target.operation == Profile
    val files = edit.extras.uploads
    var invalid by remember { mutableStateOf(false) }
    fun update(current: Editing, selected: List<Upload>) {
        reader.composer.edit(current.draft.copy(files = selected.size), current.extras.copy(uploads = selected))
    }
    Text(if (avatar) "头像 · GIF、JPG、PNG，最多 256 KB" else "附件 · GIF、JPG、PNG、torrent，最多 5 个，每个 1024 KB。文件不存入草稿。",
        style = MaterialTheme.typography.bodySmall)
    if (invalid) Text("文件格式、大小或读取权限不符合要求", color = MaterialTheme.colorScheme.error)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (files.size < (if (avatar) 1 else 5)) OutlinedButton({
            pick(avatar) { upload ->
                val latest = reader.composer.state.value
                if (latest != null && latest.draft.target == edit.draft.target) {
                    invalid = upload == null
                    if (upload != null) update(latest, latest.extras.uploads + upload)
                }
            }
        }) { Text(if (avatar) "选择头像" else "添加附件") }
        if (edit.draft.files > files.size) TextButton({ update(edit, files) }) { Text("移除附件记录") }
        for ((index, file) in files.withIndex()) InputChip(selected = false, onClick = { update(edit, files - file) },
            label = { Text("${index + 1} · ${file.extension} ${file.bytes.size / 1024} KB") }, trailingIcon = { Glyph(Symbol.Close, "移除", 16) })
    }
}
