package app.kf.site

import app.kf.domain.Board
import app.kf.domain.BoardFilter
import app.kf.domain.BoardOption
import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Post
import app.kf.domain.Problem
import app.kf.domain.Topic
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.http.Parameters

internal object ForumParser {
    private const val loginForm = "form[name=login]"

    fun form(html: String, username: String, password: String): Parameters {
        val doc = Ksoup.parse(html)
        val form = doc.selectFirst(loginForm) ?: fail(doc, Problem.FormChanged)
        if (!form.attr("method").equals("post", true) || form.attr("action").route("login.php") == null) fail(doc, Problem.FormChanged)
        // Some responses wrap the form in table rows. HTML5 parsers can move the inputs out of it.
        val fields = doc.select("input[name]")
        if (!fields.any { it.attr("name") == "pwuser" } ||
            !fields.any { it.attr("type") == "password" && it.attr("name") == "pwpwd" }) fail(doc, Problem.FormChanged)
        if (fields.any { it.attr("type") in setOf("text", "password") && it.attr("name") !in setOf("pwuser", "pwpwd") }) {
            throw ForumFailure(Problem.Verification)
        }
        return Parameters.build {
            fields.filter { it.attr("type") in setOf("hidden", "submit") }.forEach {
                if (it.attr("name") !in setOf("pwuser", "pwpwd")) append(it.attr("name"), it.attr("value"))
            }
            append("pwuser", username)
            append("pwpwd", password)
        }
    }

    fun requireLoginResult(html: String) {
        val doc = Ksoup.parse(html)
        if (doc.selectFirst(".indexlbtc") != null) return
        if (doc.select("meta[http-equiv]").none { it.attr("http-equiv").equals("refresh", true) } ||
            doc.select("a[href]").none { it.attr("href").route("index.php") != null }) fail(doc, Problem.Login)
    }

    fun parse(key: PageKey, html: String, onDocument: ((Document, Long) -> Unit)? = null,
              checkOwner: (Long?) -> Unit = {}): ForumPage {
        val doc = Ksoup.parse(html)
        if (doc.select(loginForm).any { it.closest(".k_flr_body") == null }) fail(doc, Problem.Expired)
        val page = when (key) {
            PageKey.Home -> home(doc)
            is PageKey.Listing -> listing(doc, key)
            is PageKey.Read -> reading(doc, key)
        }
        val viewer = owner(doc)
        checkOwner(viewer)
        if (viewer != null) onDocument?.invoke(doc, viewer)
        return page
    }

    // A post author's profile, a duplicate menu or a malformed link cannot identify the viewer.
    internal fun owner(doc: Document): Long? {
        val link = doc.select(".topmenuo a[href]").singleOrNull {
            val label = it.text()
            "我的" in label && "资料" in label && it.closest(".k_flr, .k_flr_body, .indexlbtc, .k_thlist, .rightboxa") == null
        } ?: return null
        val url = link.attr("href").route("profile.php") ?: return null
        if (url.fragment.isNotEmpty() || url.parameters.names() != setOf("action", "uid") ||
            url.parameters.getAll("action") != listOf("show")) return null
        return url.parameters.getAll("uid")?.singleOrNull()?.takeIf { value ->
            value.isNotEmpty() && value.all { it in '0'..'9' }
        }?.toLongOrNull()?.takeIf { it > 0 }
    }

    private fun home(doc: Document): ForumPage.Home {
        val boards = doc.select(".topmenuo2 a[href]").mapNotNull { link ->
            val id = link.attr("href").route("thread.php")?.number("fid") ?: return@mapNotNull null
            val name = link.text().nonEmpty() ?: return@mapNotNull null
            val group = link.closest(".topmenuo3")?.label("a") ?: "其他"
            Board(id, name, group)
        }.distinctBy { it.id }
        val feed = doc.select(".indexlbtc a[href]").mapNotNull { link ->
            val title = link.attr("title").removeSurrounding("《", "》").nonEmpty()
                ?: link.selectFirst(".indexlbtc_t")?.ownText()?.nonEmpty() ?: return@mapNotNull null
            Topic(
                link.ref() ?: return@mapNotNull null, title, link.label(".indexlbtc_l"),
                link.attr("uname").nonEmpty(), link.label(".indexlbtc_s"),
            )
        }.distinctBy { it.ref.id }
        fun side(label: String) = doc.select(".rightboxa").firstOrNull { it.label(".k_f18") == label }
            ?.select("a[href]")?.mapNotNull { link ->
                Topic(
                    link.ref() ?: return@mapNotNull null, link.label(".righttita") ?: return@mapNotNull null,
                    activity = link.label(".k_fr"),
                )
            }?.distinctBy { it.ref.id }.orEmpty()
        if (boards.isEmpty() || feed.isEmpty()) fail(doc)
        return ForumPage.Home(boards, feed, side("最新主题帖"), side("最新被推帖"))
    }

    private fun listing(doc: Document, key: PageKey.Listing): ForumPage.Threads {
        val options = doc.select(".pages a[href]").mapNotNull { a ->
            if (a.inContentRow()) return@mapNotNull null
            val url = a.attr("href").route("thread.php") ?: return@mapNotNull null
            if (url.parameters["page"] != null) return@mapNotNull null
            val filter = url.boardFilter(key.boardId)?.takeUnless { it == BoardFilter() } ?: return@mapNotNull null
            BoardOption(a.text().nonEmpty() ?: return@mapNotNull null, filter)
        }.distinctBy { it.filter }
        val canPost = doc.select(".b_tit2 a[href]").any { a ->
            !a.inContentRow() && a.attr("href").route("post.php")?.let {
                it.only("fid") && it.number("fid") == key.boardId
            } == true
        }
        val topics = doc.select(".k_thlist a.k_tt").mapNotNull { link ->
            val row = link.closest("tr") ?: return@mapNotNull null
            val cells = row.select("td")
            val category = row.selectFirst(".k_tt_box a:not(.k_tt) font")?.text()?.nonEmpty()
            Topic(
                link.ref() ?: return@mapNotNull null, link.text().nonEmpty() ?: return@mapNotNull null,
                category, row.label(".bl"), cells.getOrNull(3)?.text()?.nonEmpty(),
                cells.getOrNull(1)?.label("li a")?.toIntOrNull(), row.select(".k_statusmark").any { "顶" in it.text() },
                row.select("a.bl[href]").singleOrNull()?.attr("href")?.memberRef(), key,
            )
        }.distinctBy { it.ref.id }
        if (topics.isEmpty() && (doc.selectFirst(".k_thlist .k_tt") != null || doc.select(".k_thlist td").none {
                it.text().trim() in setOf("暂无主题", "没有符合条件的主题")
            })) fail(doc)
        val links = doc.neighbors("thread.php", key)
        return ForumPage.Threads(topics, links[key.page + 1], links[key.page - 1], options, canPost)
    }

    private fun reading(doc: Document, key: PageKey.Read): ForumPage.Reading {
        val controls = doc.topicControls(key.topic)
        val posts = doc.select(".k_flr").mapNotNull { floor ->
            if (floor.closest(".k_flr_body,.rightboxa,blockquote,.signature") != null || floor.invisible() ||
                floor.parents().any { it.invisible() }) return@mapNotNull null
            val body = floor.selectFirst(".k_flr_body")?.takeIf { it.closest(".k_flr") === floor } ?: return@mapNotNull null
            val number = floor.selectFirst(".k_flr_no")?.attr("data-no")?.toIntOrNull()?.takeIf { it >= 0 }
            val author = floor.select("a.k_flr_name[href]").singleOrNull { it.closest(".k_flr_body") == null }
            val member = author?.attr("href")?.memberRef()
            val sales = if (body.selectFirst("fieldset > legend") != null) mutableListOf<Post.Sale>() else null
            val content = bodyBlocks(body, sales)
            Post(number, floor.label(".k_flr_name"), floor.label(".k_flr_time"), content,
                floor.attr("id").postId(), member?.uid, member, floor.floorControls(key.topic, controls, number, member),
                sales.orEmpty(), hasEditNotice = author != null && member != null && body.hasEditNotice(author.text().trim(), content))
        }
        if (posts.isEmpty()) {
            // A permission notice inside a damaged post is not a denial for the whole topic.
            if (doc.selectFirst(".k_flr, .k_flr_body") != null) throw ForumFailure(Problem.Changed)
            fail(doc)
        }
        val candidates = doc.select(".pages a[href]").mapNotNull { link ->
            if (link.closest(".k_flr, .k_thlist") != null) return@mapNotNull null
            val url = link.attr("href").route("read.php") ?: return@mapNotNull null
            if (url.fragment.isNotEmpty() || url.parameters["page"] == null) return@mapNotNull null
            val target = url.readKey()?.takeIf { it.topic.id == key.topic.id } ?: return@mapNotNull null
            target to (link.text().trim() == "末页")
        }
        val links = candidates.map { it.first }.distinct().groupBy { it.page }
            .mapNotNull { (_, values) -> values.singleOrNull() }.associateBy { it.page }
        val last = candidates.filter { it.second }.map { it.first }.distinct().singleOrNull()
            ?.takeIf { it.page >= key.page && it == links[it.page] && links.keys.none { n -> n > it.page } }
        return ForumPage.Reading(doc.label("h1.k_head_title"), doc.label(".k_head_crumb"), posts,
            links[key.page + 1], links[key.page - 1], key, links.values.toList(), last, controls)
    }

    // The real site's toolbar and pagination bars are rows of the same table as the topics.
    private fun Element.inContentRow() = closest(".k_flr,.k_tt_box") != null ||
        (closest(".k_thlist") != null && closest("tr")?.selectFirst("a.k_tt") != null)

    private inline fun <reified K : PageKey> Document.neighbors(path: String, key: K): Map<Int, K?> =
        select(".pages a[href]").asSequence().filterNot { it.inContentRow() }
            .mapNotNull { it.attr("href").route(path)?.neighbor(key) as? K }.distinct()
            .groupBy { it.page }.mapValues { it.value.singleOrNull() }

    private fun Element.ref() = attr("href").route("read.php")?.topicRef()
    private fun Element.label(selector: String) = selectFirst(selector)?.text()?.nonEmpty()
    private fun String.nonEmpty() = trim().takeIf { it.isNotBlank() }

    internal fun fail(doc: Document, fallback: Problem = Problem.Changed): Nothing {
        val text = doc.text()
        throw ForumFailure(when {
            "验证码" in text || "安全验证" in text -> Problem.Verification
            "无权" in text || "权限不足" in text -> Problem.Denied
            "过于频繁" in text -> Problem.Busy
            else -> fallback
        })
    }
}
