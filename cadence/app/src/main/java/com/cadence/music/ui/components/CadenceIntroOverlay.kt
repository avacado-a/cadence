package com.cadence.music.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

private data class HarmonicBarSpec(
    val xOffsetFactor: Float, // relative to logo size (normalized to 108dp viewport)
    val heightFactor: Float,
    val topColor: Color,
    val bottomColor: Color,
    val waveFreq: Float,
    val wavePhase: Float,
    val waveAmpFactor: Float,
)

private val CADENCE_BARS = listOf(
    HarmonicBarSpec(-22f / 108f, 20f / 108f, Color(0xFF9E8CFF), Color(0xFF6742FF), 1.4f, 0.0f, -0.85f),
    HarmonicBarSpec(-11f / 108f, 40f / 108f, Color(0xFFBBAFFF), Color(0xFF724EFF), 2.1f, 0.9f, -0.35f),
    HarmonicBarSpec(0f / 108f, 30f / 108f, Color(0xFFE3DEFF), Color(0xFF8970FF), 2.8f, 1.8f, 0.15f),
    HarmonicBarSpec(11f / 108f, 48f / 108f, Color(0xFF88ECFF), Color(0xFF7A6BFF), 3.4f, 2.6f, 0.55f),
    HarmonicBarSpec(22f / 108f, 16f / 108f, Color(0xFFEC88FF), Color(0xFF8F52FF), 4.1f, 3.5f, 0.95f),
)

private data class IntroMote(
    val angle: Float,
    val speed: Float,
    val radiusFactor: Float,
    val sizeDp: Float,
    val color: Color,
    val phase: Float,
)

private fun easeOutCubic(t: Float): Float {
    val inv = 1f - t.coerceIn(0f, 1f)
    return 1f - inv * inv * inv
}

private fun easeInOutCubic(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return if (x < 0.5f) 4f * x * x * x else 1f - (-2f * x + 2f).pow(3) / 2f
}

/**
 * Cold-start "Harmonic Convergence" intro animation (~2.1s).
 *
 * Act 1 (0.00-0.45s): First note ignites + concentric ripple + 5 harmonic spectral ribbons unfurl.
 * Act 2 (0.45-1.15s): Ribbons converge inward and crystallize upward into the 5 harmonic bars.
 * Act 3 (1.15-1.70s): Squircle badge rim sheen + prism sweep + "Cadence" wordmark lock-in.
 * Act 4 (1.70-2.10s): Smooth dissolve into the app.
 */
@Composable
fun CadenceIntroOverlay(
    onFinished: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var progress by remember { mutableFloatStateOf(0f) } // 0f .. 1f over 2.1s
    val totalDurationSec = 2.10f
    val audioPlayer = remember { CadenceIntroAudioPlayer() }

    DisposableEffect(Unit) {
        onDispose {
            audioPlayer.stopAndRelease()
        }
    }

    val motes = remember {
        val rng = Random(2026)
        val palette = listOf(
            Color(0xFF9E8CFF),
            Color(0xFFE3DEFF),
            Color(0xFF88ECFF),
            Color(0xFFEC88FF),
        )
        List(28) { idx ->
            IntroMote(
                angle = rng.nextFloat() * 2f * PI.toFloat(),
                speed = 0.25f + rng.nextFloat() * 0.65f,
                radiusFactor = 0.35f + rng.nextFloat() * 0.95f,
                sizeDp = 1.4f + rng.nextFloat() * 2.4f,
                color = palette[idx % palette.size],
                phase = rng.nextFloat() * 2f * PI.toFloat(),
            )
        }
    }

    LaunchedEffect(Unit) {
        audioPlayer.start()
        var startNanos = 0L
        while (progress < 1f) {
            withFrameNanos { nanos ->
                if (startNanos == 0L) startNanos = nanos
                val elapsedSec = (nanos - startNanos) / 1_000_000_000f
                progress = (elapsedSec / totalDurationSec).coerceIn(0f, 1f)
            }
        }
        onFinished()
    }

    // Overall dissolve at the very end (0.82 -> 1.0)
    val exitT = ((progress - 0.82f) / 0.18f).coerceIn(0f, 1f)
    val overlayAlpha = 1f - easeInOutCubic(exitT)

    // Wordmark reveal (0.56 -> 0.78)
    val wordT = easeOutCubic(((progress - 0.56f) / 0.22f).coerceIn(0f, 1f))
    val wordAlpha = wordT * overlayAlpha
    val wordOffsetDp = (1f - wordT) * 14f
    val wordSpacing = (6f - 5.2f * wordT).sp

    Box(
        modifier = modifier
            .fillMaxSize()
            .alpha(overlayAlpha)
            .background(Color(0xFF08070D))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {
                    audioPlayer.stopAndRelease()
                    onFinished()
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val cx = w * 0.5f
            val cy = h * 0.46f
            val logoSize = 116.dp.toPx()
            val barWidth = logoSize * (6.5f / 108f)
            val cornerR = barWidth * 0.5f

            // Ambient deep-space aura that swells as the harmonics converge
            val auraProgress = easeOutCubic((progress / 0.65f).coerceIn(0f, 1f))
            val auraRadius = logoSize * (1.2f + auraProgress * 1.4f)
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0xFF3E268A).copy(alpha = 0.34f * auraProgress),
                        Color(0xFF1A113B).copy(alpha = 0.18f * auraProgress),
                        Color.Transparent,
                    ),
                    center = Offset(cx, cy),
                    radius = auraRadius,
                ),
                radius = auraRadius,
                center = Offset(cx, cy),
            )

            // Act 1: First-note spark + concentric shockwave ripple (0.00 -> 0.42)
            val rippleT = (progress / 0.42f).coerceIn(0f, 1f)
            if (rippleT < 1f) {
                val r1 = logoSize * (0.08f + easeOutCubic(rippleT) * 2.1f)
                val alpha1 = (1f - rippleT).pow(1.6f) * 0.65f
                drawCircle(
                    color = Color(0xFFC4B5FD).copy(alpha = alpha1),
                    radius = r1,
                    center = Offset(cx, cy),
                    style = Stroke(width = (3.5f * (1f - rippleT) + 0.8f).dp.toPx()),
                )

                if (rippleT > 0.12f) {
                    val rt2 = ((rippleT - 0.12f) / 0.88f).coerceIn(0f, 1f)
                    val r2 = logoSize * (0.06f + easeOutCubic(rt2) * 1.65f)
                    val alpha2 = (1f - rt2).pow(1.8f) * 0.45f
                    drawCircle(
                        color = Color(0xFF88ECFF).copy(alpha = alpha2),
                        radius = r2,
                        center = Offset(cx, cy),
                        style = Stroke(width = 1.6.dp.toPx()),
                    )
                }

                // Center ignition star
                val sparkAlpha = (1f - (progress / 0.28f).coerceIn(0f, 1f))
                if (sparkAlpha > 0f) {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(
                                Color.White.copy(alpha = sparkAlpha),
                                Color(0xFFA79BFF).copy(alpha = sparkAlpha * 0.4f),
                                Color.Transparent,
                            ),
                            center = Offset(cx, cy),
                            radius = 28.dp.toPx(),
                        ),
                        radius = 28.dp.toPx(),
                        center = Offset(cx, cy),
                    )
                }
            }

            // Act 1 & 2: 5 Harmonic Spectral Ribbons unfurl and converge into the 5 pillars (0.04 -> 0.56)
            val waveVisibility = if (progress < 0.56f) {
                val fadeIn = easeOutCubic(((progress - 0.03f) / 0.14f).coerceIn(0f, 1f))
                val fadeOut = 1f - easeInOutCubic(((progress - 0.40f) / 0.16f).coerceIn(0f, 1f))
                fadeIn * fadeOut
            } else 0f

            if (waveVisibility > 0.005f) {
                val convergeT = easeInOutCubic(((progress - 0.20f) / 0.34f).coerceIn(0f, 1f))
                val spreadHalfW = w * 0.48f * (1f - convergeT * 0.84f)
                val samples = 44

                CADENCE_BARS.forEach { bar ->
                    val path = Path()
                    val ySpread = logoSize * 0.55f * bar.waveAmpFactor * (1f - convergeT)
                    val waveAmp = logoSize * 0.24f * (1f - convergeT * 0.88f)
                    val targetX = cx + bar.xOffsetFactor * logoSize

                    for (s in 0..samples) {
                        val u = s.toFloat() / samples.toFloat() // 0..1
                        val x = (cx - spreadHalfW) + u * (spreadHalfW * 2f)
                        val blendX = x * (1f - convergeT * 0.45f) + targetX * (convergeT * 0.45f)
                        val envelope = sin(u * PI).toFloat()
                        val dy = sin(u * PI * bar.waveFreq * 2.0 + bar.wavePhase + progress * 14f).toFloat() *
                            waveAmp * envelope
                        val y = cy + ySpread + dy
                        if (s == 0) path.moveTo(blendX, y) else path.lineTo(blendX, y)
                    }

                    val ribbonBrush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            bar.topColor.copy(alpha = 0.85f * waveVisibility),
                            Color.White.copy(alpha = 0.90f * waveVisibility),
                            bar.bottomColor.copy(alpha = 0.85f * waveVisibility),
                            Color.Transparent,
                        ),
                        startX = cx - spreadHalfW,
                        endX = cx + spreadHalfW,
                    )

                    drawPath(
                        path = path,
                        brush = ribbonBrush,
                        style = Stroke(width = 3.2.dp.toPx(), cap = StrokeCap.Round),
                    )
                }
            }

            // Floating spectral dust motes trailing the convergence
            val moteAlphaGlobal = if (progress < 0.78f) {
                easeOutCubic((progress / 0.22f).coerceIn(0f, 1f)) *
                    (1f - easeInOutCubic(((progress - 0.58f) / 0.20f).coerceIn(0f, 1f)))
            } else 0f

            if (moteAlphaGlobal > 0.01f) {
                val pullIn = easeInOutCubic(((progress - 0.16f) / 0.42f).coerceIn(0f, 1f))
                motes.forEach { m ->
                    val r = logoSize * (1.85f * m.radiusFactor * (1f - pullIn * 0.52f))
                    val theta = m.angle + progress * m.speed * 2.4f
                    val mx = cx + cos(theta) * r
                    val my = cy + sin(theta) * r
                    val twinkle = (0.45f + 0.55f * sin(progress * 10f + m.phase)).coerceIn(0f, 1f)
                    drawCircle(
                        color = m.color.copy(alpha = moteAlphaGlobal * twinkle * 0.75f),
                        radius = m.sizeDp.dp.toPx(),
                        center = Offset(mx, my),
                    )
                }
            }

            // Act 2 & 3: Squircle logo badge + 5 harmonic bars crystallize into final Cadence logo (0.36 -> 1.0)
            val badgeT = easeOutCubic(((progress - 0.42f) / 0.22f).coerceIn(0f, 1f))
            if (badgeT > 0.005f) {
                val badgeRadius = 28.dp.toPx()
                val badgeTopLeft = Offset(cx - logoSize / 2f, cy - logoSize / 2f)
                // Dark glass squircle matching the launcher icon background
                drawRoundRect(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            Color(0xFF1F163D).copy(alpha = badgeT),
                            Color(0xFF120E24).copy(alpha = badgeT),
                            Color(0xFF08070D).copy(alpha = badgeT),
                        ),
                        center = Offset(cx, cy - logoSize * 0.08f),
                        radius = logoSize * 0.7f,
                    ),
                    topLeft = badgeTopLeft,
                    size = Size(logoSize, logoSize),
                    cornerRadius = CornerRadius(badgeRadius, badgeRadius),
                )

                // Sweeping iridescent rim sheen around the badge (0.50 -> 0.80)
                val sheenT = ((progress - 0.50f) / 0.30f).coerceIn(0f, 1f)
                val rimAlpha = badgeT * (0.20f + 0.45f * sin(sheenT * PI).toFloat())
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF88ECFF).copy(alpha = rimAlpha),
                            Color(0xFF9E8CFF).copy(alpha = rimAlpha * 0.55f),
                            Color(0xFFEC88FF).copy(alpha = rimAlpha),
                        ),
                        start = badgeTopLeft + Offset(logoSize * sheenT, 0f),
                        end = badgeTopLeft + Offset(logoSize * (1f - sheenT), logoSize),
                    ),
                    topLeft = badgeTopLeft,
                    size = Size(logoSize, logoSize),
                    cornerRadius = CornerRadius(badgeRadius, badgeRadius),
                    style = Stroke(width = 1.4.dp.toPx()),
                )
            }

            // The 5 Cadence Harmonic Bars (staggered rise & settle into exact logo geometry)
            val barsGlobalStart = 0.36f
            if (progress > barsGlobalStart) {
                CADENCE_BARS.forEachIndexed { idx, bar ->
                    val stagger = idx * 0.032f
                    val rawT = ((progress - (barsGlobalStart + stagger)) / 0.24f).coerceIn(0f, 1f)
                    val riseT = easeOutCubic(rawT)
                    // Subtle harmonic overshoot bounce when locking into place
                    val bounce = if (rawT > 0.55f) {
                        val bt = ((rawT - 0.55f) / 0.45f).coerceIn(0f, 1f)
                        1f + sin(bt * PI).toFloat() * 0.14f * (1f - bt)
                    } else 1f

                    val finalH = bar.heightFactor * logoSize
                    val curH = (finalH * riseT * bounce).coerceAtLeast(barWidth)
                    val bx = cx + bar.xOffsetFactor * logoSize - barWidth * 0.5f
                    val by = cy - curH * 0.5f

                    val barAlpha = easeOutCubic((rawT * 1.4f).coerceIn(0f, 1f))
                    if (barAlpha > 0.01f) {
                        // Subtle bar glow during lock-in
                        val glowT = sin((rawT).coerceIn(0f, 1f) * PI).toFloat()
                        if (glowT > 0.02f) {
                            drawRoundRect(
                                color = bar.topColor.copy(alpha = 0.32f * glowT),
                                topLeft = Offset(bx - 3.dp.toPx(), by - 3.dp.toPx()),
                                size = Size(barWidth + 6.dp.toPx(), curH + 6.dp.toPx()),
                                cornerRadius = CornerRadius(cornerR + 3.dp.toPx(), cornerR + 3.dp.toPx()),
                            )
                        }

                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(
                                    bar.topColor.copy(alpha = barAlpha),
                                    bar.bottomColor.copy(alpha = barAlpha),
                                ),
                                startY = by,
                                endY = by + curH,
                            ),
                            topLeft = Offset(bx, by),
                            size = Size(barWidth, curH),
                            cornerRadius = CornerRadius(cornerR, cornerR),
                        )
                    }
                }
            }
        }

        // "Cadence" brand wordmark below the logo
        if (wordAlpha > 0.01f) {
            Text(
                text = "Cadence",
                fontSize = 27.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                letterSpacing = wordSpacing,
                modifier = Modifier
                    .offset { IntOffset(0, (82.dp.toPx() + wordOffsetDp.dp.toPx()).roundToInt()) }
                    .alpha(wordAlpha),
            )
        }
    }
}
