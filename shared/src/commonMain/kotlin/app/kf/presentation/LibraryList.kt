package app.kf.presentation

import app.kf.data.AccountData
import app.kf.data.CachedPages
import app.kf.domain.Topic

internal enum class LibraryOrder(val label: String) {
    Recent("最近在前"), Oldest("最早在前"), Title("按标题"), Offline("离线可读优先"),
}

internal fun AccountData.listTopics(historyTab: Boolean, query: String, order: LibraryOrder, cache: CachedPages): List<Topic> {
    val source = if (historyTab) history.map { it.topic } else bookmarks
    val term = query.trim()
    val matches = if (term.isEmpty()) source else source.filter { topic ->
        listOfNotNull(topic.title, topic.author, topic.category).any { it.contains(term, ignoreCase = true) }
    }
    return when (order) {
        LibraryOrder.Recent -> matches
        LibraryOrder.Oldest -> matches.asReversed()
        LibraryOrder.Title -> matches.sortedBy { it.title.lowercase() }
        LibraryOrder.Offline -> matches.sortedByDescending { cache.includes(it.ref.id, positions[it.ref.id]?.page ?: 1) }
    }
}

internal fun List<Int>.pageRanges(): String = buildList {
    var start = 0
    while (start < this@pageRanges.size) {
        var last = start
        while (last < this@pageRanges.lastIndex && this@pageRanges[last + 1] == this@pageRanges[last] + 1) last++
        add(if (start == last) "${this@pageRanges[start]}" else "${this@pageRanges[start]}–${this@pageRanges[last]}")
        start = last + 1
    }
}.joinToString("、")
