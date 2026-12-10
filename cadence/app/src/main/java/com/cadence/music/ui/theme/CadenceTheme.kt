package com.cadence.music.ui.theme

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.cadence.music.data.model.ThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class AlbumPalette(
    val primary: Color = Color(0xFF8B7CFF),
    val secondary: Color = Color(0xFF47C5FB),
    val darkMuted: Color = Color(0xFF13131E),
    val surfaceTint: Color = Color(0xFF1D1D2B),
)

@Composable
fun rememberAlbumPalette(imageUrl: String?): AlbumPalette {
    val context = LocalContext.current
    var palette by remember { mutableStateOf(AlbumPalette()) }

    LaunchedEffect(imageUrl) {
        if (imageUrl.isNullOrBlank()) {
            palette = AlbumPalette()
            return@LaunchedEffect
        }
        val extracted = extractPalette(context, imageUrl)
        if (extracted != null) {
            palette = extracted
        }
    }
    return palette
}

private suspend fun extractPalette(context: Context, url: String): AlbumPalette? =
    withContext(Dispatchers.IO) {
        runCatching {
            val loader = SingletonImageLoader.get(context)
            val req = ImageRequest.Builder(context)
                .data(url)
                .allowHardware(false)
                .size(160)
                .build()
            val result = loader.execute(req)
            val bmp: Bitmap = result.image?.toBitmap() ?: return@runCatching null
            val p = Palette.from(bmp).generate()
            val vibrant = p.vibrantSwatch?.rgb ?: p.lightVibrantSwatch?.rgb ?: 0xFF8B7CFF.toInt()
            val darkMuted = p.darkMutedSwatch?.rgb ?: p.darkVibrantSwatch?.rgb ?: 0xFF13131E.toInt()
            val muted = p.mutedSwatch?.rgb ?: 0xFF47C5FB.toInt()
            AlbumPalette(
                primary = Color(vibrant),
                secondary = Color(muted),
                darkMuted = Color(darkMuted),
                surfaceTint = Color(darkMuted).copy(alpha = 0.85f),
            )
        }.getOrNull()
    }

private val CadenceDarkScheme = darkColorScheme(
    primary = Color(0xFFA79BFF),
    onPrimary = Color(0xFF120C3A),
    primaryContainer = Color(0xFF2D2566),
    onPrimaryContainer = Color(0xFFE6E0FF),
    secondary = Color(0xFF6CD4FF),
    onSecondary = Color(0xFF002D3E),
    background = Color(0xFF0D0D14),
    onBackground = Color(0xFFF3F3F8),
    surface = Color(0xFF13131D),
    onSurface = Color(0xFFF3F3F8),
    surfaceVariant = Color(0xFF1E1E2C),
    onSurfaceVariant = Color(0xFFA9A9BE),
    outline = Color(0xFF34344A),
)

private val CadenceAmoledScheme = CadenceDarkScheme.copy(
    background = Color.Black,
    surface = Color.Black,
    surfaceVariant = Color(0xFF111116),
)

private val CadenceLightScheme = lightColorScheme(
    primary = Color(0xFF5D4EE0),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE8E3FF),
    onPrimaryContainer = Color(0xFF19105C),
    secondary = Color(0xFF006783),
    background = Color(0xFFF8F8FC),
    onBackground = Color(0xFF14141C),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF14141C),
    surfaceVariant = Color(0xFFECECF4),
    onSurfaceVariant = Color(0xFF555568),
)

private val CadenceTypography = Typography(
    headlineLarge = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontSize = 19.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
    labelMedium = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp),
)

@Composable
fun CadenceTheme(
    themeMode: ThemeMode,
    albumPalette: AlbumPalette,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()

    val colorScheme: ColorScheme = when (themeMode) {
        ThemeMode.DYNAMIC_ALBUM -> CadenceDarkScheme.copy(
            primary = albumPalette.primary,
            secondary = albumPalette.secondary,
            primaryContainer = albumPalette.primary.copy(alpha = 0.25f),
        )
        ThemeMode.MATERIAL_YOU -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            } else {
                if (systemDark) CadenceDarkScheme else CadenceLightScheme
            }
        }
        ThemeMode.AMOLED_BLACK -> CadenceAmoledScheme
        ThemeMode.DARK -> CadenceDarkScheme
        ThemeMode.LIGHT -> CadenceLightScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CadenceTypography,
        content = content,
    )
}
