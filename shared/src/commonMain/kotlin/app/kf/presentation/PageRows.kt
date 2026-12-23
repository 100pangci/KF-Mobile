package app.kf.presentation

import app.kf.domain.ForumPage.Reading
import app.kf.domain.ForumPage.Threads
import app.kf.domain.PageKey
import app.kf.domain.Post
import app.kf.domain.PostId
import app.kf.domain.Topic

internal data class PageRow<T>(val key: String, val page: Int, val item: T, val floorKey: String? = null)

/** Boundary numbers refer to the page on the right. No boundary check initiates a request. */
internal data class PageRows<T>(val rows: List<PageRow<T>>, val boundaries: Set<Int>)

/** Keep the original row location when pages overlap, but display the freshest copy. */
private class Rows<T> {
    private val positions = mutableMapOf<String, Int>()
    private val saved = mutableMapOf<String, Long>()
    val items = mutableListOf<PageRow<T>>()

    fun add(key: String, page: LoadedPage<*>, item: T, floorKey: String? = null): Boolean {
        val index = positions[key]
        if (index == null) {
            positions[key] = items.size
            saved[key] = page.savedAt
            items += PageRow(key, page.number, item, floorKey)
        } else if (page.savedAt > saved.getValue(key)) {
            saved[key] = page.savedAt
            items[index] = items[index].copy(item = item, floorKey = floorKey)
        }
        return index == null
    }
}

internal fun List<LoadedPage<Threads>>.topicRows(): PageRows<Topic> {
    val rows = Rows<Topic>()
    val boundaries = mutableSetOf<Int>()
    for ((index, page) in withIndex()) {
        if (index > 0 && this[index - 1].data.next?.page != page.number) boundaries += page.number
        for (topic in page.data.topics) {
            val added = rows.add("topic:${topic.ref.id}", page, topic)
            if (!added && !topic.pinned && index > 0) boundaries += page.number
        }
    }
    return PageRows(rows.items, boundaries)
}

internal fun List<LoadedPage<Reading>>.postRows(): PageRows<Post> {
    val rows = Rows<Post>()
    val boundaries = mutableSetOf<Int>()
    // An older snapshot may only know a floor number. Use it to bridge to a unique known ID,
    // but never collapse two distinct verified replies solely because their numbers coincide.
    val identities = mutableMapOf<Int, PostId?>()
    for (page in this) for (post in page.data.posts) {
        val number = post.number ?: continue
        val id = post.id ?: continue
        if (number in identities && identities[number] != id) identities[number] = null
        else identities[number] = id
    }
    for ((index, page) in withIndex()) {
        val topic = (page.key as PageKey.Read).topic.id
        val left = getOrNull(index - 1)?.data
        if (left != null && !connected(left, page)) boundaries += page.number
        var unknown = 0
        for (post in page.data.posts) {
            val identity = when (val id = post.id ?: post.number?.let(identities::get)) {
                PostId.Original -> "original"
                is PostId.Reply -> "reply:${id.id}"
                null -> post.number?.let { "floor:$it" } ?: "unknown:${page.number}:${unknown++}"
            }
            val floorKey = post.number?.takeIf { identities[it] != null }?.let { "post:$topic:floor:$it" }
            rows.add("post:$topic:$identity", page, post, floorKey)
        }
    }
    return PageRows(rows.items, boundaries)
}

private fun connected(left: Reading, right: LoadedPage<Reading>): Boolean {
    if (left.next?.page != right.number) return false
    val a = left.posts.lastOrNull() ?: return false
    val b = right.data.posts.firstOrNull() ?: return false
    if (a.id != null && a.id == b.id) return a.number == b.number
    val last = a.number ?: return false
    val first = b.number ?: return false
    return first - last == 1 || (first == last && (a.id == null || b.id == null))
}
