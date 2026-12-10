package com.cadence.music.data.repo

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.cadence.music.data.model.NetworkState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class NetworkMonitor(context: Context) {
    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _state = MutableStateFlow(readCurrentState())
    val state: StateFlow<NetworkState> = _state.asStateFlow()

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _state.value = readCurrentState()
        }

        override fun onLost(network: Network) {
            _state.value = readCurrentState()
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            _state.value = readCurrentState()
        }
    }

    init {
        runCatching { cm.registerDefaultNetworkCallback(callback) }
    }

    fun current(): NetworkState = _state.value

    private fun readCurrentState(): NetworkState {
        val active = cm.activeNetwork ?: return NetworkState(isConnected = false)
        val caps = cm.getNetworkCapabilities(active) ?: return NetworkState(isConnected = false)
        val connected = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        val isCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
            !caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        val isMetered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        return NetworkState(
            isConnected = connected,
            isCellular = isCellular,
            isMetered = isMetered,
        )
    }
}
