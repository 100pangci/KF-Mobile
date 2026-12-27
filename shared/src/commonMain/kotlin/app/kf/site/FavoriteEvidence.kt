package app.kf.site

import app.kf.domain.CommunityPage
import app.kf.data.moveDigest
import app.kf.data.CategoryProgress
import okio.ByteString.Companion.encodeUtf8

internal val CommunityPage.topicIds get() = rows.mapNotNull { it.topic?.ref?.id }.toSet()

internal fun CommunityPage.moveProof(owner: Long, category: Long, target: CommunityPage) =
    if (complete && target.categoryPage == category && category in categoryChoices && categoryChoices == target.categoryChoices)
        app.kf.data.VerifiedMove(owner, category, categoryChoices) else null

// Before submission only the moving topic is outside the destination. Preserve the
// original format for one-item inventories, and bind every other ID for larger lists.
internal fun CommunityPage.inverseMoveBinding(owner: Long, salt: String, topic: Long, destination: Long, source: Long): String? {
    if (!complete || topic !in topicIds || categoryChoices.size !in 2..7 || 0L !in categoryChoices) return null
    if (source == destination || source !in categoryChoices) return null
    val label = categoryChoices[destination] ?: return null
    val key = if (topicIds.size == 1) "$salt/$owner/$topic" else inventoryBinding(owner, salt, topic, destination) ?: return null
    return moveDigest(moveDigest(key, source, categoryChoices.getValue(source)), destination, label)
}

internal fun CommunityPage.matchesMoveBinding(binding: String, owner: Long, salt: String, topic: Long, destination: Long) =
    categoryChoices.size in 2..7 && categoryChoices.keys.any { source ->
        binding == inverseMoveBinding(owner, salt, topic, destination, source)
    }

internal fun CommunityPage.inventoryBinding(owner: Long, salt: String, topic: Long, destination: Long): String? {
    if (!complete || topic !in topicIds || destination !in categoryChoices || 0L !in categoryChoices) return null
    val fields = categoryChoices.keys.sorted().joinToString { id -> moveDigest(salt, id, categoryChoices.getValue(id)) }
    return "$salt/$owner/$topic/$destination/$fields/${topicIds.sorted()}".encodeUtf8().sha256().hex()
}

/** Every window rechecks both inventory and destination, leaving at most two sibling reads.
 * Only an exhaustive disjoint partition can compensate for the missing selected tab. */
internal suspend fun CommunityPage.continuePartition(
    inventory: String, category: Long, target: CommunityPage, inverse: Boolean, saved: CategoryProgress?,
    checkpoint: suspend (CategoryProgress) -> Unit, read: suspend (Long) -> CommunityPage?,
): Boolean? {
    val all = topicIds
    val found = target.topicIds
    if (!complete || categoryChoices.size !in 4..7 || category !in categoryChoices || 0L !in categoryChoices ||
        target.categoryPage != category || target.categoryChoices != categoryChoices || found.isEmpty() ||
        !all.containsAll(found) || (found == all) != inverse) return false
    val binding = "$inventory/${found.sorted()}/$inverse".encodeUtf8().sha256().hex()
    val siblings = (categoryChoices.keys - category).sorted()
    val start = saved?.siblings ?: 0
    if (saved != null && (saved.binding != binding || start !in 1 until siblings.size ||
            !all.containsAll(saved.seen) || !saved.seen.containsAll(found))) return false
    val seen = (saved?.seen ?: found).toMutableSet()
    for (index in start until siblings.size) {
        val id = siblings[index]
        val page = read(id) ?: return null
        if (page.categoryPage != id || page.categoryChoices != categoryChoices ||
            page.topicIds.any { it !in all || !seen.add(it) }) return false
        if (index < siblings.lastIndex) checkpoint(CategoryProgress(binding, index + 1, seen.toSet()))
    }
    return seen == all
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
    // The immediate path never fans out beyond one four-GET window. Larger unmarked
    // inventories use continuePartition in the bounded, persisted background recovery.
    if ((found == all) != inverseObserved || categoryChoices.size !in 2..3 || 0L !in categoryChoices || category !in categoryChoices ||
        target.categoryChoices != categoryChoices) return false
    val seen = found.toMutableSet()
    for (id in categoryChoices.keys - category) {
        val sibling = read(id) ?: return false
        if (sibling.categoryPage != id || sibling.categoryChoices != categoryChoices ||
            sibling.topicIds.any { !seen.add(it) }) return false
    }
    return seen == all
}
