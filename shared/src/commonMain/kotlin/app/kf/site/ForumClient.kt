package app.kf.site

import app.kf.domain.ForumFailure
import app.kf.domain.ForumPage
import app.kf.domain.PageKey
import app.kf.domain.Problem
import app.kf.domain.CommunityRoute
import app.kf.domain.CommunityPage
import app.kf.domain.Section
import app.kf.domain.Draft
import app.kf.domain.Extras
import app.kf.domain.Operation
import app.kf.domain.Target
import app.kf.domain.Receipt
import app.kf.domain.TopicRef
import app.kf.domain.PostId
import app.kf.domain.PostLink
import app.kf.domain.SearchCursor
import app.kf.domain.amountAtMost
import app.kf.domain.isPositiveAmount
import app.kf.domain.plainText
import io.ktor.http.content.OutgoingContent
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.Parameters
import kotlinx.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class ForumClient(
    private val session: Session,
    private val persist: suspend (ByteArray) -> Unit,
    private val http: HttpClient = HttpClient {
        followRedirects = false
        install(HttpTimeout) {
            connectTimeoutMillis = 12_000
            requestTimeoutMillis = 25_000
        }
    },
) : AutoCloseable {
    private val access = Mutex()
    private var owner: Long? = null
    private val searches = linkedMapOf<SearchCursor, String>()

    private fun rememberResult(number: Int, address: String): SearchCursor {
        if (searches.size >= 12) searches.remove(searches.keys.first())
        return SearchCursor(number).also { searches[it] = address }
    }

    internal class Login(val home: ForumPage.Home, val uid: Long?)

    fun bindOwner(uid: Long?) { if (owner != uid) searches.clear(); owner = uid }
    val viewer get() = owner
    private var icons: Pair<String, Map<Int, String>>? = null

    suspend fun emoticons(folder: String): Map<Int, String> = withContext(Dispatchers.Default) {
        access.withLock {
            if (owner == null) throw ForumFailure(Problem.UnknownOwner)
            icons?.takeIf { it.first == folder }?.second ?: request(ROOT + FACE_INDEX) { parseEmoticons(folder, it) }
                .also { icons = folder to it }
        }
    }

    /** Resolve the site's page locator without handing redirects (or credentials) to the engine. */
    suspend fun resolveReply(topic: TopicRef, post: PostId.Reply): PageKey.Read = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (post.id <= 0 || topic.id <= 0 || !topic.locator.matches(locatorPattern)) throw ForumFailure(Problem.Changed)
            val first = PageKey.Read(topic)
            request(first.address() + "&spid=${post.id}", redirect = { location ->
                val url = location.route("read.php")
                url?.readKey()?.takeIf { it.topic == topic && "page" in url.parameters &&
                    (url.fragment.isEmpty() || url.fragment == "pid${post.id}" || url.fragment == post.id.toString()) }
            }) { html ->
                val doc = verifiedDocument(html, uid)
                val result = ForumParser.parse(first, html) as ForumPage.Reading
                if (result.posts.none { it.id == post } || result.previous != null || doc.selectFirst(".pages") != null) ForumParser.fail(doc)
                first
            }
        }
    }

    suspend fun community(route: CommunityRoute): CommunityPage = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            val address = if (route.section == Section.GameHelp) {
                request(CommunityRoute(Section.Game).address()) { gameHelpLink(verifiedDocument(it, uid)) }
            } else if (route.section == Section.Mentions) {
                // The menu target contains the current name. Keep it out of routes and snapshots.
                request(INDEX) { html ->
                    val doc = verifiedDocument(html, uid)
                    doc.select(".topmenuo a[href]").singleOrNull { it.text().contains("被@记录") }
                        ?.attr("href")?.route("guanjianci.php")?.takeIf { it.only("gjc") && !it.parameters["gjc"].isNullOrBlank() }
                        ?.toString() ?: ForumParser.fail(doc)
                }
            } else route.address()
            val result = request(address) { CommunityPages.parse(route, it, uid) }
            persist(session.encode())
            result
        }
    }

    suspend fun login(user: String, password: String): Login = withContext(Dispatchers.Default) {
        access.withLock {
            val form = request(LOGIN) { ForumParser.form(it, user, password) }
            request(LOGIN, FormDataContent(form), LOGIN, parse = ForumParser::requireLoginResult)
            authenticatedHome()
        }
    }

    suspend fun verifyLegacySession(): Login = withContext(Dispatchers.Default) {
        access.withLock { authenticatedHome() }
    }

    private suspend fun authenticatedHome(): Login = request(INDEX) { html ->
        val page = ForumParser.parse(PageKey.Home, html) { owner = it }
        Login(page as ForumPage.Home, owner)
    }

    suspend fun fetch(key: PageKey): ForumPage = withContext(Dispatchers.Default) {
        access.withLock {
            val page = request(key.address()) { html ->
                ForumParser.parse(key, html) { observed ->
                    if (owner != null && observed != null && observed != owner) throw ForumFailure(Problem.Expired)
                    if (owner != null && observed == null && key == PageKey.Home) throw ForumFailure(Problem.Changed)
                }
            }
            persist(session.encode())
            page
        }
    }

    suspend fun prepare(target: Target, cursor: SearchCursor? = null): Prepared = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (target.operation == Operation.MoreSearch) {
                val address = searches[cursor]?.takeIf { cursor?.page == target.page } ?: throw ForumFailure(Problem.FormChanged)
                return@withLock Prepared(app.kf.domain.EditorDefaults(Draft(target), notice = "读取第 ${target.page} 页，可能继续计费。"),
                    INDEX, address, emptyMap(), getAction = true).bind(this@ForumClient)
            }
            if (target.operation == Operation.Edit && target.member?.uid != uid) throw ForumFailure(Problem.Denied)
            val ready = fetchForm(target, uid)
            persist(session.encode())
            ready.bind(this@ForumClient)
        }
    }

    private suspend fun fetchForm(target: Target, uid: Long): Prepared {
        val source = WriteForms.source(target)
        val url = if (target.operation == Operation.Dispute) request(source) {
            scoreDetailAddress(verifiedDocument(it, uid), target)
        } else source
        return request(url) { WriteForms.prepare(target, it, uid) }
    }

    suspend fun submit(prepared: Prepared, draft: Draft, extras: Extras): Receipt = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            prepared.checkIssuer(this@ForumClient)
            if (draft.target != prepared.defaults.draft.target || draft.pending) throw ForumFailure(Problem.FormChanged)
            val op = draft.target.operation
            if ((op.needsConsent || extras.packet.isNotBlank()) && !extras.accepted) throw ForumFailure(Problem.FormChanged)
            if (op == Operation.MoreSearch && prepared.refreshNeeded()) return@withLock Receipt.Rejected(Problem.FormChanged)
            val form = if (prepared.refreshNeeded() || op.needsConsent && !op.search || op in setOf(Operation.Profile, Operation.Edit,
                    Operation.DeleteMail, Operation.Folder, Operation.Move, Operation.Unfavorite, Operation.Block) ||
                draft.resource != null || extras.packet.isNotBlank()) {
                try {
                    val charge = prepared.defaults.cost
                    if (op == Operation.Buy || extras.packet.isNotBlank() || charge != null) {
                        val cost = charge?.value ?: prepared.defaults.price?.toString() ?: extras.packet
                        if (!cost.isPositiveAmount()) return@withLock Receipt.Rejected(Problem.FormChanged)
                        val unit = charge?.unit ?: if (op == Operation.Buy) "KFB" else "贡献"
                        val amount = if (unit == "普通盒子") request(CommunityRoute(Section.Inventory).address()) {
                            boxCount(verifiedDocument(it, uid), 1).toString()
                        } else request(CommunityRoute(Section.Bank).address()) { verifiedDocument(it, uid).bankBalances()[unit] }
                        if (amount == null || !amountAtMost(cost, amount)) return@withLock Receipt.Rejected(Problem.Denied, "可用余额不足，未提交。")
                    }
                    val fresh = fetchForm(draft.target, uid)
                    prepared.replaceWith(fresh)
                } catch (e: ForumFailure) {
                    if (e.problem == Problem.Expired) throw e
                    return@withLock Receipt.Rejected(e.problem, "提交前复核失败，未发出操作。请重新读取表单。")
                }
            } else prepared
            // Only a saved sent copy can be independently verified. Never open received messages here.
            val sentBefore = if (op == Operation.Mail && draft.saveCopy) {
                try { sentCopies(uid).takeIf { it.complete }?.rows?.mapNotNull { it.target?.id }?.toSet() }
                catch (e: ForumFailure) {
                    if (e.problem == Problem.Expired) throw e
                    return@withLock Receipt.Rejected(e.problem, "无法核实发件箱，尚未发送。请检查站点状态。")
                }
            } else null
            val send = form.consume(draft, extras)
            if (op == Operation.MoreSearch) {
                val key = searches.keys.firstOrNull { it.page == draft.target.page && searches[it] == send.address }
                    ?: throw ForumFailure(Problem.FormChanged)
                searches.remove(key)
            }
            var returned: PostLink? = null
            val result = try {
                request(send.address, send.body, prepared.source, mutation = true, redirect = { location ->
                    if (op.post) returned = location.writeDestination(draft)
                    val first = if (op.search && op != Operation.MoreSearch) location.resultAddress(1) else null
                    if (first != null) Receipt.Results(CommunityPage(detail = "论坛返回了结果入口，请核对费用后打开。",
                        searchNext = rememberResult(1, first))) else Receipt.Unknown
                }) { html ->
                    WriteForms.receipt(op, html, uid, draft.target.page, send.address.takeIf { op == Operation.MoreSearch },
                        ::rememberResult) { location -> returned = location.writeDestination(draft) }
                }
            } catch (e: ForumFailure) {
                return@withLock when (e.problem) {
                    Problem.Expired -> throw e
                    Problem.Denied, Problem.Busy -> Receipt.Rejected(e.problem)
                    else -> Receipt.Unknown
                }
            }
            if (result is Receipt.Results) persist(session.encode())
            if (result != Receipt.Unknown) return@withLock result
            // After crossing the network boundary even a malformed verification page means unknown.
            try {
                val verified = confirmState(draft, extras, uid, returned, sentBefore)
                persist(session.encode())
                if (verified) Receipt.Confirmed else Receipt.Unknown
            } catch (e: ForumFailure) {
                if (e.problem == Problem.Expired) throw e
                Receipt.Unknown
            }
        }
    }

    private suspend fun sentCopies(uid: Long): CommunityPage {
        val route = CommunityRoute(Section.Outbox)
        return request(route.address()) { CommunityPages.parse(route, it, uid) }
    }

    private suspend fun confirmState(draft: Draft, extras: Extras, uid: Long, returned: PostLink?, sentBefore: Set<Long>?): Boolean {
        val target = draft.target
        val op = target.operation
        suspend fun communityPage(route: CommunityRoute) = request(route.address()) { CommunityPages.parse(route, it, uid) }
        return when (op) {
            Operation.New, Operation.Reply, Operation.Quote, Operation.Edit -> {
                val key = returned?.page ?: return false
                val page = request(key.address()) { html ->
                    ForumParser.parse(key, html) { seen ->
                        if (seen == null) throw ForumFailure(Problem.Changed)
                        if (seen != uid) throw ForumFailure(Problem.Expired)
                    } as ForumPage.Reading
                }
                if (target.board == null || page.controls.replyBoard != target.board) return false
                val post = page.posts.singleOrNull { it.id == returned.post && it.authorId == uid } ?: return false
                val text = post.content.plainText().trim()
                // Only compare text that round-trips without interpreting markup or attachment IDs.
                text.isNotEmpty() && text == draft.body.trim() && draft.files == 0 && extras.packet.isBlank() &&
                    (op != Operation.New && !(op == Operation.Edit && returned.post == PostId.Original) || page.title == draft.title)
            }
            Operation.Folder, Operation.Move, Operation.Favorite, Operation.Unfavorite -> {
                val category = if (op == Operation.Move) draft.category.toLongOrNull() ?: return false else null
                val favorites = communityPage(CommunityRoute(Section.Favorites, id = category))
                val present = favorites.rows.any { it.topic?.ref?.id == target.topic?.id }
                when (op) {
                    Operation.Favorite -> present
                    Operation.Move -> present && favorites.activeCategory == category
                    Operation.Folder -> favorites.tabs.any { it.first == draft.title.trim() && (it.second.id ?: 0) > 0 }
                    else -> favorites.complete && !present
                }
            }
            Operation.Mail -> {
                if (sentBefore == null || draft.recipient.isBlank() || draft.body.isBlank()) return false
                val newCopy = sentCopies(uid).rows.singleOrNull { entry ->
                    entry.target?.id != null && entry.target.id !in sentBefore && entry.title == draft.title &&
                        entry.correspondent == draft.recipient && (target.member == null || target.member.uid == entry.member?.uid)
                }?.target ?: return false
                if (newCopy.section != Section.Message || newCopy.selector != "readsnd") return false
                val copy = communityPage(newCopy)
                copy.title == draft.title && copy.rows.singleOrNull()?.title?.trim() == draft.body.trim()
            }
            Operation.DeleteMail -> {
                val box = communityPage(CommunityRoute(target.box ?: return false))
                box.complete && box.rows.none { it.target?.id == target.message }
            }
            Operation.Block, Operation.Profile -> {
                if (extras.uploads.isNotEmpty() || extras.newPassword.isNotEmpty()) return false
                val after = request(WriteForms.source(target)) { WriteForms.prepare(target, it, uid).defaults }
                after.draft.body == draft.body && (op == Operation.Block || after.extras.let {
                    it.email == extras.email && it.topics == extras.topics && it.posts == extras.posts &&
                        it.width == extras.width && it.height == extras.height
                })
            }
            else -> false
        }
    }

    private suspend fun <T> request(address: String, body: OutgoingContent? = null, referer: String = ROOT,
                                    mutation: Boolean = false, redirect: ((String) -> T?)? = null, parse: (String) -> T): T {
        session.awaitRequestSlot()
        val response = try {
            http.request(address) {
                header(HttpHeaders.Accept, "text/html")
                // Keep the site representation consistent across native targets.
                header(HttpHeaders.UserAgent, "KFReader/0.1 (Kotlin Multiplatform)")
                header(HttpHeaders.Referrer, referer)
                session.header().takeIf { it.isNotEmpty() }?.let { header(HttpHeaders.Cookie, it) }
                if (body != null) {
                    method = HttpMethod.Post
                    header(HttpHeaders.Origin, ROOT.dropLast(1))
                    setBody(body)
                }
            }
        } catch (e: IOException) {
            currentCoroutineContext().ensureActive()
            throw ForumFailure(Problem.Offline)
        }
        when (response.status.value) {
            200 -> Unit
            401 -> throw ForumFailure(Problem.Expired)
            403 -> throw ForumFailure(Problem.Denied)
            429 -> throw ForumFailure(Problem.Busy)
            in 500..599 -> throw ForumFailure(if (mutation) Problem.Unexpected else Problem.Busy)
            in 300..399 -> {
                val location = response.headers.getAll(HttpHeaders.Location)?.singleOrNull() ?: throw ForumFailure(Problem.Changed)
                if (location.route("login.php") != null) throw ForumFailure(Problem.Expired)
                if (response.status.value == 302 || response.status.value == 303) redirect?.invoke(location)?.let { return it }
                throw ForumFailure(Problem.Changed)
            }
            else -> throw ForumFailure(Problem.Changed)
        }
        // A rejected page must not mutate even the in-memory credentials used by the next request.
        val result = parse(response.bodyAsText())
        currentCoroutineContext().ensureActive()
        if (!mutation || result is Receipt.Results || result == Receipt.Confirmed) {
            session.receive(response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        }
        return result
    }

    override fun close() { searches.clear(); http.close() }
}
