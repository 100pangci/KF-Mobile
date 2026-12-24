package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Url

internal val PostId.parameter get() = when (this) {
    PostId.Original -> "tpc"
    is PostId.Reply -> id.toString()
}

private val setLocation = Regex("""location\.href="([^"\s]+)";?""")
private val salePrice = Regex("此帖售价\\s*([1-9][0-9]{0,4})\\s*KFB(?:\\s*[,，]\\s*已有\\s*[0-9]+\\s*人购买)?")

internal fun Element.priceLabel() = salePrice.matchEntire(ownText().trim())?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it <= 10000 }

/** Never evaluate script or persist the one-use verification parameter in a cached floor. */
internal fun Element.sale(topic: TopicRef, pid: PostId): Pair<Int, Url>? {
    if (closest(".k_flr_body") != null) return null
    val button = select(".k_flr_body > fieldset > legend > input[type=button][onclick]").singleOrNull {
        it.closest(".k_flr") === this && it.attr("value") == "愿意购买,支付KFB" && !it.hasAttr("disabled")
    } ?: return null
    val legend = button.parent() ?: return null
    val box = legend.parent() ?: return null
    if (box.selectFirst("b")?.text() != "购买后可见本内容" || button.invisible() || button.parents().any { it.invisible() }) return null
    val price = legend.priceLabel() ?: return null
    val href = setLocation.matchEntire(button.attr("onclick"))?.groupValues?.get(1) ?: return null
    val url = href.route("job.php")?.takeIf {
        it.only("action", "tid", "pid", "verify") && it.parameters["action"] == "buytopic" && it.number("tid") == topic.id &&
            it.parameters["pid"] == pid.parameter && it.parameters["verify"]?.matches(Regex("[A-Za-z0-9_-]{1,128}")) == true
    } ?: return null
    return price to url
}

internal fun Document.favoriteLink(topic: TopicRef) = select(".k_head_acts a[href]").filter {
    it.closest(".k_flr") == null && it.text().trim() == "收藏"
}.mapNotNull { it.attr("href").route("kf_tidfavor.php") }.singleOrNull {
    it.only("action", "tid", "sf") && it.parameters["action"] == "favor" && it.topicRef() == topic
}

internal fun Document.ratingLink(topic: TopicRef) = select(".k_flr--op .k_flr_main > fieldset.k_selftip > a[href]").filter {
    it.closest(".k_flr_body") == null && it.closest(".k_flr")?.attr("id") == "pidtpc" && "给本帖评分" in it.text()
}.mapNotNull { it.attr("href").route("kf_fw_1wkfb.php") }.singleOrNull {
    it.only("ptid", "do", "safeid") && it.number("ptid") == topic.id && it.parameters["do"] == "1" &&
        it.parameters["safeid"]?.matches(Regex("[A-Za-z0-9_-]{1,128}")) == true
}

internal fun Document.topicControls(topic: TopicRef): TopicControls {
    val reply = select(".k_head_acts a[href]").filter { it.closest(".k_flr") == null }
        .mapNotNull { it.attr("href").route("post.php") }
        .singleOrNull { it.only("action", "fid", "tid") && it.parameters["action"] == "reply" && it.number("tid") == topic.id }
    return TopicControls(reply?.number("fid"), favoriteLink(topic) != null,
        select(".k_head_acts .k_head_btn--tui").singleOrNull { it.closest(".k_flr") == null }
            ?.attr("onclick")?.removeSuffix(";") == "read_tui()",
        ratingLink(topic) != null)
}

private val recommendCall = Regex("""cztzyx\(['"]?([1-9][0-9]*)['"]?,\s*['"]?(tpc|[1-9][0-9]*)['"]?\);?""")

internal fun Element.recommendButton(topic: TopicRef, post: PostId) = select(".k_floormenu a[onclick]").singleOrNull { a ->
    val args = recommendCall.matchEntire(a.attr("onclick"))?.groupValues ?: return@singleOrNull false
    a.text() == "提交优秀" && a.closest(".k_flr_body,.rightboxa,[hidden]") == null && a.closest(".k_flr") === this &&
        args[1] == topic.id.toString() && args[2] == post.parameter
}

internal fun Element.floorControls(topic: TopicRef, controls: TopicControls, number: Int?, member: MemberRef?): FloorControls {
    val id = attr("id").postId()
    val links = select(".k_floormenu a[href]").filter { it.closest(".k_flr_body") == null }
        .mapNotNull { it.attr("href").route("post.php") }.filter {
            it.only("action", "fid", "tid", "pid", "article") && it.number("tid") == topic.id && controls.replyBoard != null &&
                it.number("fid") == controls.replyBoard && id != null && number != null &&
                it.parameters["pid"] == id.parameter && it.parameters["article"] == number.toString()
        }.map { it.parameters["action"] }
    val author = member != null && select(".k_flr_head a[href]").any { a ->
        a.closest(".k_flr_body") == null && a.attr("href").route("read.php")?.let {
            it.only("tid", "sf", "uid") && it.topicRef() == topic && it.number("uid") == member.uid
        } == true
    }
    return FloorControls("quote" in links, "modify" in links, author,
        id != null && recommendButton(topic, id) != null,
        id?.let { sale(topic, it)?.first })
}
