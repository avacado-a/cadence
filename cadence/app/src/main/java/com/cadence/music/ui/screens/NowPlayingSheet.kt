package com.cadence.music.ui.screens

import android.app.Activity
import android.app.PictureInPictureParams
import android.util.Rational
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PictureInPictureAlt
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ThumbDown
import androidx.compose.material.icons.outlined.ThumbDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import com.cadence.music.AppContainer
import com.cadence.music.R
import com.cadence.music.data.model.LikeStatus
import com.cadence.music.data.model.Track
import com.cadence.music.network.connect.ConnectHandoffState
import com.cadence.music.ui.components.AnimatedMeshGradient
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.ConnectDevicesSheet
import com.cadence.music.ui.components.TrackRow
import com.cadence.music.ui.components.formatDuration
import com.cadence.music.ui.theme.AlbumPalette

private enum class PlayerSubTab(val label: String) {
    PLAYER("Player"),
    UP_NEXT("Up Next"),
    LYRICS("Lyrics"),
    VISUALIZER("Pulse"),
    RELATED("Related"),
}

@OptIn(UnstableApi::class)
@Composable
fun NowPlayingSheet(
    container: AppContainer,
    palette: AlbumPalette,
    onCollapse: () -> Unit,
    onNavigateArtist: (String) -> Unit,
    onNavigateAlbum: (String) -> Unit = {},
    onOpenStage: () -> Unit = {},
) {
    val context = LocalContext.current
    val pc = container.playbackController
    val settings by container.settingsRepository.settings.collectAsState()
    val track by pc.currentTrack.collectAsState()
    val isPlaying by pc.isPlaying.collectAsState()
    val isBuffering by pc.isBuffering.collectAsState()
    val positionMs by pc.positionMs.collectAsState()
    val durationMs by pc.durationMs.collectAsState()
    val bufferedPositionMs by pc.bufferedPositionMs.collectAsState()
    val cachedPercent by pc.cachedPercent.collectAsState()
    val shuffle by pc.shuffleEnabled.collectAsState()
    val repeatMode by pc.repeatMode.collectAsState()
    val isVideoMode by pc.isVideoMode.collectAsState()
    val streamInfo by pc.streamInfo.collectAsState()
    val lyrics by pc.lyrics.collectAsState()
    val queue by pc.queue.collectAsState()
    val currentIndex by pc.currentIndex.collectAsState()
    val related by pc.relatedTracks.collectAsState()
    val sleepTimer by pc.sleepTimer.collectAsState()
    val sponsorUndo by pc.skippedSegmentUndo.collectAsState()
    val queueSourceLabel by pc.queueSourceLabel.collectAsState()
    val autoplayStartIndex by pc.autoplayStartIndex.collectAsState()
    val isRefreshingRadio by pc.isRefreshingRadio.collectAsState()

    var activeTab by remember { mutableStateOf(PlayerSubTab.PLAYER) }
    var showSleepDialog by remember { mutableStateOf(false) }
    var showConnectSheet by remember { mutableStateOf(false) }
    val connectDevices by container.connectClient.devices.collectAsState()

    val activeTrack = track ?: return

    Box(
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            ),
    ) {
        AnimatedMeshGradient(
            palette = palette,
            animated = settings.animatedNowPlayingGradient,
        )

        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Top bar: Collapse + Song/Video pill + PiP + Sleep Timer
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                IconButton(onClick = onCollapse) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = "Collapse", tint = Color.White)
                }

                SingleChoiceSegmentedButtonRow {
                    SegmentedButton(
                        selected = !isVideoMode,
                        onClick = { pc.toggleVideoMode(false) },
                        shape = SegmentedButtonDefaults.itemShape(index = 0, count = 2),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Color.White.copy(alpha = 0.22f),
                            activeContentColor = Color.White,
                            inactiveContainerColor = Color.Transparent,
                            inactiveContentColor = Color.White.copy(alpha = 0.65f),
                        ),
                    ) {
                        Text("Song", fontSize = 12.sp)
                    }
                    SegmentedButton(
                        selected = isVideoMode,
                        onClick = {
                            pc.toggleVideoMode(true)
                            activeTab = PlayerSubTab.PLAYER
                        },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 2),
                        colors = SegmentedButtonDefaults.colors(
                            activeContainerColor = Color.White.copy(alpha = 0.22f),
                            activeContentColor = Color.White,
                            inactiveContainerColor = Color.Transparent,
                            inactiveContentColor = Color.White.copy(alpha = 0.65f),
                        ),
                    ) {
                        Text("Video", fontSize = 12.sp)
                    }
                }

                Row {
                    if (isVideoMode && settings.pipEnabled) {
                        IconButton(onClick = {
                            val act = context as? Activity ?: return@IconButton
                            runCatching {
                                val params = PictureInPictureParams.Builder()
                                    .setAspectRatio(Rational(16, 9))
                                    .build()
                                act.enterPictureInPictureMode(params)
                            }
                        }) {
                            Icon(Icons.Default.PictureInPictureAlt, contentDescription = "PiP", tint = Color.White)
                        }
                    }
                    IconButton(onClick = { showConnectSheet = true }) {
                        Icon(
                            Icons.Default.Devices,
                            contentDescription = "Cadence Connect",
                            tint = if (connectDevices.isNotEmpty()) MaterialTheme.colorScheme.primary else Color.White,
                        )
                    }
                    IconButton(onClick = onOpenStage) {
                        Icon(
                            Icons.Default.AutoAwesome,
                            contentDescription = "Stage Mode",
                            tint = Color.White,
                        )
                    }
                    IconButton(onClick = { showSleepDialog = true }) {
                        Icon(
                            Icons.Default.Bedtime,
                            contentDescription = "Sleep timer",
                            tint = if (sleepTimer.active) MaterialTheme.colorScheme.primary else Color.White,
                        )
                    }
                }
            }

            // Tab switcher: Player | Up Next | Lyrics | Related
            TabRow(
                selectedTabIndex = activeTab.ordinal,
                containerColor = Color.Transparent,
                contentColor = Color.White,
            ) {
                PlayerSubTab.entries.forEach { tab ->
                    Tab(
                        selected = activeTab == tab,
                        onClick = { activeTab = tab },
                        text = {
                            Text(
                                tab.label,
                                fontSize = 13.sp,
                                fontWeight = if (activeTab == tab) FontWeight.Bold else FontWeight.Medium,
                                color = if (activeTab == tab) Color.White else Color.White.copy(alpha = 0.6f),
                            )
                        },
                    )
                }
            }

            AnimatedContent(
                targetState = activeTab,
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                label = "playerSubTab",
            ) { tab ->
                when (tab) {
                    PlayerSubTab.PLAYER -> {
                        val rawBadge = streamInfo?.badgeText ?: "RESOLVING..."
                        val fullBadge = when {
                            streamInfo?.isFromCache == true && streamInfo?.audio == null -> rawBadge
                            streamInfo?.audio != null -> "$rawBadge • $cachedPercent% CACHED"
                            else -> rawBadge
                        }
                        PlayerMainContent(
                            track = activeTrack,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            isVideoMode = isVideoMode,
                            positionMs = positionMs,
                            bufferedPositionMs = bufferedPositionMs,
                            durationMs = durationMs,
                            shuffle = shuffle,
                            repeatMode = repeatMode,
                            qualityBadge = fullBadge,
                            sponsorUndoAvailable = sponsorUndo != null,
                            playerProvider = { pc.getPlayerForVideoSurface() },
                            onSeekTo = pc::seekTo,
                            onTogglePlayPause = pc::togglePlayPause,
                            onPrev = pc::skipPrevious,
                            onNext = pc::skipNext,
                            onToggleShuffle = pc::toggleShuffle,
                            onCycleRepeat = pc::cycleRepeatMode,
                            onToggleLike = pc::toggleLikeCurrentTrack,
                            onDislike = {
                                val next = if (activeTrack.likeStatus == LikeStatus.DISLIKE) LikeStatus.INDIFFERENT else LikeStatus.DISLIKE
                                pc.setTrackLikeStatus(activeTrack, next)
                            },
                            onDownload = { container.downloadRepository.downloadTrack(activeTrack) },
                            onUndoSponsor = pc::undoLastSponsorSkip,
                            onTitleClick = {
                                val alb = activeTrack.albumId
                                if (!alb.isNullOrBlank()) {
                                    onCollapse()
                                    onNavigateAlbum(alb)
                                } else {
                                    activeTrack.artistIds.firstOrNull()?.let {
                                        onCollapse()
                                        onNavigateArtist(it)
                                    }
                                }
                            },
                            onArtistClick = {
                                activeTrack.artistIds.firstOrNull()?.let {
                                    onCollapse()
                                    onNavigateArtist(it)
                                }
                            },
                        )
                    }

                PlayerSubTab.UP_NEXT -> {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "PLAYING FROM",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = Color.White.copy(alpha = 0.6f),
                                )
                                Text(
                                    queueSourceLabel,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { pc.refreshRadioRecommendations() },
                                    enabled = !isRefreshingRadio,
                                ) {
                                    if (isRefreshingRadio) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            strokeWidth = 2.dp,
                                            color = Color.White,
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.Refresh,
                                            contentDescription = "Refresh recommendations",
                                            tint = Color.White,
                                        )
                                    }
                                }
                                Text(
                                    "Autoplay",
                                    fontSize = 12.sp,
                                    color = Color.White.copy(alpha = 0.85f),
                                )
                                Spacer(Modifier.width(6.dp))
                                Switch(
                                    checked = settings.endlessRadioEnabled,
                                    onCheckedChange = { pc.setAutoplayEnabled(it) },
                                )
                            }
                        }

                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            itemsIndexed(queue, key = { idx, t -> "${idx}_${t.id}" }) { idx, qTrack ->
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (autoplayStartIndex != null && idx == autoplayStartIndex && autoplayStartIndex!! > 0) {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                        ) {
                                            Text(
                                                "Autoplay • YouTube Music Picks",
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White,
                                            )
                                            Text(
                                                "Similar songs added automatically",
                                                fontSize = 11.sp,
                                                color = Color.White.copy(alpha = 0.65f),
                                            )
                                        }
                                    }
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .background(
                                                if (idx == currentIndex) Color.White.copy(alpha = 0.12f) else Color.Transparent
                                            ),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Box(Modifier.weight(1f)) {
                                            TrackRow(
                                                track = qTrack,
                                                isPlaying = idx == currentIndex,
                                                onClick = { pc.jumpToQueueIndex(idx) },
                                            )
                                        }
                                        if (queue.size > 1) {
                                            IconButton(
                                                onClick = { pc.moveQueueItem(idx, idx - 1) },
                                                enabled = idx > 0,
                                            ) {
                                                Icon(
                                                    Icons.Default.KeyboardArrowUp,
                                                    contentDescription = "Move up",
                                                    tint = if (idx > 0) Color.White.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.2f),
                                                )
                                            }
                                            IconButton(
                                                onClick = { pc.moveQueueItem(idx, idx + 1) },
                                                enabled = idx < queue.lastIndex,
                                            ) {
                                                Icon(
                                                    Icons.Default.KeyboardArrowDown,
                                                    contentDescription = "Move down",
                                                    tint = if (idx < queue.lastIndex) Color.White.copy(alpha = 0.8f) else Color.White.copy(alpha = 0.2f),
                                                )
                                            }
                                            if (idx != currentIndex) {
                                                IconButton(onClick = { pc.removeQueueItem(idx) }) {
                                                    Icon(Icons.Default.Close, contentDescription = "Remove", tint = Color.White.copy(alpha = 0.6f))
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                PlayerSubTab.LYRICS -> {
                    LyricsView(
                        lyrics = lyrics,
                        positionMs = positionMs,
                        fontScale = settings.lyricsFontScale,
                        showRomanization = settings.showRomanization,
                        httpClient = container.okHttpClient,
                        onSeekTo = pc::seekTo,
                        onNudgeOffset = pc::nudgeLyricsOffset,
                        isPlaying = isPlaying,
                        accentColor = palette.primary,
                    )
                }

                PlayerSubTab.VISUALIZER -> {
                    VisualizerView(
                        visualizerSink = container.visualizerSink,
                        isPlaying = isPlaying,
                        palette = palette,
                        trackTitle = activeTrack.title,
                        trackArtist = activeTrack.artistDisplay,
                        onOpenStage = onOpenStage,
                    )
                }

                PlayerSubTab.RELATED -> {
                    LazyColumn(modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(related, key = { idx, t -> "rel_${idx}_${t.id}" }) { idx, rTrack ->
                            TrackRow(
                                track = rTrack,
                                onClick = { pc.playTrack(rTrack, listOf(rTrack), 0, "Radio • ${rTrack.title}") },
                            )
                        }
                    }
                }
            }
            }
        }
    }

    if (showConnectSheet) {
        val authSession by container.authStore.session.collectAsState()
        ConnectDevicesSheet(
            connectClient = container.connectClient,
            authSession = authSession,
            currentHandoffState = {
                if (queue.isEmpty()) null
                else ConnectHandoffState(
                    queue = queue,
                    queueIndex = currentIndex,
                    positionMs = positionMs,
                    isPlaying = isPlaying,
                    queueSourceLabel = queueSourceLabel,
                )
            },
            onDismiss = { showConnectSheet = false },
        )
    }

    if (showSleepDialog) {
        SleepTimerDialog(
            active = sleepTimer.active,
            remainingMs = sleepTimer.remainingMs,
            endOfTrack = sleepTimer.endOfTrack,
            onSelectMinutes = { mins ->
                pc.startSleepTimer(mins, endOfTrack = false)
                showSleepDialog = false
            },
            onSelectEndOfTrack = {
                pc.startSleepTimer(0, endOfTrack = true)
                showSleepDialog = false
            },
            onCancelTimer = {
                pc.cancelSleepTimer()
                showSleepDialog = false
            },
            onDismiss = { showSleepDialog = false },
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun PlayerMainContent(
    track: Track,
    isPlaying: Boolean,
    isBuffering: Boolean,
    isVideoMode: Boolean,
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    shuffle: Boolean,
    repeatMode: Int,
    qualityBadge: String,
    sponsorUndoAvailable: Boolean,
    playerProvider: () -> Player?,
    onSeekTo: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onToggleShuffle: () -> Unit,
    onCycleRepeat: () -> Unit,
    onToggleLike: () -> Unit,
    onDislike: () -> Unit,
    onDownload: () -> Unit,
    onUndoSponsor: () -> Unit,
    onTitleClick: () -> Unit,
    onArtistClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.SpaceBetween,
    ) {
        // Artwork or ExoPlayer Video Surface
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false),
            contentAlignment = Alignment.Center,
        ) {
            if (isVideoMode) {
                key(track.id, isVideoMode) {
                    AndroidView(
                        factory = { ctx ->
                            (LayoutInflater.from(ctx).inflate(R.layout.cadence_video_view, null) as PlayerView).apply {
                                useController = false
                                player = playerProvider()
                            }
                        },
                        update = { view ->
                            val targetPlayer = playerProvider()
                            if (view.player !== targetPlayer) {
                                view.player = targetPlayer
                            }
                        },
                        onRelease = { view ->
                            view.player = null
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(18.dp)),
                    )
                }
            } else {
                CadenceArtwork(
                    url = track.highResThumbnailUrl,
                    contentDescription = track.title,
                    cornerRadius = 24,
                    modifier = Modifier
                        .fillMaxWidth(0.88f)
                        .aspectRatio(1f)
                        .shadow(24.dp, RoundedCornerShape(24.dp)),
                )
            }

            if (sponsorUndoAvailable) {
                Surface(
                    onClick = onUndoSponsor,
                    color = Color.Black.copy(alpha = 0.75f),
                    shape = RoundedCornerShape(20.dp),
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(12.dp),
                ) {
                    Text(
                        "Skipped non-music segment • Tap to Undo",
                        color = Color.White,
                        fontSize = 12.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    )
                }
            }
        }

        Column(modifier = Modifier.fillMaxWidth()) {
            // Quality / Codec / Network badge
            Surface(
                color = Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(10.dp),
            ) {
                Text(
                    text = qualityBadge,
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = track.title,
                        style = MaterialTheme.typography.headlineMedium.copy(color = Color.White, fontWeight = FontWeight.Bold),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClick = onTitleClick),
                    )
                    Text(
                        text = track.artistDisplay,
                        style = MaterialTheme.typography.titleMedium.copy(color = Color.White.copy(alpha = 0.78f)),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(onClick = onArtistClick),
                    )
                }
                IconButton(onClick = onDislike) {
                    Icon(
                        imageVector = if (track.likeStatus == LikeStatus.DISLIKE) Icons.Default.ThumbDown else Icons.Outlined.ThumbDown,
                        contentDescription = "Dislike",
                        tint = Color.White.copy(alpha = 0.8f),
                    )
                }
                IconButton(onClick = onToggleLike) {
                    Icon(
                        imageVector = if (track.likeStatus == LikeStatus.LIKE) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                        contentDescription = "Like",
                        tint = if (track.likeStatus == LikeStatus.LIKE) Color(0xFFFF5E7E) else Color.White,
                    )
                }
                IconButton(onClick = onDownload) {
                    Icon(Icons.Default.Download, contentDescription = "Download", tint = Color.White.copy(alpha = 0.85f))
                }
            }

            // Seekbar with dual-layer buffered/cached indicator
            var dragging by remember { mutableStateOf(false) }
            var dragFraction by remember { mutableFloatStateOf(0f) }
            val currentFraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            val bufferedFraction = if (durationMs > 0L) (bufferedPositionMs.toFloat() / durationMs.toFloat()).coerceIn(currentFraction, 1f) else 0f

            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp)
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(Color.White.copy(alpha = 0.18f)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(bufferedFraction)
                            .height(4.dp)
                            .background(Color.White.copy(alpha = 0.44f)),
                    )
                }
                Slider(
                    value = if (dragging) dragFraction else currentFraction,
                    onValueChange = {
                        dragging = true
                        dragFraction = it
                    },
                    onValueChangeFinished = {
                        dragging = false
                        if (durationMs > 0L) onSeekTo((dragFraction * durationMs).toLong())
                    },
                    colors = SliderDefaults.colors(
                        thumbColor = Color.White,
                        activeTrackColor = Color.White,
                        inactiveTrackColor = Color.Transparent,
                    ),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                val shownMs = if (dragging && durationMs > 0L) (dragFraction * durationMs).toLong() else positionMs
                Text(formatDuration(shownMs), color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
                Text(formatDuration(durationMs), color = Color.White.copy(alpha = 0.7f), fontSize = 12.sp)
            }

            Spacer(Modifier.height(10.dp))

            // Transport Controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(onClick = onToggleShuffle) {
                    Icon(
                        Icons.Default.Shuffle,
                        contentDescription = "Shuffle",
                        tint = if (shuffle) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.65f),
                    )
                }
                IconButton(onClick = onPrev, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                FilledIconButton(
                    onClick = onTogglePlayPause,
                    shape = CircleShape,
                    colors = IconButtonDefaults.filledIconButtonColors(
                        containerColor = Color.White,
                        contentColor = Color.Black,
                    ),
                    modifier = Modifier.size(68.dp),
                ) {
                    if (isBuffering && !isPlaying) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(30.dp),
                            color = Color.Black,
                            strokeWidth = 3.dp,
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            modifier = Modifier.size(38.dp),
                        )
                    }
                }
                IconButton(onClick = onNext, modifier = Modifier.size(52.dp)) {
                    Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = onCycleRepeat) {
                    Icon(
                        imageVector = if (repeatMode == Player.REPEAT_MODE_ONE) Icons.Default.RepeatOne else Icons.Default.Repeat,
                        contentDescription = "Repeat",
                        tint = if (repeatMode != Player.REPEAT_MODE_OFF) MaterialTheme.colorScheme.primary else Color.White.copy(alpha = 0.65f),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun SleepTimerDialog(
    active: Boolean,
    remainingMs: Long,
    endOfTrack: Boolean,
    onSelectMinutes: (Int) -> Unit,
    onSelectEndOfTrack: () -> Unit,
    onCancelTimer: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sleep Timer") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (active) {
                    val status = if (endOfTrack) "Stopping at end of track" else "Remaining: ${formatDuration(remainingMs)}"
                    Text(status, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                    Spacer(Modifier.height(4.dp))
                }
                listOf(10, 15, 30, 45, 60).forEach { mins ->
                    TextButton(onClick = { onSelectMinutes(mins) }, modifier = Modifier.fillMaxWidth()) {
                        Text("$mins minutes (with fade-out)")
                    }
                }
                TextButton(onClick = onSelectEndOfTrack, modifier = Modifier.fillMaxWidth()) {
                    Text("End of current track")
                }
                if (active) {
                    TextButton(onClick = onCancelTimer, modifier = Modifier.fillMaxWidth()) {
                        Text("Turn Off Timer", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
