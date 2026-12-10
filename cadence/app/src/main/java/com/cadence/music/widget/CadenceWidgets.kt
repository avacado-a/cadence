package com.cadence.music.widget

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.appwidget.updateAll
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.padding
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import androidx.glance.unit.ColorProvider
import com.cadence.music.CadenceApplication
import com.cadence.music.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object CadenceWidgetUpdater {
    private val scope = CoroutineScope(Dispatchers.IO)

    fun updateAll(context: Context) {
        scope.launch {
            runCatching { CadenceCompactWidget().updateAll(context) }
            runCatching { CadenceExpandedWidget().updateAll(context) }
        }
    }
}

class WidgetPlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? CadenceApplication)?.container?.playbackController?.togglePlayPause()
    }
}

class WidgetNextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? CadenceApplication)?.container?.playbackController?.skipNext()
    }
}

class WidgetPrevAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? CadenceApplication)?.container?.playbackController?.skipPrevious()
    }
}

class WidgetLikeAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        (context.applicationContext as? CadenceApplication)?.container?.playbackController?.toggleLikeCurrentTrack()
    }
}

class WidgetOpenAppAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        context.startActivity(intent)
    }
}

class CadenceCompactWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? CadenceApplication
        val track = app?.container?.playbackController?.currentTrack?.value
        val isPlaying = app?.container?.playbackController?.isPlaying?.value == true

        provideContent {
            CompactWidgetContent(
                title = track?.title ?: "Cadence",
                artist = track?.artistDisplay ?: "Tap to open music",
                isPlaying = isPlaying,
            )
        }
    }
}

@Composable
private fun CompactWidgetContent(title: String, artist: String, isPlaying: Boolean) {
    val bg = ColorProvider(Color(0xFF171722))
    val fg = ColorProvider(Color.White)
    val sub = ColorProvider(Color(0xFFB3B3C6))
    val accent = ColorProvider(Color(0xFF9E8CFF))

    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .background(bg)
            .cornerRadius(20.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .clickable(actionRunCallback<WidgetOpenAppAction>()),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = GlanceModifier.defaultWeight()) {
            Text(
                text = title,
                maxLines = 1,
                style = TextStyle(color = fg, fontSize = 15.sp, fontWeight = FontWeight.Bold),
            )
            Text(
                text = artist,
                maxLines = 1,
                style = TextStyle(color = sub, fontSize = 12.sp),
            )
        }
        Spacer(GlanceModifier.width(8.dp))
        Text(
            text = "⏮",
            modifier = GlanceModifier.padding(8.dp).clickable(actionRunCallback<WidgetPrevAction>()),
            style = TextStyle(color = fg, fontSize = 18.sp),
        )
        Text(
            text = if (isPlaying) "⏸" else "▶",
            modifier = GlanceModifier.padding(8.dp).clickable(actionRunCallback<WidgetPlayPauseAction>()),
            style = TextStyle(color = accent, fontSize = 20.sp, fontWeight = FontWeight.Bold),
        )
        Text(
            text = "⏭",
            modifier = GlanceModifier.padding(8.dp).clickable(actionRunCallback<WidgetNextAction>()),
            style = TextStyle(color = fg, fontSize = 18.sp),
        )
    }
}

class CadenceExpandedWidget : GlanceAppWidget() {
    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val app = context.applicationContext as? CadenceApplication
        val track = app?.container?.playbackController?.currentTrack?.value
        val isPlaying = app?.container?.playbackController?.isPlaying?.value == true
        val liked = track?.likeStatus?.name == "LIKE"

        provideContent {
            val bg = ColorProvider(Color(0xFF14141E))
            val fg = ColorProvider(Color.White)
            val sub = ColorProvider(Color(0xFFB3B3C6))
            val accent = ColorProvider(Color(0xFF9E8CFF))

            Column(
                modifier = GlanceModifier
                    .fillMaxSize()
                    .background(bg)
                    .cornerRadius(24.dp)
                    .padding(16.dp)
                    .clickable(actionRunCallback<WidgetOpenAppAction>()),
            ) {
                Text(
                    text = track?.title ?: "Cadence Music",
                    maxLines = 1,
                    style = TextStyle(color = fg, fontSize = 17.sp, fontWeight = FontWeight.Bold),
                )
                Text(
                    text = track?.artistDisplay ?: "YouTube Music • Ready to play",
                    maxLines = 1,
                    style = TextStyle(color = sub, fontSize = 13.sp),
                )
                Spacer(GlanceModifier.defaultWeight())
                Row(
                    modifier = GlanceModifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (liked) "♥" else "♡",
                        modifier = GlanceModifier.padding(8.dp).clickable(actionRunCallback<WidgetLikeAction>()),
                        style = TextStyle(color = accent, fontSize = 20.sp),
                    )
                    Spacer(GlanceModifier.defaultWeight())
                    Text(
                        text = "⏮",
                        modifier = GlanceModifier.padding(10.dp).clickable(actionRunCallback<WidgetPrevAction>()),
                        style = TextStyle(color = fg, fontSize = 20.sp),
                    )
                    Text(
                        text = if (isPlaying) "⏸" else "▶",
                        modifier = GlanceModifier.padding(10.dp).clickable(actionRunCallback<WidgetPlayPauseAction>()),
                        style = TextStyle(color = accent, fontSize = 24.sp, fontWeight = FontWeight.Bold),
                    )
                    Text(
                        text = "⏭",
                        modifier = GlanceModifier.padding(10.dp).clickable(actionRunCallback<WidgetNextAction>()),
                        style = TextStyle(color = fg, fontSize = 20.sp),
                    )
                }
            }
        }
    }
}

class CadenceCompactWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CadenceCompactWidget()
}

class CadenceExpandedWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = CadenceExpandedWidget()
}
