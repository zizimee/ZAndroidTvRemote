package com.don.omniremotetv

import android.content.Context
import android.os.Build
import android.util.Base64
import android.util.Log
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
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

sealed class ConnectionState {
    object Disconnected : ConnectionState()
    data class Connecting(val tvName: String, val hint: String = "Establishing secure local Wi-Fi session") : ConnectionState()
    data class Reconnecting(val tvName: String, val attempt: Int) : ConnectionState()
    data class PairingRequired(val tv: DiscoveredTv) : ConnectionState()
    data class Connected(val tv: DiscoveredTv) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

class UniversalTvClient(
    private val context: Context,
    private val certManager: CertificateManager,
    private val telemetry: TelemetryLogger
) {
    private val prefs = context.getSharedPreferences("omni_remote_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    // Android TV / Fire TV TLS Sockets
    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var remoteIn: InputStream? = null
    private var readerJob: Job? = null
    private var reconnectJob: Job? = null

    private var pairingSocket: SSLSocket? = null
    private var pairingOut: OutputStream? = null
    private var pairingIn: InputStream? = null
    private var serverCert: X509Certificate? = null

    // Samsung Tizen & LG webOS OkHttp WebSocket Sessions
    private val trustAllManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
    }

    private val wsHttpClient: OkHttpClient by lazy {
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustAllManager), SecureRandom())
        }
        OkHttpClient.Builder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(35, TimeUnit.SECONDS) // Allow 35s for user to accept prompt on TV screen
            .pingInterval(15, TimeUnit.SECONDS)
            .sslSocketFactory(sslContext.socketFactory, trustAllManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    private var activeWebSocket: WebSocket? = null
    private var webOsPointerSocket: WebSocket? = null
    private val ssapMsgCounter = AtomicInteger(1)

    private var activeTv: DiscoveredTv? = null
    private var userInitiatedDisconnect = false

    fun getLastConnectedTv(): DiscoveredTv? {
        val host = prefs.getString("last_host", null) ?: return null
        val name = prefs.getString("last_name", "Smart TV") ?: "Smart TV"
        val port = prefs.getInt("last_port", 6466)
        val platformName = prefs.getString("last_platform", TvPlatform.ANDROID_TV.name) ?: TvPlatform.ANDROID_TV.name
        val platform = runCatching { TvPlatform.valueOf(platformName) }.getOrDefault(TvPlatform.ANDROID_TV)
        return DiscoveredTv(name, host, port, platform)
    }

    private fun saveLastConnectedTv(tv: DiscoveredTv) {
        prefs.edit()
            .putString("last_host", tv.host)
            .putString("last_name", tv.name)
            .putInt("last_port", tv.port)
            .putString("last_platform", tv.platform.name)
            .apply()
    }

    private fun createAndroidTvSslSocketFactory(
        keyManagers: Array<KeyManager>,
        onServerCert: ((X509Certificate) -> Unit)? = null
    ): SSLSocketFactory {
        val trustAll = arrayOf<TrustManager>(object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) {}
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                if (chain.isNotEmpty()) {
                    onServerCert?.invoke(chain[0])
                }
            }
            override fun getAcceptedIssuers(): Array<X509Certificate> = arrayOf()
        })
        val sslContext = SSLContext.getInstance("TLS")
        sslContext.init(keyManagers, trustAll, SecureRandom())
        return sslContext.socketFactory
    }

    fun connectToTv(tv: DiscoveredTv) {
        userInitiatedDisconnect = false
        reconnectJob?.cancel()
        activeTv = tv
        scope.launch {
            _state.value = ConnectionState.Connecting(tv.name)
            when (tv.platform) {
                TvPlatform.ANDROID_TV, TvPlatform.FIRE_TV -> {
                    val connected = tryConnectAndroidTvPort(tv, 6466)
                    if (!connected) {
                        startAndroidTvPairing(tv, 6467)
                    }
                }
                TvPlatform.ROKU -> {
                    val reachable = checkRokuReachable(tv.host, tv.port)
                    if (reachable) {
                        saveLastConnectedTv(tv)
                        telemetry.logEvent("tv_connect_success", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Connected(tv)
                    } else {
                        telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Error("Cannot reach Roku device at ${tv.host}. Check Wi-Fi.")
                    }
                }
                TvPlatform.SAMSUNG_TIZEN -> {
                    connectSamsungTizenWebSocket(tv)
                }
                TvPlatform.LG_WEBOS -> {
                    connectLgWebOsWebSocket(tv)
                }
            }
        }
    }

    // --- 1. Samsung Tizen Real WebSocket Protocol (Port 8002 WSS with Token -> Fallback 8001 WS) ---
    private fun connectSamsungTizenWebSocket(tv: DiscoveredTv) {
        disconnectSockets()
        val appNameB64 = Base64.encodeToString("OmniRemoteTV".toByteArray(), Base64.NO_WRAP)
        val savedToken = prefs.getString("samsung_token_${tv.host}", null)
        val tokenParam = if (!savedToken.isNullOrEmpty()) "&token=$savedToken" else ""

        val wssUrl = "wss://${tv.host}:8002/api/v2/channels/samsung.remote.control?name=$appNameB64$tokenParam"
        val request = Request.Builder().url(wssUrl).build()

        activeWebSocket = wsHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _state.value = ConnectionState.Connecting(
                    tv.name,
                    "Please select 'Allow' on your Samsung TV screen if prompted"
                )
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val event = json.optString("event")
                    if (event == "ms.channel.connect") {
                        val token = json.optJSONObject("data")?.optString("token")
                        if (!token.isNullOrEmpty()) {
                            prefs.edit().putString("samsung_token_${tv.host}", token).apply()
                        }
                        saveLastConnectedTv(tv)
                        telemetry.logEvent("tv_connect_success", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Connected(tv)
                    } else if (event == "ms.channel.unauthorized") {
                        telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Error("Samsung TV denied access. Please select 'Allow' on your TV screen.")
                    }
                } catch (e: Exception) {
                    Log.w("OmniSamsung", "Parse error: ${e.message}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!userInitiatedDisconnect && _state.value is ConnectionState.Connected) {
                    triggerAutoReconnect(tv)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (_state.value is ConnectionState.Connected && !userInitiatedDisconnect) {
                    triggerAutoReconnect(tv)
                } else {
                    connectSamsungLegacyWs8001(tv, appNameB64)
                }
            }
        })
    }

    private fun connectSamsungLegacyWs8001(tv: DiscoveredTv, appNameB64: String) {
        val wsUrl = "ws://${tv.host}:8001/api/v2/channels/samsung.remote.control?name=$appNameB64"
        val request = Request.Builder().url(wsUrl).build()
        activeWebSocket = wsHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                saveLastConnectedTv(tv)
                telemetry.logEvent("tv_connect_success", mapOf("platform" to tv.platform.name))
                _state.value = ConnectionState.Connected(tv)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!userInitiatedDisconnect && _state.value is ConnectionState.Connected) {
                    triggerAutoReconnect(tv)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                _state.value = ConnectionState.Error("Could not connect to Samsung TV (${tv.host}). Ensure TV is ON.")
            }
        })
    }

    // --- 2. LG webOS Real SSAP WebSocket Protocol (Port 3000) ---
    private fun connectLgWebOsWebSocket(tv: DiscoveredTv) {
        disconnectSockets()
        val wsUrl = "ws://${tv.host}:${tv.port}"
        val request = Request.Builder().url(wsUrl).build()

        activeWebSocket = wsHttpClient.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                _state.value = ConnectionState.Connecting(
                    tv.name,
                    "Please accept the pairing prompt on your LG TV screen"
                )
                val savedClientKey = prefs.getString("webos_client_key_${tv.host}", null)
                val registerPayload = buildWebOsRegisterJson(savedClientKey)
                webSocket.send(registerPayload)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    val type = json.optString("type")
                    val payload = json.optJSONObject("payload")

                    if (type == "registered") {
                        val clientKey = payload?.optString("client-key")
                        if (!clientKey.isNullOrEmpty()) {
                            prefs.edit().putString("webos_client_key_${tv.host}", clientKey).apply()
                        }
                        saveLastConnectedTv(tv)
                        telemetry.logEvent("tv_connect_success", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Connected(tv)
                        requestWebOsPointerInputSocket(webSocket)
                    } else if (type == "response" && payload?.has("socketPath") == true) {
                        val socketPath = payload.optString("socketPath")
                        if (socketPath.isNotEmpty()) {
                            connectWebOsPointerSocket(socketPath)
                        }
                    } else if (type == "error") {
                        telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                        _state.value = ConnectionState.Error("LG TV pairing rejected. Please accept prompt on TV screen.")
                    }
                } catch (e: Exception) {
                    Log.w("OmniWebOS", "Parse error: ${e.message}")
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!userInitiatedDisconnect && _state.value is ConnectionState.Connected) {
                    triggerAutoReconnect(tv)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (_state.value is ConnectionState.Connected && !userInitiatedDisconnect) {
                    triggerAutoReconnect(tv)
                } else {
                    telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                    _state.value = ConnectionState.Error("Cannot connect to LG webOS TV at ${tv.host}: ${t.message}")
                }
            }
        })
    }

    private fun buildWebOsRegisterJson(clientKey: String?): String {
        val permissions = JSONArray(
            listOf(
                "LAUNCH", "LAUNCH_WEBAPP", "CONTROL_AUDIO", "CONTROL_DISPLAY",
                "CONTROL_INPUT_JOYSTICK", "CONTROL_INPUT_MEDIA_PLAYBACK",
                "CONTROL_INPUT_TEXT", "CONTROL_POWER", "READ_INSTALLED_APPS"
            )
        )
        val manifest = JSONObject().apply {
            put("manifestVersion", 1)
            put("permissions", permissions)
        }
        val payload = JSONObject().apply {
            put("forcePairing", false)
            put("pairingType", "PROMPT")
            put("manifest", manifest)
            if (!clientKey.isNullOrEmpty()) {
                put("client-key", clientKey)
            }
        }
        return JSONObject().apply {
            put("type", "register")
            put("id", "register_${ssapMsgCounter.getAndIncrement()}")
            put("payload", payload)
        }.toString()
    }

    private fun requestWebOsPointerInputSocket(mainSocket: WebSocket?) {
        val req = JSONObject().apply {
            put("type", "request")
            put("id", "pointer_${ssapMsgCounter.getAndIncrement()}")
            put("uri", "ssap://com.webos.service.networkinput/getPointerInputSocket")
        }.toString()
        mainSocket?.send(req)
    }

    private fun connectWebOsPointerSocket(socketPath: String) {
        val req = Request.Builder().url(socketPath).build()
        webOsPointerSocket = wsHttpClient.newWebSocket(req, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.i("OmniWebOS", "Pointer input socket connected")
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                webOsPointerSocket = null
            }
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                webOsPointerSocket = null
            }
        })
    }

    // --- 3. Roku ECP Check ---
    private suspend fun checkRokuReachable(host: String, port: Int): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                val url = URL("http://$host:$port/query/device-info")
                val conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 2500
                    readTimeout = 2500
                }
                conn.responseCode in 200..299
            } catch (e: Exception) {
                false
            }
        }
    }

    // --- 4. Android TV & Fire TV Remote Protocol v2 (TLS 6466 / 6467) ---
    private suspend fun tryConnectAndroidTvPort(tv: DiscoveredTv, port: Int): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                disconnectSockets()
                val (_, keyManagers) = certManager.getOrCreateClientCertificate()
                val factory = createAndroidTvSslSocketFactory(keyManagers)
                val sock = factory.createSocket(tv.host, port) as SSLSocket
                sock.soTimeout = 0
                sock.keepAlive = true
                sock.startHandshake()

                remoteSocket = sock
                remoteOut = sock.outputStream
                remoteIn = sock.inputStream

                val deviceModel = Build.MODEL ?: "AndroidPhone"
                remoteOut?.write(ProtobufCodec.buildRemoteConfigure(deviceModel, "com.don.omniremotetv"))
                remoteOut?.flush()

                delay(120)
                remoteOut?.write(ProtobufCodec.buildRemoteSetActive())
                remoteOut?.flush()

                saveLastConnectedTv(tv)
                telemetry.logEvent("tv_connect_success", mapOf("platform" to tv.platform.name))
                _state.value = ConnectionState.Connected(tv)
                startRemoteReaderLoop(tv)
                true
            } catch (e: Exception) {
                Log.w("OmniRemote", "Android TV port 6466 connect failed: ${e.message}")
                false
            }
        }
    }

    private suspend fun startAndroidTvPairing(tv: DiscoveredTv, port: Int) {
        withContext(Dispatchers.IO) {
            try {
                disconnectSockets()
                val (_, keyManagers) = certManager.getOrCreateClientCertificate()
                val factory = createAndroidTvSslSocketFactory(keyManagers) { cert ->
                    serverCert = cert
                }
                val sock = factory.createSocket(tv.host, port) as SSLSocket
                sock.startHandshake()

                pairingSocket = sock
                pairingOut = sock.outputStream
                pairingIn = sock.inputStream

                val deviceModel = Build.MODEL ?: "AndroidPhone"
                pairingOut?.write(ProtobufCodec.buildPairingRequest("androidtvremote2", deviceModel))
                pairingOut?.flush()
                ProtobufCodec.readFramedMessage(pairingIn!!)

                pairingOut?.write(ProtobufCodec.buildPairingOption())
                pairingOut?.flush()
                ProtobufCodec.readFramedMessage(pairingIn!!)

                pairingOut?.write(ProtobufCodec.buildPairingConfiguration())
                pairingOut?.flush()
                ProtobufCodec.readFramedMessage(pairingIn!!)

                _state.value = ConnectionState.PairingRequired(tv)
            } catch (e: Exception) {
                telemetry.logEvent("tv_connect_fail", mapOf("platform" to tv.platform.name))
                _state.value = ConnectionState.Error("Pairing failed: ${e.message}. Ensure TV & phone share the same Wi-Fi.")
            }
        }
    }

    fun submitPairingPin(pinHex: String) {
        val tv = activeTv ?: return
        val cleanPin = pinHex.trim().uppercase()
        if (cleanPin.length != 6) {
            _state.value = ConnectionState.Error("Please enter the exact 6-character code shown on TV.")
            return
        }

        scope.launch {
            try {
                val (clientCert, _) = certManager.getOrCreateClientCertificate()
                val srvCert = serverCert ?: throw IllegalStateException("Server certificate missing.")

                val (clientMod, clientExp) = certManager.getPublicKeyModulusAndExponent(clientCert)
                val (serverMod, serverExp) = certManager.getPublicKeyModulusAndExponent(srvCert)

                val nonceHex = cleanPin.substring(2, 6)
                val nonceBytes = hexToBytes(nonceHex)

                val digest = MessageDigest.getInstance("SHA-256")
                digest.update(clientMod)
                digest.update(clientExp)
                digest.update(serverMod)
                digest.update(serverExp)
                digest.update(nonceBytes)
                val secretHash = digest.digest()

                pairingOut?.write(ProtobufCodec.buildPairingSecret(secretHash))
                pairingOut?.flush()

                val ack = ProtobufCodec.readFramedMessage(pairingIn!!)
                pairingSocket?.close()
                pairingSocket = null

                if (ack != null) {
                    delay(300)
                    val ok = tryConnectAndroidTvPort(tv, 6466)
                    if (!ok) {
                        _state.value = ConnectionState.Error("Paired, but remote session failed to open.")
                    }
                } else {
                    _state.value = ConnectionState.Error("Invalid PIN code. Please try again.")
                }
            } catch (e: Exception) {
                _state.value = ConnectionState.Error("PIN verification error: ${e.message}")
            }
        }
    }

    private fun startRemoteReaderLoop(tv: DiscoveredTv) {
        readerJob?.cancel()
        readerJob = scope.launch {
            try {
                while (isActive && remoteSocket?.isConnected == true) {
                    val packet = ProtobufCodec.readFramedMessage(remoteIn ?: break) ?: break
                    if (packet.isNotEmpty() && (packet[0].toInt() and 0xFF) == 0x42) {
                        val pingVal = parsePingVal1(packet)
                        remoteOut?.write(ProtobufCodec.buildPingResponse(pingVal))
                        remoteOut?.flush()
                    }
                }
            } catch (e: Exception) {
                Log.w("OmniRemote", "Socket disconnected: ${e.message}")
            } finally {
                if (!userInitiatedDisconnect && _state.value is ConnectionState.Connected) {
                    triggerAutoReconnect(tv)
                }
            }
        }
    }

    // Unified Auto-Reconnect across Android TV, Fire TV, Samsung Tizen, and LG webOS
    private fun triggerAutoReconnect(tv: DiscoveredTv) {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            for (attempt in 1..4) {
                if (userInitiatedDisconnect) return@launch
                _state.value = ConnectionState.Reconnecting(tv.name, attempt)
                delay(1200L * attempt)
                when (tv.platform) {
                    TvPlatform.ANDROID_TV, TvPlatform.FIRE_TV -> {
                        if (tryConnectAndroidTvPort(tv, 6466)) return@launch
                    }
                    TvPlatform.SAMSUNG_TIZEN -> {
                        connectSamsungTizenWebSocket(tv)
                        return@launch
                    }
                    TvPlatform.LG_WEBOS -> {
                        connectLgWebOsWebSocket(tv)
                        return@launch
                    }
                    TvPlatform.ROKU -> {
                        if (checkRokuReachable(tv.host, tv.port)) {
                            _state.value = ConnectionState.Connected(tv)
                            return@launch
                        }
                    }
                }
            }
            _state.value = ConnectionState.Error("Connection lost to ${tv.name}. Tap to reconnect.")
        }
    }

    private fun parsePingVal1(packet: ByteArray): Int {
        if (packet.size >= 4 && packet[2] == 0x08.toByte()) {
            var res = 0
            var shift = 0
            for (i in 3 until packet.size) {
                val b = packet[i].toInt() and 0xFF
                res = res or ((b and 0x7F) shl shift)
                if ((b and 0x80) == 0) break
                shift += 7
            }
            return res
        }
        return 0
    }

    // --- Unified Multi-Platform Command Dispatch ---
    fun sendKey(keyCode: TvKeyCode, direction: KeyDirection = KeyDirection.SHORT) {
        val tv = activeTv ?: return
        scope.launch {
            try {
                when (tv.platform) {
                    TvPlatform.ANDROID_TV, TvPlatform.FIRE_TV -> {
                        val bytes = ProtobufCodec.buildKeyInject(keyCode.androidCode, direction.value)
                        remoteOut?.write(bytes)
                        remoteOut?.flush()
                    }
                    TvPlatform.ROKU -> {
                        sendHttpPost("http://${tv.host}:${tv.port}/keypress/${keyCode.rokuKey}")
                    }
                    TvPlatform.SAMSUNG_TIZEN -> {
                        val payload = JSONObject().apply {
                            put("method", "ms.remote.control")
                            put("params", JSONObject().apply {
                                put("Cmd", "Click")
                                put("DataOfCmd", keyCode.samsungKey)
                                put("Option", "false")
                                put("TypeOfRemote", "SendRemoteKey")
                            })
                        }.toString()
                        activeWebSocket?.send(payload)
                    }
                    TvPlatform.LG_WEBOS -> {
                        when (keyCode) {
                            TvKeyCode.VOLUME_UP -> sendWebOsSsapRequest("ssap://audio/volumeUp")
                            TvKeyCode.VOLUME_DOWN -> sendWebOsSsapRequest("ssap://audio/volumeDown")
                            TvKeyCode.MUTE -> sendWebOsSsapRequest("ssap://audio/setMute", JSONObject().put("mute", true))
                            TvKeyCode.POWER -> sendWebOsSsapRequest("ssap://system/turnOff")
                            else -> {
                                val pointer = webOsPointerSocket
                                if (pointer != null) {
                                    pointer.send("type:button\nname:${keyCode.webOsKey}\n\n")
                                } else {
                                    // Re-bind pointer socket if not yet established
                                    requestWebOsPointerInputSocket(activeWebSocket)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e("OmniRemote", "Send key error: ${e.message}")
            }
        }
    }

    fun sendText(text: String) {
        val tv = activeTv ?: return
        if (text.isEmpty()) return
        scope.launch {
            try {
                when (tv.platform) {
                    TvPlatform.ANDROID_TV, TvPlatform.FIRE_TV -> {
                        val bytes = ProtobufCodec.buildImeBatchEdit(text)
                        remoteOut?.write(bytes)
                        remoteOut?.flush()
                    }
                    TvPlatform.ROKU -> {
                        for (ch in text) {
                            val encoded = URLEncoder.encode(ch.toString(), "UTF-8")
                            sendHttpPost("http://${tv.host}:${tv.port}/keypress/Lit_$encoded")
                            delay(40)
                        }
                    }
                    TvPlatform.SAMSUNG_TIZEN -> {
                        val b64Text = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                        val payload = JSONObject().apply {
                            put("method", "ms.remote.control")
                            put("params", JSONObject().apply {
                                put("Cmd", b64Text)
                                put("DataOfCmd", "base64")
                                put("TypeOfRemote", "SendInputString")
                            })
                        }.toString()
                        activeWebSocket?.send(payload)
                    }
                    TvPlatform.LG_WEBOS -> {
                        sendWebOsSsapRequest(
                            "ssap://com.webos.service.ime/insertText",
                            JSONObject().put("text", text).put("replace", 0)
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("OmniRemote", "Send text error: ${e.message}")
            }
        }
    }

    fun launchOttApp(app: OttApp) {
        val tv = activeTv ?: return
        scope.launch {
            try {
                when (tv.platform) {
                    TvPlatform.ANDROID_TV, TvPlatform.FIRE_TV -> {
                        val bytes = ProtobufCodec.buildAppLinkLaunch(app.deepLinkUrl)
                        remoteOut?.write(bytes)
                        remoteOut?.flush()
                    }
                    TvPlatform.ROKU -> {
                        sendHttpPost("http://${tv.host}:${tv.port}/launch/${app.rokuAppId}")
                    }
                    TvPlatform.SAMSUNG_TIZEN -> {
                        val payload = JSONObject().apply {
                            put("method", "ms.channel.emit")
                            put("params", JSONObject().apply {
                                put("event", "ed.apps.launch")
                                put("to", "host")
                                put("data", JSONObject().apply {
                                    put("appId", app.samsungAppId)
                                    put("action_type", "DEEP_LINK")
                                })
                            })
                        }.toString()
                        activeWebSocket?.send(payload)
                    }
                    TvPlatform.LG_WEBOS -> {
                        sendWebOsSsapRequest(
                            "ssap://system.launcher/launch",
                            JSONObject().put("id", app.webOsAppId)
                        )
                    }
                }
            } catch (e: Exception) {
                Log.e("OmniRemote", "Launch OTT error: ${e.message}")
            }
        }
    }

    private fun sendWebOsSsapRequest(uri: String, payload: JSONObject? = null) {
        val req = JSONObject().apply {
            put("type", "request")
            put("id", "cmd_${ssapMsgCounter.getAndIncrement()}")
            put("uri", uri)
            if (payload != null) put("payload", payload)
        }.toString()
        activeWebSocket?.send(req)
    }

    private fun sendHttpPost(urlString: String) {
        try {
            val url = URL(urlString)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 2000
                readTimeout = 2000
                doOutput = true
            }
            conn.outputStream.use { it.write(ByteArray(0)) }
            conn.responseCode
            conn.disconnect()
        } catch (e: Exception) {
            Log.w("OmniRemote", "HTTP POST failed: $urlString")
        }
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        reconnectJob?.cancel()
        scope.launch {
            disconnectSockets()
            _state.value = ConnectionState.Disconnected
        }
    }

    private fun disconnectSockets() {
        readerJob?.cancel()
        try { remoteSocket?.close() } catch (_: Exception) {}
        try { pairingSocket?.close() } catch (_: Exception) {}
        try { activeWebSocket?.close(1000, "Client closed") } catch (_: Exception) {}
        try { webOsPointerSocket?.close(1000, "Client closed") } catch (_: Exception) {}
        remoteSocket = null
        pairingSocket = null
        activeWebSocket = null
        webOsPointerSocket = null
    }

    private fun hexToBytes(hex: String): ByteArray {
        val len = hex.length
        val data = ByteArray(len / 2)
        var i = 0
        while (i < len) {
            data[i / 2] = ((Character.digit(hex[i], 16) shl 4) + Character.digit(hex[i + 1], 16)).toByte()
            i += 2
        }
        return data
    }
}
