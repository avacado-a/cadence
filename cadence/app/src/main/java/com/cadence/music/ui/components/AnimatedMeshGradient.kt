package com.cadence.music.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.cadence.music.ui.theme.AlbumPalette
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AnimatedMeshGradient(
    palette: AlbumPalette,
    animated: Boolean,
    modifier: Modifier = Modifier,
) {
    val c1 by animateColorAsState(palette.primary.copy(alpha = 0.45f), tween(900), label = "c1")
    val c2 by animateColorAsState(palette.secondary.copy(alpha = 0.35f), tween(900), label = "c2")
    val c3 by animateColorAsState(palette.darkMuted.copy(alpha = 0.95f), tween(900), label = "c3")

    if (!animated) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(c1, c3, Color(0xFF0A0A10))
                    )
                )
        )
        return
    }

    val transition = rememberInfiniteTransition(label = "mesh")
    val phase by transition.animateFloat(
        initialValue = 0f,
        targetValue = (2f * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "phase",
    )

    Canvas(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF0A0A10))
    ) {
        val w = size.width
        val h = size.height

        val p1 = Offset(
            x = w * (0.3f + 0.25f * cos(phase)),
            y = h * (0.25f + 0.15f * sin(phase)),
        )
        val p2 = Offset(
            x = w * (0.7f + 0.2f * sin(phase * 0.8f)),
            y = h * (0.55f + 0.2f * cos(phase * 0.8f)),
        )

        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c1, Color.Transparent),
                center = p1,
                radius = w * 0.95f,
            )
        )
        drawRect(
            brush = Brush.radialGradient(
                colors = listOf(c2, Color.Transparent),
                center = p2,
                radius = w * 0.9f,
            )
        )
        drawRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color.Transparent, c3.copy(alpha = 0.65f), Color(0xFF08080D))
            )
        )
    }
}
