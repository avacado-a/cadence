package com.cadence.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.HomeFeed
import com.cadence.music.data.model.Track
import com.cadence.music.network.ytm.YtmClient

@Composable
fun ExploreScreen(
    ytmClient: YtmClient,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    var feed by remember { mutableStateOf<HomeFeed?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        loading = true
        feed = ytmClient.getExplore()
        loading = false
    }

    if (loading && feed == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(top = 8.dp, bottom = 140.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        items(feed?.sections.orEmpty(), key = { it.title + it.items.size }) { section ->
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
