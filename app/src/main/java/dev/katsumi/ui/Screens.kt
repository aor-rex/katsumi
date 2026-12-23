package dev.katsumi.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil.compose.AsyncImage
import dev.katsumi.R
import dev.katsumi.data.library.EpisodeRow
import dev.katsumi.data.library.MatchCandidate
import dev.katsumi.data.library.ReviewItem
import dev.katsumi.data.library.ShowCard
import dev.katsumi.data.library.ShowDetail
import dev.katsumi.data.library.WatchStatus
import kotlinx.coroutines.launch

// ---------------------------------------------------------------- Review queue

@Composable
fun ReviewScreen(vm: LibraryViewModel) {
    val state by vm.review.state.collectAsStateWithLifecycle()
    Column(Modifier.fillMaxSize()) {
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp)) {
            Text("Review queue", style = MaterialTheme.typography.headlineSmall)
            Text(
                text = if (state.isEmpty) {
                    "Everything matched — nothing to review"
                } else {
                    "${state.count} ${plural(state.count, "file")} couldn't auto-match — tap the right show"
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.isEmpty) {
            Column(
                Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text("Review queue is empty", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Files that can't be matched unambiguously land here after a scan. " +
                        "Everything else is auto-matched.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(state.items, key = { it.fileUri }) { item ->
                    val search = state.search
                    ReviewCard(
                        item = item,
                        search = if (search is ManualSearchState.Open && search.fileUri == item.fileUri) search else null,
                        onPick = { candidate -> vm.review.pickCandidate(item, candidate) },
                        onOpenSearch = { vm.review.openSearch(item.fileUri) },
                        onQueryChange = vm.review::updateQuery,
                        onSubmitSearch = vm.review::submitSearch,
                        onCancelSearch = vm.review::cancelSearch,
                        onPickSearchResult = vm.review::pickSearchResult,
                        onDisableLocalOnly = { vm.setLocalOnly(false) },
                    )
                }
                item { AutoMatchedFooter(state.autoMatchedFiles) }
            }
        }
    }
}

@Composable
private fun ReviewCard(
    item: ReviewItem,
    search: ManualSearchState.Open?,
    onPick: (MatchCandidate) -> Unit,
    onOpenSearch: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSubmitSearch: () -> Unit,
    onCancelSearch: () -> Unit,
    onPickSearchResult: (MatchCandidate) -> Unit,
    onDisableLocalOnly: () -> Unit,
) {
    // One save per row: a second tap while the first is in flight must not
    // write the override twice (the row leaves when Room re-emits).
    var resolving by remember(item.fileUri) { mutableStateOf(false) }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.fileName, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            Text(
                UiFormat.parseLine(item),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(8.dp))
            if (item.candidates.isNotEmpty()) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    item.candidates.take(2).forEachIndexed { index, candidate ->
                        CandidateTile(
                            candidate = candidate,
                            picked = index == 0 && item.candidates.size > 1,
                            enabled = !resolving,
                            onClick = {
                                resolving = true
                                onPick(candidate)
                            },
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
            } else {
                Text(
                    when (item.reason) {
                        dev.katsumi.data.library.ReviewReason.SEARCH_FAILED ->
                            "AniList search failed — pick the show manually"
                        dev.katsumi.data.library.ReviewReason.NO_RESULTS ->
                            "No AniList match — search manually"
                        dev.katsumi.data.library.ReviewReason.AMBIGUOUS ->
                            "No candidate stored — search manually"
                        dev.katsumi.data.library.ReviewReason.LOCAL_ONLY ->
                            "Local-only library — AniList matching is off"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (item.reason == dev.katsumi.data.library.ReviewReason.LOCAL_ONLY) {
                TextButton(onClick = onDisableLocalOnly, modifier = Modifier.fillMaxWidth()) {
                    Text("turn off local-only mode to match this")
                }
            } else if (search == null) {
                TextButton(onClick = onOpenSearch, modifier = Modifier.fillMaxWidth()) {
                    Text("neither? search manually →")
                }
            } else {
                ManualSearchPanel(
                    search = search,
                    onQueryChange = onQueryChange,
                    onSubmit = onSubmitSearch,
                    onCancel = onCancelSearch,
                    onPick = onPickSearchResult,
                )
            }
        }
    }
}

@Composable
private fun CandidateTile(
    candidate: MatchCandidate,
    picked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .then(if (picked) Modifier.border(2.dp, MaterialTheme.colorScheme.primary, shape) else Modifier)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(bottom = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.fillMaxWidth().height(64.dp)) {
            CoverArt(candidate.coverUrl, candidate.coverColor, candidate.title)
        }
        Spacer(Modifier.height(6.dp))
        Text(
            candidate.title,
            style = MaterialTheme.typography.labelMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(horizontal = 6.dp),
        )
        Text(
            candidateCaption(candidate),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun candidateCaption(candidate: MatchCandidate): String =
    listOfNotNull(candidate.year?.toString(), "${candidate.matchPercent}% match").joinToString(" · ")

@Composable
private fun ManualSearchPanel(
    search: ManualSearchState.Open,
    onQueryChange: (String) -> Unit,
    onSubmit: () -> Unit,
    onCancel: () -> Unit,
    onPick: (MatchCandidate) -> Unit,
) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = search.query,
            onValueChange = onQueryChange,
            singleLine = true,
            placeholder = { Text("Search AniList…") },
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = onSubmit, enabled = !search.loading && search.query.isNotBlank()) {
                Text(if (search.loading) "Searching…" else "Search")
            }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        if (search.loading) {
            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
        }
        search.error?.let { message ->
            Text(message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
        if (!search.loading && search.searched && search.error == null && search.results.isEmpty()) {
            Text(
                "No results for \"${search.query.trim()}\"",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        search.results.forEach { candidate ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { onPick(candidate) }
                    .padding(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier
                        .size(40.dp)
                        .clip(RoundedCornerShape(8.dp)),
                ) {
                    CoverArt(candidate.coverUrl, candidate.coverColor, candidate.title)
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(candidate.title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        listOfNotNull(candidate.year?.toString(), candidate.format, "${candidate.matchPercent}% match")
                            .joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun AutoMatchedFooter(autoMatchedFiles: Int) {
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                "$autoMatchedFiles ${plural(autoMatchedFiles, "file")} auto-matched ✓",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Bold,
            )
            Text(
                "remembered overrides applied · same patterns skip review next scan",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// -------------------------------------------------------------------- Library

@Composable
fun LibraryScreen(vm: LibraryViewModel) {
    var selected by remember { mutableStateOf<Long?>(null) }
    val current = selected
    if (current == null) {
        LibraryGridScreen(vm = vm, onOpenShow = { selected = it })
    } else {
        val controller = remember(current) { vm.showDetail(current) }
        ShowDetailScreen(controller = controller, onBack = { selected = null })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryGridScreen(vm: LibraryViewModel, onOpenShow: (Long) -> Unit) {
    val state by vm.library.state.collectAsStateWithLifecycle()
    val refreshing by vm.syncingState.collectAsStateWithLifecycle()
    var searchOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Library", style = MaterialTheme.typography.headlineSmall)
                Text(
                    state.subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            // Search lives behind an icon on the right; refresh is pull-down.
            IconButton(onClick = { searchOpen = !searchOpen }) {
                Icon(
                    painterResource(R.drawable.ic_search),
                    contentDescription = if (searchOpen) "Close search" else "Search library",
                )
            }
        }
        if (searchOpen) {
            OutlinedTextField(
                value = state.query,
                onValueChange = vm.library::setQuery,
                singleLine = true,
                placeholder = { Text("Search your library") },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            )
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            LibraryFilter.entries.forEach { filter ->
                FilterChip(
                    selected = state.filter == filter,
                    onClick = { vm.library.setFilter(filter) },
                    label = { Text(filter.label) },
                )
            }
        }
        // Drag down anywhere on the list (or an empty state) to re-pull from AniList.
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = { vm.refreshFromAniList() },
            modifier = Modifier.fillMaxSize(),
        ) {
            when {
                state.isEmpty -> Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("No shows yet", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Pick a folder in Settings → Library to scan. Matched shows appear here; unmatched files go to Review.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                state.visibleShows.isEmpty() -> Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp),
                ) {
                    Text(
                        "No shows match this view",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> LazyVerticalGrid(
                    // Two large covers per row: readable titles on a phone.
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(state.visibleShows, key = { it.mediaId }) { card ->
                        ShowCardItem(card = card, onClick = { onOpenShow(card.mediaId) })
                    }
                }
            }
        }
    }
}

@Composable
private fun ShowCardItem(card: ShowCard, onClick: () -> Unit) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(3f / 4.2f)
            .clickable(onClick = onClick),
    ) {
        Box(Modifier.fillMaxSize()) {
            CoverArt(card.coverUrl, card.coverColor, card.title, Modifier.fillMaxSize())
            Column(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6000000))))
                    .padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 10.dp),
            ) {
                Text(
                    card.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    UiFormat.episodeLabel(card),
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White.copy(alpha = 0.85f),
                )
            }
            Box(
                Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(4.dp)
                    .background(Color(0x88000000)),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(card.progressFraction.coerceIn(0f, 1f))
                        .background(MaterialTheme.colorScheme.primary),
                )
            }
        }
    }
}

@Composable
fun ShowDetailScreen(controller: ShowDetailController, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val state by controller.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    // Reopening the page retries a fetch that failed the first time.
    LaunchedEffect(controller) { controller.onOpen() }
    Box(Modifier.fillMaxSize()) {
        when (val s = state) {
            ShowDetailUiState.Loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
            ShowDetailUiState.NotFound -> Column(Modifier.fillMaxSize()) {
                BackRow(onBack)
                Text("Show not found", Modifier.padding(20.dp))
            }
            is ShowDetailUiState.Loaded -> ShowDetailContent(
                detail = s.detail,
                onBack = onBack,
                onRefresh = { controller.refresh() },
                onPlay = { row ->
                    val fileUri = row.fileUri
                    if (fileUri != null) {
                        ctx.startActivity(
                            PlayerActivity.intent(
                                ctx,
                                mediaId = s.detail.mediaId,
                                episode = row.number,
                                fileUri = fileUri,
                                showTitle = s.detail.title,
                                episodeTitle = row.title,
                            ),
                        )
                    } else {
                        scope.launch {
                            snackbar.showSnackbar("No file mapped to EP ${row.number} yet")
                        }
                    }
                },
                onRematch = {
                    scope.launch {
                        snackbar.showSnackbar("Rescan from Settings → Library to re-apply matches")
                    }
                },
                onToggleWatched = { row -> controller.toggleWatched(row.number, !row.watched) },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}

@Composable
private fun BackRow(onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(painterResource(R.drawable.ic_arrow_left), contentDescription = "Back")
        }
    }
}

@Composable
private fun ShowDetailContent(
    detail: ShowDetail,
    onBack: () -> Unit,
    onPlay: (EpisodeRow) -> Unit,
    onRematch: () -> Unit,
    onToggleWatched: (EpisodeRow) -> Unit = {},
    onRefresh: () -> Unit = {},
) {
    LazyColumn(Modifier.fillMaxSize()) {
        item {
            Box(Modifier.fillMaxWidth().height(260.dp)) {
                CoverArt(detail.coverUrl, detail.coverColor, detail.title, Modifier.fillMaxSize())
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                        Brush.verticalGradient(
                            listOf(Color(0x33000000), MaterialTheme.colorScheme.background.copy(alpha = 0.94f)),
                        ),
                    ),
                )
                IconButton(
                    onClick = onBack,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 4.dp, top = 8.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_arrow_left), contentDescription = "Back")
                }
                // Wave 5: manual refresh — re-pull list + force-refresh AniList details.
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.align(Alignment.TopEnd).padding(end = 4.dp, top = 8.dp),
                ) {
                    Icon(painterResource(R.drawable.ic_history), contentDescription = "Refresh")
                }
                Column(
                    Modifier.align(Alignment.BottomStart).padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(8.dp)) {
                        Text(
                            UiFormat.detailStatusLabel(detail),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        )
                    }
                    Text(detail.title, style = MaterialTheme.typography.headlineSmall, color = Color.White)
                    val meta = UiFormat.showMeta(detail)
                    if (meta.isNotEmpty()) {
                        Text(meta, style = MaterialTheme.typography.bodySmall, color = Color(0xFFC4C7C5))
                    }
                }
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val next = detail.nextEpisode
                Button(
                    onClick = { next?.let(onPlay) },
                    enabled = next != null,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(if (next != null) "▶ Continue EP ${next.number}" else "Completed")
                }
                OutlinedButton(onClick = onRematch, modifier = Modifier.weight(1f)) {
                    Text("↻ Rematch")
                }
            }
        }
        item { AniListDetailsBlock(detail) }
        items(detail.episodes, key = { it.number }) { row ->
            EpisodeItem(row = row, onClick = { onPlay(row) }, onToggleWatched = { onToggleWatched(row) })
        }
        item { Spacer(Modifier.height(24.dp)) }
    }
}

/**
 * Wave 5: the six AniList fields, rendered from the Room cache. When nothing
 * is cached yet (never fetched / offline first open) the block is omitted
 * entirely — no skeleton, no banner, the rest of the page renders as before.
 */
@Composable
private fun AniListDetailsBlock(detail: ShowDetail) {
    val facts = UiFormat.detailFacts(detail)
    val genres = UiFormat.genresLabel(detail.genres)
    val synopsis = detail.synopsis?.takeIf { it.isNotBlank() }
    if (facts == null && genres == null && synopsis == null) return
    var expanded by remember(detail.mediaId) { mutableStateOf(false) }
    val isLong = synopsis != null && (synopsis.length > 180 || synopsis.count { it == '\n' } >= 3)
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (facts != null) {
            Text(
                facts,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
        }
        if (genres != null) {
            Text(
                genres,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (synopsis != null) {
            Text(
                synopsis,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (expanded || !isLong) Int.MAX_VALUE else 3,
                overflow = TextOverflow.Ellipsis,
            )
            if (isLong) {
                TextButton(
                    onClick = { expanded = !expanded },
                    contentPadding = PaddingValues(0.dp),
                ) {
                    Text(if (expanded) "less" else "more")
                }
            }
        }
    }
}

@Composable
private fun EpisodeItem(row: EpisodeRow, onClick: () -> Unit, onToggleWatched: () -> Unit = {}) {
    ElevatedCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp, vertical = 5.dp)
            .clickable(enabled = row.fileUri != null, onClick = onClick),
    ) {
        Column(Modifier.fillMaxWidth().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .width(64.dp)
                        .height(40.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                    contentAlignment = Alignment.Center,
                ) {
                    Text("${row.number}", style = MaterialTheme.typography.labelMedium)
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        row.title ?: "Episode ${row.number}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                when {
                    row.upNext -> Text(
                        "UP NEXT",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    row.inProgress -> Text(
                        "RESUME",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                IconButton(onClick = onToggleWatched) {
                    Icon(
                        painterResource(R.drawable.ic_check),
                        contentDescription = if (row.watched) "Mark unwatched" else "Mark watched",
                        tint = if (row.watched) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                        },
                    )
                }
            }
            if (row.bannerUrl != null) {
                Spacer(Modifier.height(8.dp))
                AsyncImage(
                    model = row.bannerUrl,
                    contentDescription = "Episode ${row.number} banner",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(96.dp)
                        .clip(RoundedCornerShape(10.dp)),
                )
            }
            if (row.synopsis != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    row.synopsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val sub = UiFormat.episodeSubtitle(row.group, row.resolution, row.fileName)
            if (sub.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    sub,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

// ------------------------------------------------------------------- Continue

@Composable
fun ContinueScreen(vm: LibraryViewModel) {
    val state by vm.continueWatching.state.collectAsStateWithLifecycle()
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Continue", style = MaterialTheme.typography.headlineSmall)
        when (val s = state) {
            ContinueUiState.Loading -> CircularProgressIndicator()
            ContinueUiState.Empty -> Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Nothing in progress yet", style = MaterialTheme.typography.bodyMedium)
                Text(
                    "Episodes you start but don't finish show up here, with the exact second you stopped.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            is ContinueUiState.Item -> {
                val item = s.item
                val ctx = LocalContext.current
                ElevatedCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = item.fileUri != null) {
                            val fileUri = item.fileUri ?: return@clickable
                            ctx.startActivity(
                                PlayerActivity.intent(
                                    ctx,
                                    mediaId = item.mediaId,
                                    episode = item.episode,
                                    fileUri = fileUri,
                                    showTitle = item.showTitle,
                                ),
                            )
                        },
                ) {
                    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            Modifier
                                .width(64.dp)
                                .height(88.dp)
                                .clip(RoundedCornerShape(12.dp)),
                        ) {
                            CoverArt(item.coverUrl, item.coverColor, item.showTitle)
                        }
                        Spacer(Modifier.width(14.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(item.showTitle, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text("EP ${item.episode}", style = MaterialTheme.typography.bodyMedium)
                            Text(
                                UiFormat.continueProgress(item),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                Text(
                    if (item.fileUri != null) "Tap to resume in the player." else "No file mapped to this episode yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

// ----------------------------------------------------------------- Cover art

@Composable
fun CoverArt(coverUrl: String?, coverColor: Long?, title: String, modifier: Modifier = Modifier) {
    val base = coverColor?.let { Color(it.toInt()) } ?: MaterialTheme.colorScheme.surfaceVariant
    val brush = Brush.linearGradient(listOf(base, lerp(base, Color.Black, 0.45f)))
    Box(modifier.background(brush)) {
        if (!coverUrl.isNullOrBlank()) {
            AsyncImage(
                model = coverUrl,
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
