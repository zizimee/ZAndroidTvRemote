package com.don

import android.os.Build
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
    object Connecting : ConnectionState()
    data class PairingRequired(val tvName: String, val host: String) : ConnectionState()
    data class Connected(val tvName: String, val host: String) : ConnectionState()
    data class Error(val message: String) : ConnectionState()
}

class TvRemoteClient(private val certManager: CertificateManager) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<ConnectionState>(ConnectionState.Disconnected)
    val state: StateFlow<ConnectionState> = _state.asStateFlow()

    private var remoteSocket: SSLSocket? = null
    private var remoteOut: OutputStream? = null
    private var remoteIn: InputStream? = null
    private var readerJob: Job? = null

    private var pairingSocket: SSLSocket? = null
    private var pairingOut: OutputStream? = null
    private var pairingIn: InputStream? = null
    private var serverCert: X509Certificate? = null

    private var currentTvName: String = "Android TV"
    private var currentHost: String = ""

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
        currentTvName = tv.name
        currentHost = tv.host
        scope.launch {
            _state.value = ConnectionState.Connecting
            val connected = tryConnectRemotePort(tv.host, 6466)
            if (!connected) {
                startPairing(tv.host, 6467)
            }
        }
    }

    private suspend fun tryConnectRemotePort(host: String, port: Int): Boolean {
        return withContext(Dispatchers.IO) {
            try {
                disconnectSockets()
                val (_, keyManagers) = certManager.getOrCreateClientCertificate()
                val factory = createSslSocketFactory(keyManagers)
                val sock = factory.createSocket(host, port) as SSLSocket
                sock.soTimeout = 0
                sock.startHandshake()

                remoteSocket = sock
                remoteOut = sock.outputStream
                remoteIn = sock.inputStream

                val deviceModel = Build.MODEL ?: "AndroidPhone"
                remoteOut?.write(ProtobufCodec.buildRemoteConfigure(deviceModel, "com.don"))
                remoteOut?.flush()

                delay(150)
                remoteOut?.write(ProtobufCodec.buildRemoteSetActive())
                remoteOut?.flush()

                _state.value = ConnectionState.Connected(currentTvName, host)
                startRemoteReaderLoop()
                true
            } catch (e: Exception) {
                Log.w("ZAtvRemote", "Remote port connect failed (may need pairing): ${e.message}")
                false
            }
        }
    }

    private suspend fun startPairing(host: String, port: Int) {
        withContext(Dispatchers.IO) {
            try {
                disconnectSockets()
                val (_, keyManagers) = certManager.getOrCreateClientCertificate()
                val factory = createSslSocketFactory(keyManagers) { cert ->
                    serverCert = cert
                }
                val sock = factory.createSocket(host, port) as SSLSocket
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

                _state.value = ConnectionState.PairingRequired(currentTvName, host)
            } catch (e: Exception) {
                Log.e("ZAtvRemote", "Pairing start failed", e)
                _state.value = ConnectionState.Error("페어링 연결 실패: ${e.message}")
            }
        }
    }

    fun submitPairingPin(pinHex: String) {
        val cleanPin = pinHex.trim().uppercase()
        if (cleanPin.length != 6) {
            _state.value = ConnectionState.Error("6자리 PIN 코드를 정확히 입력하세요.")
            return
        }

        scope.launch {
            try {
                val (clientCert, _) = certManager.getOrCreateClientCertificate()
                val srvCert = serverCert ?: throw IllegalStateException("서버 인증서를 찾을 수 없습니다.")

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
                    val ok = tryConnectRemotePort(currentHost, 6466)
                    if (!ok) {
                        _state.value = ConnectionState.Error("PIN 인증 후 리모컨 포트 연결에 실패했습니다.")
                    }
                } else {
                    _state.value = ConnectionState.Error("PIN 코드가 일치하지 않습니다.")
                }
            } catch (e: Exception) {
                Log.e("ZAtvRemote", "PIN verification failed", e)
                _state.value = ConnectionState.Error("PIN 인증 오류: ${e.message}")
            }
        }
    }

    private fun startRemoteReaderLoop() {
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
                Log.w("ZAtvRemote", "Remote socket closed: ${e.message}")
            } finally {
                if (_state.value is ConnectionState.Connected) {
                    _state.value = ConnectionState.Disconnected
                }
            }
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
        scope.launch {
            try {
                val bytes = ProtobufCodec.buildKeyInject(keyCode.code, direction.value)
                remoteOut?.write(bytes)
                remoteOut?.flush()
            } catch (e: Exception) {
                Log.e("ZAtvRemote", "Send key failed", e)
            }
        }
    }

    fun sendText(text: String) {
        if (text.isEmpty()) return
        scope.launch {
            try {
                val bytes = ProtobufCodec.buildImeBatchEdit(text)
                remoteOut?.write(bytes)
                remoteOut?.flush()
            } catch (e: Exception) {
                Log.e("ZAtvRemote", "Send text failed", e)
            }
        }
    }

    fun disconnect() {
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
