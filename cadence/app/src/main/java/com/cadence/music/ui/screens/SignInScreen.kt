package com.cadence.music.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.cadence.music.data.auth.AuthHashUtil
import com.cadence.music.data.auth.AuthSession
import com.cadence.music.data.auth.AuthStore
import com.cadence.music.network.ytm.YtmClient
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SignInScreen(
    authStore: AuthStore,
    ytmClient: YtmClient,
    onBack: () -> Unit,
    onSignedIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var handled by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Sign in to YouTube Music") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
            )
        }
    ) { padding ->
        Box(modifier = Modifier.fillMaxSize().padding(padding)) {
            AndroidView(
                factory = { ctx ->
                    CookieManager.getInstance().setAcceptCookie(true)
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = true
                        settings.domStorageEnabled = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = false

                            override fun onPageFinished(view: WebView?, url: String?) {
                                super.onPageFinished(view, url)
                                if (handled || url == null) return
                                if (url.startsWith("https://music.youtube.com")) {
                                    val cookie = CookieManager.getInstance().getCookie("https://music.youtube.com").orEmpty()
                                    val sapisid = AuthHashUtil.extractSapisidFromCookie(cookie)
                                    if (sapisid.isNotBlank()) {
                                        handled = true
                                        scope.launch {
                                            authStore.saveSession(
                                                AuthSession(
                                                    cookie = cookie,
                                                    sapisid = sapisid,
                                                    visitorData = authStore.session.value.visitorData,
                                                )
                                            )
                                            val info = ytmClient.getAccountInfo()
                                            if (info != null) {
                                                authStore.saveSession(
                                                    authStore.session.value.copy(
                                                        accountName = info.first,
                                                        accountEmail = info.second,
                                                        avatarUrl = info.third,
                                                    )
                                                )
                                            }
                                            onSignedIn()
                                        }
                                    }
                                }
                            }
                        }
                        loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&continue=https%3A%2F%2Fmusic.youtube.com%2F")
                    }
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
