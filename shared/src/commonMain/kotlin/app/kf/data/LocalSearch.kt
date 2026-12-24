package app.kf.data

import app.kf.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One decrypted snapshot at a time. Searching must not replace the active reader's memory window. */
internal suspend fun searchLocal(
    query: LocalQuery, data: AccountData, disk: PageStore, revoked: suspend (Long) -> Boolean,
): List<Topic> = withContext(Dispatchers.Default) {
    val result = linkedMapOf<Long, Topic>()
    val known = mutableMapOf<Long, Topic>()
    val area = query.area
    fun String?.hit() = this?.contains(query.term, ignoreCase = true) == true
    fun consider(topic: Topic, body: Boolean = false) {
        val id = topic.ref.id
        if (topic.member != null || known[id]?.member == null) known[id] = topic
        if (query.memberId != null && topic.member?.uid != query.memberId) return
        val match = when (area) {
            SearchArea.Title -> topic.title.hit()
            SearchArea.Author -> topic.author.hit()
            SearchArea.Text -> body
            else -> body || topic.title.hit() || topic.author.hit() || topic.category.hit()
        }
        if (match && id !in result) result[id] = topic
    }
    if (area != SearchArea.History) data.bookmarks.forEach { consider(it) }
    if (area != SearchArea.Saved) data.history.forEach { consider(it.topic) }
    if (area != SearchArea.Saved && area != SearchArea.History) for (key in disk.searchableKeys()) {
        currentCoroutineContext().ensureActive()
        when (val page = disk.get(key)?.page) {
            is ForumPage.Home -> (page.feed + page.fresh + page.promoted).forEach { consider(it) }
            is ForumPage.Threads -> page.topics.forEach { consider(it) }
            is ForumPage.Reading -> {
                val source = page.source ?: continue
                if (key != source.cacheKey || revoked(source.topic.id)) continue
                val op = page.posts.singleOrNull { it.id == PostId.Original }
                val prior = known[source.topic.id]
                val topic = if (prior != null) prior.copy(member = op?.member ?: prior.member, author = op?.author ?: prior.author)
                    else Topic(source.topic, page.title ?: continue, page.board, op?.author, member = op?.member)
                val body = (area == SearchArea.All || area == SearchArea.Text) && page.posts.any { it.content.plainText().hit() }
                consider(topic, body)
            }
            null -> Unit
        }
    }
    result.values.toList()
}
