package app.kf.ui

import app.kf.data.riskFor

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.kf.domain.*
import app.kf.domain.Operation.*
import app.kf.presentation.Editing
import app.kf.presentation.Reader
import coil3.compose.LocalPlatformContext
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import androidx.compose.ui.graphics.RectangleShape

internal val LocalPicker = staticCompositionLocalOf<((Boolean, (Upload?) -> Unit) -> Unit)?> { null }
internal val LocalEditorDialog = staticCompositionLocalOf {
    DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)
}
internal val LocalEditorBars = staticCompositionLocalOf<@Composable (compact: Boolean) -> Unit> { {} }

@Composable
private fun EditorWindow(compact: Boolean, close: () -> Unit, content: @Composable () -> Unit) {
    // Dialog creates its own root. Honor the same font scale as the reader that opened it.
    val density = LocalDensity.current
    Dialog(close, properties = LocalEditorDialog.current) {
        LocalEditorBars.current(compact)
        CompositionLocalProvider(LocalDensity provides density, content = content)
    }
}

@Composable
internal fun EditorScreen(reader: Reader, edit: Editing, currentTopic: Topic?) {
    val composer = reader.composer
    val draft = edit.draft
    val op = draft.target.operation
    val form = edit.defaults
    val extras = edit.extras
    val resource = draft.resource
    val previewTitle = if (resource != null && form?.resourceDate != null) resource.title(form.resourceDate, draft.title, true) else draft.title
    val topicTitle = currentTopic?.takeIf { it.ref.id == draft.target.topic?.id }?.title
    val floorLabel = draft.target.floor?.let { if (it == 0) "首楼" else "第 $it 楼" }
    if (op == Buy) {
        PurchaseSheet(reader, edit, topicTitle, floorLabel)
        return
    }
    var confirm by remember { mutableStateOf(false) }
    val records by reader.library.data.collectAsStateWithLifecycle()
    val repeatRisk = records.riskFor(draft, extras)
    val risky = draft.requiresConfirmation(extras) || repeatRisk
    var preview by remember { mutableStateOf(false) }
    val reply = op == Reply || op == Quote
    var full by rememberSaveable { mutableStateOf(!reply) }
    var advanced by rememberSaveable { mutableStateOf(false) }
    val hasKeywords = draft.keywords.isNotBlank()
    val hasPacket = extras.packetEnabled || extras.packet.isNotBlank() || extras.count.isNotBlank()
    LaunchedEffect(hasKeywords, hasPacket) { if (hasKeywords || hasPacket) advanced = true }
    var attachments by rememberSaveable { mutableStateOf(false) }
    val quickAllowed = reply && !draft.pending && edit.receipt == null && draft.files == 0 && !hasPacket &&
        draft.resource == null && !hasKeywords && (draft.title.isBlank() || draft.title == "none") && form?.categories.isNullOrEmpty()
    val compact = !full && !preview && quickAllowed
    LaunchedEffect(quickAllowed) { if (!quickAllowed) full = true }
    val focus = remember { FocusRequester() }
    // Keep private text and IME composition in memory. Only selection indices enter saved state.
    var start by rememberSaveable { mutableIntStateOf(-1) }
    var end by rememberSaveable { mutableIntStateOf(-1) }
    var input by remember { mutableStateOf<TextFieldValue?>(null) }
    val value = input?.takeIf { it.text == draft.body } ?: TextFieldValue(draft.body,
        if (start in 0..draft.body.length && end in 0..draft.body.length) TextRange(start, end) else TextRange(draft.body.length))
    fun change(new: TextFieldValue) {
        input = new
        start = new.selection.start
        end = new.selection.end
        if (new.text != draft.body) composer.edit(draft.copy(body = new.text))
    }
    val locked = edit.sending || edit.closing || !edit.restored || draft.pending || edit.receipt == Receipt.Confirmed ||
        (edit.loading && (op == Edit || op == Block || op == Profile || op == Quote))
    val duplicate = remember(records.attempts, draft, extras.uploads) {
        if (!op.post || draft.pending || draft.files != extras.uploads.size) null
        else records.attempts.firstOrNull { it.blocks(draft, extras) }
    }
    val issue = edit.validation() ?: when {
        duplicate == null -> null
        draft.files > 0 && duplicate.digest == null -> "旧记录没有附件摘要，无法区分同文同数量附件。请补充正文说明或调整附件数量。"
        else -> "相同内容仍未核实，请勿重复发送。"
    }
    val action = when {
        op == Transfer -> "转出 ${extras.amount} 贡献"
        op == Withdraw -> "提取 ${extras.amount} KFB"
        form?.cost != null -> "支付 ${form.cost.value} ${form.cost.unit}"
        op == DeleteMail -> "删除私信"
        else -> "确认提交"
    }
    fun close() { if (preview) preview = false else composer.close() }
    EditorWindow(compact, ::close) {
        val colors = MaterialTheme.colorScheme
        BoxWithConstraints(Modifier.fillMaxSize().background(if (compact) androidx.compose.ui.graphics.Color.Transparent else colors.surface)
            .safeDrawingPadding().imePadding(), contentAlignment = Alignment.BottomCenter) {
        val large = LocalDensity.current.fontScale > 1.3f
        // Keep tool dialogs mounted when the IME changes the available height.
        val inlineTools = maxWidth >= 520.dp && maxWidth > maxHeight
        val tools = op.post && !preview && !locked
        val draftStatus = when {
            !op.writing || draft.pending || edit.receipt != null -> null
            edit.saveIssue -> "保存失败"
            edit.saved -> if (large || inlineTools) "草稿已存" else "本机草稿已保存"
            composer.unsaved() != null -> if (large || inlineTools) "保存中…" else "正在保存草稿…"
            else -> null
        }
        val draftColor = if (edit.saveIssue) colors.error else colors.onSurfaceVariant
        val attach: (() -> Unit)? = if (form?.attachments == true && LocalPicker.current != null) {
            { attachments = true }
        } else null
        val size = if (compact) Modifier.heightIn(max = if (large) 356.dp else 296.dp) else Modifier.fillMaxHeight()
        Surface(Modifier.widthIn(max = 760.dp).fillMaxWidth().then(size),
            shape = if (compact) RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp) else RectangleShape) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(::close, enabled = !edit.sending) { Glyph(if (compact) Symbol.Close else Symbol.Back, "返回") }
                    if (tools && inlineTools) Box(Modifier.weight(1f)) {
                        BodyTools(reader, value, form?.smileRoot != null, attach, ::change)
                    } else Column(Modifier.weight(1f)) {
                        val title = when {
                            preview -> if (large) "预览" else "本机预览"
                            large && op == Reply -> "回复"
                            large && op == Quote -> "引用"
                            else -> op.label
                        }
                        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (draftStatus != null && !large && !inlineTools) {
                            Text(draftStatus, color = draftColor, style = MaterialTheme.typography.labelSmall)
                        }
                    }
                    if (quickAllowed && !preview) {
                        IconButton({ full = !full }) { Glyph(if (compact) Symbol.Expand else Symbol.Fold, if (compact) "完整编辑" else "快捷回复模式", 19) }
                    }
                    if (op.post && !compact) TextButton({ preview = !preview }) {
                        if (large) Glyph(if (preview) Symbol.Edit else Symbol.Eye, if (preview) "继续编辑" else "预览", 20)
                        else Text(if (preview) "继续编辑" else "预览")
                    }
                    if (!locked && edit.receipt !is Receipt.Rejected && op != Buy) {
                        Button({ preview = false; if (risky) confirm = true else composer.send() }, shape = MaterialTheme.shapes.medium,
                            enabled = !edit.loading && !edit.checkCurrent && form != null && issue == null && edit.issue == null) {
                            Text(when (op) { New -> "发表"; Reply, Quote, Mail -> "发送"; else -> "提交" })
                        }
                    }
                }
                HorizontalDivider(thickness = .5.dp)
                if (edit.loading || edit.sending || edit.closing) LinearProgressIndicator(Modifier.fillMaxWidth())
                val failure = edit.issue
                if (failure != null && !draft.pending) Failure(failure, composer::prepare)
                if (edit.saveIssue) Text("草稿保存失败，内容仍在编辑器中。请检查本机空间后重试。", Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.error)
                val scroll = rememberScrollState()
                LaunchedEffect(edit.receipt, edit.checkCurrent, compact) { scroll.scrollTo(0) }
                if (preview) EditorPreview(reader, previewTitle, edit, Modifier.weight(1f))
                else Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(scroll).padding(horizontal = 16.dp, vertical = if (compact || inlineTools) 8.dp else 16.dp),
                    verticalArrangement = Arrangement.spacedBy(if (compact) 6.dp else 12.dp)) {
                    if (edit.sending && !draft.pending) Text(if (op.writing) "正在发送…" else "正在提交…")
                    val receipt = edit.receipt
                    when (receipt) {
                        Receipt.Unknown -> {
                            RiskLine(if (op == Mail) "暂时无法确认私信发送结果" else "暂时无法确认${op.label}结果")
                            Text(if (op == Mail && !draft.saveCopy) "未保存发件副本，暂时无法确认是否送达。请勿重复发送。" else
                                "论坛可能已收到这次操作。请勿重复提交，稍后可在「我的」查看。")
                            val canCheck = reply && edit.attempt?.replyCheck != null
                            val idle = !edit.loading && !edit.sending
                            if (canCheck) {
                                if (failure != null) Text(failure.message, color = colors.error)
                                if (edit.replyNotFound) Text("还没找到唯一匹配的新楼层，已保留待核对记录。")
                                Button(composer::checkReply, enabled = idle) { Text(if (idle) "重新核对回复" else "正在核对回复…") }
                            }
                            val reviewLabel = when {
                                op.post -> "查看帖子"
                                op == Mail -> if (draft.saveCopy) "打开发件箱" else "查看消息跟踪"
                                op.money -> "查看交易记录"
                                else -> "查看相关页面"
                            }
                            if (canCheck) OutlinedButton({ reader.review(draft) }, enabled = idle) { Text(reviewLabel) }
                            else Button({ reader.review(draft) }, enabled = idle) { Text(reviewLabel) }
                            if (edit.attempt != null && op in setOf(New, Reply, Quote, Edit, Mail))
                                TextButton(composer::newCreation, enabled = idle) { Text("另写一篇") }
                        }
                        Receipt.Accepted, Receipt.Moderated, Receipt.Paid -> Unit
                        Receipt.Confirmed -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Symbol.Check, size = 20, tint = colors.success)
                            Text("已完成", Modifier.padding(start = 8.dp), color = colors.success)
                        }
                        is Receipt.Rejected -> {
                            Text(receipt.reason ?: receipt.problem.message, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(composer::prepare) { Text("继续修改") }
                        }
                        null -> Unit
                    }
                    if (reply && topicTitle != null) {
                        Text(listOfNotNull(floorLabel, topicTitle).joinToString(" · "),
                            style = MaterialTheme.typography.labelMedium, color = colors.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    if (!locked && !form?.notice.isNullOrBlank()) Text(form.notice, style = MaterialTheme.typography.bodySmall)
                    if (edit.checkCurrent && form != null && !locked && edit.issue == null) {
                        CurrentVersion(form) { composer.compared(form) }
                    }
                    if (draft.pending && !op.writing) return@Column
                    if (op == Promote || op == Recommend) Text("站点尚未说明此次操作的费用和间隔，请核实后再提交。")
                    if (op.activity != null && !draft.pending) {
                        form?.cost?.let { cost -> Text("本次消耗 ${cost.value} ${cost.unit}", color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.titleLarge) }
                        Text("提交前会重新读取活动页面。奖励、次数、费用或目标发生变化时请重新核对。", style = MaterialTheme.typography.bodySmall)
                        if (op == Allocate && form != null) {
                            val points = extras.points
                            for ((id, label) in form.pointLabels) Field("$label · 原值 ${form.extras.points[id]}", points[id].orEmpty(), !locked) { value ->
                                composer.edit(draft, extras.copy(points = points + (id to value.filter { it in '0'..'9' }.take(3))))
                            }
                        }
                    }
                    if (op.money && !draft.pending) {
                        if (op == Withdraw) {
                            ChoiceRow("取款类型", mapOf("1" to "活期", "2" to "定期"), extras.accountType, !locked) {
                                composer.edit(draft, extras.copy(accountType = it))
                            }
                        } else Field("对方用户名", draft.recipient, !locked) { composer.edit(draft.copy(recipient = it)) }
                        Field(if (op == Transfer) "转账额（贡献）" else "取款额（KFB）", extras.amount, !locked) {
                            composer.edit(draft, extras.copy(amount = it.trim()))
                        }
                        if (op == Transfer) Field("附言（选填）", draft.body, !locked) { composer.edit(draft.copy(body = it)) }
                        Text("交易金额与附言不会保存在草稿箱。请先核实对方、余额及利息条件。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (op == Mail) Field("收件人", draft.recipient, !locked) {
                        composer.edit(draft.copy(recipient = it))
                    }
                    if (form != null && form.categories.isNotEmpty()) ChoiceRow("分类", form.categories, draft.category, !locked) {
                        composer.edit(draft.copy(category = it))
                    }
                    if (op == Dispute) Text("只看详情可直接返回。提交异议将进入人工审核。站点用网址参数接收理由，请勿填写个人隐私。")
                    if (!compact && (op.post || op == Mail || op == Folder)) {
                        Field(when (op) { Folder -> "分类名"; else -> if (resource == null) "标题" else "资源名称" }, draft.title, !locked) {
                            composer.edit(draft.copy(title = it))
                        }
                    }
                    if (resource != null) {
                        ResourceFields(resource, !locked) { composer.edit(draft.copy(resource = it)) }
                        Text("标题预览 · $previewTitle", color = MaterialTheme.colorScheme.primary)
                    }
                    if (op.writing || op == Block || op == Profile) {
                        OutlinedTextField(value, { updated ->
                            // A field leaving composition reports a collapsed selection on blur.
                            // Ignore that trailing event from the outgoing editor, including on preview.
                            if (!preview && compact == (!full && quickAllowed)) change(updated)
                        }, Modifier.fillMaxWidth().focusRequester(focus), enabled = !locked,
                            textStyle = MaterialTheme.typography.bodyLarge,
                            minLines = when { op == Profile || inlineTools -> 2; compact -> 3; else -> 6 }, maxLines = if (compact) 4 else 14,
                            label = { Text(when (op) { Block -> "屏蔽名单"; Profile -> "个性签名"; Dispute -> "异议理由"; else -> "正文" }) },
                            supportingText = {
                                // Changing save state above a focused field would move the caret on every pause.
                                val count = if (op.post) draft.body.forumLength() else draft.body.encodeToByteArray().size
                                val limit = when { !op.post -> ""; large -> "/5万"; else -> " / 50000" }
                                val style = if (large) MaterialTheme.typography.labelSmall else MaterialTheme.typography.bodySmall
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("$count$limit 字节", style = style)
                                    if (draftStatus != null && (large || inlineTools)) Text(draftStatus, color = draftColor, style = style)
                                }
                            })
                        LaunchedEffect(locked, compact) { if (compact && !locked) focus.requestFocus() }
                    }
                    if (op == Mail) {
                        CheckRow("保存到站内发件箱", draft.saveCopy, !locked) { composer.edit(draft.copy(saveCopy = it)) }
                        if (!locked) Text(if (draft.saveCopy) "发送后核对新增副本，不打开收件箱。" else "不留副本。发送时会核对消息跟踪列表。",
                            style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                    }
                    if (op.post && !compact) {
                        val show = advanced
                        Row(Modifier.fillMaxWidth().clickable { advanced = !show }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                            Glyph(Symbol.Tags, size = 19, tint = colors.secondary)
                            Column(Modifier.weight(1f).padding(start = 10.dp)) {
                                Text(if (form?.packet == true) "关键词、提醒与红包" else "关键词与提醒", style = MaterialTheme.typography.titleSmall)
                                if (!show && hasKeywords) Text("可能通知用户 · ${draft.keywords}", style = MaterialTheme.typography.bodySmall,
                                    color = colors.warning, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                if (!show && hasPacket) Text("红包 · ${extras.packet.ifBlank { "待填写" }} 贡献，${extras.count.ifBlank { "待填写" }} 个",
                                    style = MaterialTheme.typography.bodySmall, color = colors.error)
                            }
                            Glyph(if (show) Symbol.Up else Symbol.Down, if (show) "收起高级选项" else "展开高级选项", 18)
                        }
                    }
                    if (op.post && !compact && advanced) {
                        Field("关键词或 @ 用户", draft.keywords, !locked) { composer.edit(draft.copy(keywords = it)) }
                        Text("英文逗号分隔，最多 5 个，每个 16 字节。填写用户名可能通知对方。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (op == Profile && form != null && !locked) ProfileFields(form, extras) { composer.edit(draft, it) }
                    if (op == Edit && !locked && form != null) for (id in draft.originals) {
                        CheckRow("保留原附件 #$id", id !in draft.removed, id in form.removable) { keep ->
                            composer.edit(draft.copy(removed = if (keep) draft.removed - id else draft.removed + id))
                        }
                    }
                    if (form?.attachments == true && !locked && !compact) Attachments(reader, edit)
                    if (form?.packet == true && !locked && !compact && advanced) {
                        CheckRow("附带贡献红包", extras.packetEnabled) {
                            composer.edit(draft, if (it) extras.copy(packetEnabled = true)
                                else extras.copy(packetEnabled = false, packet = "", count = "", random = false))
                        }
                        if (extras.packetEnabled) {
                            Text("发帖一次扣除全部贡献，未领不退，30 天失效。", color = MaterialTheme.colorScheme.error)
                            Field("贡献总额", extras.packet) { composer.edit(draft, extras.copy(packet = it)) }
                            Field("红包个数（1–500）", extras.count) { composer.edit(draft, extras.copy(count = it)) }
                            CheckRow("随机奖励（关闭时固定数量）", extras.random) { composer.edit(draft, extras.copy(random = it)) }
                        }
                    }
                    if (op == Profile || op == Block) Text("此处修改论坛账号设置。离开后不会保存密码或所选文件。")
                    if (!locked && issue != null) Text(issue, color = if (draft == form?.draft && extras == form.extras)
                        MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                if (tools) {
                    if (!inlineTools) {
                        HorizontalDivider(thickness = .5.dp)
                        BodyTools(reader, value, form?.smileRoot != null, attach, ::change)
                    }
                    if (attachments) AlertDialog({ attachments = false }, title = { Text("本次上传") }, text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) { Attachments(reader, edit) }
                    }, confirmButton = { TextButton({ attachments = false }) { Text("完成") } })
                }
            }
        }
        }
        if (confirm && !draft.pending) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(op.label + "？") },
            icon = { Glyph(if (risky) Symbol.Warning else Symbol.Shield, tint = if (risky) colors.warning else colors.primary) },
            text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                if (repeatRisk) RiskLine("有一笔可能相关的历史操作，结果无法核实。继续将新建另一笔，可能重复扣费或消耗次数。")
                Text(when {
                    op == Transfer -> "向 ${draft.recipient} 转出 ${extras.amount} 贡献。目前免手续费，转账可能无法撤回。"
                    op == Withdraw -> "从${if (extras.accountType == "2") "定期" else "活期"}账户提取 ${extras.amount} KFB。提前动用定期存款可能失去利息。"
                    op == Promote || op == Recommend || op == Rate -> "${op.label}可能立即改变站内记录或积分。"
                    op == Dispute -> "将提交评分异议，进入站点人工审核。提交后可能无法撤回。\n理由 · ${draft.body}"
                    op == DeleteMail -> "将从论坛删除这封私信，删除后可能无法恢复。"
                    op == Allocate -> "本次会消耗一次配点机会。请核对更改的属性。"
                    op == Smelt || op == OpenBox -> "物品会被消耗，操作可能无法撤销。请核对以下物品。"
                    op == Aura || op == BuyItem -> "将消耗 ${form?.cost?.value} ${form?.cost?.unit}，可能无法退款。"
                    op.activity != null -> "此操作可能立即改变奖励、次数或账号状态，请先核对站内规则。"
                    op == Profile -> "将更新论坛资料和偏好。修改密码可能导致当前会话失效。"
                    op.post -> "内容将提交到论坛，其他有权限的用户可以看到。"
                    else -> "${op.label}后立即生效。"
                })
                if (previewTitle.isNotBlank()) Text(previewTitle, fontWeight = FontWeight.SemiBold)
                if (op.post && !draft.pending) {
                    val board = draft.target.board?.let { id ->
                        val home by reader.home.state.collectAsStateWithLifecycle()
                        home.value?.boards?.singleOrNull { it.id == id }?.title ?: "版块 $id"
                    }
                    val topic = topicTitle ?: draft.target.topic?.let { "主题 ${it.id}" }
                    Text(listOfNotNull(board, topic, floorLabel).joinToString(" · "))
                    if (draft.keywords.isNotBlank()) Text("关键词可能通知用户 · ${draft.keywords}")
                    if ("[sell=" in draft.body.lowercase()) Text("正文包含出售内容，请核对标价和版规。", color = MaterialTheme.colorScheme.error)
                }
                if (!draft.pending && !op.money && !op.post && !form?.notice.isNullOrBlank()) Text(form.notice)
                if (!draft.pending && form != null) {
                    form.categories[draft.category]?.let { Text(if (op == Move) "移入分类 · $it" else "分类 · $it") }
                    if (op == Profile) {
                        if (draft.body != form.draft.body) Text(if (draft.body.isBlank()) "将清空个性签名" else "将更新个性签名")
                        if (extras.email != form.extras.email) Text("新邮箱 · ${extras.email}")
                        if (extras.width != form.extras.width || extras.height != form.extras.height) Text("将调整头像尺寸")
                        if (extras.topics != form.extras.topics) Text("每页主题 · ${form.topics[extras.topics]}")
                        if (extras.posts != form.extras.posts) Text("每页楼层 · ${form.posts[extras.posts]}")
                        if (extras.newPassword.isNotEmpty()) Text("将修改登录密码，请确认已记住新密码。", color = MaterialTheme.colorScheme.error)
                    }
                    if (op == Block) Text(if (draft.body.isBlank()) "将清空屏蔽名单" else "更新后的屏蔽名单\n${draft.body}")
                }
                if (op == Allocate && !draft.pending && form != null) for ((id, label) in form.pointLabels) {
                    if (extras.points[id] != form.extras.points[id]) Text("$label   ${form.extras.points[id]} → ${extras.points[id]}")
                }
                if (!draft.pending && op == Transfer && draft.body.isNotEmpty()) Text("附言 · ${draft.body}")
                if (!draft.pending && extras.packet.isNotBlank()) Text("一次扣除 ${extras.packet} 贡献，共 ${extras.count} 个红包，未领不退。", color = MaterialTheme.colorScheme.error)
                if (!draft.pending && draft.files > 0) Text("将上传 ${draft.files} 个文件，可能包含位置等元数据。")
                if (draft.removed.isNotEmpty()) RiskLine("将删除原附件 ${draft.removed.joinToString()}，可能无法恢复。")
            } },
            confirmButton = { Button({ confirm = false; composer.send(accepted = true, newIntent = repeatRisk) }) { Text(if (repeatRisk) "另行$action" else action) } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PurchaseSheet(reader: Reader, edit: Editing, title: String?, floor: String?) {
    val composer = reader.composer
    val busy = edit.loading || edit.sending
    val price = edit.defaults?.price ?: edit.attempt?.price
    val heading = edit.defaults?.notice?.substringBefore('\n') ?: listOfNotNull(title, floor).joinToString(" · ")
    ModalBottomSheet(onDismissRequest = composer::close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true, confirmValueChange = { !edit.sending || it != SheetValue.Hidden })) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 22.dp, end = 22.dp, bottom = 22.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(heading.ifBlank { "购买付费内容" }, style = MaterialTheme.typography.titleLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            when {
                edit.draft.pending -> {
                    Text(when {
                        edit.issue == Problem.FormChanged -> "旧记录缺少主题或楼层信息，暂时无法确认付款。请勿重复购买。"
                        edit.receipt == Receipt.Paid -> "已付款，正文暂时无法显示。重新加载不会再次扣款。"
                        else -> "还不能确认付款结果。可以继续阅读，稍后再加载本楼。"
                    })
                    if (edit.issue != Problem.FormChanged) Button(composer::checkPurchase, Modifier.fillMaxWidth(), enabled = !busy) { Text("重新加载本楼") }
                }
                edit.receipt is Receipt.Rejected || edit.issue != null -> {
                    val rejected = edit.receipt as? Receipt.Rejected
                    Text(rejected?.reason ?: (edit.issue ?: rejected?.problem ?: Problem.Changed).message, color = MaterialTheme.colorScheme.error)
                    OutlinedButton(composer::prepare, enabled = !busy) { Text("重新查看价格") }
                }
                price != null -> {
                    val records by reader.library.data.collectAsStateWithLifecycle()
                    val risk = records.riskFor(edit.draft, edit.extras)
                    if (risk) RiskLine("旧购买缺少楼层信息，可能已经付款。继续将新建一笔购买，可能重复扣款。")
                    Text("付款后可阅读本楼。购买名单可能公开，付款后可能无法退款。", style = MaterialTheme.typography.bodyMedium)
                    Button({ composer.send(accepted = true, newIntent = risk) }, Modifier.fillMaxWidth(), enabled = !busy && edit.restored) {
                        Text(if (edit.sending) "正在付款…" else if (risk) "另行支付 $price KFB" else "支付 $price KFB")
                    }
                }
                else -> Text("正在获取价格…")
            }
        }
    }
}

@Composable
private fun EditorPreview(reader: Reader, title: String, edit: Editing, modifier: Modifier) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (title.isNotBlank()) Text(title, style = MaterialTheme.typography.titleLarge)
        DraftText(reader, edit.draft.body)
        edit.extras.uploads.forEachIndexed { index, file -> AttachmentRow(index, file, null) }
        HorizontalDivider(thickness = .5.dp)
        Text("预览基础排版、站内表情和本机附件。外链图片仅显示地址。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun CurrentVersion(form: EditorDefaults, compared: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.large) {
        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("核对当前站内版本", style = MaterialTheme.typography.titleMedium)
            Text("站内内容可能已被修改。请与下方输入对照，提交会覆盖站内版本。", color = MaterialTheme.colorScheme.error)
            SelectionContainer { Text(buildString {
                val draft = form.draft
                if (draft.title.isNotEmpty()) appendLine(draft.title)
                form.categories[draft.category]?.let { appendLine("分类 · $it") }
                if (draft.keywords.isNotEmpty()) appendLine("关键词 · ${draft.keywords}")
                if (draft.target.operation == Profile) {
                    val info = form.extras
                    appendLine("邮箱 · ${info.email}")
                    appendLine("每页主题 ${info.topics} · 每页楼层 ${info.posts}")
                    appendLine("头像尺寸 ${info.width} × ${info.height}")
                }
                append(draft.body.ifBlank { "（空）" })
            }) }
            OutlinedButton(compared) { Text("已对照，继续编辑") }
        }
    }
}

private fun Editing.validation(): String? {
    val op = draft.target.operation
    return when {
        defaults == null -> null
        op.money -> defaults.moneyError(draft, extras)
        op == Allocate -> defaults.pointsError(extras.points)
        op == Mail && (draft.recipient.isBlank() || draft.recipient.length > 100) -> "请填写收件人，最多 100 个字符"
        op == Mail && draft.title.length > 75 -> "私信标题最多 75 个字符"
        op == Folder && draft.title.isBlank() -> "请填写分类名"
        op in setOf(Mail, New) && draft.title.isBlank() -> "请填写标题"
        op.writing && draft.body.isBlank() && !(op.post && draft.files > 0) -> "请填写内容"
        op.post && (draft.keywords.length > 75 || draft.keywords.split(',').filter(String::isNotBlank).let { words ->
            words.size > 5 || words.any { it.encodeToByteArray().size > 16 }
        }) -> "请检查关键词长度和个数"
        defaults.categories.isNotEmpty() && draft.category !in defaults.categories -> "请选择分类"
        draft.files != extras.uploads.size -> "请重新选择草稿中的附件或移除附件记录"
        op == Profile && (extras.email.isBlank() || extras.email.length > 75) -> "请检查邮箱，最多 75 个字符"
        op == Profile && ((extras.width.isNotEmpty() && extras.width.toIntOrNull() !in 1..140) ||
            (extras.height.isNotEmpty() && extras.height.toIntOrNull() !in 1..200)) -> "头像宽度需在 1 至 140，高度需在 1 至 200 之间"
        op in setOf(Profile, Block, Edit) && draft == defaults.draft && extras == defaults.extras -> "内容尚未修改"
        op == Profile -> extras.passwordError()
        (extras.packetEnabled || extras.packet.isNotBlank() || extras.count.isNotBlank()) &&
            (!extras.packet.isPositiveAmount() || extras.count.toIntOrNull() !in 1..500) -> "请核对贡献总额和个数"
        op.post -> draft.postError(defaults)
        else -> null
    }
}

@Composable
private fun ResourceFields(value: ResourceTitle, enabled: Boolean, update: (ResourceTitle) -> Unit) {
    Field("网盘类型", value.service, enabled) { update(value.copy(service = it)) }
    Field("资源体积", value.size, enabled) { update(value.copy(size = it)) }
    Field("有效期限", value.duration, enabled) { update(value.copy(duration = it)) }
    Field("资源格式（选填）", value.format, enabled) { update(value.copy(format = it)) }
    CheckRow("自购实体版，需提供实物照片", value.purchased, enabled) { update(value.copy(purchased = it)) }
    CheckRow("新作（网络首次出现 20 日内）", value.recent, enabled) { update(value.copy(recent = it)) }
}

@Composable
private fun BodyTools(reader: Reader, actual: TextFieldValue, faces: Boolean, attach: (() -> Unit)?, change: (TextFieldValue) -> Unit) {
    var restriction by remember { mutableStateOf<String?>(null) }
    var destination by remember { mutableStateOf<String?>(null) }
    fun wrap(tag: String) = change(actual.applyTag(tag))
    destination?.let { tag ->
        var address by remember { mutableStateOf(actual.text.substring(actual.selection.min, actual.selection.max).takeIf {
            it.startsWith("https://") && it.length <= 512
        }.orEmpty()) }
        val result = actual.insertAddress(tag, address)
        AlertDialog({ destination = null }, title = { Text(if (tag == "img") "插入图片地址" else "插入链接") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Field("HTTPS 地址", address) { address = it }
                Text(if (tag == "img") "发布后其他人可能直接访问图床。" else "选中的正文将作为链接文字，未选中文字时显示地址。")
                if (result == null && address.isNotBlank()) Text("请检查地址和格式，最长 512 个字符。", color = MaterialTheme.colorScheme.error)
            } }, confirmButton = { Button({ result?.let(change); destination = null }, enabled = result != null) { Text("插入") } },
            dismissButton = { TextButton({ destination = null }) { Text("取消") } })
    }
    restriction?.let { tag ->
        var number by remember { mutableStateOf("") }
        val sell = tag == "sell"
        AlertDialog(onDismissRequest = { restriction = null }, title = { Text(if (sell) "出售选中内容" else "限制浏览等级") },
            text = { Column {
                Field(if (sell) "售价（KFB）" else "神秘等级", number) { number = it.filter { c -> c in '0'..'9' }.take(6) }
                Text(if (sell) "帮助规定的上限为资源区 200 KFB，其他区 10000 KFB。请核对版规与账号权限。" else "仅满足等级要求的会员可见，资源区上限以帮助规定为准。")
            } }, confirmButton = { Button({ wrap("$tag=$number"); restriction = null }, enabled = number.toIntOrNull() in 1..(if (sell) 10000 else 999999)) { Text("插入") } },
            dismissButton = { TextButton({ restriction = null }) { Text("取消") } })
    }
    EditorTools(reader, faces, attach) { tag ->
        when (tag) {
            "sell", "hide" -> restriction = tag
            "url", "img" -> destination = tag
            else -> wrap(tag)
        }
    }
}

@Composable
private fun RiskLine(text: String) {
    val c = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(c.errorContainer, MaterialTheme.shapes.medium).padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(Symbol.Warning, size = 19, tint = c.onErrorContainer)
        Text(text, color = c.onErrorContainer, style = MaterialTheme.typography.bodyMedium)
    }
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
    Row(Modifier.fillMaxWidth().toggleable(value, enabled = enabled, role = Role.Checkbox, onValueChange = update).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(value, onCheckedChange = null, modifier = Modifier.padding(horizontal = 12.dp), enabled = enabled)
        Text(label)
    }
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
    fun update(current: Editing, selected: List<Upload>, expected: Int = selected.size) {
        reader.composer.edit(current.draft.copy(files = expected), current.extras.copy(uploads = selected))
    }
    Text(if (avatar) "头像 · GIF、JPG、PNG，最多 256 KB" else "附件 · GIF、JPG、PNG、torrent，最多 5 个，每个 1024 KB。文件不存入草稿。",
        style = MaterialTheme.typography.bodySmall)
    if (invalid) Text("文件格式、大小或读取权限不符合要求", color = MaterialTheme.colorScheme.error)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (files.size < (if (avatar) 1 else 5)) OutlinedButton({
            pick(avatar) { upload ->
                val latest = reader.composer.state.value
                if (latest != null && latest.defaults === edit.defaults && latest.draft.target == edit.draft.target) {
                    invalid = upload == null
                    if (upload != null && latest.extras.uploads.size < (if (avatar) 1 else 5)) {
                        val selected = latest.extras.uploads + upload
                        update(latest, selected, maxOf(latest.draft.files, selected.size))
                    }
                }
            }
        }) { Glyph(Symbol.Attach, size = 17); Spacer(Modifier.width(6.dp)); Text(if (avatar) "选择头像" else "添加附件") }
        val missing = edit.draft.files - files.size
        if (missing > 0) TextButton({ update(edit, files) }) { Text("移除附件记录（还差 $missing 个）") }
    }
    files.forEachIndexed { index, file -> AttachmentRow(index, file) { update(edit, files - file, edit.draft.files - 1) } }
}

@Composable
private fun AttachmentRow(index: Int, file: Upload, remove: (() -> Unit)?) {
    val context = LocalPlatformContext.current
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(56.dp).clip(MaterialTheme.shapes.small).background(MaterialTheme.colorScheme.surfaceContainer), contentAlignment = Alignment.Center) {
            var failed by remember(file) { mutableStateOf(false) }
            if (file.extension == "torrent" || failed) Glyph(Symbol.Attach, size = 20)
            else InlineImage(remember(context, file) {
                ImageRequest.Builder(context).data(file.bytes).size(168).diskCachePolicy(CachePolicy.DISABLED)
                    .memoryCachePolicy(CachePolicy.DISABLED).networkCachePolicy(CachePolicy.DISABLED).build()
            }, "附件 ${index + 1} 预览") { failed = true }
        }
        Text("${index + 1} · ${file.extension.uppercase()}  ${file.bytes.size.toLong().byteSize()}", Modifier.weight(1f).padding(horizontal = 12.dp), style = MaterialTheme.typography.bodyMedium)
        if (remove != null) IconButton(remove) { Glyph(Symbol.Close, "移除附件 ${index + 1}", 18) }
    }
}
