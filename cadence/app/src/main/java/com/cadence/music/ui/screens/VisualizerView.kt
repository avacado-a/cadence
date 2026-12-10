package com.cadence.music.ui.screens

import android.os.SystemClock
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.cadence.music.playback.CadenceAudioVisualizerSink
import com.cadence.music.ui.theme.AlbumPalette
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.random.Random

private class AirParticle(
    var x: Float,          // Normalized 0..1 canvas X
    var y: Float,          // Normalized 0..1 canvas Y
    var vx: Float,
    var vy: Float,
    val baseSize: Float,
    val bandIndex: Int,
    val phaseOffset: Float,
    val isAccent: Boolean,
)

@Composable
fun VisualizerView(
    visualizerSink: CadenceAudioVisualizerSink,
    isPlaying: Boolean,
    palette: AlbumPalette,
    trackTitle: String,
    trackArtist: String,
    onOpenStage: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val bandCount = visualizerSink.bandCount
    var bands by remember { mutableStateOf(FloatArray(bandCount) { 0.04f }) }
    var beatEnergy by remember { mutableFloatStateOf(0f) }
    var frameTick by remember { mutableFloatStateOf(0f) }

    val particles = remember(bandCount) {
        val rng = Random(42)
        List(48) { idx ->
            AirParticle(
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

    LaunchedEffect(isPlaying) {
        if (!isPlaying) {
            visualizerSink.reset()
            bands = FloatArray(bandCount) { 0.04f }
            beatEnergy = 0f
            var lastNanos = 0L
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos
                    val t = frameTick + dt
                    particles.forEach { p ->
                        val driftX = cos(t * 0.45f + p.phaseOffset) * 0.012f
                        val driftY = sin(t * 0.38f + p.phaseOffset * 1.3f) * 0.012f - 0.006f
                        p.vx = p.vx * 0.96f + driftX * 0.04f
                        p.vy = p.vy * 0.96f + driftY * 0.04f
                        p.x = (p.x + p.vx * dt + 1f) % 1f
                        p.y = (p.y + p.vy * dt + 1f) % 1f
                    }
                    frameTick = t
                }
            }
        } else {
            var lastNanos = 0L
            var prevBeat = 0f
            while (true) {
                withFrameNanos { nanos ->
                    val dt = if (lastNanos == 0L) 0.016f else ((nanos - lastNanos) / 1_000_000_000f).coerceIn(0.001f, 0.05f)
                    lastNanos = nanos

                    val (sampledBands, sampledBeat) = visualizerSink.sampleAt(SystemClock.elapsedRealtime())
                    bands = sampledBands
                    beatEnergy = sampledBeat

                    val beatDelta = (sampledBeat - prevBeat).coerceAtLeast(0f)
                    prevBeat = sampledBeat
                    val t = frameTick + dt

                    particles.forEach { p ->
                        val bandAmp = sampledBands[p.bandIndex]
                        val dx = p.x - 0.5f
                        val dy = p.y - 0.5f
                        val dist = hypot(dx, dy).coerceAtLeast(0.06f)
                        val nx = dx / dist
                        val ny = dy / dist

                        // Gentle organic air currents across the whole canvas
                        val swirlAngle = t * 0.55f + p.phaseOffset + dist * 3.2f
                        val airVx = cos(swirlAngle) * (0.022f + bandAmp * 0.055f)
                        val airVy = sin(swirlAngle) * (0.022f + bandAmp * 0.055f) - 0.008f

                        // Acoustic pressure gust from the sound pushing nearby air outward & swirling
                        val gustStrength = (beatDelta * 0.95f + sampledBeat * 0.06f) / (dist * 1.6f + 0.25f)
                        p.vx = p.vx * 0.94f + airVx * 0.06f + (nx * gustStrength - ny * gustStrength * 0.45f) * dt
                        p.vy = p.vy * 0.94f + airVy * 0.06f + (ny * gustStrength + nx * gustStrength * 0.45f) * dt

                        // Clamp max velocity so particles flair gracefully without teleporting
                        val speed = hypot(p.vx, p.vy)
                        if (speed > 0.42f) {
                            p.vx = (p.vx / speed) * 0.42f
                            p.vy = (p.vy / speed) * 0.42f
                        }

                        p.x = (p.x + p.vx * dt + 1f) % 1f
                        p.y = (p.y + p.vy * dt + 1f) % 1f
                    }
                    frameTick = t
                }
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            contentAlignment = Alignment.Center,
        ) {
            val primaryColor = palette.primary
            val accentColor = palette.secondary

            if (onOpenStage != null) {
                Surface(
                    onClick = onOpenStage,
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.14f),
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(top = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Fullscreen,
                            contentDescription = "Open Stage",
                            tint = Color.White,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Stage",
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height
                val cx = w / 2f
                val cy = h / 2f
                val minDim = minOf(w, h)

                // Subtle, controlled expansion with beat drops
                val beatExpand = beatEnergy * 0.042f
                val baseR = minDim * (0.205f + beatExpand)
                val maxSpike = minDim * 0.135f

                // Ambient radial aura behind the halo
                val auraR = (baseR + maxSpike * 1.25f).coerceAtLeast(10f)
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = (0.22f + beatEnergy * 0.18f).coerceAtMost(0.45f)),
                            accentColor.copy(alpha = (0.08f + beatEnergy * 0.10f).coerceAtMost(0.22f)),
                            Color.Transparent,
                        ),
                        center = Offset(cx, cy),
                        radius = auraR,
                    ),
                    radius = auraR,
                    center = Offset(cx, cy),
                )

                // Free-floating air particles scattered across the canvas
                particles.forEach { p ->
                    val bandAmp = bands[p.bandIndex]
                    val px = p.x * w
                    val py = p.y * h
                    val pColor = if (p.isAccent) accentColor else Color.White
                    val pSize = p.baseSize * (1f + bandAmp * 0.55f + beatEnergy * 0.25f)
                    val pAlpha = (0.20f + bandAmp * 0.42f + beatEnergy * 0.18f).coerceIn(0.14f, 0.85f)

                    drawCircle(
                        color = pColor.copy(alpha = pAlpha * 0.24f),
                        radius = pSize * 2.5f,
                        center = Offset(px, py),
                    )
                    drawCircle(
                        color = pColor.copy(alpha = pAlpha),
                        radius = pSize,
                        center = Offset(px, py),
                    )
                }

                // Gentle 3-tap circular smoothing so adjacent vertices flow as one liquid shape
                val vertices = Array(bandCount) { i ->
                    val prev = bands[(i - 1 + bandCount) % bandCount]
                    val cur = bands[i]
                    val next = bands[(i + 1) % bandCount]
                    val smoothAmp = prev * 0.22f + cur * 0.56f + next * 0.22f
                    val r = baseR + smoothAmp * maxSpike
                    val angle = (i.toDouble() / bandCount.toDouble()) * 2.0 * PI - PI / 2.0
                    Offset(
                        x = cx + (cos(angle) * r).toFloat(),
                        y = cy + (sin(angle) * r).toFloat(),
                    )
                }

                // One continuous closed smooth Bezier loop through segment midpoints
                val haloPath = Path()
                val firstMid = Offset(
                    (vertices[bandCount - 1].x + vertices[0].x) * 0.5f,
                    (vertices[bandCount - 1].y + vertices[0].y) * 0.5f,
                )
                haloPath.moveTo(firstMid.x, firstMid.y)
                for (i in 0 until bandCount) {
                    val p0 = vertices[i]
                    val p1 = vertices[(i + 1) % bandCount]
                    val mid = Offset((p0.x + p1.x) * 0.5f, (p0.y + p1.y) * 0.5f)
                    haloPath.quadraticTo(p0.x, p0.y, mid.x, mid.y)
                }
                haloPath.close()

                // Translucent inner fill
                drawPath(
                    path = haloPath,
                    brush = Brush.radialGradient(
                        colors = listOf(
                            primaryColor.copy(alpha = (0.12f + beatEnergy * 0.12f).coerceAtMost(0.28f)),
                            accentColor.copy(alpha = (0.20f + beatEnergy * 0.14f).coerceAtMost(0.36f)),
                        ),
                        center = Offset(cx, cy),
                        radius = baseR + maxSpike,
                    ),
                )

                val ringBrush = Brush.sweepGradient(
                    colors = listOf(primaryColor, Color.White, accentColor, primaryColor),
                    center = Offset(cx, cy),
                )

                // Soft outer bloom stroke
                drawPath(
                    path = haloPath,
                    brush = ringBrush,
                    alpha = (0.26f + beatEnergy * 0.18f).coerceAtMost(0.48f),
                    style = Stroke(width = 14f + beatEnergy * 5f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // Crisp main interconnected halo contour
                drawPath(
                    path = haloPath,
                    brush = ringBrush,
                    style = Stroke(width = 5.5f + beatEnergy * 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round),
                )

                // Subtle inner core ring
                drawCircle(
                    color = Color.White.copy(alpha = (0.16f + beatEnergy * 0.16f).coerceAtMost(0.36f)),
                    radius = (baseR * 0.72f).coerceAtLeast(8f),
                    center = Offset(cx, cy),
                    style = Stroke(width = 2.5f),
                )
            }
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = trackTitle,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                maxLines = 1,
            )
            Text(
                text = trackArtist,
                fontSize = 12.sp,
                color = Color.White.copy(alpha = 0.7f),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(12.dp))
    }
}
