package com.cadence.music.ui

import android.view.LayoutInflater
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BarChart
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Explore
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.QueueMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.ui.PlayerView
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.cadence.music.AppContainer
import com.cadence.music.R
import com.cadence.music.data.model.BrowseItem
import com.cadence.music.data.model.Track
import com.cadence.music.ui.components.CadenceArtwork
import com.cadence.music.ui.components.CadenceIntroOverlay
import com.cadence.music.ui.components.FloatingMiniPlayer
import com.cadence.music.ui.screens.AlbumDetailScreen
import com.cadence.music.ui.screens.ArtistDetailScreen
import com.cadence.music.ui.screens.ExploreScreen
import com.cadence.music.ui.screens.HomeScreen
import com.cadence.music.ui.screens.KineticStageScreen
import com.cadence.music.ui.screens.LibraryScreen
import com.cadence.music.ui.screens.NowPlayingSheet
import com.cadence.music.ui.screens.PlaylistDetailScreen
import com.cadence.music.ui.screens.SearchScreen
import com.cadence.music.ui.screens.SettingsScreen
import com.cadence.music.ui.screens.SignInScreen
import com.cadence.music.ui.screens.StatsDashboardScreen
import com.cadence.music.ui.theme.CadenceTheme
import com.cadence.music.ui.theme.rememberAlbumPalette
import java.net.URLDecoder
import java.net.URLEncoder

private object Routes {
    const val HOME = "home"
    const val EXPLORE = "explore"
    const val SEARCH = "search"
    const val LIBRARY = "library"
    const val SETTINGS = "settings"
    const val STATS = "stats"
    const val SIGN_IN = "signin"
    const val PLAYLIST = "playlist/{id}"
    const val ALBUM = "album/{id}"
    const val ARTIST = "artist/{id}"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CadenceApp(container: AppContainer) {
    val settings by container.settingsRepository.settings.collectAsState()
    val session by container.authStore.session.collectAsState()
    val pc = container.playbackController
    val currentTrack by pc.currentTrack.collectAsState()
    val isPlaying by pc.isPlaying.collectAsState()
    val isBuffering by pc.isBuffering.collectAsState()
    val positionMs by pc.positionMs.collectAsState()
    val bufferedPositionMs by pc.bufferedPositionMs.collectAsState()
    val durationMs by pc.durationMs.collectAsState()
    val isInPipMode by pc.isInPipModeFlow.collectAsState()
    val isVideoMode by pc.isVideoMode.collectAsState()

    val palette = rememberAlbumPalette(currentTrack?.highResThumbnailUrl)
    val navController = rememberNavController()
    val backStack by navController.currentBackStackEntryAsState()
    val currentRoute = backStack?.destination?.route

    var isNowPlayingOpen by remember { mutableStateOf(false) }
    var isStageModeOpen by remember { mutableStateOf(false) }
    var actionSheetTrack by remember { mutableStateOf<Track?>(null) }
    var showSplash by remember { mutableStateOf(!container.hasPlayedColdStartIntro) }

    LaunchedEffect(showSplash) {
        if (showSplash) {
            container.hasPlayedColdStartIntro = true
        }
    }

    fun openBrowseItem(item: BrowseItem) {
        val encoded = URLEncoder.encode(item.id, "UTF-8")
        when (item) {
            is BrowseItem.AlbumItem -> navController.navigate("album/$encoded")
            is BrowseItem.ArtistItem -> navController.navigate("artist/$encoded")
            is BrowseItem.PlaylistItem -> navController.navigate("playlist/$encoded")
            is BrowseItem.SongItem -> pc.playTrack(item.track)
            is BrowseItem.VideoItem -> pc.playTrack(item.track)
        }
    }

    val topLevelRoutes = setOf(Routes.HOME, Routes.EXPLORE, Routes.SEARCH, Routes.LIBRARY)

    CadenceTheme(themeMode = settings.themeMode, albumPalette = palette) {
        if (isInPipMode) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black),
                contentAlignment = Alignment.Center,
            ) {
                if (isVideoMode) {
                    AndroidView(
                        factory = { ctx ->
                            (LayoutInflater.from(ctx).inflate(R.layout.cadence_video_view, null) as PlayerView).apply {
                                useController = false
                                player = pc.getPlayerForVideoSurface()
                            }
                        },
                        update = { view ->
                            val p = pc.getPlayerForVideoSurface()
                            if (view.player !== p) view.player = p
                        },
                        onRelease = { it.player = null },
                        modifier = Modifier.fillMaxSize(),
                    )
                } else {
                    CadenceArtwork(
                        url = currentTrack?.highResThumbnailUrl,
                        contentDescription = currentTrack?.title ?: "Now Playing",
                        cornerRadius = 0,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }
            return@CadenceTheme
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    if (currentRoute in topLevelRoutes) {
                        TopAppBar(
                            title = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(
                                        "Cadence",
                                        style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.ExtraBold),
                                    )
                                    if (settings.incognitoMode) {
                                        Spacer(Modifier.width(8.dp))
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(10.dp),
                                        ) {
                                            Row(
                                                Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                            ) {
                                                Icon(Icons.Default.VisibilityOff, contentDescription = null, modifier = Modifier.size(14.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("Incognito", style = MaterialTheme.typography.labelMedium)
                                            }
                                        }
                                    }
                                }
                            },
                            actions = {
                                IconButton(onClick = { navController.navigate(Routes.STATS) }) {
                                    Icon(Icons.Default.BarChart, contentDescription = "Stats & Data")
                                }
                                IconButton(onClick = { navController.navigate(Routes.SETTINGS) }) {
                                    Icon(Icons.Default.Settings, contentDescription = "Settings")
                                }
                                IconButton(onClick = {
                                    if (session.isSignedIn) navController.navigate(Routes.SETTINGS)
                                    else navController.navigate(Routes.SIGN_IN)
                                }) {
                                    if (session.isSignedIn && session.avatarUrl.isNotBlank()) {
                                        CadenceArtwork(
                                            url = session.avatarUrl,
                                            contentDescription = "Account",
                                            isCircle = true,
                                            modifier = Modifier.size(28.dp).clip(CircleShape),
                                        )
                                    } else {
                                        Icon(
                                            Icons.Default.AccountCircle,
                                            contentDescription = "Sign In",
                                            tint = if (session.isSignedIn) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                        )
                    }
                },
                bottomBar = {
                    if (currentRoute in topLevelRoutes) {
                        NavigationBar {
                            NavigationBarItem(
                                selected = currentRoute == Routes.HOME,
                                onClick = {
                                    navController.navigate(Routes.HOME) {
                                        popUpTo(Routes.HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Default.Home, contentDescription = null) },
                                label = { Text("Home") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.EXPLORE,
                                onClick = {
                                    navController.navigate(Routes.EXPLORE) {
                                        popUpTo(Routes.HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Default.Explore, contentDescription = null) },
                                label = { Text("Explore") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.SEARCH,
                                onClick = {
                                    navController.navigate(Routes.SEARCH) {
                                        popUpTo(Routes.HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Default.Search, contentDescription = null) },
                                label = { Text("Search") },
                            )
                            NavigationBarItem(
                                selected = currentRoute == Routes.LIBRARY,
                                onClick = {
                                    navController.navigate(Routes.LIBRARY) {
                                        popUpTo(Routes.HOME) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(Icons.Default.LibraryMusic, contentDescription = null) },
                                label = { Text("Library") },
                            )
                        }
                    }
                },
            ) { innerPadding ->
                Box(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                    NavHost(
                        navController = navController,
                        startDestination = Routes.HOME,
                    ) {
                        composable(Routes.HOME) {
                            HomeScreen(
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onPlayTrack = { t, _ -> pc.playTrack(t, listOf(t), 0, "Radio • ${t.title}") },
                                onOpenBrowseItem = ::openBrowseItem,
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                        composable(Routes.EXPLORE) {
                            ExploreScreen(
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onPlayTrack = { t, _ -> pc.playTrack(t, listOf(t), 0, "Radio • ${t.title}") },
                                onOpenBrowseItem = ::openBrowseItem,
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                        composable(Routes.SEARCH) {
                            SearchScreen(
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onPlayTrack = { t, _ -> pc.playTrack(t, listOf(t), 0, "Radio • ${t.title}") },
                                onOpenBrowseItem = ::openBrowseItem,
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                        composable(Routes.LIBRARY) {
                            LibraryScreen(
                                ytmClient = container.ytmClient,
                                authStore = container.authStore,
                                database = container.database,
                                downloadRepository = container.downloadRepository,
                                networkMonitor = container.networkMonitor,
                                currentTrackId = currentTrack?.id,
                                onPlayTrack = { t, q ->
                                    if (q.size <= 1) pc.playTrack(t, listOf(t), 0, "Radio • ${t.title}")
                                    else pc.playTrack(t, q, q.indexOf(t).coerceAtLeast(0), "Library")
                                },
                                onOpenBrowseItem = ::openBrowseItem,
                                onTrackMore = { actionSheetTrack = it },
                                onOpenSignIn = { navController.navigate(Routes.SIGN_IN) },
                            )
                        }
                        composable(Routes.SETTINGS) {
                            SettingsScreen(
                                container = container,
                                onBack = { navController.popBackStack() },
                                onOpenSignIn = { navController.navigate(Routes.SIGN_IN) },
                                onOpenStats = { navController.navigate(Routes.STATS) },
                            )
                        }
                        composable(Routes.STATS) {
                            StatsDashboardScreen(
                                container = container,
                                onBack = { navController.popBackStack() },
                            )
                        }
                        composable(Routes.SIGN_IN) {
                            SignInScreen(
                                authStore = container.authStore,
                                ytmClient = container.ytmClient,
                                onBack = { navController.popBackStack() },
                                onSignedIn = {
                                    navController.popBackStack()
                                    navController.navigate(Routes.HOME) {
                                        popUpTo(Routes.HOME) { inclusive = true }
                                    }
                                },
                            )
                        }
                        composable(
                            route = Routes.PLAYLIST,
                            arguments = listOf(navArgument("id") { type = NavType.StringType }),
                        ) { entry ->
                            val id = URLDecoder.decode(entry.arguments?.getString("id").orEmpty(), "UTF-8")
                            PlaylistDetailScreen(
                                browseId = id,
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onBack = { navController.popBackStack() },
                                onPlayTracks = { list, idx, shuf ->
                                    if (shuf && !pc.shuffleEnabled.value) pc.toggleShuffle()
                                    pc.playTrack(list[idx], list, idx, "Playlist")
                                },
                                onDownloadAll = { container.downloadRepository.downloadAll(it) },
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                        composable(
                            route = Routes.ALBUM,
                            arguments = listOf(navArgument("id") { type = NavType.StringType }),
                        ) { entry ->
                            val id = URLDecoder.decode(entry.arguments?.getString("id").orEmpty(), "UTF-8")
                            AlbumDetailScreen(
                                browseId = id,
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onBack = { navController.popBackStack() },
                                onPlayTracks = { list, idx, shuf ->
                                    if (shuf && !pc.shuffleEnabled.value) pc.toggleShuffle()
                                    pc.playTrack(list[idx], list, idx, "Album")
                                },
                                onDownloadAll = { container.downloadRepository.downloadAll(it) },
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                        composable(
                            route = Routes.ARTIST,
                            arguments = listOf(navArgument("id") { type = NavType.StringType }),
                        ) { entry ->
                            val id = URLDecoder.decode(entry.arguments?.getString("id").orEmpty(), "UTF-8")
                            ArtistDetailScreen(
                                browseId = id,
                                ytmClient = container.ytmClient,
                                currentTrackId = currentTrack?.id,
                                onBack = { navController.popBackStack() },
                                onPlayTrack = { t, q -> pc.playTrack(t, q, q.indexOf(t).coerceAtLeast(0), "Artist Top Songs") },
                                onOpenBrowseItem = ::openBrowseItem,
                                onTrackMore = { actionSheetTrack = it },
                            )
                        }
                    }

                    // Floating Mini-Player
                    val active = currentTrack
                    if (active != null && !isNowPlayingOpen && currentRoute != Routes.SIGN_IN) {
                        FloatingMiniPlayer(
                            track = active,
                            isPlaying = isPlaying,
                            isBuffering = isBuffering,
                            positionMs = positionMs,
                            bufferedPositionMs = bufferedPositionMs,
                            durationMs = durationMs,
                            swipeToSkip = settings.swipeMiniPlayerToSkip,
                            onClick = { isNowPlayingOpen = true },
                            onPlayPause = pc::togglePlayPause,
                            onLikeToggle = pc::toggleLikeCurrentTrack,
                            onSwipeNext = pc::skipNext,
                            onSwipePrev = pc::skipPrevious,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .let { if (currentRoute !in topLevelRoutes) it.navigationBarsPadding() else it },
                        )
                    }
                }
            }

            // Full-screen Now Playing Sheet
            AnimatedVisibility(
                visible = isNowPlayingOpen && currentTrack != null,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it }),
            ) {
                NowPlayingSheet(
                    container = container,
                    palette = palette,
                    onCollapse = { isNowPlayingOpen = false },
                    onNavigateArtist = { artistId ->
                        val encoded = URLEncoder.encode(artistId, "UTF-8")
                        navController.navigate("artist/$encoded")
                    },
                    onNavigateAlbum = { albumId ->
                        val encoded = URLEncoder.encode(albumId, "UTF-8")
                        navController.navigate("album/$encoded")
                    },
                    onOpenStage = { isStageModeOpen = true },
                )
            }

            // Full-screen Kinetic Stage Mode
            AnimatedVisibility(
                visible = isStageModeOpen && currentTrack != null,
                enter = slideInVertically(initialOffsetY = { it }),
                exit = slideOutVertically(targetOffsetY = { it }),
            ) {
                val active = currentTrack
                if (active != null) {
                    val lyrics by pc.lyrics.collectAsState()
                    KineticStageScreen(
                        visualizerSink = container.visualizerSink,
                        lyrics = lyrics,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        isPlaying = isPlaying,
                        trackTitle = active.title,
                        trackArtist = active.artistDisplay,
                        palette = palette,
                        onTogglePlayPause = pc::togglePlayPause,
                        onNext = pc::skipNext,
                        onPrev = pc::skipPrevious,
                        onClose = { isStageModeOpen = false },
                    )
                }
            }
        }
    }

    actionSheetTrack?.let { target ->
        ModalBottomSheet(onDismissRequest = { actionSheetTrack = null }) {
            Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
                Text(
                    target.title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                )
                SheetActionRow(Icons.AutoMirrored.Filled.PlaylistAdd, "Play Next") {
                    pc.addToQueueNext(target)
                    actionSheetTrack = null
                }
                SheetActionRow(Icons.AutoMirrored.Filled.QueueMusic, "Add to Queue") {
                    pc.addToQueueEnd(target)
                    actionSheetTrack = null
                }
                SheetActionRow(Icons.Default.Download, "Download Offline") {
                    container.downloadRepository.downloadTrack(target)
                    actionSheetTrack = null
                }
                target.artistIds.firstOrNull()?.let { aId ->
                    SheetActionRow(Icons.Default.Person, "Go to Artist") {
                        actionSheetTrack = null
                        val encoded = URLEncoder.encode(aId, "UTF-8")
                        navController.navigate("artist/$encoded")
                    }
                }
            }
        }
    }

    if (showSplash) {
        CadenceIntroOverlay(onFinished = { showSplash = false })
    }
}

@Composable
private fun SheetActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(icon, contentDescription = null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
