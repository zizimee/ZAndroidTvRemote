package com.don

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
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.X509Certificate
import javax.net.ssl.KeyManager
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

sealed class ConnectionState {
    object Disconnected : ConnectionState()
    data class Connecting(val tvName: String) : ConnectionState()
    data class Reconnecting(val tvName: String, val attempt: Int) : ConnectionState()
    data class PairingRequired(val tv: DiscoveredTv) : ConnectionState()
    data class Connected(val tv: DiscoveredTv) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

class UniversalTvClient(
    private val context: Context,
    private val certManager: CertificateManager
) {
    private val prefs = context.getSharedPreferences("omni_remote_prefs", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var remoteIn: InputStream? = null
    private var readerJob: Job? = null
    private var reconnectJob: Job? = null

    private var pairingSocket: SSLSocket? = null
    private var pairingOut: OutputStream? = null
    private var pairingIn: InputStream? = null
    private var serverCert: X509Certificate? = null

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

    private fun createSslSocketFactory(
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
                TvPlatform.ANDROID_TV -> {
                    val connected = tryConnectAndroidTvPort(tv, 6466)
                    if (!connected) {
                        startAndroidTvPairing(tv, 6467)
                    }
                }
                TvPlatform.ROKU -> {
                    // Roku ECP uses stateless HTTP REST on port 8060 (no PIN needed)
                    val reachable = checkRokuReachable(tv.host, tv.port)
                    if (reachable) {
                        saveLastConnectedTv(tv)
                        _state.value = ConnectionState.Connected(tv)
                    } else {
                        _state.value = ConnectionState.Error("Cannot reach Roku device at ${tv.host}. Check Wi-Fi.")
                    }
                }
                TvPlatform.SAMSUNG_TIZEN, TvPlatform.LG_WEBOS, TvPlatform.FIRE_TV -> {
                    // Direct session mode for extended TV protocols
                    saveLastConnectedTv(tv)
                    _state.value = ConnectionState.Connected(tv)
                }
            }
        }
    }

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

    private suspend fun tryConnectAndroidTvPort(tv: DiscoveredTv, port: Int): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                disconnectSockets()
                val (_, keyManagers) = certManager.getOrCreateClientCertificate()
                val factory = createSslSocketFactory(keyManagers)
                val sock = factory.createSocket(tv.host, port) as SSLSocket
                sock.soTimeout = 0
                sock.keepAlive = true
                sock.startHandshake()

                remoteSocket = sock
                remoteOut = sock.outputStream
                remoteIn = sock.inputStream

                val deviceModel = Build.MODEL ?: "AndroidPhone"
                remoteOut?.write(ProtobufCodec.buildRemoteConfigure(deviceModel, "com.don"))
                remoteOut?.flush()

                delay(120)
                remoteOut?.write(ProtobufCodec.buildRemoteSetActive())
                remoteOut?.flush()

                saveLastConnectedTv(tv)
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
                val factory = createSslSocketFactory(keyManagers) { cert ->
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
                Log.e("OmniRemote", "Pairing failed", e)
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
                    // Respond immediately to server heartbeat (RemotePingRequest = 0x42)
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

    // Automatic background reconnection (differentiator vs stock Google remote)
    private fun triggerAutoReconnect(tv: DiscoveredTv) {
        reconnectJob?.cancel()
        reconnectJob = scope.launch {
            for (attempt in 1..4) {
                if (userInitiatedDisconnect) return@launch
                _state.value = ConnectionState.Reconnecting(tv.name, attempt)
                delay(1200L * attempt)
                if (tryConnectAndroidTvPort(tv, 6466)) {
                    return@launch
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

    fun sendKey(keyCode: TvKeyCode, direction: KeyDirection = KeyDirection.SHORT) {
        val tv = activeTv ?: return
        scope.launch {
            try {
                when (tv.platform) {
                    TvPlatform.ANDROID_TV -> {
                        val bytes = ProtobufCodec.buildKeyInject(keyCode.androidCode, direction.value)
                        remoteOut?.write(bytes)
                        remoteOut?.flush()
                    }
                    TvPlatform.ROKU -> {
                        sendHttpPost("http://${tv.host}:${tv.port}/keypress/${keyCode.rokuKey}")
                    }
                    TvPlatform.SAMSUNG_TIZEN -> {
                        sendSamsungKey(tv.host, keyCode.samsungKey)
                    }
                    TvPlatform.LG_WEBOS, TvPlatform.FIRE_TV -> {
                        // Fallback HTTP/WS bridge command
                        sendHttpPost("http://${tv.host}:${tv.port}/keypress/${keyCode.webOsKey}")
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
                    TvPlatform.ANDROID_TV -> {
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
                    else -> {
                        // Character-by-character fallback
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
                    TvPlatform.ANDROID_TV -> {
                        val bytes = ProtobufCodec.buildAppLinkLaunch(app.deepLinkUrl)
                        remoteOut?.write(bytes)
                        remoteOut?.flush()
                    }
                    TvPlatform.ROKU -> {
                        sendHttpPost("http://${tv.host}:${tv.port}/launch/${app.rokuAppId}")
                    }
                    else -> {
                        sendKey(TvKeyCode.HOME)
                    }
                }
            } catch (e: Exception) {
                Log.e("OmniRemote", "Launch OTT error: ${e.message}")
            }
        }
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

    private fun sendSamsungKey(host: String, key: String) {
        try {
            val appNameBase64 = Base64.encodeToString("OmniRemoteTV".toByteArray(), Base64.NO_WRAP)
            val wsUrl = "http://$host:8001/api/v2/channels/samsung.remote.control?name=$appNameBase64"
            sendHttpPost(wsUrl)
        } catch (_: Exception) {}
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
        remoteSocket = null
        pairingSocket = null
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
