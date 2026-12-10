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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.SearchFilter
import com.cadence.music.data.model.SearchResults
import com.cadence.music.data.model.Track
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.TrackRow
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SearchScreen(
    ytmClient: YtmClient,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val focusManager = LocalFocusManager.current
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var liveResults by remember { mutableStateOf<SearchResults?>(null) }
    var isLiveSearching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<SearchResults?>(null) }
    var loading by remember { mutableStateOf(false) }

    fun executeSearch(q: String, f: SearchFilter = filter) {
        if (q.isBlank()) return
        focusManager.clearFocus()
        scope.launch {
            loading = true
            results = if (f == SearchFilter.ALL) {
                coroutineScope {
                    val allDef = async { ytmClient.search(q, SearchFilter.ALL) }
                    val songsDef = async { ytmClient.search(q, SearchFilter.SONGS) }
                    val allRes = allDef.await()
                    val songItems = songsDef.await().sections.flatMap { it.items }
                    if (songItems.isEmpty()) {
                        allRes
                    } else {
                        val existingSections = allRes.sections.toMutableList()
                        val songsIdx = existingSections.indexOfFirst { it.title.equals("Songs", ignoreCase = true) }
                        if (songsIdx >= 0) {
                            val merged = (existingSections[songsIdx].items + songItems).distinctBy { it.id }
                            existingSections[songsIdx] = existingSections[songsIdx].copy(items = merged)
                        } else {
                            existingSections.add(
                                com.cadence.music.data.model.SearchSection(
                                    title = "Songs",
                                    items = songItems.distinctBy { it.id },
                                )
                            )
                        }
                        allRes.copy(sections = existingSections)
                    }
                }
            } else {
                ytmClient.search(q, f)
            }
            loading = false
        }
    }

    LaunchedEffect(query) {
        if (query.isBlank()) {
            suggestions = emptyList()
            liveResults = null
            isLiveSearching = false
            results = null
            return@LaunchedEffect
        }
        delay(280)
        isLiveSearching = true
        coroutineScope {
            val sugDef = async { ytmClient.getSearchSuggestions(query) }
            val liveDef = async { ytmClient.search(query, SearchFilter.ALL) }
            suggestions = sugDef.await()
            liveResults = liveDef.await()
        }
        isLiveSearching = false
    }

    Column(modifier = modifier.fillMaxSize()) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            placeholder = { Text("Search songs, artists, albums, videos...") },
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
            trailingIcon = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (isLiveSearching) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                    }
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { query = ""; liveResults = null; results = null }) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear")
                        }
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(28.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = { executeSearch(query) }),
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            items(SearchFilter.entries) { f ->
                FilterChip(
                    selected = filter == f,
                    onClick = {
                        filter = f
                        if (query.isNotBlank()) executeSearch(query, f)
                    },
                    label = { Text(f.label) },
                )
            }
        }

        if (loading) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (results != null) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 140.dp, top = 4.dp),
            ) {
                results?.sections.orEmpty().forEach { sec ->
                    item {
                        Text(
                            text = sec.title,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    val tracks = sec.items.mapNotNull {
                        when (it) {
                            is BrowseItem.SongItem -> it.track
                            is BrowseItem.VideoItem -> it.track
                            else -> null
                        }
                    }
                    items(sec.items, key = { it.id + it.title + sec.title }) { item ->
                        when (item) {
                            is BrowseItem.SongItem -> TrackRow(
                                track = item.track,
                                isPlaying = item.track.id == currentTrackId,
                                onClick = { onPlayTrack(item.track, tracks) },
                                onMoreClick = { onTrackMore(item.track) },
                            )
                            is BrowseItem.VideoItem -> TrackRow(
                                track = item.track,
                                isPlaying = item.track.id == currentTrackId,
                                onClick = { onPlayTrack(item.track, tracks) },
                                onMoreClick = { onTrackMore(item.track) },
                            )
                            else -> Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenBrowseItem(item) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CadenceArtwork(
                                    url = item.thumbnailUrl,
                                    contentDescription = item.title,
                                    isCircle = item is BrowseItem.ArtistItem,
                                    modifier = Modifier.size(52.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(item.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                    Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        } else {
            val quickMatches = liveResults?.sections.orEmpty().flatMap { it.items }.distinctBy { it.id }.take(8)
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = 140.dp),
            ) {
                if (quickMatches.isNotEmpty()) {
                    item {
                        Text(
                            text = "Top Matches",
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    val quickTracks = quickMatches.mapNotNull {
                        when (it) {
                            is BrowseItem.SongItem -> it.track
                            is BrowseItem.VideoItem -> it.track
                            else -> null
                        }
                    }
                    items(quickMatches, key = { "live_${it.id}_${it.title}" }) { item ->
                        when (item) {
                            is BrowseItem.SongItem -> TrackRow(
                                track = item.track,
                                isPlaying = item.track.id == currentTrackId,
                                onClick = { onPlayTrack(item.track, quickTracks) },
                                onMoreClick = { onTrackMore(item.track) },
                            )
                            is BrowseItem.VideoItem -> TrackRow(
                                track = item.track,
                                isPlaying = item.track.id == currentTrackId,
                                onClick = { onPlayTrack(item.track, quickTracks) },
                                onMoreClick = { onTrackMore(item.track) },
                            )
                            else -> Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onOpenBrowseItem(item) }
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CadenceArtwork(
                                    url = item.thumbnailUrl,
                                    contentDescription = item.title,
                                    isCircle = item is BrowseItem.ArtistItem,
                                    modifier = Modifier.size(44.dp),
                                )
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(item.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                    Text(item.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { executeSearch(query) }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(12.dp))
                            Text(
                                "See all results for \"${query.trim()}\"",
                                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
                items(suggestions) { sug ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                query = sug
                                executeSearch(sug)
                            }
                            .padding(horizontal = 20.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.Search,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(16.dp))
                        Text(sug, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
        }
    }
}
