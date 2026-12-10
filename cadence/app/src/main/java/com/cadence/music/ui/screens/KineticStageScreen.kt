package com.cadence.music.ui.screens

import android.app.Activity
import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.Landscape
import androidx.compose.material.icons.filled.PauseCircleFilled
import androidx.compose.material.icons.filled.PlayCircleFilled
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material.icons.filled.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.cadence.music.data.model.SyncedLyrics
import com.cadence.music.playback.CadenceAudioVisualizerSink
import com.cadence.music.ui.theme.AlbumPalette
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

enum class StageVisualizerStyle(val label: String, val icon: ImageVector) {
    AURORA("Aurora", Icons.Default.Waves),
    TERRAIN_3D("3D Terrain", Icons.Default.Landscape),
    TUNNEL("Tunnel", Icons.Default.ViewInAr),
    BLOOM("Bloom", Icons.Default.AutoAwesome),
    PULSE("Pulse", Icons.Default.RadioButtonChecked),
}

private data class KineticLyricsState(
    val previousWord: String?,
    val currentWord: String,
    val nextWord: String?,
    val wordProgress: Float,
    val isWordSynced: Boolean,
    val isSynced: Boolean,
)

private object KineticLyricsResolver {
    fun resolve(
        lyrics: SyncedLyrics?,
        positionMs: Long,
        durationMs: Long,
        fallbackTitle: String,
        fallbackArtist: String,
    ): KineticLyricsState {
        if (lyrics == null || lyrics.lines.isEmpty()) {
            return KineticLyricsState(
                previousWord = null,
                currentWord = fallbackTitle.ifBlank { "Cadence" },
                nextWord = fallbackArtist.takeIf { it.isNotBlank() },
                wordProgress = 0.5f,
                isWordSynced = false,
                isSynced = false,
            )
        }

        val adjustedPos = positionMs + lyrics.offsetMs
        val nonEmpty = lyrics.lines.filter { it.text.trim().isNotEmpty() }
        if (nonEmpty.isEmpty()) {
            return KineticLyricsState(null, fallbackTitle, fallbackArtist, 0.5f, false, lyrics.isSynced)
        }

        val lineIdx: Int
        val lineStartMs: Long
        val lineEndMs: Long

        if (lyrics.isSynced) {
            if (adjustedPos < nonEmpty[0].startTimeMs - 150L) {
                return KineticLyricsState(null, "♪", fallbackTitle, 0.5f, lyrics.isWordSynced, true)
            }
            val rawIdx = lyrics.lines.indexOfLast { it.startTimeMs <= adjustedPos }.coerceAtLeast(0)
            if (lyrics.lines[rawIdx].text.trim().isEmpty()) {
                return KineticLyricsState(null, "♪", null, 0.5f, lyrics.isWordSynced, true)
            }
            val found = nonEmpty.indexOfLast { it.startTimeMs <= adjustedPos }.coerceAtLeast(0)
            lineIdx = found
            lineStartMs = nonEmpty[found].startTimeMs
            val nextStart = nonEmpty.getOrNull(found + 1)?.startTimeMs ?: (lineStartMs + 4200L)
            val explicitEnd = nonEmpty[found].endTimeMs
            if (explicitEnd > lineStartMs && adjustedPos > explicitEnd + 1200L) {
                return KineticLyricsState(null, "♪", null, 0.5f, lyrics.isWordSynced, true)
            }
            lineEndMs = if (explicitEnd > lineStartMs) explicitEnd else lineStartMs + (nextStart - lineStartMs).coerceIn(1200L, 6000L)
        } else {
            val total = maxOf(nonEmpty.size * 2800L, durationMs)
            val perLine = maxOf(1200L, total / maxOf(1, nonEmpty.size))
            val idx = (adjustedPos / perLine).toInt().coerceIn(0, nonEmpty.lastIndex)
            lineIdx = idx
            lineStartMs = idx * perLine
            lineEndMs = lineStartMs + perLine
        }

        val activeLine = nonEmpty[lineIdx]
        if (activeLine.words.isNotEmpty()) {
            val timedWords = activeLine.words
            val wordIdx = timedWords.indexOfLast { it.startTimeMs <= adjustedPos }.coerceAtLeast(0)
            val w = timedWords[wordIdx]
            val span = maxOf(80L, w.endTimeMs - w.startTimeMs).toFloat()
            val prog = ((adjustedPos - w.startTimeMs).toFloat() / span).coerceIn(0f, 1f)
            val prevWord = timedWords.getOrNull(wordIdx - 1)?.text?.trim()?.takeIf { it.isNotEmpty() }
            val nextWord = timedWords.getOrNull(wordIdx + 1)?.text?.trim()?.takeIf { it.isNotEmpty() }
            return KineticLyricsState(
                previousWord = prevWord,
                currentWord = w.text.trim().ifEmpty { "♪" },
                nextWord = nextWord,
                wordProgress = prog,
                isWordSynced = lyrics.isWordSynced,
                isSynced = true,
            )
        }

        val words = activeLine.text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        if (words.isEmpty()) {
            return KineticLyricsState(null, "♪", null, 0.5f, false, lyrics.isSynced)
        }
        val weights = words.map { maxOf(2, it.length).toFloat() }
        val totalWeight = weights.sum().coerceAtLeast(1f)
        val elapsed = (adjustedPos - lineStartMs).coerceAtLeast(0L).toFloat()
        val span = maxOf(400L, lineEndMs - lineStartMs).toFloat()
        val lineProg = (elapsed / span).coerceIn(0f, 0.999f)
        val targetWeight = lineProg * totalWeight

        var acc = 0f
        var wordIdx = 0
        var wordProgress = 0f
        for (i in weights.indices) {
            val w = weights[i]
            if (targetWeight <= acc + w || i == weights.lastIndex) {
                wordIdx = i
                wordProgress = ((targetWeight - acc) / w).coerceIn(0f, 1f)
                break
            }
            acc += w
        }
        return KineticLyricsState(
            previousWord = words.getOrNull(wordIdx - 1),
            currentWord = words[wordIdx],
            nextWord = words.getOrNull(wordIdx + 1),
            wordProgress = wordProgress,
            isWordSynced = false,
            isSynced = lyrics.isSynced,
        )
    }
}

private class StageParticle(
    var x: Float,
    var y: Float,
    var vx: Float,
    var vy: Float,
    val baseSize: Float,
    val bandIndex: Int,
    val phaseOffset: Float,
    val isAccent: Boolean,
)

@Composable
fun KineticStageScreen(
    visualizerSink: CadenceAudioVisualizerSink,
    lyrics: SyncedLyrics?,
    positionMs: Long,
    durationMs: Long,
    isPlaying: Boolean,
    trackTitle: String,
    trackArtist: String,
    palette: AlbumPalette,
    onTogglePlayPause: () -> Unit,
    onNext: () -> Unit,
    onPrev: () -> Unit,
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)

    val context = LocalContext.current
    var selectedStyle by remember { mutableStateOf(StageVisualizerStyle.AURORA) }
    var autoCycle by remember { mutableStateOf(true) }
    var showHud by remember { mutableStateOf(true) }
    var hudTrigger by remember { mutableLongStateOf(0L) }
    var isImmersive by remember { mutableStateOf(true) }

    val bandCount = visualizerSink.bandCount
    var bands by remember { mutableStateOf(FloatArray(bandCount) { 0.04f }) }
    var beatEnergy by remember { mutableFloatStateOf(0f) }
    var animTimeSec by remember { mutableFloatStateOf(0f) }
    var smoothPosMs by remember { mutableLongStateOf(positionMs) }

    val particles = remember(bandCount) {
        val rng = Random(42)
        List(48) { idx ->
            StageParticle(
                x = rng.nextFloat(),
                y = rng.nextFloat(),
                vx = (rng.nextFloat() - 0.5f) * 0.04f,
                vy = (rng.nextFloat() - 0.5f) * 0.04f,
                baseSize = 1.8f + rng.nextFloat() * 3.8f,
                bandIndex = idx % bandCount,
                phaseOffset = rng.nextFloat() * (2f * PI.toFloat()),
                isAccent = idx % 3 == 0,
            )
        }
    }

    DisposableEffect(isImmersive) {
        val act = context as? Activity
        val window = act?.window
        if (window != null) {
            val ctrl = WindowCompat.getInsetsController(window, window.decorView)
            ctrl.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isImmersive) {
                ctrl.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                ctrl.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {
            if (window != null) {
                WindowCompat.getInsetsController(window, window.decorView)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    LaunchedEffect(hudTrigger) {
        showHud = true
        delay(3500L)
        showHud = false
    }

    LaunchedEffect(positionMs, isPlaying) {
        val anchorPos = positionMs
        val anchorElapsed = SystemClock.elapsedRealtime()
        smoothPosMs = anchorPos
        var lastNanos = 0L
        var prevBeat = 0f
        while (true) {
            withFrameNanos { nanos ->
                val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                lastNanos = nanos
                val t = animTimeSec + dt
                animTimeSec = t
                if (isPlaying) {
                    smoothPosMs = anchorPos + (SystemClock.elapsedRealtime() - anchorElapsed).coerceIn(0L, 400L)
                    val (sampledBands, sampledBeat) = visualizerSink.sampleAt(SystemClock.elapsedRealtime())
                    bands = sampledBands
                    beatEnergy = sampledBeat
                    val beatDelta = (sampledBeat - prevBeat).coerceAtLeast(0f)
                    prevBeat = sampledBeat
                    particles.forEach { p ->
                        val bandAmp = sampledBands[p.bandIndex]
                        val dx = p.x - 0.5f
                        val dy = p.y - 0.5f
                        val dist = hypot(dx, dy).coerceAtLeast(0.06f)
                        val nx = dx / dist
                        val ny = dy / dist
                        val swirl = t * 0.55f + p.phaseOffset + dist * 3.2f
                        val airVx = cos(swirl) * (0.022f + bandAmp * 0.055f)
                        val airVy = sin(swirl) * (0.022f + bandAmp * 0.055f) - 0.008f
                        val gust = (beatDelta * 0.95f + sampledBeat * 0.06f) / (dist * 1.6f + 0.25f)
                        p.vx = p.vx * 0.94f + airVx * 0.06f + (nx * gust - ny * gust * 0.45f) * dt
                        p.vy = p.vy * 0.94f + airVy * 0.06f + (ny * gust + nx * gust * 0.45f) * dt
                        val speed = hypot(p.vx, p.vy)
                        if (speed > 0.42f) {
                            p.vx = (p.vx / speed) * 0.42f
                            p.vy = (p.vy / speed) * 0.42f
                        }
                        p.x = (p.x + p.vx * dt + 1f) % 1f
                        p.y = (p.y + p.vy * dt + 1f) % 1f
                    }
                } else {
                    smoothPosMs = anchorPos
                    bands = FloatArray(bandCount) { 0.04f }
                    beatEnergy = 0f
                    particles.forEach { p ->
                        p.vx = p.vx * 0.96f + cos(t * 0.45f + p.phaseOffset) * 0.012f * 0.04f
                        p.vy = p.vy * 0.96f + (sin(t * 0.38f + p.phaseOffset * 1.3f) * 0.012f - 0.006f) * 0.04f
                        p.x = (p.x + p.vx * dt + 1f) % 1f
                        p.y = (p.y + p.vy * dt + 1f) % 1f
                    }
                }
            }
        }
    }

    val activeStyle = if (autoCycle) {
        val all = StageVisualizerStyle.entries
        all[(animTimeSec / 14f).toInt() % all.size]
    } else {
        selectedStyle
    }

    val kinetic = KineticLyricsResolver.resolve(
        lyrics = lyrics,
        positionMs = smoothPosMs,
        durationMs = durationMs,
        fallbackTitle = trackTitle,
        fallbackArtist = trackArtist,
    )

    val popScale by animateFloatAsState(
        targetValue = 1f + beatEnergy * 0.06f + sin(kinetic.wordProgress * PI.toFloat()) * 0.04f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "kineticPop",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { hudTrigger++ },
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            when (activeStyle) {
                StageVisualizerStyle.AURORA -> drawAuroraOcean(animTimeSec, bands, beatEnergy)
                StageVisualizerStyle.TERRAIN_3D -> drawTerrain3D(animTimeSec, bands, beatEnergy)
                StageVisualizerStyle.TUNNEL -> drawWarpTunnel(animTimeSec, bands, beatEnergy)
                StageVisualizerStyle.BLOOM -> drawAmbientBloom(animTimeSec, beatEnergy)
                StageVisualizerStyle.PULSE -> drawStagePulseHalo(
                    bands = bands,
                    beat = beatEnergy,
                    particles = particles,
                    primary = palette.primary,
                    accent = palette.secondary,
                    drawHalo = true,
                )
            }
            if (activeStyle != StageVisualizerStyle.PULSE) {
                drawStagePulseHalo(
                    bands = bands,
                    beat = beatEnergy,
                    particles = particles,
                    primary = palette.primary,
                    accent = palette.secondary,
                    drawHalo = false,
                )
            }
        }

        // Kinetic 3-word typography overlay
        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 28.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            kinetic.previousWord?.let { prev ->
                if (activeStyle == StageVisualizerStyle.TERRAIN_3D) {
                    Surface(color = Color(0xFFE626C7), shape = RoundedCornerShape(6.dp)) {
                        Text(
                            text = prev,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                } else {
                    Text(
                        text = prev,
                        fontSize = 24.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White.copy(alpha = 0.65f),
                        textAlign = TextAlign.Center,
                    )
                }
            }

            val mainColor = when (activeStyle) {
                StageVisualizerStyle.AURORA -> Color(0xFFFFDBEB)
                StageVisualizerStyle.TERRAIN_3D -> Color(0xFF75FF38)
                StageVisualizerStyle.TUNNEL -> Color.White
                StageVisualizerStyle.BLOOM -> Color(0xFFFFF5E0)
                StageVisualizerStyle.PULSE -> Color(0xFF87EDFF)
            }
            Text(
                text = kinetic.currentWord,
                fontSize = if (activeStyle == StageVisualizerStyle.BLOOM) 58.sp else 52.sp,
                lineHeight = 58.sp,
                fontWeight = FontWeight.Black,
                color = mainColor,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.graphicsLayer {
                    scaleX = popScale
                    scaleY = popScale
                },
            )

            kinetic.nextWord?.let { next ->
                Text(
                    text = next,
                    fontSize = if (activeStyle == StageVisualizerStyle.TERRAIN_3D) 22.sp else 26.sp,
                    fontWeight = FontWeight.ExtraBold,
                    color = if (activeStyle == StageVisualizerStyle.TERRAIN_3D) Color(0xFF73D9FF) else Color.White.copy(alpha = 0.82f),
                    textAlign = TextAlign.Center,
                )
            }
        }

        // Auto-hiding HUD
        AnimatedVisibility(
            visible = showHud,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .navigationBarsPadding(),
                verticalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)))
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    text = trackTitle,
                                    color = Color.White,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (lyrics != null) {
                                    val badgeText = when {
                                        kinetic.isWordSynced -> "Word-Synced"
                                        kinetic.isSynced -> "Line-Synced"
                                        else -> "Unsynced"
                                    }
                                    Surface(
                                        color = if (kinetic.isWordSynced) Color(0xFF75FF38) else Color.White.copy(alpha = 0.22f),
                                        shape = CircleShape,
                                    ) {
                                        Text(
                                            text = badgeText,
                                            color = if (kinetic.isWordSynced) Color.Black else Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = trackArtist,
                                color = Color.White.copy(alpha = 0.72f),
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        IconButton(onClick = { isImmersive = !isImmersive; hudTrigger++ }) {
                            Icon(
                                imageVector = if (isImmersive) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                                contentDescription = "Toggle Fullscreen",
                                tint = Color.White,
                            )
                        }
                        IconButton(onClick = onClose) {
                            Icon(Icons.Default.Close, contentDescription = "Close Stage", tint = Color.White)
                        }
                    }

                    Spacer(Modifier.height(8.dp))
                    LazyRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(end = 8.dp),
                    ) {
                        items(StageVisualizerStyle.entries) { style ->
                            val isSel = activeStyle == style
                            Surface(
                                onClick = {
                                    autoCycle = false
                                    selectedStyle = style
                                    hudTrigger++
                                },
                                shape = CircleShape,
                                color = if (isSel) Color.White else Color.White.copy(alpha = 0.16f),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Icon(
                                        imageVector = style.icon,
                                        contentDescription = null,
                                        tint = if (isSel) Color.Black else Color.White,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = style.label,
                                        color = if (isSel) Color.Black else Color.White,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                            }
                        }
                        item {
                            Surface(
                                onClick = { autoCycle = !autoCycle; hudTrigger++ },
                                shape = CircleShape,
                                color = if (autoCycle) Color(0xFF87EDFF) else Color.White.copy(alpha = 0.16f),
                            ) {
                                Text(
                                    text = "Auto",
                                    color = if (autoCycle) Color.Black else Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                        }
                    }
                }

                // Bottom transport
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.72f))))
                        .padding(vertical = 20.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { onPrev(); hudTrigger++ }) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "Previous", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                    Spacer(Modifier.width(24.dp))
                    IconButton(
                        onClick = { onTogglePlayPause(); hudTrigger++ },
                        modifier = Modifier.size(56.dp),
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.PauseCircleFilled else Icons.Default.PlayCircleFilled,
                            contentDescription = if (isPlaying) "Pause" else "Play",
                            tint = Color.White,
                            modifier = Modifier.size(54.dp),
                        )
                    }
                    Spacer(Modifier.width(24.dp))
                    IconButton(onClick = { onNext(); hudTrigger++ }) {
                        Icon(Icons.Default.SkipNext, contentDescription = "Next", tint = Color.White, modifier = Modifier.size(34.dp))
                    }
                }
            }
        }
    }
}

private fun DrawScope.drawStagePulseHalo(
    bands: FloatArray,
    beat: Float,
    particles: List<StageParticle>,
    primary: Color,
    accent: Color,
    drawHalo: Boolean,
) {
    val w = size.width
    val h = size.height
    val cx = w * 0.5f
    val cy = h * 0.5f
    val minDim = minOf(w, h)
    val baseR = minDim * (0.21f + beat * 0.042f)
    val maxSpike = minDim * 0.12f

    if (drawHalo) {
        val auraR = (baseR + maxSpike * 1.25f).coerceAtLeast(10f)
        drawCircle(
            brush = Brush.radialGradient(
                colors = listOf(
                    primary.copy(alpha = (0.22f + beat * 0.18f).coerceAtMost(0.45f)),
                    accent.copy(alpha = (0.08f + beat * 0.10f).coerceAtMost(0.22f)),
                    Color.Transparent,
                ),
                center = Offset(cx, cy),
                radius = auraR,
            ),
            radius = auraR,
            center = Offset(cx, cy),
        )
    }

    val pAlphaScale = if (drawHalo) 1f else 0.45f
    particles.forEach { p ->
        val amp = bands[p.bandIndex]
        val px = p.x * w
        val py = p.y * h
        val pColor = if (p.isAccent) accent else Color.White
        val pSize = p.baseSize * (1f + amp * 0.55f + beat * 0.25f)
        val pAlpha = (0.20f + amp * 0.42f + beat * 0.18f).coerceIn(0.14f, 0.85f) * pAlphaScale
        drawCircle(color = pColor.copy(alpha = pAlpha * 0.24f), radius = pSize * 2.5f, center = Offset(px, py))
        drawCircle(color = pColor.copy(alpha = pAlpha), radius = pSize, center = Offset(px, py))
    }

    if (!drawHalo) return
    val n = bands.size
    val vertices = Array(n) { i ->
        val smooth = bands[(i - 1 + n) % n] * 0.22f + bands[i] * 0.56f + bands[(i + 1) % n] * 0.22f
        val r = baseR + smooth * maxSpike
        val angle = (i.toDouble() / n.toDouble()) * 2.0 * PI - PI / 2.0
        Offset(cx + (cos(angle) * r).toFloat(), cy + (sin(angle) * r).toFloat())
    }
    val haloPath = Path()
    val firstMid = Offset((vertices[n - 1].x + vertices[0].x) * 0.5f, (vertices[n - 1].y + vertices[0].y) * 0.5f)
    haloPath.moveTo(firstMid.x, firstMid.y)
    for (i in 0 until n) {
        val p0 = vertices[i]
        val p1 = vertices[(i + 1) % n]
        haloPath.quadraticTo(p0.x, p0.y, (p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
    }
    haloPath.close()
    val sweep = Brush.sweepGradient(listOf(primary, Color.White, accent, primary), center = Offset(cx, cy))
    drawPath(haloPath, brush = sweep, alpha = (0.26f + beat * 0.18f).coerceAtMost(0.48f), style = Stroke(14f + beat * 5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    drawPath(haloPath, brush = sweep, style = Stroke(5.5f + beat * 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}

private fun DrawScope.drawAuroraOcean(time: Float, bands: FloatArray, beat: Float) {
    val w = size.width
    val h = size.height
    val horizonY = h * 0.44f
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF0A0F24), Color(0xFF1F1447), Color(0xFF14B875).copy(alpha = 0.85f)),
            startY = 0f,
            endY = horizonY,
        ),
        size = Size(w, horizonY),
    )
    val curtains = 24
    for (i in 0 until curtains) {
        val norm = i.toFloat() / curtains
        val b = bands[i % bands.size]
        val x = norm * w + sin(time * 0.7f + norm * 6f) * 18f
        val cw = (w / curtains) * (1.8f + b)
        val topY = horizonY * (0.08f + 0.25f * sin(time * 0.5f + norm * 5f))
        val col = if (i % 3 == 0) Color(0xFF7A47F5).copy(alpha = 0.22f + b * 0.25f) else Color(0xFF29F28C).copy(alpha = 0.20f + b * 0.30f)
        drawRect(color = col, topLeft = Offset(x - cw * 0.5f, topY), size = Size(cw, horizonY - topY))
    }
    drawRect(
        brush = Brush.verticalGradient(colors = listOf(Color(0xFF080D12), Color.Black), startY = horizonY, endY = h),
        topLeft = Offset(0f, horizonY),
        size = Size(w, h - horizonY),
    )
    val rows = 24
    val segs = 40
    for (r in 0 until rows) {
        val depth = (r + 1).toFloat() / rows
        val persp = depth.pow(1.85f)
        val baseY = horizonY + (h - horizonY) * persp
        val amp = (6f + beat * 26f) * persp
        val path = Path()
        for (s in 0..segs) {
            val u = s.toFloat() / segs
            val x = u * w
            val b = bands[s % bands.size]
            val ripple = sin(u * 12f + time * 2.2f - r * 0.55f) + cos(u * 7f - time * 1.4f + r * 0.35f) * 0.6f
            val y = baseY + ripple * amp * (0.5f + b * 0.9f)
            if (s == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        drawPath(path, color = Color(0xFFBFF2E6).copy(alpha = 0.18f + 0.52f * persp), style = Stroke(0.8f + 1.1f * persp))
    }
}

private fun DrawScope.drawTerrain3D(time: Float, bands: FloatArray, beat: Float) {
    val w = size.width
    val h = size.height
    drawRect(
        brush = Brush.radialGradient(
            colors = listOf(Color(0xFF24082E), Color(0xFF610A5C).copy(alpha = 0.65f), Color.Black),
            center = Offset(w * 0.5f, h * 0.52f),
            radius = maxOf(w, h) * 0.72f,
        )
    )
    val cols = 32
    val rows = 20
    val cxCenter = w * 0.5f
    val cyCenter = h * 0.62f
    val spanX = minOf(w * 0.92f, 920f)
    val spanY = minOf(h * 0.38f, 340f)
    for (r in 0 until rows) {
        val rz = r.toFloat() / (rows - 1) - 0.5f
        for (c in 0 until cols) {
            val cx = c.toFloat() / (cols - 1) - 0.5f
            val dist = sqrt(cx * cx * 2.2f + rz * rz * 1.4f)
            val env = (1f - dist * 1.35f).coerceAtLeast(0f)
            val b = bands[(c + r) % bands.size]
            val ridge = sin(cx * 10f + time * 2.4f) * cos(rz * 8f - time * 1.6f) * 0.5f + 0.5f
            val heightPx = env * (26f + 125f * (b * 0.65f + beat * 0.35f) * (0.4f + ridge * 0.8f))
            val isoX = cxCenter + (cx - rz * 0.45f) * spanX
            val isoY = cyCenter + (rz * 0.85f + cx * 0.18f) * spanY - heightPx
            val dotR = 2.2f + env * 2.4f
            val alpha = 0.25f + 0.75f * env
            val col = if (heightPx > 80f) Color.White.copy(alpha = alpha) else Color(0xFFDB9EFF).copy(alpha = alpha * 0.85f)
            drawCircle(color = col, radius = dotR, center = Offset(isoX, isoY))
        }
    }
}

private fun DrawScope.drawWarpTunnel(time: Float, bands: FloatArray, beat: Float) {
    val w = size.width
    val h = size.height
    drawRect(Color.Black)
    val vx = w * (0.56f + 0.08f * sin(time * 0.6f))
    val vy = h * (0.38f + 0.06f * cos(time * 0.5f))
    val rings = 30
    val ptsPerSide = 12
    for (r in 0 until rings) {
        val t = r.toFloat() / (rings - 1)
        val persp = t.pow(1.45f)
        val hw = w * 0.75f * persp
        val hh = h * 0.75f * persp
        val b = bands[r % bands.size]
        val warp = (3f + beat * 22f) * persp
        val path = Path()
        var started = false
        fun addPt(x: Float, y: Float) {
            if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
        }
        for (i in 0 until ptsPerSide) {
            val u = i.toFloat() / ptsPerSide
            addPt(vx - hw + u * hw * 2f, vy - hh + sin(u * 8f + time * 3f - r * 0.4f) * warp * (0.4f + b))
        }
        for (i in 0 until ptsPerSide) {
            val u = i.toFloat() / ptsPerSide
            addPt(vx + hw + cos(u * 9f - time * 2.6f + r * 0.35f) * warp * (0.4f + b), vy - hh + u * hh * 2f)
        }
        for (i in 0 until ptsPerSide) {
            val u = i.toFloat() / ptsPerSide
            addPt(vx + hw - u * hw * 2f, vy + hh + sin(u * 8f - time * 2.9f + r * 0.4f) * warp * (0.4f + b))
        }
        for (i in 0 until ptsPerSide) {
            val u = i.toFloat() / ptsPerSide
            addPt(vx - hw + cos(u * 9f + time * 2.4f - r * 0.35f) * warp * (0.4f + b), vy + hh - u * hh * 2f)
        }
        path.close()
        drawPath(path, color = Color.White.copy(alpha = 0.20f + 0.72f * persp), style = Stroke(0.9f + 1.4f * persp))
    }
}

private fun DrawScope.drawAmbientBloom(time: Float, beat: Float) {
    val w = size.width
    val h = size.height
    drawRect(Color(0xFF0D0D12))
    val palettes = listOf(
        Triple(Color(0xFF59D17A), Color(0xFFBF5CE0), Color(0xFFEBD9B3)),
        Triple(Color(0xFFF0388F), Color(0xFFF2A624), Color(0xFF7329AD)),
        Triple(Color(0xFFADBD6B), Color(0xFF406B52), Color(0xFFE0D194)),
    )
    val cols = palettes[((time * 0.12f).toInt()) % palettes.size]
    val pulse = 1f + beat * 0.22f
    val maxDim = maxOf(w, h)
    val orbs = listOf(
        Triple(Offset(w * (0.28f + 0.14f * sin(time * 0.45f)), h * (0.35f + 0.12f * cos(time * 0.38f))), maxDim * 0.48f * pulse, cols.first),
        Triple(Offset(w * (0.72f + 0.14f * cos(time * 0.40f)), h * (0.58f + 0.14f * sin(time * 0.44f))), maxDim * 0.52f * pulse, cols.second),
        Triple(Offset(w * (0.50f + 0.12f * sin(time * 0.30f)), h * (0.68f + 0.10f * cos(time * 0.35f))), maxDim * 0.44f * pulse, cols.third),
    )
    orbs.forEach { (center, radius, color) ->
        drawCircle(
            brush = Brush.radialGradient(listOf(color.copy(alpha = 0.85f), Color.Transparent), center = center, radius = radius),
            radius = radius,
            center = center,
        )
    }
}
