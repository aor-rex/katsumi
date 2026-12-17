package dev.katsumi.data.library

import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * Serialises the review-queue candidates stored on a file mapping
 * (`file_mappings.candidatesJson`). Decode never throws: a malformed or empty
 * blob yields an empty list.
 */
object ReviewCandidateCodec {
    /** Stored candidates are capped to the two the review card shows. */
    const val MAX_STORED = 2

    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = ListSerializer(MatchCandidate.serializer())

    fun encode(candidates: List<MatchCandidate>): String =
        json.encodeToString(serializer, candidates.take(MAX_STORED))

    fun decode(text: String?): List<MatchCandidate> {
        if (text.isNullOrBlank()) return emptyList()
        return try {
            json.decodeFromString(serializer, text)
        } catch (_: Exception) {
            emptyList()
        }
    }
}
