package app.kf.site

import app.kf.data.ResultState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/** Closed vocabulary. No arbitrary text, business keys, hashes or exceptions enter the buffer. */
internal enum class Signal(val label: String) {
    Gesture("提交手势"), Originals("保留原图"), Uploads("新增上传"), SubmitReply("回复提交"), SubmitEdit("编辑提交"),
    Form("表单读取"), Page("页面读取"), Prefetch("预取读取"), Baseline("提交前边界读取"), Immediate("即时回读"),
    Recovery("后台核验读取"), Table("表情表读取"), Favorites("收藏清单读取"),
    Ok("HTTP 2xx"), Redirect("HTTP 3xx"), ClientError("HTTP 4xx"), RateLimit("HTTP 429"), ServerError("HTTP 5xx"), OtherHttp("其他状态"),
    Lost("传输失败·请求"), LostBody("传输失败·读取"), ParseFailed("页面解析失败"),
    Owner("登录归属一致"), Guest("无可信登录归属"), WrongOwner("登录归属冲突"),
    Confirmed("成功回执"), Denied("明确拒绝"), Review("待审核"), Unknown("回执未知"), UnknownBox("未识别独立提示"),
    Location("响应头跳转"), Meta("页面跳转"), Link("提示链接"), Conflict("跳转冲突"), NoLocation("无跳转地址"),
    Anchor("有楼层锚点"), NoAnchor("无楼层锚点"), HasPage("指定页码"), NoPage("无页码"), LastHint("末页提示"),
    MissingIds("上传编号缺失"), ValidIds("上传编号有效"), InvalidIds("上传编号损坏"),
    Tail("核对原末页"), Adjacent("核对相邻页"), Original("核对原楼"), Explicit("核对指定页"), Candidates("匹配候选"),
    Target("目标一致"), WrongTarget("目标不符"), WrongAuthor("作者不符"), WrongFloor("楼层不符"), WrongTitle("标题不符"),
    Edge("原末楼边界不符"), Ambiguous("候选不唯一"), Competing("发表凭据冲突"), OldBody("新文未匹配"),
    Body("正文已见"), Footer("识别独立编辑说明"), BadAsset("图片来源或编号异常"), Duplicate("重复或混杂图片"),
    OriginalsBound("原附件已核实"), OriginalsUnknown("原附件或标题未核实"), Bound("新增图已绑定"), Unbound("新增图未绑定"),
    Checks("已用轮数"), Balance("剩余 GET"), Need("批次最多需要 GET"), Refill("等待补充额度"), Wait("等待核验时点"),
    Paused("等待限流解除"), Challenge("安全验证暂停"), Offline("连接中断"), Busy("等待空闲"), Refunded("归还未交付读取"),
    Exhausted("轮数耗尽"), Stopped("停止核验"), AwaitBody("已收回执待正文"), Before("落盘前"), After("落盘后"),
    Storage("落盘失败"), Stale("记录已变更"), Cancelled("核验取消"),
    Closed("编辑器收起"), Session("阅读会话一致"), Moved("滚动后抑制定位"), Left("离开后抑制定位"), Writing("新创作抑制定位"),
    Locate("派发定位"), Refresh("派发刷新"), Applied("页面已应用"), Ignored("页面未应用"),
    VisibleReply("新楼进入视口"), VisibleEdit("原楼进入视口"), Highlight("楼层已高亮")
}

private const val lifetime = 20 * 60_000L
private const val capacity = 192
private fun elapsedClock(): () -> Long {
    val origin = TimeSource.Monotonic.markNow()
    return { origin.elapsedNow().inWholeMilliseconds }
}

internal class ReceiptTrace(private val clock: () -> Long = elapsedClock()) {
    private data class Event(val elapsed: Long, val signal: Signal, val count: Int?, val state: ResultState?)
    private data class Window(val token: Uuid, val start: Long, val events: List<Event> = emptyList(), val clipped: Boolean = false)
    private val current = MutableStateFlow<Window?>(null)
    private var expiry: Job? = null

    fun start(scope: CoroutineScope? = null) {
        clear()
        runCatching {
            val token = Uuid.random()
            current.value = Window(token, clock())
            expiry = scope?.launch {
                delay(lifetime)
                current.update { it?.takeUnless { window -> window.token == token } }
            }
        }.onFailure { clear() }
    }

    fun clear() {
        current.value = null
        expiry?.cancel()
        expiry = null
    }

    // Check expiry synchronously too, including after app suspension. Never invoke a business callback.
    private fun active(): Window? {
        val w = current.value ?: return null
        if (clock() - w.start in 0 until lifetime) return w
        current.update { it?.takeUnless { window -> window.token == w.token } }
        return null
    }

    val token get() = runCatching { active()?.token }.getOrNull()

    fun record(signal: Signal, count: Int? = null, state: ResultState? = null) {
        if (current.value == null) return
        runCatching {
            val w = active() ?: return
            val elapsed = clock() - w.start
            if (elapsed !in 0 until lifetime) return
            val event = Event(elapsed, signal, count?.coerceIn(0, 32), state)
            current.update { old ->
                if (old == null || old.token != w.token) old else old.copy(
                    events = old.events.takeLast(capacity - 1) + event,
                    clipped = old.clipped || old.events.size >= capacity)
            }
        }
    }

    fun summary(): String? = runCatching {
        val w = active() ?: return null
        buildString {
            append("临时窗口 ").appendLine(w.token)
            appendLine("每次请求在交付客户端时计一次，传输层重试未测。")
            if (w.clipped) appendLine("仅保留最近 $capacity 项")
            for (event in w.events) {
                append('+').append(event.elapsed).append(" ms  ").append(event.signal.label)
                event.count?.let { append(if (it == 32) " ≥32" else " $it") }
                event.state?.let { append(' ').append(it.label) }
                appendLine()
            }
        }.trimEnd()
    }.getOrNull()
}
