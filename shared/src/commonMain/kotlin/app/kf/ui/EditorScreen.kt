package app.kf.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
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
    val resource = draft.resource
    val previewTitle = if (resource != null && form?.resourceDate != null) resource.title(form.resourceDate, draft.title, true) else draft.title
    var confirm by remember { mutableStateOf(false) }
    var accepted by remember(confirm) { mutableStateOf(false) }
    val risky = !draft.pending && (op.needsConsent || extras.packet.isNotBlank())
    var preview by remember { mutableStateOf(false) }
    val locked = edit.sending || edit.closing || !edit.restored || draft.pending || edit.receipt == Receipt.Confirmed ||
        (edit.loading && (op == Edit || op == Block || op == Profile || op == Quote))
    val issue = edit.validation()
    val action = if (draft.pending) "已核对，解除锁定" else if (op.search) "提交查询" else "确认提交"
    val results = edit.receipt as? Receipt.Results
    LaunchedEffect(results) {
        if (results != null) {
            composer.close()
            val panel = reader.navigation.value.panel
            if (op == MoreSearch && panel?.route?.section == Section.Results) panel.append(results.result)
            else reader.show(CommunityRoute(Section.Results), results.result)
        }
    }
    fun close() { if (preview) preview = false else composer.close() }
    Dialog(::close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.safeDrawingPadding().imePadding().widthIn(max = 760.dp).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(::close, enabled = !edit.sending) { Glyph(Symbol.Back, "返回") }
                    Text(if (preview) "本机预览" else op.label, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    if (op.post) TextButton({ preview = !preview }) { Text(if (preview) "继续编辑" else "预览") }
                    if (!locked && edit.receipt !is Receipt.Results && edit.receipt !is Receipt.Rejected) {
                        Button({ preview = false; confirm = true }, enabled = !edit.loading && !edit.checkCurrent && form != null && issue == null && edit.issue == null) {
                            Text(if (op.search) "查询" else "提交")
                        }
                    }
                }
                if (edit.loading || edit.sending || edit.closing) LinearProgressIndicator(Modifier.fillMaxWidth())
                val failure = edit.issue
                if (failure != null) Failure(failure, composer::prepare)
                if (edit.saveIssue) Text("草稿保存失败，内容仍在编辑器中。请检查本机空间后重试。", Modifier.padding(horizontal = 18.dp), color = MaterialTheme.colorScheme.error)
                val scroll = key(preview, edit.receipt, edit.checkCurrent) { rememberScrollState() }
                Column(Modifier.weight(1f).verticalScroll(scroll).padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (preview) {
                        Text(previewTitle, style = MaterialTheme.typography.titleLarge)
                        Text(remember(draft.body) { previewText(draft.body) }, style = MaterialTheme.typography.bodyLarge)
                        Text("仅预览基础排版，图片和附件不会在此加载。", style = MaterialTheme.typography.bodySmall)
                        return@Column
                    }
                    if (edit.waitingForSearch) {
                        Text("查询已经开始，停止等待后仍可能计费。请先核对站内结果。")
                        OutlinedButton(composer::stopWaiting) { Text("停止等待") }
                    } else if (edit.sending) Text("正在提交，请勿重复操作")
                    val receipt = edit.receipt
                    when (receipt) {
                        Receipt.Unknown -> {
                            Text("结果尚未确认", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.titleMedium)
                            Text("请求可能已送达。请先核对站内记录，避免重复发送或扣费。此操作已锁定，可在草稿箱找回。")
                            if (op.search) Text("可先查看余额变化。本站未提供已核实的查询历史入口，不能据此判断查询是否完成。")
                            if (op == Mail && !draft.saveCopy) Text("发送时没有选择保存副本，发件箱中可能没有对应记录。")
                            Button({ reader.review(draft) }) { Text("去核对结果") }
                            OutlinedButton({ confirm = true }) { Text(action) }
                        }
                        Receipt.Confirmed -> Text("已重新读取并核对站内状态", color = MaterialTheme.colorScheme.primary)
                        is Receipt.Rejected -> {
                            Text(receipt.reason ?: receipt.problem.message, color = MaterialTheme.colorScheme.error)
                            OutlinedButton(composer::prepare) { Text("重新读取表单") }
                        }
                        is Receipt.Results -> return@Column
                        null -> Unit
                    }
                    if (op.writing && edit.saved) Text("已保存到当前账号的本机草稿箱", style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary)
                    if (!locked && !form?.notice.isNullOrBlank()) Text(form.notice, style = MaterialTheme.typography.bodySmall)
                    if (edit.checkCurrent && form != null && !locked && edit.issue == null) {
                        CurrentVersion(form) { composer.compared(form) }
                    }
                    if (draft.pending && !op.writing) return@Column
                    form?.price?.let { price ->
                        Text("本次支付 $price KFB", style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.error)
                        Text("确认后将核实余额和最新售价，价格变动会取消提交。购买名单可能公开，付款后可能无法退款。")
                    }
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
                    if (op.search) Text("论坛搜索可能消耗积分。扣费、配额和间隔尚未确认，请先核对站内规则。每次确认只发送一次。")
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
                    if (op == Mail || op == Search) Field(if (op == Mail) "收件人" else "用户名", draft.recipient, !locked) {
                        composer.edit(draft.copy(recipient = it))
                    }
                    if (form != null && form.categories.isNotEmpty()) ChoiceRow("分类", form.categories, draft.category, !locked) {
                        composer.edit(draft.copy(category = it))
                    }
                    if (op == Dispute) Text("只看详情可直接返回。提交异议将进入人工审核。站点用网址参数接收理由，请勿填写个人隐私。")
                    if (op.post || op == Mail || op == Folder || op == Search) {
                        Field(when (op) { Folder -> "分类名"; Search -> "标题关键词"; else -> if (resource == null) "标题" else "资源名称" }, draft.title, !locked) {
                            composer.edit(draft.copy(title = it))
                        }
                    }
                    if (resource != null) {
                        ResourceFields(resource, !locked) { composer.edit(draft.copy(resource = it)) }
                        Text("标题预览 · $previewTitle", color = MaterialTheme.colorScheme.primary)
                    }
                    if (op.writing || op == Block || op == Profile) {
                        BodyInput(reader, draft.body, op, !locked, form?.smileRoot != null) { composer.edit(draft.copy(body = it)) }
                    }
                    if (op == Mail) CheckRow("保存到站内发件箱", draft.saveCopy, !locked) {
                        composer.edit(draft.copy(saveCopy = it))
                    }
                    if (op == Mail && !locked) Text(if (draft.saveCopy) "发送前后会读取发件箱，并核对新增的已发送副本。" else
                        "不保留副本时，发送后需要自行核对结果。", style = MaterialTheme.typography.bodySmall)
                    if (op.post) {
                        Field("关键词或 @ 用户", draft.keywords, !locked) { composer.edit(draft.copy(keywords = it)) }
                        Text("英文逗号分隔，最多 5 个，每个 16 字节。填写用户名可能通知对方。", style = MaterialTheme.typography.bodySmall)
                    }
                    if (op == Profile && form != null && !locked) ProfileFields(form, extras) { composer.edit(draft, it) }
                    if (form?.attachments == true && !locked) Attachments(reader, edit)
                    if (form?.packet == true && !locked) {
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
                    if (!locked && !op.writing && !op.search && op != Profile && op != Block) Text("此操作将更改站内记录，请核对目标后再提交。")
                    if (!locked && issue != null) Text(issue, color = if (draft == form?.draft && extras == form.extras)
                        MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text(if (draft.pending) action else op.label + "？") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(when {
                    draft.pending -> "请确认已检查站内结果。解除锁定只允许手动编辑，不会自动重发。"
                    op.search -> "费用和间隔未知。只有已核实并接受可能的积分或配额消耗，才可确认。"
                    op == Buy -> "支付 ${form?.price} KFB 购买下方内容。可能无法退款，支付结果不明时请先核对。"
                    op == Transfer -> "向 ${draft.recipient} 转出 ${extras.amount} 贡献。当前表单显示免手续费，转账可能无法撤回。"
                    op == Withdraw -> "从${if (extras.accountType == "2") "定期" else "活期"}账户提取 ${extras.amount} KFB。提前动用定期存款可能失去利息。"
                    op == Promote || op == Recommend || op == Rate -> "此操作可能立即改变站内记录或积分，扣费、奖励与撤销规则尚未核实。"
                    op == Mail -> "发给 ${draft.recipient}，发送后对方将能看到内容。"
                    op == Dispute -> "将提交评分异议，进入站点人工审核。提交后可能无法撤回。\n理由 · ${draft.body}"
                    op == DeleteMail || op == Unfavorite -> "将从论坛移除选定记录，可能无法撤销。本机收藏不受影响。"
                    op == Allocate -> "本次会消耗一次配点机会。请核对更改的属性。"
                    op == Smelt || op == OpenBox -> "物品会被消耗，操作可能无法撤销。请核对以下物品。"
                    op == Aura || op == BuyItem -> "将消耗 ${form?.cost?.value} ${form?.cost?.unit}，可能无法退款。"
                    op.activity != null -> "此操作可能立即改变奖励、次数或账号状态，请先核对站内规则。"
                    op == Profile -> "将更新论坛资料和偏好。修改密码可能导致当前会话失效。"
                    op.post -> "内容将提交到论坛，其他有权限的用户可以看到。"
                    else -> "只提交一次。如果结果不明，请到论坛记录中核对。"
                })
                if (previewTitle.isNotBlank()) Text(previewTitle, fontWeight = FontWeight.SemiBold)
                if (op.post && !draft.pending) {
                    Text("版块 ${draft.target.board}" + (draft.target.topic?.let { " · 主题 ${it.id}" } ?: "") +
                        (draft.target.floor?.let { " · $it 楼" } ?: ""))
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
                    if (op == Mail) Text(if (draft.saveCopy) "保留站内副本" else "不保留站内副本，发送后需自行核对。")
                }
                if (op == Allocate && !draft.pending && form != null) for ((id, label) in form.pointLabels) {
                    if (extras.points[id] != form.extras.points[id]) Text("$label   ${form.extras.points[id]} → ${extras.points[id]}")
                }
                if (!draft.pending && op == Transfer && draft.body.isNotEmpty()) Text("附言 · ${draft.body}")
                if (!draft.pending && op == Search) {
                    Text(draft.target.board?.let { "版块 $it" } ?: "全站搜索")
                    if (draft.recipient.isNotBlank()) Text("用户名 · ${draft.recipient}")
                }
                if (!draft.pending && extras.packet.isNotBlank()) Text("一次扣除 ${extras.packet} 贡献，共 ${extras.count} 个红包，未领不退。", color = MaterialTheme.colorScheme.error)
                if (!draft.pending && draft.files > 0) Text("将上传 ${draft.files} 个文件，可能包含位置等元数据。")
                if (risky) CheckRow("已核对目标并接受本次操作的费用和影响", accepted) { accepted = it }
            } },
            confirmButton = { Button({ confirm = false; if (draft.pending) composer.reviewed() else composer.send(accepted) }, enabled = !risky || accepted) { Text(action) } },
            dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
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
        op in setOf(Mail, New, Folder) && draft.title.isBlank() -> "请填写标题或分类名"
        op.writing && draft.body.isBlank() -> "请填写内容"
        op.post && (draft.keywords.length > 75 || draft.keywords.split(',').filter(String::isNotBlank).let { words ->
            words.size > 5 || words.any { it.encodeToByteArray().size > 16 }
        }) -> "请检查关键词长度和个数"
        defaults.categories.isNotEmpty() && draft.category !in defaults.categories -> "请选择分类"
        draft.files != extras.uploads.size -> "请重新选择草稿中的附件或移除附件记录"
        op == Search && draft.title.isBlank() && draft.recipient.isBlank() -> "请填写关键词或用户名"
        op == Profile && (extras.email.isBlank() || extras.email.length > 75) -> "请检查邮箱，最多 75 个字符"
        op == Profile && ((extras.width.isNotEmpty() && extras.width.toIntOrNull() !in 1..140) ||
            (extras.height.isNotEmpty() && extras.height.toIntOrNull() !in 1..200)) -> "头像宽度需在 1 至 140，高度需在 1 至 200 之间"
        op in setOf(Profile, Block, Edit) && draft == defaults.draft && extras == defaults.extras -> "内容尚未修改"
        op == Profile -> extras.passwordError()
        (extras.packetEnabled || extras.packet.isNotBlank() || extras.count.isNotBlank()) &&
            (!extras.packet.matches(Regex("[0-9]+(?:\\.[0-9]+)?")) || extras.packet.toDoubleOrNull()?.let { it.isFinite() && it > 0 } != true ||
                extras.count.toIntOrNull() !in 1..500) -> "请核对贡献总额和个数"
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
private fun BodyInput(reader: Reader, value: String, op: Operation, enabled: Boolean, faces: Boolean, update: (String) -> Unit) {
    var editor by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
    val actual = if (editor.text == value) editor else TextFieldValue(value, TextRange(value.length))
    fun change(new: TextFieldValue) { editor = new; if (new.text != value) update(new.text) }
    var restriction by remember { mutableStateOf<String?>(null) }
    var destination by remember { mutableStateOf<String?>(null) }
    fun wrap(tag: String) = change(actual.applyTag(tag))
    destination?.let { tag ->
        var address by remember { mutableStateOf(value.substring(actual.selection.min, actual.selection.max).takeIf {
            it.startsWith("https://") && it.length <= 512
        }.orEmpty()) }
        val result = actual.insertAddress(tag, address)
        AlertDialog({ destination = null }, title = { Text(if (tag == "img") "插入图片地址" else "插入链接") },
            text = { Column(Modifier.verticalScroll(rememberScrollState())) {
                Field("HTTPS 地址", address) { address = it }
                Text(if (tag == "img") "发布后其他人可能直接访问图床。" else "选中的正文将作为链接文字，未选中文字时显示地址。")
                if (result == null && address.isNotBlank()) Text("请检查地址和格式，最长 512 个字符。", color = MaterialTheme.colorScheme.error)
            } }, confirmButton = { Button({ result?.let(::change); destination = null }, enabled = result != null) { Text("插入") } },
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
    if (op.post) EditorTools(reader, enabled, faces) { tag ->
        when (tag) {
            "sell", "hide" -> restriction = tag
            "url", "img" -> destination = tag
            else -> wrap(tag)
        }
    }
    OutlinedTextField(actual, ::change, Modifier.fillMaxWidth(), enabled = enabled, minLines = if (op == Profile) 2 else 6,
        label = { Text(when (op) { Block -> "屏蔽名单"; Profile -> "个性签名"; Dispute -> "异议理由"; else -> "正文" }) },
        supportingText = { Text("${if (op.post) value.forumLength() else value.encodeToByteArray().size} 字节") })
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
        }) { Text(if (avatar) "选择头像" else "添加附件") }
        val missing = edit.draft.files - files.size
        if (missing > 0) TextButton({ update(edit, files) }) { Text("移除附件记录（还差 $missing 个）") }
        for ((index, file) in files.withIndex()) InputChip(selected = false, onClick = { update(edit, files - file, edit.draft.files - 1) },
            label = { Text("${index + 1} · ${file.extension} ${file.bytes.size / 1024} KB") }, trailingIcon = { Glyph(Symbol.Close, "移除", 16) })
    }
}
