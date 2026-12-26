package app.kf.site

import app.kf.domain.Draft
import app.kf.domain.Operation
import app.kf.domain.Target
import com.fleeksoft.ksoup.nodes.Document

/** Created inside the serial dispatch, never reconstructed from action history. */
internal class DirectContext(val owner: Long, val draft: Draft, val form: Prepared, val request: Submission) {
    fun matches(op: Operation, uid: Long) = owner == uid && draft.target.operation == op &&
        draft.target == form.defaults.draft.target && form.source == WriteForms.source(draft.target)

    fun claim(doc: Document, html: String): Boolean {
        if (draft.target != Target(Operation.Claim) || request.body != null || !form.defaults.notice.startsWith("你可以领取") ||
            "KFB" !in form.defaults.notice || !html.contains("</center>", ignoreCase = true)) return false
        val url = request.address.route("kf_growup.php") ?: return false
        if (!url.only("ok", "safeid") || url.parameters["ok"] != "3" || url.parameters["safeid"].isNullOrBlank()) return false
        val message = doc.standaloneNotice("kf_growup.php") ?: return false
        // R2-007 retained the affirmative clause and a two-character, redacted next-day suffix.
        return message.startsWith("领取成功，请明天") && message.removePrefix("领取成功，请明天").let { tail ->
            tail.length == 2 && tail.all { it in '\u4e00'..'\u9fff' } && tail !in setOf("失败", "重试", "补领", "核实", "确认", "撤销")
        }
    }
}

/** Standalone results have no account menu. The timed and manual destinations must agree. */
internal fun Document.standaloneNotice(destination: String, seconds: String? = null): String? {
    val refresh = select("meta[http-equiv]").singleOrNull { it.attr("http-equiv").equals("refresh", true) } ?: return null
    val content = refresh.attr("content")
    val delay = content.substringBefore(';')
    if (refresh.parent() !== head() || !delay.matches(Regex("[0-9]{1,3}")) || seconds != null && delay != seconds ||
        content != "$delay;url=$destination" || selectFirst("script,form,iframe,base,object,template,[role=alert]") != null) return null
    val center = body().children().singleOrNull() ?: return null
    val panel = center.children().singleOrNull() ?: return null
    if (center.tagName() != "center" || panel.tagName() != "div" || center.ownText().isNotBlank() || body().ownText().isNotBlank() ||
        panel.ownText() != "提示信息" || panel.children().map { it.tagName() } != listOf("br", "span", "br", "a")) return null
    if (body().getAllElements().any { it.invisible() || it.hasAttr("class") || it.hasAttr("onclick") }) return null
    val result = panel.child(1)
    val fallback = panel.child(3)
    if (result.children().isNotEmpty() || fallback.children().isNotEmpty() || fallback.attr("href") != destination ||
        fallback.text() != "如果您的浏览器没有自动跳转,请点击这里") return null
    return result.text()
}
