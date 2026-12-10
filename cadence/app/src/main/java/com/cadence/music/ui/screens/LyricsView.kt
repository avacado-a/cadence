package com.cadence.music.ui.screens

import android.os.SystemClock
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cadence.music.data.model.SyncedLyrics
import com.cadence.music.network.lyrics.LrcParser
import com.cadence.music.network.lyrics.RomanizerTranslator
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

@Composable
fun LyricsView(
    lyrics: SyncedLyrics?,
    positionMs: Long,
    fontScale: Float,
    showRomanization: Boolean,
    httpClient: OkHttpClient,
    onSeekTo: (Long) -> Unit,
    onNudgeOffset: (Long) -> Unit,
    isPlaying: Boolean = true,
    accentColor: Color = MaterialTheme.colorScheme.primary,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var showTranslation by remember { mutableStateOf(false) }
    var translatedLines by remember { mutableStateOf<List<String>>(emptyList()) }
    var smoothPosMs by remember { mutableLongStateOf(positionMs) }

    LaunchedEffect(positionMs, isPlaying) {
        val anchorPos = positionMs
        val anchorElapsed = SystemClock.elapsedRealtime()
        smoothPosMs = anchorPos
        if (isPlaying) {
            while (true) {
                withFrameNanos {
                    smoothPosMs = anchorPos + (SystemClock.elapsedRealtime() - anchorElapsed).coerceIn(0L, 400L)
                }
            }
        }
    }

    LaunchedEffect(lyrics?.trackId, showTranslation) {
        if (showTranslation && lyrics != null && lyrics.lines.isNotEmpty() && translatedLines.isEmpty()) {
            translatedLines = RomanizerTranslator.translateLines(
                httpClient = httpClient,
                lines = lyrics.lines.map { it.text },
                targetLang = "en",
            )
        } else if (!showTranslation) {
            translatedLines = emptyList()
        }
    }

    if (lyrics == null) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(
                "Searching for synced lyrics...",
                style = MaterialTheme.typography.bodyLarge,
                color = Color.White.copy(alpha = 0.7f),
            )
        }
        return
    }

    if (!lyrics.isSynced) {
        LazyColumn(
            modifier = modifier.fillMaxSize(),
            contentPadding = PaddingValues(20.dp),
        ) {
            item {
                Text(
                    text = lyrics.plainLyrics ?: "No lyrics available for this track.",
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontSize = (18f * fontScale).sp,
                        lineHeight = (28f * fontScale).sp,
                        color = Color.White.copy(alpha = 0.9f),
                    ),
                )
            }
        }
        return
    }

    val activeIdx = LrcParser.findActiveLineIndex(lyrics.lines, smoothPosMs, lyrics.offsetMs)

    LaunchedEffect(activeIdx) {
        if (activeIdx >= 0) {
            scope.launch {
                runCatching {
                    listState.animateScrollToItem(index = (activeIdx - 1).coerceAtLeast(0))
                }
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                color = Color.White.copy(alpha = 0.1f),
                shape = RoundedCornerShape(12.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { onNudgeOffset(-250L) }) {
                        Text("-0.25s", color = Color.White, fontSize = 12.sp)
                    }
                    Text(
                        "${lyrics.offsetMs}ms",
                        color = Color.White.copy(alpha = 0.75f),
                        fontSize = 12.sp,
                    )
                    TextButton(onClick = { onNudgeOffset(250L) }) {
                        Text("+0.25s", color = Color.White, fontSize = 12.sp)
                    }
                }
            }

            Surface(
                color = if (lyrics.isWordSynced) Color(0xFF75FF38) else Color.White.copy(alpha = 0.14f),
                shape = RoundedCornerShape(999.dp),
            ) {
                Text(
                    text = if (lyrics.isWordSynced) "Word-Synced" else "Line-Synced",
                    color = if (lyrics.isWordSynced) Color.Black else Color.White.copy(alpha = 0.85f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }

            FilterChip(
                selected = showTranslation,
                onClick = { showTranslation = !showTranslation },
                label = { Text("Translate") },
                leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null) },
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            itemsIndexed(lyrics.lines) { idx, line ->
                val isActive = idx == activeIdx
                val scale by animateFloatAsState(
                    targetValue = if (isActive) 1.04f else 0.96f,
                    animationSpec = spring(),
                    label = "lyricScale",
                )
                val lineColor by animateColorAsState(
                    targetValue = when {
                        isActive -> Color.White
                        idx < activeIdx -> Color.White.copy(alpha = 0.35f)
                        else -> Color.White.copy(alpha = 0.52f)
                    },
                    label = "lyricColor",
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { onSeekTo((line.startTimeMs - lyrics.offsetMs).coerceAtLeast(0L)) }
                        .padding(vertical = 4.dp, horizontal = 4.dp)
                        .padding(end = 12.dp)
                        .graphicsLayer {
                            transformOrigin = TransformOrigin(0f, 0.5f)
                            scaleX = scale
                            scaleY = scale
                        },
                ) {
                    if (isActive && line.words.isNotEmpty()) {
                        val adjusted = smoothPosMs + lyrics.offsetMs
                        val activeWordIdx = line.words.indexOfLast { it.startTimeMs <= adjusted }.coerceAtLeast(0)
                        val annotated = buildAnnotatedString {
                            line.words.forEachIndexed { wIdx, w ->
                                val cleanWord = w.text.trim()
                                if (cleanWord.isNotEmpty()) {
                                    if (wIdx > 0) append(" ")
                                    val color = when {
                                        wIdx < activeWordIdx -> Color.White
                                        wIdx == activeWordIdx -> accentColor
                                        else -> Color.White.copy(alpha = 0.42f)
                                    }
                                    val weight = when {
                                        wIdx == activeWordIdx -> FontWeight.Black
                                        wIdx < activeWordIdx -> FontWeight.ExtraBold
                                        else -> FontWeight.SemiBold
                                    }
                                    withStyle(SpanStyle(color = color, fontWeight = weight)) {
                                        append(cleanWord)
                                    }
                                }
                            }
                        }
                        Text(
                            text = annotated,
                            fontSize = (24f * fontScale).sp,
                            lineHeight = (32f * fontScale).sp,
                        )
                    } else {
                        Text(
                            text = line.text,
                            color = lineColor,
                            fontSize = (23f * fontScale).sp,
                            lineHeight = (31f * fontScale).sp,
                            fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.SemiBold,
                        )
                    }

                    if (showRomanization && !line.romanizedText.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = line.romanizedText,
                            color = lineColor.copy(alpha = 0.75f),
                            fontSize = (14f * fontScale).sp,
                        )
                    }
                    val translated = translatedLines.getOrNull(idx)
                    if (showTranslation && !translated.isNullOrBlank()) {
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = translated,
                            color = MaterialTheme.colorScheme.secondary.copy(alpha = 0.9f),
                            fontSize = (14f * fontScale).sp,
                        )
                    }
                }
            }
            item {
                Spacer(Modifier.height(48.dp))
                Text(
                    text = "Source: ${lyrics.source}",
                    style = MaterialTheme.typography.labelMedium,
                    color = Color.White.copy(alpha = 0.45f),
                )
            }
        }
    }
}
