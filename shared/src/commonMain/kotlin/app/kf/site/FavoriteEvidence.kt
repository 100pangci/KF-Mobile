package app.kf.site

import app.kf.domain.CommunityPage

internal val CommunityPage.topicIds get() = rows.mapNotNull { it.topic?.ref?.id }.toSet()

/** A route parameter alone does not show whether the server used it. Never treat the full list as type=0. */
internal suspend fun CommunityPage.verifyCategory(
    category: Long, target: CommunityPage, read: suspend (Long) -> CommunityPage?,
): Boolean {
    if (!complete || target.categoryPage != category || target.rows.isEmpty() ||
        tabs.singleOrNull { it.second.id == category }?.first != target.tabs.singleOrNull { it.second.id == category }?.first) return false
    val all = topicIds
    val found = target.topicIds
    if (!all.containsAll(found)) return false
    if (target.activeCategory == category) return true
    // Only an exhaustive partition fits the four-GET window. A fallback to all, including a
    // one-topic account, is indistinguishable from a real category containing every topic.
    if (found == all || categoryChoices.size !in 2..3 || 0L !in categoryChoices || category !in categoryChoices ||
        target.categoryChoices != categoryChoices) return false
    val seen = found.toMutableSet()
    for (id in categoryChoices.keys - category) {
        val sibling = read(id) ?: return false
        if (sibling.categoryPage != id || sibling.categoryChoices != categoryChoices ||
            sibling.topicIds.any { !seen.add(it) }) return false
    }
    return seen == all
}
