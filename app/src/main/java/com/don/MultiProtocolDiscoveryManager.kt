package com.don

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.URI

class MultiProtocolDiscoveryManager(context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val mdnsServices = listOf(
        "_androidtvremote2._tcp." to TvPlatform.ANDROID_TV,
        "_googlecast._tcp." to TvPlatform.ANDROID_TV,
        "_webostv._tcp." to TvPlatform.LG_WEBOS
    )

    private val activeListeners = mutableListOf<NsdManager.DiscoveryListener>()

    private val _discoveredTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = _discoveredTvs.asStateFlow()

    private fun addOrUpdateTv(tv: DiscoveredTv) {
        val current = _discoveredTvs.value.toMutableList()
        val existingIdx = current.indexOfFirst { it.host == tv.host }
        if (existingIdx == -1) {
            current.add(tv)
            _discoveredTvs.value = current
        } else if (current[existingIdx].port != 6466 && tv.port == 6466) {
            // Upgrade generic cast discovery to full Android TV Remote v2 port
            current[existingIdx] = tv
            _discoveredTvs.value = current
        }
    }

    fun startDiscovery() {
        stopDiscovery()
        try {
            multicastLock = wifiManager.createMulticastLock("OmniRemoteMulticastLock").apply {
                setReferenceCounted(true)
                acquire()
            }
        } catch (e: Exception) {
            Log.w("OmniDiscovery", "MulticastLock error: ${e.message}")
        }

        // 1. mDNS Discovery (Android TV, Google TV, webOS)
        mdnsServices.forEach { (serviceType, platform) ->
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    @Suppress("DEPRECATION")
                    nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            val hostAddress = serviceInfo.host?.hostAddress ?: return
                            val port = if (platform == TvPlatform.ANDROID_TV) 6466 else serviceInfo.port
                            val rawName = serviceInfo.serviceName ?: platform.displayName
                            val cleanName = rawName.substringBefore("-").trim().ifEmpty { rawName }
                            addOrUpdateTv(
                                DiscoveredTv(
                                    name = cleanName,
                                    host = hostAddress,
                                    port = port,
                                    platform = platform
                                )
                            )
                        }
                    })
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            try {
                nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                activeListeners.add(listener)
            } catch (e: Exception) {
                Log.w("OmniDiscovery", "Failed mDNS for $serviceType: ${e.message}")
            }
        }

        // 2. SSDP UDP Multicast Discovery (Roku ECP, Samsung Tizen, Fire TV / DIAL)
        scope.launch {
            discoverSsdpDevices()
        }
    }

    private fun discoverSsdpDevices() {
        val searchTargets = listOf(
            "roku:ecp",
            "urn:samsung.com:device:RemoteControlReceiver:1",
            "urn:dial-multiscreen-org:service:dial:1"
        )
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                soTimeout = 3500
                broadcast = true
            }
            val group = InetAddress.getByName("239.255.255.250")
            for (st in searchTargets) {
                val query = (
                    "M-SEARCH * HTTP/1.1\r\n" +
                    "HOST: 239.255.255.250:1900\r\n" +
                    "MAN: \"ssdp:discover\"\r\n" +
                    "MX: 2\r\n" +
                    "ST: $st\r\n\r\n"
                ).toByteArray(Charsets.UTF_8)
                val packet = DatagramPacket(query, query.size, group, 1900)
                socket.send(packet)
            }

            val buf = ByteArray(2048)
            val endTime = System.currentTimeMillis() + 3500
            while (System.currentTimeMillis() < endTime) {
                val respPacket = DatagramPacket(buf, buf.size)
                socket.receive(respPacket)
                val response = String(respPacket.data, 0, respPacket.length, Charsets.UTF_8)
                val host = respPacket.address.hostAddress ?: continue

                when {
                    response.contains("roku:ecp", ignoreCase = true) -> {
                        addOrUpdateTv(DiscoveredTv("Roku Streaming Device", host, 8060, TvPlatform.ROKU))
                    }
                    response.contains("samsung", ignoreCase = true) -> {
                        addOrUpdateTv(DiscoveredTv("Samsung Smart TV", host, 8001, TvPlatform.SAMSUNG_TIZEN))
                    }
                    response.contains("Amazon", ignoreCase = true) || response.contains("Fire", ignoreCase = true) -> {
                        addOrUpdateTv(DiscoveredTv("Amazon Fire TV", host, 5555, TvPlatform.FIRE_TV))
                    }
                }
            }
        } catch (_: Exception) {
            // Timeout expected after 3.5s
        } finally {
            try { socket?.close() } catch (_: Exception) {}
        }
    }

    fun stopDiscovery() {
        activeListeners.forEach { listener ->
            try {
                nsdManager.stopServiceDiscovery(listener)
            } catch (_: Exception) {}
        }
        activeListeners.clear()
        try {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
            multicastLock = null
        } catch (_: Exception) {}
    }
}
