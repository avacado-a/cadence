package com.cadence.music.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cadence.music.data.model.AlbumDetail
import com.cadence.music.data.model.ArtistDetail
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.PlaylistDetail
import com.cadence.music.data.model.Track
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.TrackRow

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistDetailScreen(
    browseId: String,
    ytmClient: YtmClient,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onDownloadAll: (List<Track>) -> Unit,
    onTrackMore: (Track) -> Unit,
) {
    var detail by remember { mutableStateOf<PlaylistDetail?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(browseId) {
        loading = true
        detail = ytmClient.getPlaylist(browseId)
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(detail?.title ?: "Playlist", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val d = detail ?: return@Scaffold
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 140.dp),
            ) {
                item {
                    DetailHeader(
                        title = d.title,
                        subtitle = d.subtitle.ifBlank { d.trackCountText.orEmpty() },
                        thumbnailUrl = d.thumbnailUrl,
                        onPlayAll = { if (d.tracks.isNotEmpty()) onPlayTracks(d.tracks, 0, false) },
                        onShuffle = { if (d.tracks.isNotEmpty()) onPlayTracks(d.tracks.shuffled(), 0, true) },
                        onDownloadAll = { if (d.tracks.isNotEmpty()) onDownloadAll(d.tracks) },
                    )
                }
                items(d.tracks, key = { it.id + it.title }) { track ->
                    TrackRow(
                        track = track,
                        isPlaying = track.id == currentTrackId,
                        onClick = { onPlayTracks(d.tracks, d.tracks.indexOf(track).coerceAtLeast(0), false) },
                        onMoreClick = { onTrackMore(track) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumDetailScreen(
    browseId: String,
    ytmClient: YtmClient,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTracks: (List<Track>, Int, Boolean) -> Unit,
    onDownloadAll: (List<Track>) -> Unit,
    onTrackMore: (Track) -> Unit,
) {
    var detail by remember { mutableStateOf<AlbumDetail?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(browseId) {
        loading = true
        detail = ytmClient.getAlbum(browseId)
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(detail?.title ?: "Album", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val d = detail ?: return@Scaffold
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 140.dp),
            ) {
                item {
                    DetailHeader(
                        title = d.title,
                        subtitle = listOfNotNull(d.artist, d.year).joinToString(" • "),
                        thumbnailUrl = d.thumbnailUrl,
                        onPlayAll = { if (d.tracks.isNotEmpty()) onPlayTracks(d.tracks, 0, false) },
                        onShuffle = { if (d.tracks.isNotEmpty()) onPlayTracks(d.tracks.shuffled(), 0, true) },
                        onDownloadAll = { if (d.tracks.isNotEmpty()) onDownloadAll(d.tracks) },
                    )
                }
                items(d.tracks, key = { it.id + it.title }) { track ->
                    TrackRow(
                        track = track,
                        isPlaying = track.id == currentTrackId,
                        onClick = { onPlayTracks(d.tracks, d.tracks.indexOf(track).coerceAtLeast(0), false) },
                        onMoreClick = { onTrackMore(track) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ArtistDetailScreen(
    browseId: String,
    ytmClient: YtmClient,
    currentTrackId: String?,
    onBack: () -> Unit,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
) {
    var detail by remember { mutableStateOf<ArtistDetail?>(null) }
    var loading by remember { mutableStateOf(true) }

    LaunchedEffect(browseId) {
        loading = true
        detail = ytmClient.getArtist(browseId)
        loading = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(detail?.name ?: "Artist", maxLines = 1) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        if (loading) {
            Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else {
            val d = detail ?: return@Scaffold
            LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(bottom = 140.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        CadenceArtwork(
                            url = d.thumbnailUrl,
                            contentDescription = d.name,
                            isCircle = true,
                            modifier = Modifier.size(140.dp),
                        )
                        Spacer(Modifier.height(12.dp))
                        Text(d.name, style = MaterialTheme.typography.headlineMedium)
                        d.subscriberCount?.let {
                            Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                items(d.sections, key = { it.title + it.items.size }) { section ->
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
    }
}

@Composable
private fun DetailHeader(
    title: String,
    subtitle: String,
    thumbnailUrl: String,
    onPlayAll: () -> Unit,
    onShuffle: () -> Unit,
    onDownloadAll: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CadenceArtwork(
            url = thumbnailUrl,
            contentDescription = title,
            cornerRadius = 18,
            modifier = Modifier.size(196.dp),
        )
        Spacer(Modifier.height(14.dp))
        Text(title, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        if (subtitle.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(14.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = onPlayAll) {
                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Play")
            }
            OutlinedButton(onClick = onShuffle) {
                Icon(Icons.Default.Shuffle, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("Shuffle")
            }
            IconButton(onClick = onDownloadAll) {
                Icon(Icons.Default.Download, contentDescription = "Download all")
            }
        }
    }
}
