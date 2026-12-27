package app.kf.site

import app.kf.domain.*
import app.kf.domain.Target
import app.kf.domain.Operation.*
import com.fleeksoft.ksoup.Ksoup
import com.fleeksoft.ksoup.nodes.Document
import com.fleeksoft.ksoup.nodes.Element
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.forms.MultiPartFormDataContent
import io.ktor.client.request.forms.formData
import io.ktor.http.*
import io.ktor.http.content.OutgoingContent
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** A capability bound to one freshly validated same-origin document. Never serialized or logged. */
internal class Prepared internal constructor(
    val defaults: EditorDefaults, val source: String, private val destination: String?,
    private val fields: Map<String, String>, private val multipart: Boolean = false,
    private val getAction: Boolean = false, private val keep: List<String> = emptyList(),
    private val issued: TimeMark = TimeSource.Monotonic.markNow(),
    val dailyReward: Boolean = false,
    private val attachmentFields: Map<String, String> = emptyMap(),
) {
    private var used = false
    private var issuer: ForumClient? = null
    private var account: Long? = null
    var verifiedPost: PostLink? = null
    var attemptId: String? = null
    var currentOnly = false
    var replyCheck: ReplyCheck? = null
    var editCheck: EditCheck? = null
    var independentCheck: ReplyCheck? = null
    var faces: FaceProof? = null
    var mailCheck: MailCheck? = null
    var trackingProof: String? = null
    var verifiedPage: ForumPage.Reading? = null
    var partial: String? = null
    var attachmentIds: List<Long> = emptyList()
    var dispatched = false
    var verifiedFavorites: CommunityPage? = null
    var verifiedMove: app.kf.data.VerifiedMove? = null
    var moveInventory: CommunityPage? = null
    var moveBefore: String? = null
    var moveBinding: String? = null
    var verifiedMailbox: Pair<Section, CommunityPage>? = null
    fun points(editable: Map<String, String> = defaults.extras.points): Map<String, String> {
        checkForm(defaults.draft.target.operation == Allocate && editable.keys == defaults.pointLabels.keys)
        return editable + fields.filterKeys { it == "p" || it == "l" }
    }
    fun bind(client: ForumClient): Prepared {
        checkForm(issuer == null && client.viewer != null)
        issuer = client
        account = client.viewer
        return this
    }
    fun checkIssuer(client: ForumClient) = checkForm(issuer === client && account == client.viewer && !used)
    fun refreshNeeded() = issued.elapsedNow().inWholeSeconds >= 120
    fun replaceWith(new: Prepared): Prepared {
        checkForm(!used)
        used = true
        checkForm(new.source == source && keep == new.keep && attachmentFields == new.attachmentFields && dailyReward == new.dailyReward && new.defaults.let {
            defaults.draft == it.draft && defaults.categories == it.categories && defaults.extras == it.extras &&
                defaults.notice == it.notice && defaults.balances == it.balances && defaults.packet == it.packet &&
                defaults.attachments == it.attachments && defaults.topics == it.topics && defaults.posts == it.posts &&
                defaults.resourceDate == it.resourceDate && defaults.price == it.price && defaults.cost == it.cost && defaults.pointLabels == it.pointLabels &&
                defaults.smileRoot == it.smileRoot && defaults.removable == it.removable
        })
        return new
    }

    fun consume(draft: Draft, extra: Extras): Submission {
        val destination = destination ?: changed() // A display-only price never contains a payment URL.
        checkForm(!used && !draft.pending && draft.target == defaults.draft.target)
        used = true
        val op = draft.target.operation
        checkForm(!(op.needsConsent || extra.packet.isNotEmpty()) || extra.accepted)
        checkForm(extra.uploads.isEmpty() || defaults.attachments && draft.files == extra.uploads.size)
        if (getAction) return Submission(destination, null)
        val values = Parameters.build {
            fields.forEach { (key, value) -> append(key, value) }
            when (op) {
                Dispute -> {
                    checkForm(draft.body.isNotBlank())
                    append("pohno", "2")
                    append("ptext", draft.body)
                }
                Allocate -> {
                    checkForm(defaults.pointsError(extra.points) == null)
                    extra.points.forEach { (field, number) -> append(field, number) }
                }
                New, Reply, Edit, Quote -> {
                    checkForm((draft.body.isNotBlank() || draft.files > 0) && (op != New || draft.title.isNotBlank()))
                    checkForm(draft.postError(defaults) == null)
                    val details = draft.resource
                    if (details == null) {
                        // Editing a reply must preserve the site's single-space title verbatim.
                        val useDefault = (op == Reply || op == Quote) && draft.title.isBlank()
                        append("atc_title", if (useDefault) defaults.draft.title else draft.title)
                    } else {
                        append("atc_title", details.title(defaults.resourceDate ?: changed(), draft.title))
                        if (details.recent) append("diy_xinzuo", "1")
                    }
                    if (defaults.categories.isNotEmpty()) {
                        checkForm(draft.category in defaults.categories)
                        append("p_type", draft.category)
                    }
                    val words = draft.keywords.split(',').filter { it.isNotBlank() }
                    checkForm(words.size <= 5 && draft.keywords.length <= 75 && words.all { it.encodeToByteArray().size <= 16 })
                    append("diy_guanjianci", draft.keywords)
                    checkForm(draft.originals == defaults.draft.originals && defaults.removable.containsAll(draft.removed))
                    keep.filterNot { it.toLong() in draft.removed }.forEach { id ->
                        append("keep[]", id)
                        for (key in listOf("downrvrc[$id]", "attdesc[$id]")) attachmentFields[key]?.let { append(key, it) }
                    }
                    checkForm(draft.files == extra.uploads.size && draft.files <= 5 && (draft.files == 0 || defaults.attachments))
                    val body = draft.submittedBody()
                    for (n in 1..draft.files) {
                        append("atc_downrvrc$n", "0")
                        append("atc_desc$n", "")
                    }
                    checkForm(body.forumLength() <= 50000)
                    append("atc_content", body)
                    if (extra.packetEnabled || extra.packet.isNotBlank() || extra.count.isNotBlank()) {
                        checkForm(defaults.packet && op == New && extra.packet.isPositiveAmount() && extra.count.toIntOrNull() in 1..500)
                        append("packet_on", "1"); append("packet_mode", if (extra.random) "2" else "1")
                        append("packet_total", extra.packet); append("packet_cnt", extra.count)
                    }
                }
                Mail -> {
                    checkForm(draft.recipient.isNotBlank() && draft.recipient.length <= 100 && draft.title.isNotBlank() &&
                        draft.title.length <= 75 && draft.body.isNotBlank())
                    append("pwuser", draft.recipient); append("msg_title", draft.title); append("atc_content", draft.body)
                    if (draft.saveCopy) append("ifsave", keep.singleOrNull() ?: changed())
                }
                Block -> append("banidinfo", draft.body)
                Move -> { checkForm(draft.category in defaults.categories); append("type", draft.category) }
                Folder -> { checkForm(draft.title.isNotBlank() && draft.title.trim() !in keep); append("type", draft.title.trim()) }
                Profile -> {
                    checkForm(extra.topics in defaults.topics && extra.posts in defaults.posts &&
                        extra.email.isNotBlank() && extra.email.length <= 75 && extra.uploads.size <= 1)
                    checkForm(extra.passwordError() == null)
                    checkForm((extra.width.isEmpty() || extra.width.toIntOrNull() in 1..140) &&
                        (extra.height.isEmpty() || extra.height.toIntOrNull() in 1..200))
                    append("prohonor", draft.body); append("proemail", extra.email)
                    append("oldpwd", extra.oldPassword); append("propwd", extra.newPassword); append("check_pwd", extra.confirmPassword)
                    append("uploadurl[1]", extra.width); append("uploadurl[2]", extra.height)
                    append("t_num", extra.topics); append("p_num", extra.posts)
                }
                Search -> {
                    checkForm(draft.title.isNotBlank() || draft.recipient.isNotBlank())
                    append("keyword", draft.title); append("pwuser", draft.recipient)
                }
                Transfer, Withdraw -> {
                    checkForm(defaults.moneyError(draft, extra) == null)
                    if (op == Transfer) {
                        append("pwuser", draft.recipient); append("to_money", extra.amount); append("memo", draft.body)
                    } else {
                        append("btype", extra.accountType); append("drawmoney", extra.amount)
                    }
                }
                else -> Unit
            }
        }
        // The site explicitly uses a GET form here. Never store this address or pass it to an external viewer.
        if (op == Dispute) return Submission(destination + "?" + values.formUrlEncode(), null)
        val content = if (!multipart) FormDataContent(values) else MultiPartFormDataContent(formData {
            values.forEach { name, items -> items.forEach { append(name, it) } }
            extra.uploads.forEachIndexed { i, file ->
                val avatar = op == Profile
                val mime = when (file.extension) {
                    "jpg", "jpeg" -> "image/jpeg"
                    "gif" -> "image/gif"
                    "png" -> "image/png"
                    "torrent" -> { checkForm(!avatar); "application/x-bittorrent" }
                    else -> changed()
                }
                checkForm(file.bytes.size in 1..(if (avatar) 262144 else 1048576))
                val extension = file.wireExtension
                append(if (avatar) "upload" else "attachment_${i + 1}", file.bytes, Headers.build {
                    append(HttpHeaders.ContentType, mime)
                    append(HttpHeaders.ContentDisposition, "filename=\"file${i + 1}.$extension\"")
                })
            }
        })
        return Submission(destination, content)
    }
}

internal class Submission(val address: String, val body: OutgoingContent?)
private fun changed(): Nothing = throw ForumFailure(Problem.FormChanged)
private fun checkForm(valid: Boolean) { if (!valid) changed() }
private fun Element.field(name: String) = select("input[name],select[name],textarea[name]").singleOrNull {
    it.attr("name") == name && !it.hasAttr("disabled")
} ?: changed()
private fun Element.inputValue(name: String) = field(name).attr("value")
private fun Element.choices(name: String) = field(name).select("option[value]").filter {
    !it.hasAttr("disabled") && it.attr("value").all { c -> c in '0'..'9' } && it.attr("value").isNotEmpty()
}.associate { it.attr("value") to it.text() }
private fun Element.selected(name: String) = field(name).selectFirst("option[selected]")?.attr("value")
    ?: field(name).selectFirst("option")?.attr("value").orEmpty()

private fun Document.form(path: String, action: String? = null, select: (Element) -> Boolean = { true }): Element {
    val form = select("form[action]").filter { f ->
        val u = f.attr("action").route(path) ?: return@filter false
        val destination = if (path == "hack.php") u.only("H_name") && u.parameters["H_name"] == "bank"
            else u.only("action") && u.parameters["action"] == action
        f.attr("method").equals("post", true) && destination &&
            f.closest(".k_flr,.k_msg_read_body,.rightboxa") == null && select(f)
    }.singleOrNull() ?: ForumParser.fail(this, Problem.FormChanged)
    if (form.selectFirst("input[name*=captcha],input[name*=gdcode]") != null) throw ForumFailure(Problem.Verification)
    return form
}

private fun Element.preserved(allowed: Set<String>): Map<String, String> = buildMap {
    for (field in select("input[name]")) {
        if (field.attr("type").lowercase() !in setOf("hidden", "submit") || field.hasAttr("disabled")) continue
        val name = field.attr("name")
        checkForm(name in allowed && name !in this)
        put(name, field.attr("value"))
    }
}

// An existing attachment can carry a hidden permission and description. Only the
// free, unannotated pair belonging to this row may be returned with its keep[].
private fun Element.freeAttachmentFields(controls: List<Element>): Map<String, String> = buildMap {
    val fields = select("input[name]").filter { it.attr("name").startsWith("downrvrc[") || it.attr("name").startsWith("attdesc[") }
    if (fields.isEmpty()) return@buildMap
    checkForm(fields.size == controls.size * 2)
    for (control in controls) {
        val id = control.attr("value")
        val row = control.closest(".katt_row") ?: changed()
        checkForm(control.attr("type") == "checkbox" && control.hasAttr("checked"))
        for ((name, value) in listOf("downrvrc[$id]" to "0", "attdesc[$id]" to "")) {
            val field = fields.singleOrNull { it.attr("name") == name } ?: changed()
            checkForm(field.closest(".katt_row") == row && field.attr("type") == "hidden" && !field.hasAttr("disabled") &&
                field.hasAttr("value") && field.attr("value") == value)
            put(name, value)
        }
    }
}

internal object WriteForms {
    /** Called only for the rows present in a fully validated all-items inventory. */
    fun removalForms(html: String, uid: Long, topics: List<TopicRef>): Map<Long, Prepared> {
        if (topics.isEmpty()) return emptyMap()
        val doc = verifiedDocument(html, uid)
        val form = doc.form("profile.php", "favor") { it.selectFirst("input[type=radio][name=job][value=clear]") != null }
        val rows = form.select(".k_fav_r").groupBy { it.selectFirst(".k_fav_title a")?.attr("href")?.route("read.php")?.number("tid") }
        return topics.associate { topic ->
            val target = Target(Unfavorite, topic = topic)
            val row = rows[topic.id]?.singleOrNull() ?: changed()
            checkForm(row.inputValue("delid[]") == topic.id.toString())
            val source = source(target)
            topic.id to Prepared(EditorDefaults(Draft(target)), source, source,
                mapOf("job" to "clear", "delid[]" to topic.id.toString()))
        }
    }

    fun source(target: Target): String {
        val op = target.operation
        val tid = target.topic?.id
        val fid = target.board
        checkForm((tid == null || tid > 0 && target.topic.locator.matches(locatorPattern)) &&
            (fid == null || fid > 0) && (target.member == null || target.member.uid > 0) && target.page > 0)
        return when (op) {
            New -> "${ROOT}post.php?fid=${fid ?: changed()}"
            Reply -> "${ROOT}post.php?action=reply&fid=${fid ?: changed()}&tid=${tid ?: changed()}"
            Edit, Quote -> {
                val action = if (op == Quote) "quote" else "modify"
                val pid = target.post?.parameter ?: changed()
                checkForm(target.floor != null && target.floor >= 0)
                "${ROOT}post.php?action=$action&fid=${fid ?: changed()}&tid=${tid ?: changed()}&pid=$pid&article=${target.floor}"
            }
            Favorite, Promote, Recommend, Rate, Buy -> PageKey.Read(target.topic ?: changed(), target.page).address()
            Move, Folder, Unfavorite -> CommunityRoute(Section.Favorites).address()
            Mail -> "${ROOT}message.php?action=write" + (target.member?.let { "&touid=${it.uid}" } ?: "")
            Block -> CommunityRoute(Section.Banned).address()
            DeleteMail -> CommunityRoute(target.box?.takeIf { it in mailboxes } ?: changed(), page = target.page).address()
            Profile -> CommunityRoute(Section.Preferences).address()
            Search -> if (fid == null) INDEX else PageKey.Listing(fid).address()
            MoreSearch -> changed() // The server supplies the complete address, never replay the original query.
            ByMember -> CommunityRoute(Section.Member, target.member ?: changed()).address()
            Transfer, Withdraw -> CommunityRoute(Section.Bank).address()
            Dispute -> CommunityRoute(Section.Scores, page = target.page, selector = "4").address()
            else -> CommunityRoute(op.activity ?: changed()).address()
        }
    }

    fun prepare(target: Target, html: String, uid: Long): Prepared = prepare(target, verifiedDocument(html, uid), uid, html)

    fun quote(target: Target, title: String, price: Int, payment: String? = null): Prepared {
        checkForm(target.operation == Buy && title.isNotBlank() && price in 1..10000)
        val label = if (target.post == PostId.Original) "首楼" else "第 ${target.floor} 楼"
        return Prepared(EditorDefaults(Draft(target), notice = "$title · $label\n购买后可见本内容", price = price),
            source(target), payment, emptyMap(), getAction = true)
    }

    fun prepare(target: Target, doc: Document, uid: Long, html: String): Prepared {
        val source = source(target)
        val op = target.operation
        val blank = Draft(target)
        val tid = target.topic?.id
        if (op.activity != null) return prepareActivity(doc, target, source)
        if (op == Dispute) return prepareDispute(doc, target, source)
        if (op.money) {
            val transfer = op == Transfer
            val f = doc.form("hack.php") { it.closest(".k_bank_card") != null && it.attr("name") == if (transfer) "form3" else "form2" }
            val fields = f.preserved(setOf("action", "submit"))
            checkForm(fields["action"] == (if (transfer) "virement" else "draw") && fields["submit"] == (if (transfer) "确认转账" else "确认取款"))
            val rules = bankPage(doc).detail
            if (transfer) {
                f.field("pwuser"); f.field("memo"); f.field("to_money")
                checkForm("0.1 ~ 10" in rules && "目前免手续费" in rules && "最小 0.1，最大 10" in f.text())
            } else {
                f.field("drawmoney")
                checkForm(f.select("input[type=radio][name=btype]").filterNot { it.hasAttr("disabled") }.map { it.attr("value") } == listOf("1", "2"))
                checkForm("活期" in rules && "定期" in rules && "3 个月" in rules)
            }
            val balances = doc.bankBalances()
            val available = if (transfer) "可用 ${balances["贡献"]} 贡献" else "活期 ${balances["1"]} KFB · 定期 ${balances["2"]} KFB"
            return Prepared(EditorDefaults(blank, notice = "$available\n$rules", balances = balances), source, source, fields)
        }
        if (op.post) {
            val f = doc.form("post.php") { it.attr("name") == "FORM" }
            val structured = f.field("atc_title").attr("type") == "hidden"
            val date = if (structured) {
                checkForm(op == New && f.inputValue("diy_xinzuo") == "1" &&
                    listOf("wplx", "zytj", "yxqx", "zygs", "zigou", "zpmc").all { f.select("input#diy_title$it").size == 1 })
                doc.select("script").mapNotNull { script ->
                    val code = script.data().substringAfter("function titleyl(", "").substringBefore("function ")
                    if (!code.contains("diy_titlezpmc")) null else Regex("""biaotlr\s*=\s*"(\[[01][0-9]\.[0-3][0-9]])"""").find(code)?.groupValues?.get(1)
                }.singleOrNull() ?: changed()
            } else null
            val controls = f.select("input[name]").filter { it.attr("name") == "keep[]" }
            val keep = controls.map {
                checkForm(op == Edit && !it.hasAttr("disabled"))
                it.attr("value").takeIf { v -> (v.toLongOrNull() ?: 0) > 0 && v.toLong().toString() == v } ?: changed()
            }
            val original = keep.map { it.toLong() }
            checkForm(original.distinct().size == original.size)
            val attachmentFields = f.freeAttachmentFields(controls)
            val values = f.preserved(setOf("magicname", "magicid", "verify", "atc_autourl", "atc_usesign", "atc_convert",
                "atc_iconid", "step", "pid", "action", "fid", "tid", "article", "special", "Submit", "atc_title") + attachmentFields.keys) -
                attachmentFields.keys - "atc_title"
            val action = if (op == Edit) "modify" else op.name.lowercase()
            checkForm(f.attr("enctype") == "multipart/form-data" && values["action"] == action && values["step"] == "2" &&
                !values["verify"].isNullOrBlank() && values["fid"] == target.board.toString() && values["tid"] == (tid ?: 0).toString() &&
                values["pid"].orEmpty() == target.post?.parameter.orEmpty() && values["article"].orEmpty() == target.floor?.toString().orEmpty() &&
                values["special"] in listOf("0", "") && values["magicid"].isNullOrEmpty())
            if (op == Edit && target.member?.uid != uid) throw ForumFailure(Problem.Denied)
            val types = if (f.selectFirst("select[name=p_type]") != null) f.choices("p_type") else emptyMap()
            val input = blank.copy(title = f.inputValue("atc_title"), body = f.field("atc_content").wholeText(), resource = if (structured) ResourceTitle() else null,
                keywords = f.inputValue("diy_guanjianci"), category = if (types.isNotEmpty()) f.selected("p_type") else "")
            val defaults = EditorDefaults(input.copy(originals = original), types, packet = op == New && f.selectFirst("input[name=packet_on]") != null,
                removable = controls.filter { it.attr("type") == "checkbox" && it.hasAttr("checked") }.map { it.attr("value").toLong() }.toSet(),
                attachments = doc.selectFirst(".katt_row input[name=attachment_]") != null && f.selectFirst(".katt_box") != null,
                notice = doc.selectFirst(".ped_notice")?.text().orEmpty(), resourceDate = date, smileRoot = doc.smileRoot())
            return Prepared(defaults, source, ROOT + "post.php", values, multipart = true, keep = keep, attachmentFields = attachmentFields)
        }
        if (op == Mail || op == Block) {
            val f = doc.form("message.php")
            val fields = f.preserved(setOf("action", "step", "Submit"))
            checkForm(fields["step"] == "2" && fields["action"] == (if (op == Mail) "write" else "banned"))
            val draft = if (op == Mail) blank.copy(recipient = f.inputValue("pwuser"), title = f.inputValue("msg_title"),
                body = f.field("atc_content").wholeText())
            else blank.copy(body = f.field("banidinfo").wholeText())
            return Prepared(EditorDefaults(draft), source, ROOT + "message.php", fields,
                keep = if (op == Mail) listOf(f.inputValue("ifsave").ifEmpty { "on" }) else emptyList())
        }
        if (op == Profile) {
            val f = doc.form("profile.php", "modify") { it.attr("name") == "creator" }
            val values = f.preserved(setOf("prooicq", "promsn", "prohomepage", "propublicemail", "facetype", "proreceivemail",
                "tpskin", "editor", "timedf", "d_type", "time_f", "prosubmit", "step"))
            checkForm(values["step"] == "2" && f.attr("enctype") == "multipart/form-data")
            val extras = Extras(email = f.inputValue("proemail"), width = f.inputValue("uploadurl[1]"), height = f.inputValue("uploadurl[2]"),
                topics = f.selected("t_num"), posts = f.selected("p_num"))
            return Prepared(EditorDefaults(blank.copy(body = f.inputValue("prohonor")), attachments = true, extras = extras,
                topics = f.choices("t_num"), posts = f.choices("p_num")), source, source, values, multipart = true)
        }
        if (op == Folder || op == Unfavorite || op == Move) {
            val f = doc.form("profile.php", "favor") { it.selectFirst(if (op == Folder) "input[value=addtype]" else "input[type=radio][name=job]") != null }
            if (op == Folder) {
                f.field("type")
                val names = doc.select(".k_fav_cate a[href]").map { it.text() }
                return Prepared(EditorDefaults(blank, notice = "已有分类 · " + names.joinToString("、")), source, source,
                    mapOf("job" to "addtype"), keep = names)
            }
            val job = if (op == Move) "change" else "clear"
            val row = f.select(".k_fav_r").singleOrNull { it.selectFirst(".k_fav_title a")?.attr("href")?.route("read.php")?.number("tid") == tid }
                ?: changed()
            checkForm(tid != null && row.field("delid[]").attr("value") == tid.toString() && f.selectFirst("input[name=job][value=$job]") != null)
            val inventory = if (op == Move) CommunityPages.parse(CommunityRoute(Section.Favorites), html, uid) else null
            val choices = if (inventory == null) emptyMap() else f.choices("type").mapValues { (id, label) ->
                if (id == "0" && label.isEmpty()) inventory.categoryChoices[0L] ?: changed() else label
            }
            return Prepared(EditorDefaults(blank, choices,
                notice = row.selectFirst(".k_fav_title a")?.text() ?: changed()), source, source,
                mapOf("job" to job, "delid[]" to tid.toString())).also { it.moveInventory = inventory }
        }
        if (op == DeleteMail) {
            val f = doc.form("message.php") { it.selectFirst("input[name=action][value=del]") != null }
            val section = target.box ?: changed()
            val box = mailboxes[section] ?: changed()
            checkForm(f.inputValue("towhere") == box && target.message != null)
            val row = f.select(".k_msg_tbl tr").singleOrNull { row ->
                row.selectFirst(".tl a")?.attr("href")?.route("message.php")?.number("mid") == target.message &&
                    row.field("delid[]").attr("value") == target.message.toString()
            } ?: changed()
            val title = CommunityPages.parse(CommunityRoute(section, page = target.page), html, uid).rows.singleOrNull {
                it.target?.id == target.message
            }?.title ?: changed()
            checkForm(row.selectFirst(".tl a")?.text()?.ifBlank { "无标题" } == title)
            return Prepared(EditorDefaults(blank, notice = section.title + " · " + title), source, ROOT + "message.php",
                mapOf("towhere" to box, "action" to "del", "delid[]" to target.message.toString()))
        }
        if (op == Search) {
            val f = doc.form("search.php") { if (target.board == null) it.closest(".k_thhead_search") == null else it.closest(".k_thhead_search") != null }
            checkForm(!f.invisible() && f.parents().none { it.invisible() } && f.closest("blockquote,.signature,.k_tt_box") == null)
            f.requireFreeSearch()
            f.closest(".k_thhead_search")?.requireFreeSearch()
            doc.select(".k_msgbox_txt,.k_search_tip,.k_search_cost").filter { it.closest("blockquote,.k_flr,.rightboxa") == null }
                .forEach { it.requireFreeSearch() }
            val fields = f.preserved(setOf("step", "method", "sch_area", "s_type", "f_fid", "orderway", "asc", "submit"))
            checkForm(fields["step"] == "2" && fields["f_fid"] == (target.board?.toString() ?: "all"))
            f.field("keyword"); f.field("pwuser")
            return Prepared(EditorDefaults(blank), source, ROOT + "search.php", fields)
        }
        if (op == ByMember) {
            val member = target.member ?: changed()
            val profile = CommunityPages.member(doc, member)
            checkForm(profile.searchableMember == member)
            (doc.select(".k_prf_ops a[href]").singleOrNull { it.attr("href").route("search.php")?.number("authorid") == member.uid } ?: changed()).requireFreeSearch()
            val url = doc.select(".k_prf_ops a[href]").mapNotNull { it.attr("href").route("search.php") }.singleOrNull {
                it.only("authorid") && it.number("authorid") == member.uid
            } ?: changed()
            return Prepared(EditorDefaults(blank, notice = "查询用户 · ${profile.title}"), source, url.toString(), emptyMap(), getAction = true)
        }
        val topic = target.topic ?: changed()
        val title = doc.selectFirst("h1.k_head_title")?.text().orEmpty()
        if (op == Buy) {
            val pid = target.post ?: changed()
            val floor = doc.select(".k_flr").singleOrNull { it.attr("id").postId() == pid } ?: changed()
            checkForm(floor.matchesPurchase(target))
            val (price, link) = floor.sale(topic, pid) ?: changed()
            return quote(target, title, price, link.toString())
        }
        if (op == Rate) return Prepared(EditorDefaults(blank, notice = "$title\n站点提示评分可能获得奖励，此入口可能立即产生记录，尚未核实后续页面。"),
            source, doc.ratingLink(topic)?.toString() ?: changed(), emptyMap(), getAction = true)
        if (op == Favorite) return Prepared(EditorDefaults(blank, notice = title), source, doc.favoriteLink(topic)?.toString() ?: changed(), emptyMap(), getAction = true)
        if (op == Promote) {
            val safe = doc.select("input#safeid[type=hidden]").singleOrNull() ?: changed()
            checkForm(safe.closest(".k_flr_body") == null && safe.attr("value").isNotBlank() && doc.topicControls(topic).promote &&
                doc.select("input#tui_tid").singleOrNull()?.attr("value") == topic.id.toString())
            val code = doc.select("script").filter { it.closest(".k_flr,.rightboxa") == null }.mapNotNull {
                it.data().substringAfter("function read_tui()", "").substringBefore("function ").takeIf { value -> value.isNotEmpty() }
            }.singleOrNull()?.filterNot(Char::isWhitespace) ?: changed()
            checkForm("url:\"diy_read_tui.php\"" in code && "type:\"POST\"" in code &&
                "data:\"tid=\"+$(\"#tui_tid\").val()+\"&safeid=\"+$(\"#safeid\").val()" in code)
            return Prepared(EditorDefaults(blank, notice = title), source, ROOT + "diy_read_tui.php", mapOf("tid" to topic.id.toString(), "safeid" to safe.attr("value")))
        }
        checkForm(op == Recommend)
        val floor = doc.select(".k_flr").singleOrNull { it.attr("id").postId() == target.post } ?: changed()
        val post = target.post ?: changed()
        val link = floor.recommendButton(topic, post) ?: changed()
        val safe = doc.select("script").filter { it.closest(".k_flr") == null }.mapNotNull { script ->
            val code = script.data().substringAfter("function cztzyx(tid,pid)", "").substringBefore("function ").filterNot(Char::isWhitespace)
            if ("url:\"diy_read_cztz.php\"" !in code || "type:\"POST\"" !in code) null else
                Regex("""data:"tid="\+tid\+"&pid="\+pid\+"&safeid=([a-zA-Z0-9_-]{1,128})"[,}]""")
                    .findAll(code).singleOrNull()?.groupValues?.get(1)
        }.singleOrNull() ?: changed()
        return Prepared(EditorDefaults(blank, notice = "$title · ${target.floor} 楼\n" + link.attr("title")), source, ROOT + "diy_read_cztz.php",
            mapOf("tid" to topic.id.toString(), "pid" to post.parameter, "safeid" to safe))
    }

    /** An HTTP 200, a redirect or an echoed message is never enough evidence of a successful write. */
    fun receipt(op: Operation, html: String, uid: Long, destination: (String) -> Unit = {}, direct: DirectContext? = null,
                trace: ReceiptTrace? = null, attachments: (List<Long>) -> Unit = {}): Receipt {
        val doc = Ksoup.parse(html)
        if (doc.selectFirst("form[name=login]") != null) {
            trace?.record(Signal.Guest)
            throw ForumFailure(Problem.Expired)
        }
        val owner = ForumParser.owner(doc)
        trace?.record(when (owner) { null -> Signal.Guest; uid -> Signal.Owner; else -> Signal.WrongOwner })
        if (owner != null && owner != uid) throw ForumFailure(Problem.Expired)
        if ('\uFFFD' in html || doc.selectFirst(".k_flr_body, .k_msg_read_body, textarea") != null) return Receipt.Unknown
        // The standalone response to the authenticated write form has no account menu.
        // Both links and the entire visible template must agree. Never follow the inbox link.
        if (op == Mail && doc.standaloneNotice("message.php?action=receivebox", "1") == "操作完成") return Receipt.Accepted
        if (op == Claim && direct?.matches(op, uid) == true && direct.claim(doc, html)) return Receipt.Confirmed
        if (op == Equip && direct?.matches(op, uid) == true && direct.equip(html)) return Receipt.Confirmed
        if (op.post) {
            // A malformed destination cannot authenticate a receipt or trigger an immediate read.
            for (refresh in doc.select("meta[http-equiv]").filter { it.attr("http-equiv").equals("refresh", true) }) {
                trace?.record(Signal.Meta)
                destination(refreshUrl.matchEntire(refresh.attr("content").trim())?.groupValues?.get(1).orEmpty())
            }
        }
        val boxes = doc.select(".k_msgbox .k_msgbox_txt")
        if (boxes.size > 1 || doc.select(".k_msgbox").size > 1) return Receipt.Unknown
        val box = boxes.singleOrNull()
        if (box != null && (box.closest(".k_flr,.rightboxa,.k_msg_read,blockquote,form,.signature,.ad,.advertisement,aside,.topmenuo,.nickname,.k_flr_name") != null ||
                box.children().isNotEmpty() || box.invisible() || box.parents().any { it.invisible() } ||
                box.closest(".k_msgbox")?.text() != box.text() || doc.selectFirst(".error,.k_error,[role=alert]") != null)) return Receipt.Unknown
        val text = (box?.text() ?: doc.text()).trim()
        if (text.length > 400 || (box == null && doc.body().children().isNotEmpty())) return Receipt.Unknown
        if (box != null && owner == uid && doc.select(".k_msgbox").size == 1) {
            val notice = text.trimEnd('。', '！', '!')
            if (op == Mail && notice in setOf("短消息发送成功", "消息发送成功", "私信发送成功", "短消息已发送")) return Receipt.Accepted
            if (op == Buy && notice in setOf("购买成功", "购买帖子成功")) return Receipt.Paid
            if (op.post && notice in setOf("帖子已提交，等待审核", "回复已提交，等待审核", "发帖成功，请等待审核")) return Receipt.Moderated
        }
        val published = when (op) {
            New -> setOf("发帖成功", "发表成功")
            Quote, Reply -> setOf("回复成功")
            Edit -> setOf("编辑成功", "修改成功")
            else -> emptySet()
        }
        if (box != null && owner == uid && text.trimEnd('。', '！', '!') in published) {
            fun malformed(): Receipt {
                trace?.record(Signal.InvalidIds)
                return Receipt.Unknown
            }
            val ids = doc.select(".k_msgbox [data-aid]").map { node ->
                if (node.invisible() || node.parents().any { it.invisible() }) return malformed()
                node.attr("data-aid").toLongOrNull()?.takeIf { it > 0 } ?: return malformed()
            }
            if (ids.distinct().size != ids.size) return malformed()
            trace?.record(if (ids.isEmpty()) Signal.MissingIds else Signal.ValidIds)
            attachments(ids)
            doc.select(".k_msgbox a[href]").mapNotNull { a -> a.attr("href").takeIf { it.route("read.php") != null } }
                .distinct().forEach { trace?.record(Signal.Link); destination(it) }
            return Receipt.Confirmed
        }
        // Mixed responses (e.g. a successful post followed by an error) must not release a lock.
        return when (text.trimEnd('。', '！', '!', '.')) {
            "验证码错误", "验证码不正确", "安全验证", "请完成安全验证" -> Receipt.Rejected(Problem.Verification)
            "无权操作", "权限不足", "没有权限", "无权访问" -> Receipt.Rejected(Problem.Denied)
            "操作过于频繁", "访问过于频繁", "操作频繁", "操作过于频繁，请稍后再试" -> Receipt.Rejected(Problem.Busy)
            "积分不足", "贡献不足", "余额不足", "KFB不足", "KFB 不足" -> Receipt.Rejected(Problem.Denied, "站点提示余额不足")
            "标题不能为空", "内容过短", "没有选择主题分类", "附件过大", "附件格式不允许" -> Receipt.Rejected(Problem.FormChanged, text)
            "用户不存在", "收件人不存在" -> Receipt.Rejected(Problem.Denied, "站点未找到目标用户。")
            else -> {
                if (box != null) trace?.record(Signal.UnknownBox)
                Receipt.Unknown
            }
        }
    }
}

private val refreshUrl = Regex("""[0-9]{1,3}\s*;\s*url\s*=\s*['"]?([^\s'"<>]+)['"]?""", RegexOption.IGNORE_CASE)

// A non-numeric last-page link can constrain the post ID. Never dispatch it as a read URL.
internal fun String.lastPageHint(target: Target): PostLink? = route("read.php")
    ?.takeIf { it.parameters["page"] == "e" }?.boundDestination(target, lastPage = true)

private fun Url.boundDestination(target: Target, lastPage: Boolean = false): PostLink? {
    val topic = target.topic ?: return null
    val keys = parameters.names()
    if (!topic.locator.matches(locatorPattern) ||
        keys.any { it !in setOf("tid", "sf", "page", "fpage", "toread") || parameters.getAll(it)?.size != 1 } ||
        number("tid") != topic.id || "sf" in keys && parameters["sf"] != topic.locator ||
        !lastPage && "page" in keys && number("page") != target.page.toLong() ||
        "fpage" in keys && parameters["fpage"] != "0" && number("fpage") == null || !parameters["toread"].isNullOrEmpty()) return null
    val id = if (fragment == "a" || fragment.isEmpty()) null else fragment.postId() ?: "pid$fragment".postId() ?: return null
    if (lastPage && target.operation in setOf(Reply, Quote)) {
        if (id != null && id !is PostId.Reply) return null
        return PostLink(PageKey.Read(topic), id)
    }
    if (target.operation != Edit || target.page < 1 || target.post == null || target.floor == null || id != null && id != target.post) return null
    return PostLink(PageKey.Read(topic, target.page), id)
}

internal fun String.writeDestination(draft: Draft): PostLink? {
    val target = draft.target
    val url = route("read.php") ?: return null
    if (target.operation == Edit && (draft.files > 0 || draft.keepsOriginalsOnly)) return url.boundDestination(target)
    val page = url.readKey() ?: run {
        // A reply receipt may identify the thread without carrying a usable navigation URL.
        // Only the already authenticated topic can supply the locator for a read-only check.
        val topic = target.topic ?: return null
        val fields = url.parameters
        if (target.operation !in setOf(Reply, Quote) || !topic.locator.matches(locatorPattern) ||
            url.fragment.isBlank() || fields.names().any { it !in setOf("tid", "page") || fields.getAll(it)?.size != 1 } ||
            url.number("tid") != topic.id) return null
        val number = if ("page" in fields) url.number("page")?.takeIf { it <= Int.MAX_VALUE }?.toInt() ?: return null else 1
        PageKey.Read(topic, number, explicitFirst = number == 1 && "page" in fields)
    }
    val anchor = url.fragment
    val id = if (anchor.isBlank() || anchor == "a") null else (anchor.postId() ?: "pid$anchor".postId() ?: return null)
    if (target.operation == New) {
        if (page.page != 1 || id != null && id != PostId.Original) return null
        return PostLink(page, PostId.Original)
    }
    if (page.topic.id != target.topic?.id || (target.operation == Edit && id != target.post) ||
        (target.operation != Edit && id != null && id !is PostId.Reply)) return null
    return PostLink(page, id)
}
