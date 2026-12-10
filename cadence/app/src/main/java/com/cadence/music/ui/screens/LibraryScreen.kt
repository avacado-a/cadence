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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DownloadDone
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cadence.music.data.auth.AuthStore
import com.cadence.music.data.db.CadenceDatabase
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.Track
import com.cadence.music.data.repo.NetworkMonitor
import com.cadence.music.download.DownloadRepository
import com.cadence.music.network.ytm.YtmClient
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.TrackRow
import kotlinx.coroutines.launch

private enum class LibraryTab(val label: String, val browseId: String?) {
    PLAYLISTS("Playlists", "FEmusic_liked_playlists"),
    LIKED("Liked Songs", "VLLM"),
    DOWNLOADS("Downloads", null),
    ALBUMS("Albums", "FEmusic_liked_albums"),
    ARTISTS("Artists", "FEmusic_library_corpus_track_artists"),
    HISTORY("History", null),
}

@Composable
fun LibraryScreen(
    ytmClient: YtmClient,
    authStore: AuthStore,
    database: CadenceDatabase,
    downloadRepository: DownloadRepository,
    networkMonitor: NetworkMonitor,
    currentTrackId: String?,
    onPlayTrack: (Track, List<Track>) -> Unit,
    onOpenBrowseItem: (BrowseItem) -> Unit,
    onTrackMore: (Track) -> Unit,
    onOpenSignIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val session by authStore.session.collectAsState()
    val netState by networkMonitor.state.collectAsState()
    val downloads by downloadRepository.allDownloads.collectAsState(initial = emptyList())
    val history by database.playHistoryDao().observeAll().collectAsState(initial = emptyList())

    var activeTab by remember {
        mutableStateOf(if (!netState.isConnected) LibraryTab.DOWNLOADS else LibraryTab.PLAYLISTS)
    }
    var remoteItems by remember { mutableStateOf<List<BrowseItem>>(emptyList()) }
    var likedTracks by remember { mutableStateOf<List<Track>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var showNewPlaylistDialog by remember { mutableStateOf(false) }
    var newPlaylistTitle by remember { mutableStateOf("") }

    LaunchedEffect(activeTab, session.isSignedIn, netState.isConnected) {
        val bId = activeTab.browseId
        if (bId == null || !session.isSignedIn || !netState.isConnected) {
            loading = false
            return@LaunchedEffect
        }
        loading = true
        try {
            if (activeTab == LibraryTab.LIKED) {
                likedTracks = ytmClient.getPlaylist(bId).tracks
            } else {
                remoteItems = ytmClient.getLibrary(bId)
            }
        } finally {
            loading = false
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(LibraryTab.entries) { tab ->
                    FilterChip(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        label = { Text(tab.label) },
                    )
                }
            }

            if (activeTab.browseId != null && !session.isSignedIn) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "Connect YouTube Music",
                        style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    )
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "Sign in once to sync your playlists, liked songs, albums, and listening history two-way.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onOpenSignIn) {
                        Text("Sign In to YouTube Music")
                    }
                }
            } else if (loading) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 140.dp),
                ) {
                    when (activeTab) {
                        LibraryTab.DOWNLOADS -> {
                            val tracks = downloads.map {
                                Track(
                                    id = it.trackId,
                                    title = it.title,
                                    artists = listOf(it.artist),
                                    durationMs = it.durationMs,
                                    thumbnailUrl = it.thumbnailUrl,
                                )
                            }
                            items(downloads, key = { it.trackId }) { dl ->
                                val t = Track(
                                    id = dl.trackId,
                                    title = dl.title,
                                    artists = listOf(dl.artist),
                                    durationMs = dl.durationMs,
                                    thumbnailUrl = dl.thumbnailUrl,
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Box(Modifier.weight(1f)) {
                                        TrackRow(
                                            track = t,
                                            isPlaying = t.id == currentTrackId,
                                            onClick = { onPlayTrack(t, tracks) },
                                        )
                                    }
                                    when (dl.state) {
                                        2 -> Icon(
                                            Icons.Default.DownloadDone,
                                            contentDescription = "Downloaded",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp),
                                        )
                                        3 -> IconButton(
                                            onClick = { downloadRepository.retryDownload(t, dl.isAutoDownload) },
                                        ) {
                                            Icon(
                                                Icons.Default.ErrorOutline,
                                                contentDescription = "Retry failed download",
                                                tint = MaterialTheme.colorScheme.error,
                                                modifier = Modifier.size(18.dp),
                                            )
                                        }
                                        else -> CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                        )
                                    }
                                    IconButton(onClick = { downloadRepository.removeDownload(dl.trackId) }) {
                                        Icon(Icons.Default.Delete, contentDescription = "Delete download")
                                    }
                                }
                            }
                        }
                        LibraryTab.HISTORY -> {
                            val tracks = history.map {
                                Track(
                                    id = it.trackId,
                                    title = it.title,
                                    artists = listOf(it.artist),
                                    durationMs = it.durationListenedMs,
                                    thumbnailUrl = it.thumbnailUrl,
                                    isVideo = it.isVideo,
                                )
                            }
                            items(history, key = { it.id }) { ev ->
                                val t = Track(
                                    id = ev.trackId,
                                    title = ev.title,
                                    artists = listOf(ev.artist),
                                    durationMs = ev.durationListenedMs,
                                    thumbnailUrl = ev.thumbnailUrl,
                                    isVideo = ev.isVideo,
                                )
                                TrackRow(
                                    track = t,
                                    isPlaying = t.id == currentTrackId,
                                    onClick = { onPlayTrack(t, listOf(t)) },
                                    onMoreClick = { onTrackMore(t) },
                                )
                            }
                        }
                        LibraryTab.LIKED -> {
                            items(likedTracks, key = { it.id }) { track ->
                                TrackRow(
                                    track = track,
                                    isPlaying = track.id == currentTrackId,
                                    onClick = { onPlayTrack(track, likedTracks) },
                                    onMoreClick = { onTrackMore(track) },
                                )
                            }
                        }
                        else -> {
                            items(remoteItems, key = { it.id + it.title }) { item ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onOpenBrowseItem(item) }
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    CadenceArtwork(
                                        url = item.thumbnailUrl,
                                        contentDescription = item.title,
                                        isCircle = item is BrowseItem.ArtistItem,
                                        modifier = Modifier.size(56.dp),
                                    )
                                    Spacer(Modifier.width(14.dp))
                                    Column {
                                        Text(item.title, style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold))
                                        Text(item.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        if (activeTab == LibraryTab.PLAYLISTS && session.isSignedIn) {
            FloatingActionButton(
                onClick = { showNewPlaylistDialog = true },
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 16.dp, bottom = 92.dp),
            ) {
                Icon(Icons.Default.Add, contentDescription = "New Playlist")
            }
        }
    }

    if (showNewPlaylistDialog) {
        AlertDialog(
            onDismissRequest = { showNewPlaylistDialog = false },
            title = { Text("Create YouTube Music Playlist") },
            text = {
                OutlinedTextField(
                    value = newPlaylistTitle,
                    onValueChange = { newPlaylistTitle = it },
                    placeholder = { Text("Playlist name") },
                    singleLine = true,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val title = newPlaylistTitle.trim()
                    if (title.isNotEmpty()) {
                        scope.launch {
                            ytmClient.createPlaylist(title)
                            remoteItems = ytmClient.getLibrary("FEmusic_liked_playlists")
                        }
                    }
                    newPlaylistTitle = ""
                    showNewPlaylistDialog = false
                }) { Text("Create") }
            },
            dismissButton = {
                TextButton(onClick = { showNewPlaylistDialog = false }) { Text("Cancel") }
            },
        )
    }
}
