package app.kf.site

import app.kf.data.Evidence
import app.kf.data.Attempt
import app.kf.data.ResultState
import app.kf.data.moveDigest
import app.kf.data.evidence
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
import app.kf.domain.ReplyCheck
import app.kf.domain.EditCheck
import app.kf.domain.keepsOriginalsOnly
import app.kf.domain.TopicRef
import app.kf.domain.PostId
import app.kf.domain.PostLink
import app.kf.domain.SearchCursor
import app.kf.domain.ForumQuery
import app.kf.domain.FaceProof
import kotlin.time.TimeSource
import kotlin.time.Duration.Companion.seconds
import app.kf.domain.amountAtMost
import app.kf.domain.isPositiveAmount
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
import kotlinx.coroutines.withContext

/** Offline measurements receive only phase durations, never routes or account data. */
internal enum class RequestPhase { Queue, Throttle, Network, Parse, Persist }

internal fun interface ReadPermit {
    suspend fun reserve()
    fun handedOff() {}
}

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
    private val observe: ((RequestPhase, Long) -> Unit)? = null,
) : AutoCloseable {
    private inline fun <T> measure(phase: RequestPhase, work: () -> T): T {
        val report = observe ?: return work()
        val start = TimeSource.Monotonic.markNow()
        try { return work() } finally { report(phase, start.elapsedNow().inWholeNanoseconds) }
    }

    private class Queue(private val observe: ((RequestPhase, Long) -> Unit)?) {
        private val mutex = Mutex()
        suspend inline fun <T> withLock(block: () -> T): T {
            val start = observe?.let { TimeSource.Monotonic.markNow() }
            mutex.lock()
            try {
                if (start != null) observe?.invoke(RequestPhase.Queue, start.elapsedNow().inWholeNanoseconds)
                return block()
            } finally { mutex.unlock() }
        }
    }
    val trace = ReceiptTrace()
    private val access = Queue(observe)
    internal var persistLimits: (suspend (ReadLimits) -> Unit)? = null
    private suspend fun saveSession() = measure(RequestPhase.Persist) { persist(session.encode(includeLimits = persistLimits == null)) }
    private var owner: Long? = null
    private class ResultLink(val query: ForumQuery, val address: String)
    private val searches = linkedMapOf<SearchCursor, ResultLink>()
    private var bookmark: Prepared? = null
    private val prices = linkedMapOf<Target, Prepared>()
    private var blockedUntil = TimeSource.Monotonic.markNow()
    internal var recoveryRows: () -> List<app.kf.data.Attempt> = { emptyList() }
    internal var publicationRows: () -> List<Attempt> = { recoveryRows() }
    internal var observedReading: suspend (List<Resolution>) -> Unit = {}
    internal val limits get() = session.limits
    internal val now get() = session.now
    internal val cooldown get() = limits.value.delayAt(now)
    internal var limitsUnavailable = false
    internal val automaticPaused get() = limitsUnavailable || limits.value.challenge || cooldown > 0
    // Connectivity is a platform observation. A failed HTTP exchange alone cannot establish it.
    internal val disconnected = kotlinx.coroutines.flow.MutableStateFlow(false)
    internal val transportRetryAt = kotlinx.coroutines.flow.MutableStateFlow(0L)

    private suspend fun checkAutomatic(uid: Long?) {
        currentCoroutineContext().ensureActive()
        if (uid == null || uid != owner) throw ForumFailure(Problem.UnknownOwner)
        if (automaticPaused) throw ForumFailure(Problem.Busy)
    }

    private suspend fun restrict(next: ReadLimits) {
        if (next == limits.value) return
        limits.value = next
        // A storage failure must not replace the result of a mutation already dispatched.
        if (owner != null) try {
            persistLimits?.invoke(next) ?: saveSession()
        } catch (_: Exception) { currentCoroutineContext().ensureActive() }
    }

    /** Issue at most one query. A continuation is a capability for one result set, never a new POST. */
    suspend fun search(query: ForumQuery, cursor: SearchCursor? = null): CommunityPage = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (blockedUntil.hasNotPassedNow()) throw ForumFailure(Problem.Busy, (-blockedUntil.elapsedNow().inWholeSeconds).toInt() + 1)
            val page = cursor?.page ?: 1
            fun checkScope(address: String): Boolean {
                val link = address.route("search.php") ?: throw ForumFailure(Problem.Changed)
                if (link.number("sid") != null && (link.parameters["seekfid"] != (query.board?.toString() ?: "all") ||
                        link.parameters["keyword"] != query.keyword)) throw ForumFailure(Problem.Changed)
                return link.number("sid") != null && link.parameters["seekfid"] == "all" &&
                    query.member == null && query.board == null && query.author.isEmpty() && link.parameters["keyword"] == query.keyword
            }
            fun remember(number: Int, address: String): SearchCursor {
                val known = checkScope(address)
                if (searches.size >= 12) searches.remove(searches.keys.first())
                return SearchCursor(number, known).also { searches[it] = ResultLink(query, address) }
            }
            fun throttled(e: ForumFailure): Nothing {
                if (e.problem == Problem.Busy && e.waitSeconds != null) blockedUntil = TimeSource.Monotonic.markNow() + e.waitSeconds.seconds
                throw e
            }
            val source: String
            val send = if (cursor == null) {
                if (query.member == null && query.keyword.isBlank() && query.author.isBlank() ||
                    query.keyword.length > 120 || query.author.length > 100) throw ForumFailure(Problem.SearchInvalid)
                val target = query.member?.let { Target(Operation.ByMember, member = it) } ?: Target(Operation.Search, board = query.board)
                val form = try { session.takeSearch(uid, target) ?: fetchForm(target, uid) } catch (e: ForumFailure) { throttled(e) }
                source = form.source
                form.consume(Draft(target, title = query.keyword, recipient = query.author), Extras())
            } else {
                val link = searches[cursor]?.takeIf { it.query == query } ?: throw ForumFailure(Problem.SearchExpired)
                source = INDEX
                Submission(link.address, null)
            }
            fun parse(html: String, previous: String?): CommunityPage {
                val doc = verifiedDocument(html, uid)
                if (doc.selectFirst(".k_flr_body,.k_msg_read_body,textarea") != null) ForumParser.fail(doc)
                return searchResults(doc, page, previous, ::remember) ?: ForumParser.fail(doc)
            }
            try {
                var redirectTo: String? = null
                val result = request(send.address, send.body, source, redirect = { url ->
                    if (cursor != null) throw ForumFailure(Problem.SearchExpired)
                    redirectTo = url?.resultAddress(1)?.also { checkScope(it) } ?: throw ForumFailure(Problem.Changed)
                    CommunityPage()
                }) { parse(it, send.address.takeIf { cursor != null }) }
                val loaded = redirectTo?.let { url -> request(url) { parse(it, url) } } ?: result
                currentCoroutineContext().ensureActive()
                if (owner != uid) throw ForumFailure(Problem.Expired)
                if (cursor != null) searches.remove(cursor)
                saveSession()
                loaded
            } catch (e: ForumFailure) { throttled(e) }
        }
    }

    internal class Login(val home: ForumPage.Home, val uid: Long?)

    fun bindOwner(uid: Long?) {
        if (owner != uid) {
            trace.clear()
            if (owner != null) limits.value = ReadLimits()
            owner?.let { session.rememberSearch(it, null) }
            searches.clear()
            bookmark = null
            prices.clear()
            icons = null
            blockedUntil = TimeSource.Monotonic.markNow()
        }
        owner = uid
    }
    val viewer get() = owner
    private var icons: Pair<String, Map<Int, String>>? = null
    internal fun cachedFaces(root: String) = icons?.takeIf { it.first == root }

    suspend fun emoticons(folder: String): Map<Int, String> = withContext(Dispatchers.Default) {
        access.withLock {
            if (owner == null) throw ForumFailure(Problem.UnknownOwner)
            faceTable(folder)
        }
    }

    private suspend fun faceTable(folder: String, reserve: ReadPermit? = null): Map<Int, String> {
        if (!folder.matches(Regex("[0-9]{10}"))) throw ForumFailure(Problem.Changed)
        return icons?.takeIf { it.first == folder }?.second ?: request(ROOT + FACE_INDEX, reserve = reserve, signal = Signal.Table) { parseEmoticons(folder, it) }
            .also { icons = folder to it }
    }

    internal suspend fun recoverFaces(folder: String, uid: Long, reserve: ReadPermit) = withContext(Dispatchers.Default) {
        access.withLock {
            if (uid != owner) throw ForumFailure(Problem.UnknownOwner)
            if (automaticPaused) throw ForumFailure(Problem.Busy)
            folder to faceTable(folder, reserve)
        }
    }

    /** Resolve the site's page locator without handing redirects (or credentials) to the engine. */
    suspend fun resolveReply(topic: TopicRef, post: PostId.Reply): PageKey.Read = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (post.id <= 0 || topic.id <= 0 || !topic.locator.matches(locatorPattern)) throw ForumFailure(Problem.Changed)
            val first = PageKey.Read(topic)
            request(first.address() + "&spid=${post.id}", redirect = { location ->
                val url = location?.route("read.php")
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

    suspend fun community(route: CommunityRoute, automatic: Boolean = false,
                          reserve: ReadPermit? = null): CommunityPage = withContext(Dispatchers.Default) {
        access.withLock {
            if (automatic) {
                val favorites = route == CommunityRoute(Section.Favorites, id = route.id) && (route.id ?: 0) >= 0
                val dailyStatus = route == CommunityRoute(Section.Growth) && reserve != null
                if (automaticPaused || !favorites && !dailyStatus && route != CommunityRoute(Section.Tracking) && route != CommunityRoute(Section.Game))
                    throw ForumFailure(Problem.Busy)
            }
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
            val result = request(address, reserve = reserve, automatic = automatic) { CommunityPages.parse(route, it, uid) }
            if (uid == owner && !automaticPaused) transportRetryAt.value = 0
            saveSession()
            result
        }
    }

    suspend fun login(user: String, password: String): Login = withContext(Dispatchers.Default) {
        access.withLock {
            val form = request(LOGIN) { ForumParser.form(it, user, password) }
            if (cooldown > 0) throw ForumFailure(Problem.Busy)
            request(LOGIN, FormDataContent(form), LOGIN, parse = ForumParser::requireLoginResult)
            if (cooldown > 0) throw ForumFailure(Problem.Busy)
            val current = owner
            val login = authenticatedHome()
            if (login.uid != null && (current == null || login.uid == current)) {
                restrict(limits.value.copy(challenge = false))
            }
            login
        }
    }

    suspend fun verifyLegacySession(): Login = withContext(Dispatchers.Default) {
        access.withLock { authenticatedHome() }
    }

    private fun controls(key: PageKey, html: String): (com.fleeksoft.ksoup.nodes.Document, Long) -> Unit = { doc, uid ->
        if (owner == uid) {
            fun form(target: Target) = try { WriteForms.prepare(target, doc, uid, html) } catch (_: ForumFailure) { null }
            when (key) {
                PageKey.Home, is PageKey.Listing -> {
                    val target = Target(Operation.Search, board = (key as? PageKey.Listing)?.boardId)
                    session.rememberSearch(uid, if (doc.selectFirst("form[action*=search.php]") == null) null else form(target))
                }
                is PageKey.Read -> if (doc.selectFirst(".k_head_acts") != null) {
                    bookmark = form(Target(Operation.Favorite, topic = key.topic, page = key.page))?.bind(this@ForumClient)
                }
            }
        }
    }

    private suspend fun authenticatedHome(): Login = request(INDEX) { html ->
        val page = ForumParser.parse(PageKey.Home, html, controls(PageKey.Home, html)) {
            if (owner != null && owner != it) throw ForumFailure(Problem.Expired)
            bindOwner(it)
        }
        Login(page as ForumPage.Home, owner)
    }

    suspend fun fetch(key: PageKey): ForumPage = fetchPage(key, false)

    suspend fun recoverReading(key: PageKey.Read, reserve: ReadPermit = ReadPermit {}) = fetchPage(key, true, reserve) as ForumPage.Reading

    private suspend fun fetchPage(key: PageKey, automatic: Boolean, reserve: ReadPermit? = null): ForumPage = withContext(Dispatchers.Default) {
        var matches = emptyList<Resolution>()
        access.withLock {
            if (automatic && automaticPaused) throw ForumFailure(Problem.Busy)
            if (key is PageKey.Read) {
                prices.keys.removeAll { it.topic?.id == key.topic.id && it.page == key.page }
                if (bookmark?.defaults?.draft?.target?.topic?.id == key.topic.id) bookmark = null
            }
            var verifiedOwner: Long? = null
            val read = when {
                automatic -> Signal.Recovery
                currentCoroutineContext()[app.kf.data.Prefetch.Key] != null -> Signal.Prefetch
                else -> Signal.Page
            }
            val page = request(key.address(), reserve = reserve, signal = read) { html ->
                val result = ForumParser.parse(key, html, controls(key, html)) { observed ->
                    trace.record(when (observed) { null -> Signal.Guest; owner -> Signal.Owner; else -> Signal.WrongOwner })
                    if (owner != null && observed != null && observed != owner) throw ForumFailure(Problem.Expired)
                    if (owner != null && observed == null && key == PageKey.Home) throw ForumFailure(Problem.Changed)
                    verifiedOwner = observed
                }
                val uid = verifiedOwner
                if (result is ForumPage.Reading && uid != null && uid == owner) {
                    matches = matchReading(recoveryRows(), result, uid, html, icons, publicationRows(), trace)
                } else if (automatic) throw ForumFailure(Problem.Changed)
                result
            }
            if (verifiedOwner != null && verifiedOwner == owner && !automaticPaused) transportRetryAt.value = 0
            saveSession()
            if (key is PageKey.Read && page is ForumPage.Reading && !page.title.isNullOrBlank() && verifiedOwner != null && verifiedOwner == owner) {
                for (post in page.posts) {
                    val amount = post.controls.price ?: continue
                    val target = Target(Operation.Buy, page.controls.replyBoard, key.topic, post.member,
                        post.id ?: continue, post.number ?: continue, page = key.page)
                    if (prices.size >= 12) prices.remove(prices.keys.first())
                    prices[target] = WriteForms.quote(target, page.title, amount).bind(this@ForumClient)
                }
            }
            page
        }.also { if (matches.isNotEmpty()) observedReading(matches) }
    }

    suspend fun prepare(target: Target): Prepared = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (target.operation.search) throw ForumFailure(Problem.FormChanged)
            if (target.operation == Operation.Edit && target.member?.uid != uid) throw ForumFailure(Problem.Denied)
            if (target.operation == Operation.Buy) prices.remove(target)?.takeUnless { it.refreshNeeded() }?.let { return@withLock it }
            val ready = fetchForm(target, uid)
            saveSession()
            ready.bind(this@ForumClient)
        }
    }

    private suspend fun fetchForm(target: Target, uid: Long): Prepared {
        val source = WriteForms.source(target)
        val url = if (target.operation == Operation.Dispute) request(source) {
            scoreDetailAddress(verifiedDocument(it, uid), target)
        } else source
        return request(url, signal = Signal.Form) { WriteForms.prepare(target, it, uid) }
    }

    private suspend fun beforeMove(fresh: Prepared, draft: Draft, uid: Long, salt: String): String? {
        val all = fresh.moveInventory ?: throw ForumFailure(Problem.FormChanged)
        val topic = draft.target.topic?.id ?: throw ForumFailure(Problem.FormChanged)
        val to = draft.category.toLongOrNull() ?: throw ForumFailure(Problem.FormChanged)
        if (!all.complete || topic !in all.topicIds) throw ForumFailure(Problem.FormChanged)
        if (all.categoryChoices.size !in 2..7) return null
        // A previously verified destination only chooses a prospective source. Check both
        // live pages before the write, without searching through all of the user's folders.
        val previous = publicationRows().firstOrNull { it.target.operation == Operation.Move &&
            it.target.topic?.id == topic && it.state == ResultState.Satisfied }
        val known = previous?.let { prior -> all.categoryChoices.keys.singleOrNull { id ->
            id != to && moveDigest(prior.id, id, all.categoryChoices.getValue(id)) == prior.digest
        } }
        val from = known ?: when {
            to == 0L -> all.categoryChoices.keys.singleOrNull { it != to } ?: return null
            all.topicIds.size == 1 -> 0L
            else -> return null
        }
        suspend fun category(id: Long): CommunityPage {
            val route = CommunityRoute(Section.Favorites, id = id)
            val page = request(route.address(), automatic = true) { CommunityPages.parse(route, it, uid) }
            if (page.categoryPage != id || page.categoryChoices != all.categoryChoices) throw ForumFailure(Problem.FormChanged)
            return page
        }
        val before = category(to).topicIds
        if (topic in before || !all.topicIds.containsAll(before)) throw ForumFailure(Problem.FormChanged)
        if (before != all.topicIds - topic) return null
        if (category(from).topicIds != setOf(topic)) {
            if (all.categoryChoices.size > 2) return null
            throw ForumFailure(Problem.FormChanged)
        }
        return all.inverseMoveBinding(uid, salt, topic, to, from)
    }

    internal class Inventory(val page: CommunityPage, val removals: Map<Long, Prepared>)

    /** A complete inventory already contains the removal controls. Do not retain the HTML. */
    suspend fun inventory(remove: List<TopicRef> = emptyList()): Inventory = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            val route = CommunityRoute(Section.Favorites)
            val snapshot = request(route.address(), automatic = true, signal = Signal.Favorites) { html ->
                val page = CommunityPages.parse(route, html, uid)
                val members = page.rows.mapNotNull { it.topic?.ref?.id }.toSet()
                val actions = if (!page.complete) emptyMap() else WriteForms.removalForms(html, uid, remove.filter { it.id in members })
                    .mapValues { it.value.bind(this@ForumClient) }
                Inventory(page, actions)
            }
            saveSession()
            snapshot
        }
    }

    /** A positive short response only permits continuing this batch. Membership always comes from the list. */
    suspend fun changeBookmark(topic: TopicRef, add: Boolean, removal: Prepared?, beforeSend: suspend (Draft) -> Unit = {},
                               stopped: () -> Boolean): Boolean =
        withContext(Dispatchers.Default) {
            access.withLock {
                val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
                if (stopped()) return@withLock false
                checkAutomatic(uid)
                val form = if (add) {
                    val cached = bookmark?.takeIf { !it.refreshNeeded() && it.defaults.draft.target.topic == topic }
                    if (cached != null) bookmark = null
                    cached ?: fetchForm(Target(Operation.Favorite, topic = topic), uid).bind(this@ForumClient)
                } else removal?.takeUnless { it.refreshNeeded() } ?: throw ForumFailure(Problem.FormChanged)
                form.checkIssuer(this@ForumClient)
                val draft = form.defaults.draft
                val op = draft.target.operation
                if (draft.target.topic != topic || op != (if (add) Operation.Favorite else Operation.Unfavorite))
                    throw ForumFailure(Problem.FormChanged)
                val send = form.consume(draft, Extras())
                measure(RequestPhase.Throttle) { session.awaitRequestSlot() }
                checkAutomatic(uid)
                if (stopped()) return@withLock false
                beforeSend(draft)
                currentCoroutineContext().ensureActive()
                request(send.address, send.body, form.source, mutation = true, reserved = true, automatic = true, redirect = { false }) { html ->
                    val result = WriteForms.receipt(op, html, uid)
                    if (result is Receipt.Rejected) throw ForumFailure(result.problem)
                    val response = html.trim().trimEnd('。', '！', '!')
                    if (add) response == "收藏成功" || html.contains("</center>", ignoreCase = true) &&
                        com.fleeksoft.ksoup.Ksoup.parse(html).standaloneNotice("profile.php?action=favor", "3") == "帖子收藏成功"
                    else response in setOf("取消收藏成功", "移除收藏成功")
                }
            }
        }

    suspend fun checkPurchase(target: Target, price: Int? = null): ForumPage.Reading? = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            if (target.operation != Operation.Buy) throw ForumFailure(Problem.FormChanged)
            request(WriteForms.source(target), automatic = true) { purchasedPage(it, uid, target, price) }
        }
    }

    private suspend fun readForWrite(key: PageKey.Read, uid: Long, automatic: Boolean = false,
                                     signal: Signal = Signal.Immediate): ForumPage.Reading =
        request(key.address(), automatic = automatic, signal = signal) { html ->
            ForumParser.parse(key, html) { seen ->
                trace.record(when (seen) { null -> Signal.Guest; uid -> Signal.Owner; else -> Signal.WrongOwner })
                if (seen == null) throw ForumFailure(Problem.Changed)
                if (seen != uid) throw ForumFailure(Problem.Expired)
            } as ForumPage.Reading
        }

    private suspend fun tail(topic: TopicRef, uid: Long): ForumPage.Reading {
        val first = readForWrite(PageKey.Read(topic), uid, signal = Signal.Baseline)
        val last = first.last ?: first.links.maxByOrNull { it.page }
        return if (last != null && last.page > 1) readForWrite(last, uid, automatic = true, signal = Signal.Baseline) else first
    }

    /** Only a validated receipt (or a lost response) can supply a read-only recovery target. */
    private fun replyCheck(before: ForumPage.Reading, uid: Long, returned: PostLink?, extras: Extras,
                           prepared: Prepared, smileRoot: String?): ReplyCheck? {
        val edge = before.source ?: return null
        val last = before.posts.mapNotNull { it.id as? PostId.Reply }.maxByOrNull { it.id }
            ?: if (before.posts.any { it.id == PostId.Original }) PostId.Original else return null
        val expected = returned?.post as? PostId.Reply
        // An omitted page is not an explicit page-one link, even with a precise post ID.
        val unpaged = returned?.page?.let { it.page == 1 && !it.explicitFirst } == true
        val start = if (unpaged) edge else returned?.page ?: edge
        val adjacent = expected == null && start.page != edge.page
        if (expected == null && (before.links.any { it.page > edge.page } || adjacent && start.page != edge.page + 1)) return null
        if (expected != null && last is PostId.Reply && expected.id <= last.id) return null
        return ReplyCheck(uid, if (adjacent) edge else start, last, expected, adjacent,
            extras.uploads.map { it.extension }, prepared.attachmentIds, smileRoot, unpagedPost = unpaged && expected != null)
    }

    suspend fun checkReply(draft: Draft, check: ReplyCheck, proof: FaceProof? = null, id: String? = null): MatchedPost? = withContext(Dispatchers.Default) {
        access.withLock {
            if (owner != check.viewer) throw ForumFailure(Problem.UnknownOwner)
            findReply(draft, check, proof, id)
        }
    }

    private suspend fun findReply(draft: Draft, check: ReplyCheck, proof: FaceProof?, id: String?): MatchedPost? {
        val target = draft.target
        val key = check.page
        val uid = check.viewer
        val high = (check.last as? PostId.Reply)?.id ?: 0L
        if (target.operation != Operation.Reply && target.operation != Operation.Quote || target.board == null ||
            key.topic.id != target.topic?.id || key.page < 1 || !key.topic.locator.matches(locatorPattern) ||
            draft.files != check.extensions.size || check.expected != null && check.expected.id <= high) return null
        val first = readForWrite(key, uid, automatic = true)
        if (first.controls.replyBoard != target.board || owner != uid) return null
        val pages = mutableListOf(first)
        if (check.expected == null || check.unpagedPost && first.posts.none { it.id == check.expected }) {
            if (!check.canContinueFrom(first)) return null
            val next = first.next
            if (check.requireNext && next == null) return null
            if (next != null) {
                if (next.topic.id != key.topic.id || next.page != key.page + 1) return null
                val other = readForWrite(next, uid, automatic = true)
                if (other.controls.replyBoard != target.board || owner != uid) return null
                pages.add(other)
            }
            val end = pages.last()
            if (end.next != null || end.links.any { it.page > (end.source?.page ?: 0) }) return null
        }
        val faces = proof?.validated(check.smileRoot) ?: check.smileRoot?.let { faceTable(it) { checkAutomatic(uid) } }.orEmpty()
        if (owner != uid) throw ForumFailure(Problem.Expired)
        val row = Attempt(id.orEmpty(), target, draft, replyCheck = check, faces = proof)
        return matchReply(row, pages, uid, check.smileRoot?.let { it to faces }, publicationRows(), trace)?.reply
    }

    suspend fun submit(prepared: Prepared, draft: Draft, extras: Extras,
                       received: suspend (Receipt) -> Unit = {},
                       beforeSend: suspend () -> Unit = {}): Receipt = withContext(Dispatchers.Default) {
        access.withLock {
            val uid = owner ?: throw ForumFailure(Problem.UnknownOwner)
            prepared.checkIssuer(this@ForumClient)
            if (draft.target != prepared.defaults.draft.target || draft.pending) throw ForumFailure(Problem.FormChanged)
            val op = draft.target.operation
            if ((op.needsConsent || extras.packet.isNotBlank()) && !extras.accepted) throw ForumFailure(Problem.FormChanged)
            if (op.evidence == Evidence.Query) throw ForumFailure(Problem.FormChanged)
            if (automaticPaused) throw ForumFailure(if (limits.value.challenge) Problem.Verification else Problem.Busy)
            if (op == Operation.Buy || op.post) prices.keys.removeAll { it.topic?.id == draft.target.topic?.id }
            val form = if (prepared.refreshNeeded() || op.needsConsent || op in setOf(Operation.Profile, Operation.Edit,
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
                    prepared.replaceWith(fresh).also {
                        if (op == Operation.Move) {
                            val salt = prepared.attemptId.orEmpty()
                            prepared.moveBefore = beforeMove(fresh, draft, uid, salt)
                            prepared.moveBinding = fresh.moveInventory?.inventoryBinding(uid, salt, requireNotNull(draft.target.topic).id, draft.category.toLong())
                        }
                    }
                } catch (e: ForumFailure) {
                    if (e.problem == Problem.Expired) throw e
                    return@withLock Receipt.Rejected(e.problem, if (op == Operation.Buy) "价格或购买条件已变化，未付款。" else "条件已变化，操作未发出。")
                }
            } else prepared
            // Tracking shows outgoing records without storing a sent copy or accessing a received message.
            val sentBefore = if (op == Operation.Mail) {
                try { outgoing(uid, draft.saveCopy).takeIf { it.complete || it.trackingHead } }
                catch (e: ForumFailure) {
                    if (e.problem == Problem.Expired) throw e
                    if (!draft.saveCopy && e.problem == Problem.Changed) null
                    else return@withLock Receipt.Rejected(e.problem, "无法核对发送记录，尚未发送。请检查站点状态。")
                }
            } else null
            val reply = op == Operation.Reply || op == Operation.Quote
            if (sentBefore != null && !draft.saveCopy) prepared.mailCheck = app.kf.domain.MailCheck(uid,
                sentBefore.rows.mapNotNull { it.target?.id }, sentBefore.complete)
            val before = if (reply) try {
                val page = tail(draft.target.topic ?: throw ForumFailure(Problem.FormChanged), uid)
                if (page.controls.replyBoard != draft.target.board) return@withLock Receipt.Rejected(Problem.FormChanged)
                page
            } catch (e: ForumFailure) {
                if (e.problem == Problem.Expired) throw e
                return@withLock Receipt.Rejected(e.problem, "无法核实原主题，回复尚未发送。")
            } else null
            val send = form.consume(draft, extras)
            if (op == Operation.Edit && draft == form.defaults.draft && extras.uploads.isEmpty())
                return@withLock Receipt.Rejected(Problem.FormChanged, "内容没有变化，未提交编辑。")
            if (op.post && draft.body.contains("[s:", true)) form.defaults.smileRoot?.let { root ->
                val ids = draft.faceIds()
                if (ids.isNotEmpty()) {
                    val table = faceTable(root)
                    if (!table.keys.containsAll(ids)) return@withLock Receipt.Rejected(Problem.Changed, "未能核实表情编号，尚未发送。")
                    prepared.faces = FaceProof(root, table.filterKeys { it in ids })
                }
            }
            measure(RequestPhase.Throttle) { session.awaitRequestSlot() }
            currentCoroutineContext().ensureActive()
            if (owner != uid) throw ForumFailure(Problem.Expired)
            checkAutomatic(uid)
            fun replyAt(link: PostLink?) = before?.let { replyCheck(it, uid, link, extras, prepared,
                prepared.defaults.smileRoot?.takeIf { draft.body.contains("[s:", true) }) }
            prepared.replyCheck = replyAt(null)
            if (op == Operation.Edit && (draft.files > 0 || draft.keepsOriginalsOnly))
                prepared.editCheck = EditCheck(extras.uploads.map { it.extension })
            measure(RequestPhase.Persist) { beforeSend() }
            currentCoroutineContext().ensureActive()
            if (owner != uid) throw ForumFailure(Problem.UnknownOwner)
            prepared.dispatched = true
            var returned: PostLink? = null
            var invalidDestination = false
            var destinations = 0
            var missingLocation = false
            var hint: PostLink? = null
            fun destination(location: String?) {
                if (!op.post) return
                destinations++
                val next = location?.writeDestination(draft)
                missingLocation = location == ""
                if (missingLocation) trace.record(Signal.NoLocation)
                hint = if (next == null && (before != null || prepared.editCheck != null)) location?.lastPageHint(draft.target) else null
                val link = next ?: hint
                if (link != null) {
                    trace.record(if (link.post == null) Signal.NoAnchor else Signal.Anchor)
                    trace.record(when {
                        hint != null -> Signal.LastHint
                        location?.substringBefore('#')?.contains("page=") == true -> Signal.HasPage
                        else -> Signal.NoPage
                    })
                }
                if (next == null || returned != null && returned != next) invalidDestination = true
                returned = next
            }
            val signal = when (op) {
                Operation.Edit -> Signal.SubmitEdit
                Operation.Reply, Operation.Quote -> Signal.SubmitReply
                else -> null
            }
            val result = try {
                request(send.address, send.body, prepared.source, mutation = true, reserved = true, signal = signal, redirect = { location ->
                    trace.record(Signal.Location)
                    destination(location)
                    Receipt.Unknown
                }) { html ->
                    if (owner != uid) throw ForumFailure(Problem.Expired)
                    WriteForms.receipt(op, html, uid, ::destination, DirectContext(uid, draft, form, send), trace) { prepared.attachmentIds = it }
                }
            } catch (e: ForumFailure) {
                when (e.problem) {
                    Problem.Expired -> throw e
                    Problem.Denied, Problem.Busy -> Receipt.Rejected(e.problem)
                    else -> Receipt.Unknown
                }
            }
            if (signal != null) trace.record(when (result) {
                Receipt.Confirmed -> Signal.Confirmed
                is Receipt.Rejected -> Signal.Denied
                Receipt.Moderated -> Signal.Review
                else -> Signal.Unknown
            })
            // A single non-conflicting hint adds no evidence. Use the authenticated receipt and
            // pre-dispatch page only. In particular never dispatch the site's page=e URL.
            val genericSuccess = result == Receipt.Confirmed && destinations == 1 && hint != null
            if (invalidDestination && !genericSuccess || returned != null && result is Receipt.Rejected) {
                if (hint == null || destinations != 1 || result != Receipt.Unknown) trace.record(Signal.Conflict)
                // An unusable redirect supplies no evidence. Keep only the independently verified
                // pre-send boundary for a later read. Never relax a specific or conflicting claim.
                val independent = destinations == 1 && returned == null && result == Receipt.Unknown
                if (independent) prepared.independentCheck = if (hint?.post != null) replyAt(hint) else prepared.replyCheck
                prepared.replyCheck = null
                // A keep-only edit can verify current content at its pre-dispatch target.
                // Ignore the redirect entirely. It proves neither acceptance nor attachment ownership.
                val originalOnly = draft.keepsOriginalsOnly && draft.independentEditBody(prepared.faces?.used.orEmpty())
                if (!independent || !missingLocation && hint == null && !originalOnly) prepared.editCheck = null
                return@withLock Receipt.Unknown
            }
            prepared.replyCheck = replyAt(returned ?: hint)
            prepared.currentOnly = op == Operation.Move || op == Operation.Edit && result != Receipt.Confirmed
            var fallback = result
            if (result == Receipt.Confirmed && op.post) {
                prepared.editCheck?.let { pending ->
                    val independent = draft.independentEditBody(prepared.faces?.used.orEmpty())
                    val bound = pending.copy(issued = prepared.attachmentIds, receipt = true, awaitingBody = independent)
                    if (!bound.validFor(draft)) {
                        trace.record(Signal.InvalidIds)
                        prepared.editCheck = null
                        return@withLock Receipt.Unknown
                    }
                    prepared.editCheck = bound
                    // A pure upload has no independently confirmed text. Checkpoint IDs before reading.
                    if (!independent) fallback = Receipt.Unknown
                }
                if (fallback == Receipt.Confirmed && (draft.files > 0 || draft.originals.isNotEmpty() || extras.packet.isNotBlank()))
                    prepared.partial = (if (op == Operation.Edit) "已收到编辑回执，" else "正文已发表，") + listOfNotNull(
                    "附件仍未核实".takeIf { draft.files > 0 }, "红包是否发放尚不确定".takeIf { extras.packet.isNotBlank() },
                    "原附件保留和删除情况仍未核实".takeIf { draft.originals.isNotEmpty() }
                ).joinToString("，") + "。"
                received(fallback)
                if (returned == null && draft.files == 0 && op != Operation.Edit && !reply) return@withLock result
            } else if (result == Receipt.Paid || result == Receipt.Accepted && draft.saveCopy) received(result)
            else if (result != Receipt.Unknown) return@withLock result
            if (automaticPaused || op.evidence == Evidence.DirectOnly) return@withLock fallback
            // After crossing the network boundary even a malformed verification page means unknown.
            try {
                val verified = confirmState(draft, extras, uid, returned, sentBefore, before, prepared)
                if (verified) {
                    try { saveSession() } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        prepared.partial = (prepared.partial ?: "操作已完成") + "。本机登录状态未能保存"
                    }
                    if (op == Operation.Mail && !draft.saveCopy) Receipt.Accepted else Receipt.Confirmed
                } else fallback
            } catch (e: ForumFailure) {
                if (e.problem == Problem.Expired) throw e
                fallback
            }
        }
    }

    private suspend fun outgoing(uid: Long, saved: Boolean, automatic: Boolean = false): CommunityPage {
        val route = CommunityRoute(if (saved) Section.Outbox else Section.Tracking)
        return request(route.address(), automatic = automatic) { CommunityPages.parse(route, it, uid) }
    }

    private suspend fun confirmState(draft: Draft, extras: Extras, uid: Long, returned: PostLink?, sentBefore: CommunityPage?,
                                     before: ForumPage.Reading?, prepared: Prepared): Boolean {
        val target = draft.target
        val op = target.operation
        suspend fun communityPage(route: CommunityRoute) = request(route.address(), automatic = true) { CommunityPages.parse(route, it, uid) }
        return when (op) {
            Operation.New, Operation.Reply, Operation.Quote, Operation.Edit -> {
                val smileRoot = prepared.defaults.smileRoot?.takeIf { draft.body.contains("[s:", ignoreCase = true) }
                val match = if (before != null) {
                    val check = prepared.replyCheck ?: return false
                    findReply(draft, check, prepared.faces, prepared.attemptId)
                } else {
                    val key = returned?.page ?: if (op == Operation.Edit && target.topic != null)
                        PageKey.Read(target.topic, target.page) else return false
                    val page = readForWrite(key, uid, automatic = true)
                    if (target.board == null || page.controls.replyBoard != target.board) return false
                    val faces = prepared.faces?.validated(smileRoot).orEmpty()
                    if (op == Operation.Edit) page.matchEdit(draft, uid, faces, extras.uploads.map { it.extension }, prepared.attachmentIds, trace)
                    else listOf(page).uniquePost(draft, uid, returned?.post, null, faces, extras.uploads.map { it.extension }, prepared.attachmentIds)
                } ?: return false
                if (op == Operation.New || op == Operation.Edit && match.post.id == PostId.Original) {
                    val page = match.page
                    val title = draft.resource?.let { it.title(prepared.defaults.resourceDate ?: return false, draft.title) }
                    if (page.title.isNullOrBlank() || page.title != (title ?: draft.title) &&
                        page.title != draft.resource?.title(prepared.defaults.resourceDate.orEmpty(), draft.title, true)) return false
                }
                prepared.partial = match.partial(draft.files, extras.packet.isNotBlank(), edit = op == Operation.Edit)
                prepared.editCheck = prepared.editCheck?.copy(awaitingBody = false)
                prepared.verifiedPost = match.link
                prepared.verifiedPage = match.page
                true
            }
            Operation.Buy -> {
                prepared.verifiedPage = request(WriteForms.source(target), automatic = true) { purchasedPage(it, uid, target, prepared.defaults.price) }
                prepared.verifiedPage != null
            }
            Operation.Folder, Operation.Move, Operation.Favorite, Operation.Unfavorite -> {
                val category = if (op == Operation.Move) draft.category.toLongOrNull() ?: return false else null
                val favorites = communityPage(CommunityRoute(Section.Favorites, id = category))
                if (category == null) prepared.verifiedFavorites = favorites
                val present = favorites.rows.any { it.topic?.ref?.id == target.topic?.id }
                when (op) {
                    Operation.Favorite -> present
                    Operation.Move -> {
                        if (!present || category == null || favorites.categoryPage != category) return false
                        val all = communityPage(CommunityRoute(Section.Favorites))
                        if (prepared.moveBinding != null && prepared.moveBinding != all.inventoryBinding(uid,
                                prepared.attemptId.orEmpty(), target.topic?.id ?: return false, category)) return false
                        if (all.tabs.singleOrNull { it.second.id == category }?.first != prepared.defaults.categories[draft.category]) return false
                        val prior = prepared.moveBefore
                        if (prior != null && !all.matchesMoveBinding(prior, uid, prepared.attemptId.orEmpty(), target.topic?.id ?: return false, category)) return false
                        if (!all.verifyCategory(category, favorites, prior != null) { id -> communityPage(CommunityRoute(Section.Favorites, id = id)) }) return false
                        prepared.verifiedFavorites = all
                        prepared.verifiedMove = all.moveProof(uid, category, favorites)
                        true
                    }
                    Operation.Folder -> favorites.tabs.singleOrNull { it.first == draft.title.trim() && (it.second.id ?: 0) > 0 } != null
                    else -> favorites.complete && !present
                }
            }
            Operation.Mail -> {
                if (sentBefore == null || draft.recipient.isBlank() || draft.body.isBlank()) return false
                val after = outgoing(uid, draft.saveCopy, automatic = true)
                if (!draft.saveCopy) {
                    val current = Attempt(prepared.attemptId.orEmpty(), target, draft, mailCheck = prepared.mailCheck)
                    val result = matchTracking(listOf(current), after, uid, publicationRows()).singleOrNull() ?: return false
                    prepared.trackingProof = result.proof
                    prepared.verifiedMailbox = Section.Tracking to after
                    return true
                }
                if (!sentBefore.complete || !after.complete) return false
                val previous = sentBefore.rows.mapNotNull { it.target?.id }
                val high = previous.maxOrNull() ?: 0L
                val newCopy = after.rows.singleOrNull { entry ->
                    entry.target?.id != null && entry.target.id > high && entry.title == draft.title &&
                        entry.correspondent == draft.recipient && (target.member == null || target.member.uid == entry.member?.uid)
                }?.target ?: return false
                if (newCopy.section != Section.Message || newCopy.selector != "readsnd") return false
                val proof = "outbox/${newCopy.id}"
                if (publicationRows().any { it.evidenceId == proof }) return false
                val copy = communityPage(newCopy)
                if (copy.title != draft.title || copy.rows.singleOrNull()?.title?.trim() != draft.body.trim()) return false
                prepared.trackingProof = proof
                prepared.verifiedMailbox = Section.Outbox to after
                true
            }
            Operation.DeleteMail -> {
                val box = communityPage(CommunityRoute(target.box ?: return false))
                box.complete && box.rows.none { it.target?.id == target.message }
            }
            Operation.Block, Operation.Profile -> {
                if (extras.uploads.isNotEmpty() || extras.newPassword.isNotEmpty()) return false
                val after = request(WriteForms.source(target), automatic = true) { WriteForms.prepare(target, it, uid).defaults }
                after.draft.body == draft.body && (op == Operation.Block || after.extras.let {
                    it.email == extras.email && it.topics == extras.topics && it.posts == extras.posts &&
                        it.width == extras.width && it.height == extras.height
                })
            }
            Operation.Transfer, Operation.Withdraw, Operation.Promote, Operation.Recommend, Operation.Dispute,
            Operation.Rate, Operation.Claim, Operation.NameColor, Operation.Allocate, Operation.Battle,
            Operation.OpenBox, Operation.Equip, Operation.Smelt, Operation.BuyItem, Operation.Aura -> false
            Operation.Search, Operation.MoreSearch, Operation.ByMember -> error("Queries never enter the write pipeline")
        }
    }

    private suspend fun <T> request(address: String, body: OutgoingContent? = null, referer: String = ROOT,
                                    mutation: Boolean = false, reserved: Boolean = false, redirect: ((String?) -> T?)? = null,
                                    reserve: ReadPermit? = null, automatic: Boolean = false,
                                    signal: Signal? = null, parse: (String) -> T): T {
        val issuingOwner = owner
        if (!reserved) measure(RequestPhase.Throttle) { session.awaitRequestSlot() }
        else session.markDispatch()
        if (automatic || reserve != null) checkAutomatic(issuingOwner)
        if (reserve != null) {
            if (disconnected.value) throw ForumFailure(Problem.Offline)
            reserve.reserve()
            // A durable reservation may suspend across sign-out, cancellation or a new restriction.
            checkAutomatic(issuingOwner)
            if (disconnected.value) throw ForumFailure(Problem.Offline)
        }
        suspend fun transportFailure(phase: Signal): Nothing {
            trace.record(phase)
            currentCoroutineContext().ensureActive()
            if (reserve != null && issuingOwner == owner) transportRetryAt.value = now + 30_000
            throw ForumFailure(Problem.Offline)
        }
        val response = try {
            measure(RequestPhase.Network) {
                reserve?.handedOff()
                if (signal != null) trace.record(signal)
                else if (reserve != null) trace.record(Signal.Recovery)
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
            }
        } catch (e: IOException) {
            transportFailure(Signal.Lost)
        }
        if (issuingOwner != owner) throw ForumFailure(Problem.UnknownOwner)
        val retry = response.headers[HttpHeaders.RetryAfter]
        val status = response.status.value
        trace.record(when (status) {
            429 -> Signal.RateLimit
            in 200..299 -> Signal.Ok
            in 300..399 -> Signal.Redirect
            in 400..499 -> Signal.ClientError
            in 500..599 -> Signal.ServerError
            else -> Signal.OtherHttp
        })
        val restricted = status == 429 || status in 500..599 || retry != null
        if (restricted) restrict(limits.value.backOff(now, status == 429, retry, response.headers[HttpHeaders.Date]))
        when (response.status.value) {
            200 -> Unit
            401 -> throw ForumFailure(Problem.Expired)
            403 -> throw ForumFailure(Problem.Denied)
            429 -> throw ForumFailure(Problem.Busy, (cooldown.coerceAtMost(2_147_483_647_000L) + 999).div(1000).toInt())
            in 500..599 -> throw ForumFailure(if (mutation) Problem.Unexpected else Problem.Busy)
            in 300..399 -> {
                val locations = response.headers.getAll(HttpHeaders.Location).orEmpty()
                val location = locations.singleOrNull()
                if (location?.route("login.php") != null) throw ForumFailure(Problem.Expired)
                if (location != null && response.status.value in 302..303) redirect?.invoke(location)?.let { return it }
                // Distinguish an invalid redirect from a lost response. Do not verify a different post by guessing.
                if (mutation) redirect?.invoke("".takeIf { locations.isEmpty() })?.let { return it }
                throw ForumFailure(Problem.Changed)
            }
            else -> throw ForumFailure(Problem.Changed)
        }
        // A rejected page must not mutate even the in-memory credentials used by the next request.
        val html = try { measure(RequestPhase.Network) { response.bodyAsText() } } catch (e: IOException) {
            transportFailure(Signal.LostBody)
        }
        val result = try { measure(RequestPhase.Parse) { parse(html) } } catch (e: ForumFailure) {
            trace.record(Signal.ParseFailed)
            if (e.problem == Problem.Verification) restrict(limits.value.copy(challenge = true))
            if (e.problem == Problem.Busy && !restricted) restrict(limits.value.backOff(now, true, e.waitSeconds?.toString()))
            throw e
        }
        when ((result as? Receipt.Rejected)?.problem) {
            Problem.Verification -> restrict(limits.value.copy(challenge = true))
            Problem.Busy -> if (!restricted) restrict(limits.value.backOff(now, true, null))
            else -> if (!restricted && !automaticPaused && !mutation && limits.value.failures > 0) restrict(ReadLimits())
        }
        currentCoroutineContext().ensureActive()
        if (!mutation || result == Receipt.Confirmed) {
            session.receive(response.headers.getAll(HttpHeaders.SetCookie).orEmpty())
        }
        return result
    }

    override fun close() { trace.clear(); searches.clear(); prices.clear(); bookmark = null; http.close() }
}
