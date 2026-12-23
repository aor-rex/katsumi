package dev.katsumi.data.library

import dev.katsumi.data.anilist.AniListTracker
import dev.katsumi.data.details.DetailsRefresher
import dev.katsumi.data.details.decodeGenres
import dev.katsumi.data.episodes.EpisodeSynopsisFiller
import dev.katsumi.data.anilist.ApiResult
import dev.katsumi.data.db.ContinueRow
import dev.katsumi.data.db.EpisodeEntity
import dev.katsumi.data.db.FileMappingEntity
import dev.katsumi.data.db.LibraryDao
import dev.katsumi.data.db.OutboxDao
import dev.katsumi.data.db.ProgressEntity
import dev.katsumi.data.db.ShowCardRow
import dev.katsumi.data.db.ShowEntity
import dev.katsumi.data.db.upsertEpisodesPreservingMeta
import dev.katsumi.data.db.upsertShowPreservingDetails
import dev.katsumi.data.match.Matcher
import dev.katsumi.data.match.OverrideStore
import dev.katsumi.data.match.ScanImporter
import dev.katsumi.data.playback.EpisodeProgress
import dev.katsumi.data.playback.PlaybackPolicy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map

/**
 * Room-backed [LibraryRepository]. Source of truth is the Room database:
 * every read is a Flow over DAO queries, every write goes through
 * [OverrideStore] / [ScanImporter] / the DAO so rescans stay idempotent.
 */
class RoomLibraryRepository(
    private val dao: LibraryDao,
    private val overrides: OverrideStore,
    private val importer: ScanImporter,
    private val tracker: AniListTracker,
    private val matcher: Matcher = Matcher(),
    private val clock: () -> Long = System::currentTimeMillis,
    private val details: DetailsRefresher? = null,
    private val synopses: EpisodeSynopsisFiller? = null,
    private val outboxDao: OutboxDao? = null,
) : LibraryRepository {

    override fun observeReviewItems(): Flow<List<ReviewItem>> =
        dao.observeReviewMappings().map { rows -> rows.map { it.toReviewItem() } }

    override fun observeShowCards(): Flow<List<ShowCard>> =
        dao.observeShowCards().map { rows -> rows.map { it.toShowCard() } }

    override fun observeShowDetail(mediaId: Long): Flow<ShowDetail?> = combine(
        dao.observeShow(mediaId),
        dao.observeEpisodes(mediaId),
        dao.observeProgressForMedia(mediaId),
        dao.observeMappingsForShow(mediaId),
    ) { show, episodes, progress, mappings ->
        show?.let { buildDetail(it, episodes, progress, mappings) }
    }

    override fun observeContinue(): Flow<ContinueItem?> =
        dao.observeContinueRow().map { row -> row?.toContinueItem() }

    override fun observeCounts(): Flow<LibraryCounts> = combine(
        dao.observeShows(),
        dao.observeMatchedMappings(),
        dao.observeReviewMappings(),
    ) { shows, matched, review ->
        LibraryCounts(shows = shows.size, matchedFiles = matched.size, unmatchedFiles = review.size)
    }

    override suspend fun saveOverrideForFile(fileUri: String, mediaId: Long, media: MatchCandidate?) {
        val mapping = dao.mappingForUri(fileUri) ?: return
        overrides.save(mapping.fileName, mediaId)
        val candidate = media
            ?: ReviewCandidateCodec.decode(mapping.candidatesJson).firstOrNull { it.mediaId == mediaId }
        val now = clock()
        val episode = if (candidate?.format.equals("MOVIE", ignoreCase = true)) 1 else mapping.episode
        if (candidate != null) {
            dao.upsertShowPreservingDetails(
                ShowEntity(
                    mediaId = mediaId,
                    title = candidate.title,
                    coverUrl = candidate.coverUrl,
                    coverColor = candidate.coverColor,
                    format = candidate.format,
                    episodes = candidate.episodes,
                    updatedAt = now,
                    seasonYear = candidate.year,
                ),
            )
            dao.upsertEpisodesPreservingMeta(listOf(EpisodeEntity(mediaId = mediaId, number = episode)))
        } else if (dao.getShow(mediaId) == null) {
            dao.upsertShowPreservingDetails(ShowEntity(mediaId = mediaId, title = mapping.parsedTitle, updatedAt = now))
            dao.upsertEpisodesPreservingMeta(listOf(EpisodeEntity(mediaId = mediaId, number = episode)))
        } else {
            dao.upsertEpisodesPreservingMeta(listOf(EpisodeEntity(mediaId = mediaId, number = episode)))
        }
        dao.resolvePending(
            fileUri = fileUri,
            mediaId = mediaId,
            viaOverride = true,
            episode = episode,
            confidence = 1.0,
            updatedAt = now,
        )
    }

    override suspend fun search(query: String): ApiResult<List<MatchCandidate>> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return ApiResult.Success(emptyList())
        return when (val result = tracker.search(trimmed)) {
            is ApiResult.Success -> ApiResult.Success(
                result.value.map { media ->
                    media.toMatchCandidate((matcher.score(trimmed, media) * 100).toInt())
                },
            )
            is ApiResult.Failure -> result
        }
    }

    override suspend fun importScan(files: List<ScannedFile>) {
        for (file in files) importer.import(file.fileUri, file.fileName, file.parsed)
    }

    override suspend fun refreshDetailsIfStale(mediaId: Long) {
        runCatching { details?.refreshIfStale(mediaId, force = false) }
    }

    override suspend fun refreshDetails(mediaId: Long) {
        runCatching { details?.refreshIfStale(mediaId, force = true) }
    }

    override suspend fun refreshSynopsesIfMissing(mediaId: Long) {
        runCatching { synopses?.fill(mediaId) }
    }

    /**
     * Manual watched toggle from the show page: writes the progress row and,
     * when syncing is configured, the matching outbox row (same idempotent
     * key as playback), so AniList gets the change on the next drain.
     */
    override suspend fun setEpisodeWatched(mediaId: Long, episode: Int, watched: Boolean) {
        val now = clock()
        val existing = dao.progressFor(mediaId, episode)
        val progress = ProgressEntity(
            mediaId = mediaId,
            episode = episode,
            positionMs = if (watched) existing?.durationMs ?: 0L else 0L,
            durationMs = existing?.durationMs ?: 0L,
            watched = watched,
            updatedAt = now,
        )
        dao.upsertProgress(progress)
        val outbox = outboxDao ?: return
        outbox.upsert(
            PlaybackPolicy.outboxFor(
                EpisodeProgress(
                    mediaId = mediaId,
                    episode = episode,
                    positionMs = progress.positionMs,
                    durationMs = progress.durationMs,
                    watched = watched,
                    updatedAt = now,
                ),
                dao.getShow(mediaId)?.episodes,
            ),
        )
    }

    override fun observeStats(): Flow<LibraryStats> =
        combine(dao.observeShows(), dao.observeStats()) { shows, row ->
            LibraryStats(
                shows = shows.size,
                watchedEpisodes = row.watchedEpisodes,
                inProgressEpisodes = row.inProgressEpisodes,
                watchedMs = row.watchedMs,
            )
        }

    private fun FileMappingEntity.toReviewItem(): ReviewItem = ReviewItem(
        fileUri = fileUri,
        fileName = fileName,
        title = parsedTitle,
        season = season,
        episode = episode,
        resolution = resolution,
        group = groupName,
        confidencePercent = confidence?.let { (it * 100).toInt() },
        reason = reviewReason?.let { runCatching { ReviewReason.valueOf(it) }.getOrNull() }
            ?: ReviewReason.NO_RESULTS,
        candidates = ReviewCandidateCodec.decode(candidatesJson),
    )

    private fun ShowCardRow.toShowCard(): ShowCard {
        val total = totalEpisodes(anilistEpisodes, mappedEpisodes, maxEpisodeNumber, watchedEpisodes, currentEpisode)
        val completed = total > 0 && watchedEpisodes >= total
        val fraction = if (total > 0) (watchedEpisodes.toFloat() / total).coerceIn(0f, 1f) else 0f
        return ShowCard(
            mediaId = mediaId,
            title = title,
            coverUrl = coverUrl,
            coverColor = coverColor,
            format = format,
            totalEpisodes = total,
            watchedEpisodes = watchedEpisodes,
            currentEpisode = currentEpisode,
            isCompleted = completed,
            progressFraction = fraction,
        )
    }

    private fun ContinueRow.toContinueItem(): ContinueItem = ContinueItem(
        mediaId = mediaId,
        showTitle = showTitle,
        episode = episode,
        positionMs = positionMs,
        durationMs = durationMs,
        coverUrl = coverUrl,
        coverColor = coverColor,
        fileName = fileName,
        fileUri = fileUri,
        updatedAt = updatedAt,
    )

    private fun buildDetail(
        show: ShowEntity,
        episodes: List<EpisodeEntity>,
        progress: List<ProgressEntity>,
        mappings: List<FileMappingEntity>,
    ): ShowDetail {
        val progressByEpisode = progress.associateBy { it.episode }
        val mappingByEpisode = mappings.groupBy { it.episode }.mapValues { it.value.first() }
        val rows = episodes.sortedBy { it.number }.map { ep ->
            val p = progressByEpisode[ep.number]
            val m = mappingByEpisode[ep.number]
            EpisodeRow(
                number = ep.number,
                title = ep.title,
                fileUri = m?.fileUri,
                fileName = m?.fileName,
                group = m?.groupName,
                resolution = m?.resolution,
                watched = p?.watched == true,
                inProgress = p != null && !p.watched && p.positionMs > 0,
                bannerUrl = ep.bannerUrl,
                // Per-episode synopsis when the secondary source had one, else
                // the show's synopsis (AniList exposes none per episode).
                synopsis = ep.synopsis ?: show.synopsis,
            )
        }
        val nextNumber = rows.firstOrNull { !it.watched }?.number
        val rowsWithNext = rows.map { if (it.number == nextNumber) it.copy(upNext = true) else it }
        val watchedCount = progress.count { it.watched }
        val currentEpisode = progress
            .filter { it.watched || it.positionMs > 0 }
            .maxOfOrNull { it.episode } ?: 0
        val total = totalEpisodes(
            anilist = show.episodes,
            mapped = episodes.size,
            maxNumber = episodes.maxOfOrNull { it.number } ?: 0,
            watched = watchedCount,
            current = currentEpisode,
        )
        val completed = total > 0 && watchedCount >= total
        val status = when {
            completed -> WatchStatus.COMPLETED
            currentEpisode > 0 -> WatchStatus.WATCHING
            progress.any { it.positionMs > 0 } -> WatchStatus.WATCHING
            else -> WatchStatus.NOT_STARTED
        }
        return ShowDetail(
            mediaId = show.mediaId,
            title = show.title,
            coverUrl = show.coverUrl,
            coverColor = show.coverColor,
            format = show.format,
            year = show.seasonYear,
            totalEpisodes = total,
            watchedEpisodes = watchedCount,
            status = status,
            currentEpisode = currentEpisode,
            nextEpisode = rowsWithNext.firstOrNull { it.upNext },
            episodes = rowsWithNext,
            synopsis = show.synopsis,
            genres = decodeGenres(show.genres),
            score = show.score?.takeIf { it > 0 },
            airingStatus = show.airingStatus,
            studio = show.studio,
        )
    }

    private fun totalEpisodes(anilist: Int?, mapped: Int, maxNumber: Int, watched: Int, current: Int): Int {
        val listed = anilist ?: 0
        return if (listed > 0) listed else maxOf(mapped, maxNumber, watched, current)
    }
}
