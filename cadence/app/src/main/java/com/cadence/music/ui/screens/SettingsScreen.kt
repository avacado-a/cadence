package com.cadence.music.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DataUsage
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Lyrics
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cadence.music.AppContainer
import com.cadence.music.BuildConfig
import com.cadence.music.data.model.AudioCodecPref
import com.cadence.music.data.model.AudioQualityTier
import com.cadence.music.data.model.BufferProfile
import com.cadence.music.data.model.DataCapAction
import com.cadence.music.data.model.DataCapPeriod
import com.cadence.music.data.model.EqPreset
import com.cadence.music.data.model.ThemeMode
import com.cadence.music.data.model.VideoQualityTier
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private enum class SettingsPage(val title: String) {
    HUB("Settings"),
    ACCOUNT("Account & YouTube Music"),
    STREAMING("Audio & Streaming"),
    STORAGE("Data Limits & Storage"),
    SOUND("Sound & Equalizer"),
    APPEARANCE("Lyrics & Look"),
    BACKGROUND("Background & Reliability"),
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    container: AppContainer,
    onBack: () -> Unit,
    onOpenSignIn: () -> Unit,
    onOpenStats: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repo = container.settingsRepository
    val s by repo.settings.collectAsState()
    val session by container.authStore.session.collectAsState()
    val activeDeviceName by container.audioEffectsManager.activeDeviceName.collectAsState()

    var currentPage by remember { mutableStateOf(SettingsPage.HUB) }
    var showEqDialog by remember { mutableStateOf(false) }
    var showAdvancedStreaming by remember { mutableStateOf(false) }
    var cacheClearedBanner by remember { mutableStateOf(false) }

    BackHandler(enabled = currentPage != SettingsPage.HUB) {
        currentPage = SettingsPage.HUB
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(currentPage.title) },
                navigationIcon = {
                    IconButton(onClick = {
                        if (currentPage == SettingsPage.HUB) onBack()
                        else currentPage = SettingsPage.HUB
                    }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        AnimatedContent(
            targetState = currentPage,
            transitionSpec = {
                if (targetState == SettingsPage.HUB) {
                    (slideInHorizontally { -it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { it / 3 } + fadeOut())
                } else {
                    (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                }
            },
            label = "settingsPage",
        ) { page ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(bottom = 120.dp),
        ) {
            when (page) {
                SettingsPage.HUB -> {
                    item {
                        Column(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CategoryCard(
                                icon = Icons.Default.AccountCircle,
                                title = "Account & YouTube Music",
                                subtitle = if (session.isSignedIn) {
                                    "Signed in as ${session.accountName.ifBlank { "YouTube Music" }}"
                                } else {
                                    "Sign in to sync playlists, likes & recommendations"
                                },
                                onClick = { currentPage = SettingsPage.ACCOUNT },
                            )
                            CategoryCard(
                                icon = Icons.Default.Speed,
                                title = "Audio & Streaming",
                                subtitle = "Quality (${friendlyAudioLabel(s.wifiAudioQuality)}), Instant Start & Video",
                                onClick = { currentPage = SettingsPage.STREAMING },
                            )
                            CategoryCard(
                                icon = Icons.Default.DataUsage,
                                title = "Data Limits & Storage",
                                subtitle = "Mobile data caps, offline downloads & smart cache",
                                onClick = { currentPage = SettingsPage.STORAGE },
                            )
                            CategoryCard(
                                icon = Icons.Default.Equalizer,
                                title = "Sound & Equalizer",
                                subtitle = "Presets, bass boost, volume leveling & crossfade",
                                onClick = { currentPage = SettingsPage.SOUND },
                            )
                            CategoryCard(
                                icon = Icons.Default.Lyrics,
                                title = "Lyrics & Look",
                                subtitle = "Theme (${s.themeMode.label}), gradients & lyrics display",
                                onClick = { currentPage = SettingsPage.APPEARANCE },
                            )
                            CategoryCard(
                                icon = Icons.Default.BatteryChargingFull,
                                title = "Background & Reliability",
                                subtitle = "Unrestricted background play, Bluetooth & endless radio",
                                onClick = { currentPage = SettingsPage.BACKGROUND },
                            )
                            Text(
                                text = "Cadence ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(top = 8.dp, start = 4.dp),
                            )
                        }
                    }
                }

                SettingsPage.ACCOUNT -> {
                    item {
                        if (session.isSignedIn) {
                            Column(Modifier.padding(16.dp)) {
                                Text(
                                    session.accountName.ifBlank { "Signed in to YouTube Music" },
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                if (session.accountEmail.isNotBlank()) {
                                    Text(session.accountEmail, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Spacer(Modifier.height(10.dp))
                                OutlinedButton(onClick = { scope.launch { container.authStore.clearSession() } }) {
                                    Text("Sign Out")
                                }
                            }
                        } else {
                            Column(Modifier.padding(16.dp)) {
                                Text("Connect your YouTube Music account", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                                Text("Syncs your Home mixes, playlists, liked songs, and listens automatically.", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Spacer(Modifier.height(10.dp))
                                Button(onClick = onOpenSignIn) { Text("Sign In to YouTube Music") }
                            }
                        }
                        HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f))
                    }
                    item {
                        SwitchRow("Pause History (Incognito)", "Listen without saving to your history or recommendations", s.incognitoMode) { v ->
                            repo.update { it.copy(incognitoMode = v) }
                        }
                        SwitchRow("Sync Listens to YouTube Music", "Keep your YouTube Music mixes and history up to date", s.syncHistoryToYtm) { v ->
                            repo.update { it.copy(syncHistoryToYtm = v) }
                        }
                    }
                }

                SettingsPage.STREAMING -> {
                    item {
                        EnumPickerRow(
                            "Wi-Fi Audio Quality",
                            friendlyAudioLabel(s.wifiAudioQuality),
                            AudioQualityTier.entries,
                            ::friendlyAudioLabel,
                        ) { tier -> repo.update { it.copy(wifiAudioQuality = tier) } }

                        EnumPickerRow(
                            "Mobile Data Audio Quality",
                            friendlyAudioLabel(s.cellularAudioQuality),
                            AudioQualityTier.entries,
                            ::friendlyAudioLabel,
                        ) { tier -> repo.update { it.copy(cellularAudioQuality = tier) } }

                        SwitchRow(
                            "Smart Instant Start",
                            "Start songs quickly at lower quality, then step up once buffered",
                            s.adaptiveFastStart,
                        ) { v -> repo.update { it.copy(adaptiveFastStart = v) } }

                        SwitchRow(
                            "Preload Song Beginnings",
                            "Cache the first 20 seconds of upcoming songs for zero-wait skipping",
                            s.smartHeadCaching,
                        ) { v -> repo.update { it.copy(smartHeadCaching = v) } }

                        SectionHeader("Video & Switching")
                        EnumPickerRow("Wi-Fi Video Resolution", s.wifiVideoQuality.label, VideoQualityTier.entries, { it.label }) { tier ->
                            repo.update { it.copy(wifiVideoQuality = tier) }
                        }
                        EnumPickerRow("Mobile Data Video Resolution", s.cellularVideoQuality.label, VideoQualityTier.entries, { it.label }) { tier ->
                            repo.update { it.copy(cellularVideoQuality = tier) }
                        }
                        SwitchRow("Audio-Only on Mobile Data", "Never load video streams when off Wi-Fi", s.audioOnlyOnCellular) { v ->
                            repo.update { it.copy(audioOnlyOnCellular = v) }
                        }
                        SwitchRow("Drop Video When Screen Locks", "Switch video to audio-only in the background to save battery", s.autoDropVideoOnBackground) { v ->
                            repo.update { it.copy(autoDropVideoOnBackground = v) }
                        }
                        SwitchRow("Picture-in-Picture (PiP)", "Keep video in a small floating window when leaving the app", s.pipEnabled) { v ->
                            repo.update { it.copy(pipEnabled = v) }
                        }
                        SwitchRow("Skip Non-Music Video Intros", "Automatically skip intros, outros & skits using SponsorBlock", s.sponsorBlockEnabled) { v ->
                            repo.update { it.copy(sponsorBlockEnabled = v) }
                        }
                    }

                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { showAdvancedStreaming = !showAdvancedStreaming }
                                .padding(horizontal = 16.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text("Advanced Audio & Network", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                            Icon(
                                if (showAdvancedStreaming) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                        if (showAdvancedStreaming) {
                            EnumPickerRow("Audio Format (Codec)", s.audioCodecPreference.label, AudioCodecPref.entries, { it.label }) { c ->
                                repo.update { it.copy(audioCodecPreference = c) }
                            }
                            val rateLabel = if (s.maxDataRateKbps == 0) "Unlimited" else "${s.maxDataRateKbps} kbps"
                            val rateOptions = listOf(0, 64, 96, 128, 160, 256, 512, 1000)
                            EnumPickerRow(
                                title = "Max Streaming Speed Cap",
                                currentLabel = rateLabel,
                                options = rateOptions,
                                labelOf = { if (it == 0) "Unlimited" else "$it kbps" },
                            ) { kbps -> repo.update { it.copy(maxDataRateKbps = kbps) } }

                            EnumPickerRow("Buffer Size", s.bufferProfile.label, BufferProfile.entries, { it.label }) { b ->
                                repo.update { it.copy(bufferProfile = b) }
                            }
                            SwitchRow("Treat Metered Wi-Fi as Mobile Data", "Apply mobile data limits on hotspots", s.treatMeteredWifiAsCellular) { v ->
                                repo.update { it.copy(treatMeteredWifiAsCellular = v) }
                            }
                        }
                    }
                }

                SettingsPage.STORAGE -> {
                    item {
                        SectionHeader("Mobile Data Limits")
                        EnumPickerRow("Mobile Data Cap Period", s.cellularCapPeriod.label, DataCapPeriod.entries, { it.label }) { p ->
                            repo.update { it.copy(cellularCapPeriod = p) }
                        }
                        if (s.cellularCapPeriod != DataCapPeriod.OFF) {
                            SliderRow(
                                title = "Cap Limit: ${s.cellularCapMb} MB",
                                value = s.cellularCapMb.toFloat(),
                                range = 100f..20480f,
                                onValueChange = { v -> repo.update { it.copy(cellularCapMb = v.roundToInt().toLong()) } },
                            )
                            EnumPickerRow("When Cap Reached", s.cellularCapAction.label, DataCapAction.entries, { it.label }) { a ->
                                repo.update { it.copy(cellularCapAction = a) }
                            }
                        }
                        SwitchRow("Offline-Only Mode", "Only play downloaded songs and block all streaming", s.offlineOnlyMode) { v ->
                            repo.update { it.copy(offlineOnlyMode = v) }
                        }
                        ActionRow("View Data Usage & Cache Savings", "See how much mobile data & Wi-Fi you used", onOpenStats)

                        SectionHeader("Offline Downloads & Smart Cache")
                        EnumPickerRow("Download Quality", friendlyAudioLabel(s.downloadQuality), AudioQualityTier.entries, ::friendlyAudioLabel) { q ->
                            repo.update { it.copy(downloadQuality = q) }
                        }
                        SwitchRow("Download on Wi-Fi Only", "Wait for Wi-Fi before downloading tracks", s.wifiOnlyDownloads) { v ->
                            repo.update { it.copy(wifiOnlyDownloads = v) }
                        }
                        SliderRow(
                            title = "Auto-Download Top Recent Songs: ${s.autoDownloadRecentCount}",
                            value = s.autoDownloadRecentCount.toFloat(),
                            range = 0f..50f,
                            onValueChange = { v -> repo.update { it.copy(autoDownloadRecentCount = v.roundToInt()) } },
                        )
                        SliderRow(
                            title = "Smart Playback Cache Limit: ${s.maxCacheSizeMb} MB",
                            value = s.maxCacheSizeMb.toFloat(),
                            range = 512f..32768f,
                            onValueChange = { v -> repo.update { it.copy(maxCacheSizeMb = v.roundToInt().toLong()) } },
                        )
                        SwitchRow("Preload Only on Wi-Fi", "Avoid preloading upcoming songs on mobile data", s.prefetchWifiOnly) { v ->
                            repo.update { it.copy(prefetchWifiOnly = v) }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            OutlinedButton(onClick = {
                                container.clearPlaybackCache()
                                cacheClearedBanner = true
                            }) {
                                Text(if (cacheClearedBanner) "Cache Cleared" else "Clear Playback Cache")
                            }
                        }
                    }
                }

                SettingsPage.SOUND -> {
                    item {
                        SectionHeader("Sound & Effects")
                        ActionRow("Equalizer ($activeDeviceName)", if (s.eqEnabled) "Active: ${s.eqPreset}" else "Off — Tap to pick a preset or customize") {
                            showEqDialog = true
                        }
                        SwitchRow("Remember EQ Per Headphones", "Automatically switch EQ when you connect Bluetooth headphones or car", s.perDeviceEqEnabled) { v ->
                            repo.update { it.copy(perDeviceEqEnabled = v) }
                        }
                        SliderRow(
                            title = "Bass Boost: ${(s.bassBoostStrength / 10)}%",
                            value = s.bassBoostStrength.toFloat(),
                            range = 0f..1000f,
                            onValueChange = { v -> repo.update { it.copy(bassBoostStrength = v.roundToInt()) } },
                        )
                        SwitchRow("Volume Leveling", "Keep quiet and loud songs at a consistent volume", s.loudnessNormalization) { v ->
                            repo.update { it.copy(loudnessNormalization = v) }
                        }
                        SliderRow(
                            title = "Smooth Song Transitions (Crossfade): ${s.crossfadeSeconds}s",
                            value = s.crossfadeSeconds.toFloat(),
                            range = 0f..12f,
                            onValueChange = { v -> repo.update { it.copy(crossfadeSeconds = v.roundToInt()) } },
                        )
                        SwitchRow("Skip Silent Gaps", "Trim long quiet intros and outros automatically", s.skipSilence) { v ->
                            repo.update { it.copy(skipSilence = v) }
                        }
                        SliderRow(
                            title = "Playback Speed: ${"%.2f".format(s.playbackSpeed)}x",
                            value = s.playbackSpeed,
                            range = 0.5f..2.0f,
                            onValueChange = { v -> repo.update { it.copy(playbackSpeed = (v * 20f).roundToInt() / 20f) } },
                        )
                    }
                }

                SettingsPage.APPEARANCE -> {
                    item {
                        SectionHeader("Look & Theme")
                        EnumPickerRow("App Theme", s.themeMode.label, ThemeMode.entries, { it.label }) { t ->
                            repo.update { it.copy(themeMode = t) }
                        }
                        SwitchRow("Animated Now Playing Backdrop", "Smooth moving album-art colors behind the player", s.animatedNowPlayingGradient) { v ->
                            repo.update { it.copy(animatedNowPlayingGradient = v) }
                        }
                        SwitchRow("Swipe Mini-Player to Skip", "Swipe left or right on the bottom bar to change songs", s.swipeMiniPlayerToSkip) { v ->
                            repo.update { it.copy(swipeMiniPlayerToSkip = v) }
                        }
                        SectionHeader("Lyrics")
                        SwitchRow("Show Romanized Pronunciation", "Show phonetic spelling below non-Latin lyrics", s.showRomanization) { v ->
                            repo.update { it.copy(showRomanization = v) }
                        }
                        SliderRow(
                            title = "Lyrics Text Size: ${"%.1f".format(s.lyricsFontScale)}x",
                            value = s.lyricsFontScale,
                            range = 0.8f..1.5f,
                            onValueChange = { v -> repo.update { it.copy(lyricsFontScale = (v * 10f).roundToInt() / 10f) } },
                        )
                    }
                }

                SettingsPage.BACKGROUND -> {
                    item {
                        val pm = context.getSystemService(PowerManager::class.java)
                        val isUnrestricted = pm?.isIgnoringBatteryOptimizations(context.packageName) == true

                        Card(
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = if (isUnrestricted) {
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                                } else {
                                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.5f)
                                }
                            ),
                        ) {
                            Column(Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        if (isUnrestricted) Icons.Default.CheckCircle else Icons.Default.BatteryChargingFull,
                                        contentDescription = null,
                                        tint = if (isUnrestricted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        if (isUnrestricted) "Unrestricted Background Play Active" else "Allow Unrestricted Background Play",
                                        style = MaterialTheme.typography.titleMedium,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    if (isUnrestricted) {
                                        "Android won't throttle Cadence's Wi-Fi or CPU when your screen is off or you switch apps."
                                    } else {
                                        "Grant Cadence unrestricted battery access so background playback never pauses or buffers on Android 17."
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                if (!isUnrestricted) {
                                    Spacer(Modifier.height(10.dp))
                                    Button(onClick = {
                                        val intent = Intent(
                                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                                            Uri.parse("package:${context.packageName}"),
                                        )
                                        runCatching { context.startActivity(intent) }
                                    }) {
                                        Text("Enable Unrestricted Play")
                                    }
                                }
                            }
                        }

                        SwitchRow("Bluetooth Auto-Resume", "Automatically resume music when your headphones or car connect", s.bluetoothAutoResume) { v ->
                            repo.update { it.copy(bluetoothAutoResume = v) }
                        }
                        SwitchRow("Endless Smart Radio", "Keep adding similar tracks when your queue ends", s.endlessRadioEnabled) { v ->
                            repo.update { it.copy(endlessRadioEnabled = v) }
                        }
                    }
                }
            }
        }
    }

    if (showEqDialog) {
        EqualizerDialog(
            enabled = s.eqEnabled,
            preset = s.eqPreset,
            bands = s.eqBandsDb,
            deviceName = activeDeviceName,
            onToggleEnabled = { v -> repo.update { it.copy(eqEnabled = v) } },
            onSelectPreset = { p ->
                repo.update { it.copy(eqEnabled = true, eqPreset = p.name, eqBandsDb = p.bandsDb) }
            },
            onBandChange = { idx, db ->
                val next = s.eqBandsDb.toMutableList().apply { set(idx, db) }
                repo.update { it.copy(eqEnabled = true, eqPreset = EqPreset.CUSTOM.name, eqBandsDb = next) }
            },
            onSaveForDevice = { container.audioEffectsManager.saveCurrentProfileForActiveDevice() },
            onDismiss = { showEqDialog = false },
        )
    }
    }
}

private fun friendlyAudioLabel(tier: AudioQualityTier): String = when (tier) {
    AudioQualityTier.AUTO -> "Smart Auto (Fast Start)"
    AudioQualityTier.MAX -> "Best Available (Up to 256k)"
    AudioQualityTier.HIGH -> "High (128–160 kbps)"
    AudioQualityTier.MEDIUM -> "Balanced (Fast, ~96 kbps)"
    AudioQualityTier.LOW -> "Data Saver (48–64 kbps)"
}

@Composable
private fun CategoryCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(28.dp),
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SectionHeader(title: String) {
    Column(Modifier.fillMaxWidth().padding(top = 18.dp, bottom = 4.dp, start = 16.dp, end = 16.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(4.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f))
    }
}

@Composable
private fun SwitchRow(title: String, subtitle: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
            Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ActionRow(title: String, subtitle: String, onClick: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SliderRow(title: String, value: Float, range: ClosedFloatingPointRange<Float>, onValueChange: (Float) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Slider(value = value, onValueChange = onValueChange, valueRange = range)
    }
}

@Composable
private fun <T> EnumPickerRow(
    title: String,
    currentLabel: String,
    options: List<T>,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { open = true }
            .padding(horizontal = 16.dp, vertical = 12.dp),
    ) {
        Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(currentLabel, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
    }
    if (open) {
        AlertDialog(
            onDismissRequest = { open = false },
            title = { Text(title) },
            text = {
                Column {
                    options.forEach { opt ->
                        TextButton(
                            onClick = { onSelect(opt); open = false },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(labelOf(opt))
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { open = false }) { Text("Close") } },
        )
    }
}

@Composable
private fun EqualizerDialog(
    enabled: Boolean,
    preset: String,
    bands: List<Float>,
    deviceName: String,
    onToggleEnabled: (Boolean) -> Unit,
    onSelectPreset: (EqPreset) -> Unit,
    onBandChange: (Int, Float) -> Unit,
    onSaveForDevice: () -> Unit,
    onDismiss: () -> Unit,
) {
    val freqLabels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("10-Band EQ")
                Switch(checked = enabled, onCheckedChange = onToggleEnabled)
            }
        },
        text = {
            Column {
                Text("Output: $deviceName", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.height(8.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(EqPreset.entries.filter { it != EqPreset.CUSTOM }) { p ->
                        FilterChip(
                            selected = preset == p.name,
                            onClick = { onSelectPreset(p) },
                            label = { Text(p.label, fontSize = 11.sp) },
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                bands.forEachIndexed { idx, db ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(freqLabels[idx], modifier = Modifier.padding(end = 8.dp), fontSize = 11.sp)
                        Slider(
                            value = db,
                            onValueChange = { onBandChange(idx, it) },
                            valueRange = -12f..12f,
                            modifier = Modifier.weight(1f).height(28.dp),
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSaveForDevice(); onDismiss() }) {
                Text("Save for $deviceName")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Done") }
        },
    )
}
