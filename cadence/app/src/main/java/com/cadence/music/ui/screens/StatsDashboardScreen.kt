package com.cadence.music.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.cadence.music.AppContainer
import com.cadence.music.data.repo.DataCapEvaluator
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun StatsDashboardScreen(
    container: AppContainer,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val settings by container.settingsRepository.settings.collectAsState()
    val usageDays by container.dataUsageRepository.last30Days.collectAsState(initial = emptyList())
    val liveCellBytes by container.dataUsageRepository.liveCellularTodayBytes.collectAsState()
    val history by container.database.playHistoryDao().observeAll().collectAsState(initial = emptyList())

    val totalCellBytes = usageDays.sumOf { it.totalCellularBytes }.coerceAtLeast(liveCellBytes)
    val totalWifiBytes = usageDays.sumOf { it.totalWifiBytes }
    val totalCacheSaved = usageDays.sumOf { it.cacheSavedBytes }
    val capStatus = DataCapEvaluator.evaluate(liveCellBytes, settings)

    val totalMinutes = history.sumOf { it.durationListenedMs } / 60_000L
    val topArtists = history.groupingBy { it.artist }.eachCount().entries.sortedByDescending { it.value }.take(5)
    val topTracks = history.groupingBy { it.title }.eachCount().entries.sortedByDescending { it.value }.take(5)

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Stats & Data Usage") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Data Usage & Savings (30 Days)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(10.dp))
                        StatRow("Cellular Streamed", formatBytes(totalCellBytes))
                        StatRow("Wi-Fi Streamed", formatBytes(totalWifiBytes))
                        StatRow("Saved by Smart Cache", formatBytes(totalCacheSaved))

                        if (capStatus.isCapEnabled) {
                            Spacer(Modifier.height(12.dp))
                            val pct = (capStatus.periodBytesUsed.toFloat() / capStatus.capBytes.coerceAtLeast(1L)).coerceIn(0f, 1f)
                            Text(
                                "Active ${settings.cellularCapPeriod.label} Cap: ${formatBytes(capStatus.periodBytesUsed)} / ${formatBytes(capStatus.capBytes)}",
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Spacer(Modifier.height(6.dp))
                            LinearProgressIndicator(
                                progress = { pct },
                                modifier = Modifier.fillMaxWidth().height(8.dp),
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { scope.launch { container.dataUsageRepository.resetAll() } }) {
                            Text("Reset Data Counters")
                        }
                    }
                }
            }

            item {
                Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Listening Overview", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                        Spacer(Modifier.height(10.dp))
                        StatRow("Tracks Played", history.size.toString())
                        StatRow("Total Listening Time", "$totalMinutes min")
                    }
                }
            }

            if (topArtists.isNotEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Top Artists", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            topArtists.forEachIndexed { i, entry ->
                                StatRow("${i + 1}. ${entry.key}", "${entry.value} plays")
                            }
                        }
                    }
                }
            }

            if (topTracks.isNotEmpty()) {
                item {
                    Card(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp)) {
                            Text("Top Tracks", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.height(8.dp))
                            topTracks.forEachIndexed { i, entry ->
                                StatRow("${i + 1}. ${entry.key}", "${entry.value} plays")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun StatRow(label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(label, style = MaterialTheme.typography.bodyLarge)
        Text(value, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
    }
}

fun formatBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return "%.1f MB".format(mb)
    return "%.2f GB".format(mb / 1024.0)
}
