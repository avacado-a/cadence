package com.cadence.music

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.cadence.music.data.model.Track
import com.cadence.music.ui.CadenceApp

class MainActivity : ComponentActivity() {

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ -> }

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        splashScreen.setOnExitAnimationListener { splashProvider ->
            splashProvider.remove()
        }
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val app = application as CadenceApplication
        app.container.playbackController.ensureServiceConnected()
        requestNeededPermissions()
        handleDeepLink(intent, app)

        setContent {
            CadenceApp(container = app.container)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleDeepLink(intent, application as CadenceApplication)
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration,
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        (application as CadenceApplication).container.playbackController.isInPipMode = isInPictureInPictureMode
    }

    private fun handleDeepLink(intent: Intent?, app: CadenceApplication) {
        val uri = intent?.data ?: return
        val videoId = uri.getQueryParameter("v")
            ?: uri.lastPathSegment?.takeIf { uri.host == "youtu.be" }
            ?: return
        app.container.playbackController.playTrack(
            Track(
                id = videoId,
                title = "YouTube Track",
                artists = listOf("Loading..."),
            )
        )
    }

    private fun requestNeededPermissions() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (needed.isNotEmpty()) {
            requestPermissionLauncher.launch(needed.toTypedArray())
        }
    }
}
