package com.cadence.music.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.HomeFeed
import com.cadence.music.data.model.HomeSection
import com.cadence.music.data.model.ShelfLayout
import com.cadence.music.data.model.Track
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.ui.components.BrowseItemCard
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.TrackRow
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    ytmClient: YtmClient,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    var feed by remember { mutableStateOf<HomeFeed?>(null) }
    var loading by remember { mutableStateOf(true) }
    var selectedMoodParams by remember { mutableStateOf<String?>(null) }

    fun load(moodParams: String? = selectedMoodParams) {
        scope.launch {
            loading = true
            feed = ytmClient.getHome(moodParams = moodParams)
            loading = false
        }
    }

    LaunchedEffect(Unit) {
        load(null)
    }

    if (loading && feed == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    val currentFeed = feed ?: HomeFeed()

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(bottom = 140.dp, top = 8.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        if (currentFeed.moodChips.isNotEmpty()) {
            item {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item {
                        FilterChip(
                            selected = selectedMoodParams == null,
                            onClick = {
                                if (selectedMoodParams != null) {
                                    selectedMoodParams = null
                                    load(null)
                                }
                            },
                            label = { Text("All") },
                        )
                    }
                    items(currentFeed.moodChips, key = { it.params }) { chip ->
                        val selected = selectedMoodParams == chip.params || chip.isSelected
                        FilterChip(
                            selected = selected,
                            onClick = {
                                val next = if (selectedMoodParams == chip.params) null else chip.params
                                selectedMoodParams = next
                                load(next)
                            },
                            label = { Text(chip.title) },
                        )
                    }
                }
            }
        }

        if (currentFeed.sections.isEmpty() && !loading) {
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text("Could not load YouTube Music feed", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(8.dp))
                    IconButton(onClick = { load() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Retry")
                    }
                }
            }
        }

        val firstSection = currentFeed.sections.firstOrNull()
        val quickItems = firstSection?.items?.take(6).orEmpty()
        if (quickItems.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    quickItems.chunked(2).forEach { rowItems ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            rowItems.forEach { item ->
                                Surface(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(56.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            when (item) {
                                                is BrowseItem.SongItem -> onPlayTrack(item.track, listOf(item.track))
                                                is BrowseItem.VideoItem -> onPlayTrack(item.track, listOf(item.track))
                                                else -> onOpenBrowseItem(item)
                                            }
                                        },
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
                                    shape = RoundedCornerShape(10.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        CadenceArtwork(
                                            url = item.thumbnailUrl,
                                            contentDescription = item.title,
                                            cornerRadius = 8,
                                            modifier = Modifier.size(56.dp),
                                        )
                                        Text(
                                            text = item.title,
                                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(end = 8.dp),
                                        )
                                    }
                                }
                            }
                            if (rowItems.size == 1) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        val remainingSections = if (firstSection != null && firstSection.items.size > 6) {
            listOf(firstSection.copy(items = firstSection.items.drop(6))) + currentFeed.sections.drop(1)
        } else if (quickItems.isNotEmpty()) {
            currentFeed.sections.drop(1)
        } else {
            currentFeed.sections
        }

        items(remainingSections, key = { it.title + it.items.size }) { section ->
            SectionBlock(
                section = section,
                currentTrackId = currentTrackId,
                onPlayTrack = onPlayTrack,
                onOpenBrowseItem = onOpenBrowseItem,
                onTrackMore = onTrackMore,
            )
        }
    }
}

@Composable
fun SectionBlock(
    section: HomeSection,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                section.strapline?.takeIf { it.isNotBlank() }?.let { strap ->
                    Text(
                        text = strap.uppercase(),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(
                    text = section.title,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                )
            }
        }
        Spacer(Modifier.height(6.dp))

        if (section.layout == ShelfLayout.QUICK_PICKS_GRID) {
            val sectionTracks = section.items.mapNotNull {
                when (it) {
                    is BrowseItem.SongItem -> it.track
                    is BrowseItem.VideoItem -> it.track
                    else -> null
                }
            }
            val chunks = sectionTracks.chunked(4)
            LazyRow(
                contentPadding = PaddingValues(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(chunks) { columnTracks ->
                    Column(modifier = Modifier.width(320.dp)) {
                        columnTracks.forEach { track ->
                            TrackRow(
                                track = track,
                                isPlaying = track.id == currentTrackId,
                                onClick = { onPlayTrack(track, sectionTracks) },
                                onMoreClick = { onTrackMore(track) },
                            )
                        }
                    }
                }
            }
        } else {
            val sectionTracks = section.items.mapNotNull {
                when (it) {
                    is BrowseItem.SongItem -> it.track
                    is BrowseItem.VideoItem -> it.track
                    else -> null
                }
            }
            LazyRow(
                contentPadding = PaddingValues(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(section.items, key = { it.id + it.title }) { item ->
                    BrowseItemCard(
                        item = item,
                        onClick = {
                            when (item) {
                                is BrowseItem.SongItem -> onPlayTrack(item.track, sectionTracks.ifEmpty { listOf(item.track) })
                                is BrowseItem.VideoItem -> onPlayTrack(item.track, sectionTracks.ifEmpty { listOf(item.track) })
                                else -> onOpenBrowseItem(item)
                            }
                        },
                    )
                }
            }
        }
    }
}
