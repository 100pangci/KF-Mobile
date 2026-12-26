package app.kf.site

import app.kf.domain.CommunityPage
import app.kf.data.moveDigest

internal val CommunityPage.topicIds get() = rows.mapNotNull { it.topic?.ref?.id }.toSet()

// Save this binding only after observing the inverse partition before submission.
internal fun CommunityPage.singleMoveBinding(owner: Long, salt: String, topic: Long, destination: Long): String? {
    if (!complete || topicIds != setOf(topic) || categoryChoices.size != 2 || 0L !in categoryChoices) return null
    val source = categoryChoices.keys.singleOrNull { it != destination } ?: return null
    val label = categoryChoices[destination] ?: return null
    return moveDigest(moveDigest("$salt/$owner/$topic", source, categoryChoices.getValue(source)), destination, label)
}

/** A route parameter alone does not show whether the server used it. Never treat the full list as type=0. */
internal suspend fun CommunityPage.verifyCategory(
    category: Long, target: CommunityPage, inverseObserved: Boolean = false, read: suspend (Long) -> CommunityPage?,
): Boolean {
    if (!complete || target.categoryPage != category || target.rows.isEmpty() ||
        tabs.singleOrNull { it.second.id == category }?.first != target.tabs.singleOrNull { it.second.id == category }?.first) return false
    val all = topicIds
    val found = target.topicIds
    if (!all.containsAll(found)) return false
    if (target.activeCategory == category && !inverseObserved) return true
    // Only an exhaustive partition fits the four-GET window. A fallback to all, including a
    // one-topic account, is indistinguishable from a real category containing every topic.
    if (found == all && !inverseObserved || categoryChoices.size !in 2..3 || 0L !in categoryChoices || category !in categoryChoices ||
        target.categoryChoices != categoryChoices) return false
    val seen = found.toMutableSet()
    for (id in categoryChoices.keys - category) {
        val sibling = read(id) ?: return false
        if (sibling.categoryPage != id || sibling.categoryChoices != categoryChoices ||
            sibling.topicIds.any { !seen.add(it) }) return false
    }
    return seen == all
}
