package com.cadence.music.network.connect

import android.content.Context
import android.os.Build
import com.cadence.music.data.auth.AuthSession
import com.cadence.music.data.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.UUID

@Serializable
data class ConnectDevice(
    val deviceId: String,
    val deviceName: String,
    val platform: String,
    val isPlaying: Boolean = false,
    val trackTitle: String? = null,
    val trackArtist: String? = null,
    val trackId: String? = null,
    val positionMs: Long = 0L,
)

@Serializable
data class ConnectHandoffState(
    val queue: List<Track>,
    val queueIndex: Int,
    val positionMs: Long,
    val isPlaying: Boolean,
    val queueSourceLabel: String = "Cadence Connect",
)

class CadenceConnectClient(
    private val context: Context,
    private val httpClient: OkHttpClient,
) {
    companion object {
        const val DEFAULT_RELAY_URL = "wss://cadence-connect.sidhparikh.workers.dev"

        fun computeAccountKey(session: AuthSession, roomOverride: String = ""): String {
            val override = roomOverride.trim()
            if (override.isNotEmpty()) {
                return sha256Prefix32(override.lowercase())
            }
            val seed = listOf(
                session.accountEmail.trim().lowercase(),
                session.accountName.trim().lowercase(),
                session.sapisid,
            ).firstOrNull { it.isNotEmpty() } ?: return ""
            return sha256Prefix32(seed)
        }

        private fun sha256Prefix32(input: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }
    private val prefs = context.getSharedPreferences("cadence_connect_prefs", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString("device_id", null)?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().also { prefs.edit().putString("device_id", it).apply() }

    val localDeviceName: String = "${Build.MANUFACTURER} ${Build.MODEL}".trim().ifEmpty { "Android" }

    fun getRoomOverride(): String = prefs.getString("room_override", "").orEmpty()

    fun setRoomOverride(roomCode: String, session: AuthSession) {
        val trimmed = roomCode.trim()
        prefs.edit().putString("room_override", trimmed).apply()
        val key = computeAccountKey(session, trimmed)
        if (key.isNotEmpty()) {
            connect(accountKey = key)
        } else {
            disconnect()
        }
    }

    private val _devices = MutableStateFlow<List<ConnectDevice>>(emptyList())
    val devices: StateFlow<List<ConnectDevice>> = _devices.asStateFlow()

    private val _isConnected = MutableStateFlow(false)
    val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val _roomFingerprint = MutableStateFlow("")
    val roomFingerprint: StateFlow<String> = _roomFingerprint.asStateFlow()

    var onReceiveHandoff: ((ConnectHandoffState) -> Unit)? = null
    var onReceiveRemoteCommand: ((String, Long?) -> Unit)? = null

    private var webSocket: WebSocket? = null
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var currentRelayUrl = DEFAULT_RELAY_URL
    private var currentAccountKey = ""
    private var currentDeviceName = localDeviceName
    private var shouldStayConnected = false
    private var reconnectAttempt = 0

    fun connect(
        relayBaseUrl: String = DEFAULT_RELAY_URL,
        accountKey: String,
        customDeviceName: String = "",
    ) {
        var base = relayBaseUrl.trim()
        if (base.startsWith("https://")) base = "wss://" + base.removePrefix("https://")
        else if (base.startsWith("http://")) base = "ws://" + base.removePrefix("http://")
        else if (base.isNotEmpty() && !base.contains("://")) base = "wss://$base"

        if (base.isEmpty() || accountKey.length < 8) {
            disconnect()
            return
        }

        val name = customDeviceName.trim().ifEmpty { localDeviceName }
        if (base == currentRelayUrl &&
            accountKey == currentAccountKey &&
            name == currentDeviceName &&
            webSocket != null &&
            _isConnected.value
        ) {
            return
        }

        closeSocketOnly()
        shouldStayConnected = true
        currentRelayUrl = base
        currentAccountKey = accountKey
        currentDeviceName = name
        _roomFingerprint.value = accountKey.take(8)
        _lastError.value = null
        reconnectAttempt = 0
        openSocket()
    }

    fun disconnect() {
        shouldStayConnected = false
        reconnectJob?.cancel()
        reconnectJob = null
        closeSocketOnly()
        _devices.value = emptyList()
        currentAccountKey = ""
        _roomFingerprint.value = ""
        _lastError.value = null
    }

    private fun closeSocketOnly() {
        heartbeatJob?.cancel()
        heartbeatJob = null
        webSocket?.close(1000, "closing")
        webSocket = null
        _isConnected.value = false
    }

    private fun openSocket() {
        if (!shouldStayConnected || currentRelayUrl.isEmpty() || currentAccountKey.length < 8) return
        val url = buildString {
            append(currentRelayUrl.trimEnd('/'))
            append("/connect?accountKey=").append(URLEncoder.encode(currentAccountKey, "UTF-8"))
            append("&deviceId=").append(URLEncoder.encode(deviceId, "UTF-8"))
            append("&deviceName=").append(URLEncoder.encode(currentDeviceName, "UTF-8"))
            append("&platform=android")
        }
        val req = Request.Builder().url(url).build()
        webSocket = httpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                _isConnected.value = true
                _lastError.value = null
                reconnectAttempt = 0
                startHeartbeat(ws)
            }

            override fun onMessage(ws: WebSocket, text: String) {
                handleMessage(text)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                _isConnected.value = false
                _lastError.value = t.message ?: "Connection failed"
                scheduleReconnect()
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                _isConnected.value = false
                scheduleReconnect()
            }
        })
    }

    private fun startHeartbeat(ws: WebSocket) {
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch {
            while (isActive) {
                delay(25_000L)
                ws.send("""{"type":"ping"}""")
            }
        }
    }

    private fun scheduleReconnect() {
        if (!shouldStayConnected) return
        reconnectJob?.cancel()
        reconnectAttempt = (reconnectAttempt + 1).coerceAtMost(5)
        val delayMs = minOf(30_000L, 2_000L * reconnectAttempt)
        reconnectJob = scope.launch {
            delay(delayMs)
            if (shouldStayConnected) openSocket()
        }
    }

    private fun handleMessage(text: String) {
        val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull() ?: return
        when (obj["type"]?.jsonPrimitive?.contentOrNull) {
            "roster", "presence" -> {
                val arr = obj["devices"]?.jsonArray ?: JsonArray(emptyList())
                val parsed = arr.mapNotNull { el ->
                    runCatching {
                        val d = el.jsonObject
                        val id = d["deviceId"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                        if (id == deviceId) return@mapNotNull null
                        ConnectDevice(
                            deviceId = id,
                            deviceName = d["deviceName"]?.jsonPrimitive?.contentOrNull ?: "Device",
                            platform = d["platform"]?.jsonPrimitive?.contentOrNull ?: "unknown",
                            isPlaying = d["isPlaying"]?.jsonPrimitive?.booleanOrNull ?: false,
                            trackTitle = d["trackTitle"]?.jsonPrimitive?.contentOrNull,
                            trackArtist = d["trackArtist"]?.jsonPrimitive?.contentOrNull,
                            trackId = d["trackId"]?.jsonPrimitive?.contentOrNull,
                            positionMs = d["positionMs"]?.jsonPrimitive?.longOrNull ?: 0L,
                        )
                    }.getOrNull()
                }
                _devices.value = parsed
            }
            "handoff" -> {
                val stateEl = obj["state"]?.jsonObject ?: return
                val normalized = normalizeHandoffJson(stateEl)
                val state = runCatching { json.decodeFromJsonElement(ConnectHandoffState.serializer(), normalized) }.getOrNull()
                    ?: run {
                        android.util.Log.w("CadenceConnect", "Failed to decode handoff state: $stateEl")
                        return
                    }
                scope.launch(Dispatchers.Main) {
                    onReceiveHandoff?.invoke(state)
                }
            }
            "remote_command" -> {
                val cmd = obj["command"]?.jsonPrimitive?.content ?: return
                val pos = obj["positionMs"]?.jsonPrimitive?.longOrNull
                scope.launch(Dispatchers.Main) {
                    onReceiveRemoteCommand?.invoke(cmd, pos)
                }
            }
        }
    }

    fun publishState(track: Track?, isPlaying: Boolean, positionMs: Long) {
        val ws = webSocket ?: return
        val payload = buildJsonObject {
            put("type", "state_update")
            put("isPlaying", isPlaying)
            put("positionMs", positionMs)
            if (track != null) {
                put("trackTitle", track.title)
                put("trackArtist", track.artistDisplay)
                put("trackId", track.id)
            }
        }
        ws.send(payload.toString())
    }

    private fun normalizeTrackJson(el: JsonElement): JsonElement {
        val obj = el.jsonObject
        return buildJsonObject {
            obj.forEach { (k, v) ->
                if (k == "thumbnailUrl" && v is JsonNull) {
                    put(k, "")
                } else {
                    put(k, v)
                }
            }
            if (!obj.containsKey("durationMs") || obj["durationMs"] is JsonNull) {
                val secs = obj["durationSeconds"]?.jsonPrimitive?.longOrNull ?: 0L
                put("durationMs", secs * 1000L)
            }
            if (!obj.containsKey("thumbnailUrl")) {
                put("thumbnailUrl", "")
            }
        }
    }

    private fun normalizeHandoffJson(stateObj: JsonObject): JsonObject = buildJsonObject {
        stateObj.forEach { (k, v) ->
            when (k) {
                "queue" -> {
                    val arr = (v as? JsonArray)?.map { normalizeTrackJson(it) } ?: emptyList()
                    put("queue", kotlinx.serialization.json.JsonArray(arr))
                }
                "currentTrack" -> put("currentTrack", normalizeTrackJson(v))
                else -> put(k, v)
            }
        }
    }

    fun sendHandoff(targetDeviceId: String, state: ConnectHandoffState) {
        val ws = webSocket ?: return
        val baseState = json.encodeToJsonElement(ConnectHandoffState.serializer(), state).jsonObject
        val idx = state.queueIndex.coerceIn(0, (state.queue.size - 1).coerceAtLeast(0))
        val enrichedQueue = baseState["queue"]?.jsonArray?.map { item ->
            val obj = item.jsonObject
            buildJsonObject {
                obj.forEach { (k, v) -> put(k, v) }
                if (!obj.containsKey("durationSeconds")) {
                    put("durationSeconds", (obj["durationMs"]?.jsonPrimitive?.longOrNull ?: 0L) / 1000L)
                }
            }
        } ?: emptyList()
        val stateJson = buildJsonObject {
            baseState.forEach { (k, v) ->
                if (k == "queue") put("queue", kotlinx.serialization.json.JsonArray(enrichedQueue))
                else put(k, v)
            }
            if (enrichedQueue.isNotEmpty() && !baseState.containsKey("currentTrack")) {
                put("currentTrack", enrichedQueue[idx])
            }
        }
        val payload = buildJsonObject {
            put("type", "handoff")
            put("targetDeviceId", targetDeviceId)
            put("state", stateJson)
        }
        ws.send(payload.toString())
    }

    fun sendRemoteCommand(targetDeviceId: String, command: String, positionMs: Long? = null) {
        val ws = webSocket ?: return
        val payload = buildJsonObject {
            put("type", "remote_command")
            put("targetDeviceId", targetDeviceId)
            put("command", command)
            if (positionMs != null) put("positionMs", positionMs)
        }
        ws.send(payload.toString())
    }
}
