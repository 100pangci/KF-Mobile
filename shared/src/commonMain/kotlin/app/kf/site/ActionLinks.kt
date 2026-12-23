package app.kf.site

import app.kf.domain.*
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element

internal val PostId.parameter get() = when (this) {
    PostId.Original -> "tpc"
    is PostId.Reply -> id.toString()
}

internal fun Document.favoriteLink(topic: TopicRef) = select(".k_head_acts a[href]").filter {
    it.closest(".k_flr") == null && it.text().trim() == "收藏"
}.mapNotNull { it.attr("href").route("kf_tidfavor.php") }.singleOrNull {
    it.only("action", "tid", "sf") && it.parameters["action"] == "favor" && it.topicRef() == topic
}

internal fun Document.topicControls(topic: TopicRef): TopicControls {
    val reply = select(".k_head_acts a[href]").filter { it.closest(".k_flr") == null }
        .mapNotNull { it.attr("href").route("post.php") }
        .singleOrNull { it.only("action", "fid", "tid") && it.parameters["action"] == "reply" && it.number("tid") == topic.id }
    return TopicControls(reply?.number("fid"), favoriteLink(topic) != null,
        selectFirst(".k_head_acts .k_head_btn--tui")?.attr("onclick")?.startsWith("read_tui(") == true)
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
        id != null && select(".k_floormenu a[onclick]").any { it.text() == "提交优秀" && it.attr("onclick").startsWith("cztzyx(") })
}
