package dev.katsumi.data.match

import dev.katsumi.data.anilist.RelatedEdge

/** One entry of a sequel/prequel chain with its episode count. */
data class NumberedEntry(val mediaId: Long, val episodes: Int)

/** Result of mapping an absolute episode number onto a relation chain. */
data class RemappedEpisode(
    val mediaId: Long,
    val episode: Int,
    /** The relation edge of the entry the episode landed on (null for the matched show). */
    val edge: RelatedEdge? = null,
)

/**
 * docs/spec.md Scanner point 5: "Absolute numbering normalised against
 * sequel/prequel relations where detectable".
 *
 * A release like `Show - 45.mkv` may number across a whole franchise while
 * AniList splits it into entries (12 + 12 + 24 ...). Given the matched entry and
 * its episode count, this walks the SEQUEL/PREQUEL chain and maps the absolute
 * number onto the entry that actually contains it.
 *
 * "Where detectable" is strict: any missing episode count, a branching chain
 * (two sequels / two prequels for one entry) or a cycle stops the walk and the
 * caller keeps the original match.
 */
object AbsoluteNumbering {
    /** Hard cap on chain length; longer franchises are treated as undetectable. */
    const val MAX_CHAIN = 16

    /**
     * Maps [absoluteEpisode] using [edgesOf] (relations of one media id, or
     * null when they could not be fetched). Returns null when the number stays
     * on the matched entry or cannot be mapped.
     */
    suspend fun resolve(
        matched: NumberedEntry,
        absoluteEpisode: Int,
        edgesOf: suspend (Long) -> List<RelatedEdge>?,
    ): RemappedEpisode? {
        if (matched.episodes <= 0 || absoluteEpisode <= 0) return null

        val prefix = mutableListOf<Pair<NumberedEntry, RelatedEdge>>() // prequels, nearest first
        val suffix = mutableListOf<Pair<NumberedEntry, RelatedEdge>>() // sequels, nearest first
        val seen = mutableSetOf(matched.mediaId)

        var cursor = matched.mediaId
        while (true) {
            val next = uniqueNeighbour(edgesOf(cursor), "PREQUEL") ?: break
            if (!seen.add(next.mediaId)) break
            val episodes = next.episodes?.takeIf { it > 0 } ?: return null
            prefix += NumberedEntry(next.mediaId, episodes) to next
            cursor = next.mediaId
            if (seen.size > MAX_CHAIN) return null
        }

        cursor = matched.mediaId
        while (true) {
            val next = uniqueNeighbour(edgesOf(cursor), "SEQUEL") ?: break
            if (!seen.add(next.mediaId)) break
            val episodes = next.episodes?.takeIf { it > 0 } ?: return null
            suffix += NumberedEntry(next.mediaId, episodes) to next
            cursor = next.mediaId
            if (seen.size > MAX_CHAIN) return null
        }

        // Prequels were collected nearest-first, so reverse them to root-first;
        // sequels are already nearest-first, which is forward order.
        val chain = prefix.asReversed().map { (entry, edge) -> entry to edge } +
            (matched to null) +
            suffix.map { (entry, edge) -> entry to edge }

        var offset = 0
        for ((entry, edge) in chain) {
            if (absoluteEpisode <= offset + entry.episodes) {
                if (entry.mediaId == matched.mediaId) return null
                return RemappedEpisode(entry.mediaId, absoluteEpisode - offset, edge)
            }
            offset += entry.episodes
        }
        return null
    }

    /** The single neighbour of [type], or null when there is none or the chain branches. */
    private fun uniqueNeighbour(edges: List<RelatedEdge>?, type: String): RelatedEdge? {
        if (edges == null) return null
        val matches = edges.filter { it.relationType.equals(type, ignoreCase = true) }
        return when (matches.size) {
            0 -> null
            1 -> matches.single()
            else -> null // branching: not detectable
        }
    }
}
