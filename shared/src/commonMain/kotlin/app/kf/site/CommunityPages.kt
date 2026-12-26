package app.kf.site

import app.kf.domain.*
import app.kf.domain.Section.*
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element

internal val mailboxes = mapOf(Inbox to "receivebox", Outbox to "sendbox", Tracking to "scout")
private val details = mapOf(Inbox to "read", Outbox to "readsnd", Tracking to "readscout")
private val ranks = setOf("sm", "cz", "ft", "gx")
private val scores = setOf("2", "3", "4", "5", "6", "8")
private val shareType = Regex("cn|[1-9][0-9]{0,8}")

internal fun CommunityRoute.address(): String {
    require(page > 0 && (id == null || id > 0 || section == Favorites && id == 0L))
    return ROOT + when (section) {
        Account -> "index.php"
        Member -> {
            val ref = requireNotNull(member)
            require(ref.uid > 0 && ref.locator?.matches(locatorPattern) != false)
            "profile.php?action=show&uid=${ref.uid}" + (ref.locator?.let { "&sf=$it" } ?: "")
        }
        Shared -> {
            require(selector.isEmpty() || shareType.matches(selector))
            val args = listOfNotNull(selector.takeIf { it.isNotEmpty() }?.let { "ti=$it" }, "new=1".takeIf { newOnly })
            "kf_share.php" + if (args.isEmpty()) "" else args.joinToString("&", "?")
        }
        Rank -> "kf_no1.php" + if (selector.isEmpty()) "" else "?no1=${selector.also { require(it in ranks) }}"
        Help -> "faq.php" + (id?.let { "?id=$it" } ?: "")
        Scores -> {
            require(selector.isEmpty() || selector in scores)
            val args = listOfNotNull(selector.takeIf { it.isNotEmpty() }?.let { "ping=$it" }, "page=$page".takeIf { page > 1 })
            "kf_fw_1wkfb.php" + if (args.isEmpty()) "" else args.joinToString("&", "?")
        }
        Favorites -> "profile.php?action=favor" + (id?.let { "&type=$it" } ?: "")
        Inbox, Outbox, Tracking -> "message.php?action=${mailboxes.getValue(section)}" + if (page == 1) "" else "&page=$page"
        Banned -> "message.php?action=banned"
        Bank -> "hack.php?H_name=bank"
        Progress -> "kf_lv200.php"
        Growth -> "kf_growup.php"
        Game, Inventory, Auras, GameRank, Shop -> gamePaths.getValue(section)
        Ledger -> {
            require(selector in setOf("", "1"))
            "hack.php?H_name=bank&action=log" + if (page == 1) {
                if (selector == "1") "&to=1" else ""
            } else "&type=&to=$selector&page=$page"
        }
        Message -> {
            require(selector in details.values && id != null)
            "message.php?action=$selector&mid=$id"
        }
        Author -> {
            val uid = requireNotNull(member).uid
            val ref = requireNotNull(topic).ref
            require(uid > 0 && ref.id > 0 && ref.locator.matches(locatorPattern))
            "read.php?tid=${ref.id}&sf=${ref.locator}&uid=$uid" + if (page == 1) "" else "&page=$page"
        }
        Preferences -> "profile.php?action=modify"
        else -> error("Local view or session-provided address required")
    }
}

internal fun verifiedDocument(html: String, uid: Long): Document {
    val doc = Ksoup.parse(html)
    if (doc.selectFirst("form[name=login]") != null) ForumParser.fail(doc, Problem.Expired)
    val observed = ForumParser.owner(doc) ?: ForumParser.fail(doc)
    if (observed != uid) throw ForumFailure(Problem.Expired)
    return doc
}

internal object CommunityPages {
    fun parse(route: CommunityRoute, html: String, uid: Long): CommunityPage {
        val doc = verifiedDocument(html, uid)
        return when (route.section) {
            Growth -> growthPage(doc)
            Game, Inventory, Auras, GameRank, Shop -> gamePage(doc, route.section)
            GameHelp -> gameHelp(doc)
            Account -> {
                val stats = doc.select(".ind_smcard .ind_sm_top .ind_sm_cell").mapNotNull { cell ->
                    val label = cell.selectFirst("small")?.text() ?: return@mapNotNull null
                    val value = cell.selectFirst("span")?.ownText() ?: return@mapNotNull null
                    if (label !in setOf("系数", "KFB", "贡献")) return@mapNotNull null
                    Entry(label, value)
                }
                if (stats.isEmpty()) ForumParser.fail(doc)
                val rewards = doc.select(".ind_prog .ind_reward > div").map { Entry(it.text()) }
                CommunityPage(doc.selectFirst(".ind_sm_rank")?.text().orEmpty(), doc.selectFirst(".ind_prog_link")?.text().orEmpty(),
                    rows = stats + rewards, tabs = listOf("进度分详情" to CommunityRoute(Progress), "评分记录" to CommunityRoute(Scores)))
            }
            Member -> member(doc, requireNotNull(route.member))
            Inbox, Outbox, Tracking -> messages(doc, route)
            Message -> message(doc)
            Banned -> {
                val input = doc.select("form[action] textarea[name=banidinfo]").singleOrNull() ?: ForumParser.fail(doc)
                CommunityPage(rows = input.wholeText().lines().filter { it.isNotBlank() }.map { Entry(it) })
            }
            Shared, Favorites, Mentions -> topics(doc, route)
            Help, Rank, Scores -> info(doc, route)
            Bank -> bankPage(doc)
            Ledger -> ledgerPage(doc, route)
            Progress -> {
                val wrap = doc.select(".k_lv2_wrap").singleOrNull() ?: ForumParser.fail(doc)
                val score = wrap.selectFirst(".k_lv2_score")?.text() ?: ForumParser.fail(doc)
                val records = wrap.select(".k_lv2_rec").map { rec ->
                    val link = rec.selectFirst("a[href]")
                    val ref = link?.attr("href")?.route("read.php")?.takeIf { it.only("tid", "sf") }?.topicRef()
                    val label = listOfNotNull(rec.selectFirst(".k_lv2_tag")?.text(), rec.selectFirst(".k_lv2_cost")?.text()).joinToString(" · ")
                    Entry(rec.text(), topic = ref?.let { Topic(it, link.text(), category = label) })
                }
                CommunityPage(score, wrap.selectFirst(".k_lv2_tip")?.text().orEmpty(), records)
            }
            Author -> {
                val topic = requireNotNull(route.topic)
                val page = ForumParser.parse(PageKey.Read(topic.ref, route.page), html) as ForumPage.Reading
                if (page.posts.any { it.authorId != route.member?.uid }) ForumParser.fail(doc)
                val pages = doc.select(".pages a[href]").filter { it.closest(".k_flr") == null }.mapNotNull { a ->
                    a.attr("href").route("read.php")?.takeIf {
                        it.only("tid", "sf", "uid", "page") && it.topicRef() == topic.ref && it.number("uid") == route.member?.uid
                    }?.number("page")?.takeIf { it <= Int.MAX_VALUE }?.toInt()
                }
                fun neighbor(n: Int) = route.copy(page = n).takeIf { n in pages }
                CommunityPage(title = page.title.orEmpty(), rows = page.posts.map {
                    Entry("${it.number ?: "?"} 楼 · ${it.author.orEmpty()}", it.content.plainText(), topic, post = it)
                }, previous = neighbor(route.page - 1), next = neighbor(route.page + 1))
            }
            else -> ForumParser.fail(doc)
        }
    }

    internal fun member(doc: Document, ref: MemberRef): CommunityPage {
        val card = doc.select(".k_prf").singleOrNull() ?: ForumParser.fail(doc)
        val name = card.selectFirst(".k_prf_name")?.ownText()?.trim()?.takeIf { it.isNotEmpty() } ?: ForumParser.fail(doc)
        val actions = card.select(".k_prf_ops a[href]")
        val recipients = actions.mapNotNull { a -> a.attr("href").route("message.php")?.takeIf {
            it.only("action", "touid") && it.parameters["action"] == "write"
        }?.number("touid") }
        val authors = actions.mapNotNull { it.attr("href").route("search.php")?.takeIf { u -> u.only("authorid") }?.number("authorid") }
        if ((recipients + authors).toSet() != setOf(ref.uid)) ForumParser.fail(doc)
        val stats = card.select(".k_prf_item").mapNotNull { row ->
            val label = row.selectFirst("span")?.text() ?: return@mapNotNull null
            if (label !in setOf("发帖数量", "神秘等级", "神秘系数", "论坛货币", "贡献数值", "日均发帖")) return@mapNotNull null
            Entry(label, row.selectFirst("b")?.text() ?: return@mapNotNull null)
        }
        val detail = card.selectFirst(".k_prf_badge")?.text().orEmpty()
        return CommunityPage(name, detail, stats, recipient = ref.takeIf { recipients.isNotEmpty() },
            searchableMember = ref.takeIf { authors.size == 1 }, content = card.selectFirst(".k_prf_sign")?.let(::bodyBlocks).orEmpty())
    }

    private fun messages(doc: Document, route: CommunityRoute): CommunityPage {
        val box = mailboxes.getValue(route.section)
        val table = doc.select(".k_msg_tbl").singleOrNull() ?: ForumParser.fail(doc)
        if (table.closest(".k_msg_read_body,.k_flr,blockquote,.signature") != null || table.invisible() ||
            table.parents().any { it.invisible() }) ForumParser.fail(doc)
        if (doc.select(".k_msg_tab_on").singleOrNull()?.attr("href")?.route("message.php")?.parameters?.get("action") != box) ForumParser.fail(doc)
        val rows = table.select("tr").mapNotNull { row ->
            val title = row.selectFirst("td.tl a[href]") ?: return@mapNotNull null
            if (title.invisible() || title.parents().any { it.invisible() } || title.closest("table") !== table ||
                row.select("td.tl a[href]").size != 1) ForumParser.fail(doc)
            val link = title.attr("href").route("message.php") ?: ForumParser.fail(doc)
            val action = details.getValue(route.section)
            if (!link.only("action", "mid") || link.parameters["action"] != action) ForumParser.fail(doc)
            val target = CommunityRoute(Message, selector = action, id = link.number("mid") ?: ForumParser.fail(doc))
            val cells = row.select("td")
            val correspondent = cells.getOrNull(if (route.section == Inbox) 2 else 3)
            val status = cells.getOrNull(5)?.text()
            val label = listOfNotNull(correspondent?.text(), cells.getOrNull(4)?.text(),
                status?.let { if (it == "是") "已读" else if (it == "否") "未读" else it }).joinToString(" · ")
            Entry(title.text().ifBlank { "无标题" }, label, target = target,
                correspondent = correspondent?.text(), unread = route.section == Inbox && status in setOf("否", "未读"),
                member = correspondent?.selectFirst("a[href]")?.attr("href")?.memberRef(),
                refreshOnReturn = route.section == Inbox && status != "是" && status != "已读")
        }
        if (rows.isEmpty() && table.selectFirst("td.tl") != null) ForumParser.fail(doc)
        val pager = doc.select(".k_msg_pages a[href],.pages a[href]")
        val pages = pager.mapNotNull { a ->
            if (a.invisible() || a.parents().any { it.invisible() } || a.closest(".k_msg_tbl,.k_msg_read_body,.k_flr,blockquote,.signature") != null) return@mapNotNull null
            val link = a.attr("href").route("message.php") ?: return@mapNotNull null
            if (!link.only("action", "page") || link.parameters["action"] != box) return@mapNotNull null
            link.number("page")?.takeIf { it <= Int.MAX_VALUE }?.toInt()
        }
        fun neighbor(n: Int) = route.copy(page = n).takeIf { n in pages }
        val validFirst = route.page == 1 && rows.distinctBy { it.target?.id }.size == rows.size &&
            table.select("tr").filter { it.selectFirst("td") != null }.let { data ->
                data.size == rows.size && data.isNotEmpty() || data.size == 1 && data.single().selectFirst("td[colspan]")?.text() in setOf("暂无消息", "暂无短消息")
            }
        val complete = validFirst && pager.isEmpty() && doc.select("a[href]").none { it.attr("href").route("message.php")?.let { u ->
            u.parameters["action"] == box && "page" in u.parameters
        } == true }
        val trackingHead = validFirst && route.section == Tracking && 2 in pages && rows.size >= 2 &&
            rows.zipWithNext().all { (a, b) -> checkNotNull(a.target?.id) > checkNotNull(b.target?.id) }
        return CommunityPage(detail = doc.selectFirst(".k_msg_sttxt")?.text().orEmpty(), rows = rows, complete = complete,
            trackingHead = trackingHead, next = neighbor(route.page + 1), previous = neighbor(route.page - 1))
    }

    private fun message(doc: Document): CommunityPage {
        val item = doc.select(".k_msg_read").singleOrNull() ?: ForumParser.fail(doc)
        val body = item.selectFirst(".k_msg_read_body") ?: ForumParser.fail(doc)
        val contact = item.select(".k_msg_read_ops a[href]").filter { it.closest(".k_msg_read_body,blockquote,[hidden]") == null }.mapNotNull { a ->
            a.attr("href").route("message.php")?.takeIf { it.only("action", "touid") && it.parameters["action"] == "write" }
                ?.number("touid")?.let { MemberRef(it) }
        }.singleOrNull()
        val blocks = bodyBlocks(body)
        return CommunityPage(item.selectFirst(".k_msg_read_tit")?.text().orEmpty(), item.selectFirst(".k_msg_read_meta")?.text().orEmpty(),
            listOf(Entry(blocks.plainText())), recipient = contact, content = blocks)
    }

    private fun topics(doc: Document, route: CommunityRoute): CommunityPage {
        val (container, rowSelector, titleSelector) = when (route.section) {
            Shared -> Triple(".kshs_wrap", ".kshs_row", ".kshs_l a[href]")
            Favorites -> Triple(".k_fav", ".k_fav_r", ".k_fav_title a[href]")
            else -> Triple(".k_gjc_body", ".k_gjc_r", ".k_gjc_title a[href]")
        }
        val root = (if (route.section == Favorites) doc.select(container).singleOrNull() else doc.selectFirst(container))
            ?: ForumParser.fail(doc)
        val rows = root.select(rowSelector).mapNotNull { row ->
            val a = row.selectFirst(titleSelector) ?: return@mapNotNull null
            val url = a.attr("href").route("read.php") ?: return@mapNotNull null
            if (!url.only("tid", "sf", "fid", "spid")) return@mapNotNull null
            val cells = row.select("td")
            val member = row.selectFirst(".k_fav_author a[href]")?.attr("href")?.memberRef()
            val category = row.selectFirst(".k_fav_forum")?.text() ?: cells.getOrNull(1)?.text()
            val author = row.selectFirst(".k_fav_author")?.text() ?: cells.getOrNull(3)?.text()
            val topic = Topic(url.topicRef() ?: return@mapNotNull null, a.text(), category, author,
                cells.firstOrNull()?.text()?.takeUnless { route.section == Favorites }, member = member)
            Entry(topic.title, topic = topic, reply = url.number("spid")?.let { PostId.Reply(it) })
        }
        if (rows.isEmpty() && (root.selectFirst(rowSelector) != null || root.selectFirst("table") == null)) ForumParser.fail(doc)
        val selectedTabs = root.select(".k_fav_cate a[href]").filter {
            it.hasClass("k_fav_cate_on") || it.attr("aria-current") == "page"
        }
        val selected = selectedTabs.singleOrNull()?.attr("href")?.route("profile.php")
            ?.takeIf { it.only("action", "type") && it.parameters["action"] == "favor" }
        val active = selected?.parameters?.get("type")?.toLongOrNull()
        // The all-items page does not always mark a selected tab. Compare the total and every row ID.
        val total = root.select(".k_fav_sub").singleOrNull()?.let {
            Regex("""收藏主题\s*([0-9]+)\s*篇""").findAll(it.text()).singleOrNull()?.groupValues?.get(1)?.toIntOrNull()
        }
        val allItems = selectedTabs.isEmpty() || selected != null && "type" !in selected.parameters
        val intact = route.section == Favorites && total == rows.size &&
            root.selectFirst(".pages,.k_fav_pages") == null && root.select("table.k_fav_tbl").size == 1 &&
            doc.selectFirst(".error,.k_error,.k_msgbox,[role=alert],.k_flr_body,.k_msg_read_body") == null &&
            !root.invisible() && root.parents().none { it.invisible() } &&
            rows.distinctBy { it.topic?.ref?.id }.size == rows.size && root.select(rowSelector).size == rows.size &&
            root.select(rowSelector).zip(rows).all { (row, entry) ->
                row.select(titleSelector).size == 1 && !row.invisible() && row.parents().none { it.invisible() } &&
                    row.closest("table.k_fav_tbl") != null && row.select("input[name]").singleOrNull { it.attr("name") == "delid[]" }
                        ?.takeUnless { it.hasAttr("disabled") }?.attr("value") == entry.topic?.ref?.id?.toString()
            }
        val tabs = tabs(doc, route)
        val links = tabs.mapNotNull { (label, tab) -> tab.id?.let { it to label } }
        // The site places a separate destructive link beside each custom filter. It must
        // never become a route. Only omit its known shape for an existing positive tab.
        val anchors = root.select(".k_fav_cate a[href]").filterNot { a ->
            if (!a.hasClass("k_fav_catedel") || a.text() != "删除" || !a.hasAttr("onclick")) return@filterNot false
            val url = a.attr("href").route("profile.php") ?: return@filterNot false
            url.only("action", "job", "type") && url.parameters["action"] == "favor" && url.parameters["job"] == "deltype" &&
                links.any { it.first > 0 && it.first == url.number("type") }
        }
        val distinct = links.map { it.first }.distinct().size == links.size && links.map { it.second }.distinct().size == links.size &&
            anchors.size == tabs.size && anchors.all { !it.hasAttr("onclick") && !it.hasClass("k_fav_catedel") &&
                !it.invisible() && it.parents().none { p -> p.invisible() } && it.text().isNotBlank() }
        val options = root.select("form select[name=type]").singleOrNull { !it.hasAttr("disabled") }
            ?.select("option[value]")?.filterNot { it.hasAttr("disabled") }?.mapNotNull { option ->
                val id = option.attr("value").toLongOrNull()?.takeIf { it >= 0 && it.toString() == option.attr("value") }
                    ?: return@mapNotNull null
                val label = option.text()
                // R4-007/009. The forum's value=0 has neither text nor a label attribute.
                id to if (id == 0L && label.isEmpty() && !option.hasAttr("label") && option.children().isEmpty() &&
                    links.singleOrNull { it.first == 0L }?.second == "默认分类") "默认分类" else label
            }.orEmpty()
        val choices = links.toMap().takeIf { distinct && options.size == links.size && options.toMap() == it }.orEmpty()
        val category = route.id?.takeIf { id -> intact && distinct && (selectedTabs.isEmpty() || active == id) && links.any { it.first == id } }
        return CommunityPage(rows = rows, tabs = tabs, activeCategory = active,
            complete = intact && route.id == null && allItems, categoryPage = category, categoryChoices = choices)
    }

    private fun tabs(doc: Document, route: CommunityRoute): List<Pair<String, CommunityRoute>> {
        val (selector, path) = when (route.section) {
            Favorites -> ".k_fav_cate" to "profile.php"
            Rank -> ".kf_no11" to "kf_no1.php"
            Shared -> ".kshs_nav" to "kf_share.php"
            Help -> ".kfaq_nav" to "faq.php"
            Scores -> ".k_pf_tabs" to "kf_fw_1wkfb.php"
            else -> return emptyList()
        }
        return doc.select("$selector a[href]").mapNotNull { a ->
            val url = a.attr("href").route(path) ?: return@mapNotNull null
            val arg = url.parameters
            val to = when {
                route.section == Favorites && url.only("action", "type") && arg["action"] == "favor" ->
                    route.copy(id = arg["type"]?.let { if (it == "0") 0L else url.number("type") ?: return@mapNotNull null })
                route.section == Rank && url.only("no1") && arg["no1"] in ranks -> route.copy(selector = arg["no1"]!!)
                route.section == Help && url.only("id") -> route.copy(id = url.number("id") ?: return@mapNotNull null)
                route.section == Shared && url.only("ti", "new") && arg["ti"]?.matches(shareType) != false &&
                    arg["new"] in listOf(null, "1") -> route.copy(selector = arg["ti"].orEmpty(), newOnly = arg["new"] != null)
                route.section == Scores && url.only("ping") && (arg["ping"] == null || arg["ping"] in scores) ->
                    route.copy(selector = arg["ping"].orEmpty(), page = 1)
                else -> return@mapNotNull null
            }
            val prefix = if (to.newOnly) a.closest(".kshs_item")?.selectFirst("a")?.text().orEmpty() + " · " else ""
            prefix + a.text() to to
        }.distinctBy { it.second }
    }

    private fun info(doc: Document, route: CommunityRoute): CommunityPage {
        val tabs = tabs(doc, route)
        if (route.section == Help) {
            val body = doc.selectFirst(".kfaq_body") ?: ForumParser.fail(doc)
            return CommunityPage(rows = bodyBlocks(body).plainText().lines().filter { it.isNotBlank() }.map { Entry(it) }, tabs = tabs)
        }
        val rank = route.section == Rank
        val root = (if (rank) doc.select("table.kf_no11").lastOrNull() else doc.selectFirst(".k_pf")) ?: ForumParser.fail(doc)
        if (!rank) return scoreRecords(doc, root, route, tabs)
        val rows = root.select("tr").mapNotNull { tr ->
            val cells = tr.select("td").map { it.text() }
            if (cells.isEmpty() || cells.first() == "名次") return@mapNotNull null
            val member = tr.select("td").getOrNull(1)?.select("a[href]")?.mapNotNull { it.attr("href").memberRef() }?.distinct()?.singleOrNull()
            val target = member?.let { CommunityRoute(Member, it) }
            if (cells.size == 7) Entry("${cells[0]}   ${cells[1]}",
                listOf("神秘系数", "贡献属性", "KFB", "本月发帖", "综合等级").zip(cells.drop(2))
                    .joinToString(" · ") { "${it.first} ${it.second}" }, target = target)
            else Entry(cells.joinToString(" · "), target = target)
        }
        return CommunityPage(rows = rows, tabs = tabs)
    }
}
