package com.don

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class TvDiscoveryManager(context: Context) {

    private val nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val serviceType = "_androidtvremote2._tcp."
    private var isDiscovering = false

    private val _discoveredTvs = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val discoveredTvs: StateFlow<List<DiscoveredTv>> = _discoveredTvs.asStateFlow()

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) {
            isDiscovering = true
            Log.d("ZAtvDiscovery", "mDNS discovery started")
        }

        override fun onServiceFound(service: NsdServiceInfo) {
            if (service.serviceType.contains("_androidtvremote2")) {
                @Suppress("DEPRECATION")
                nsdManager.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        Log.e("ZAtvDiscovery", "Resolve failed: $errorCode")
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        @Suppress("DEPRECATION")
                        val hostAddress = serviceInfo.host?.hostAddress ?: return
                        val tv = DiscoveredTv(
                            name = serviceInfo.serviceName ?: "Android TV",
                            host = hostAddress,
                            port = serviceInfo.port
                        )
                        val current = _discoveredTvs.value.toMutableList()
                        if (current.none { it.host == tv.host }) {
                            current.add(tv)
                            _discoveredTvs.value = current
                        }
                    }
                })
            }
        }

        override fun onServiceLost(service: NsdServiceInfo) {
            val current = _discoveredTvs.value.filterNot { it.name == service.serviceName }
            _discoveredTvs.value = current
        }

        override fun onDiscoveryStopped(serviceType: String) {
            isDiscovering = false
        }

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            isDiscovering = false
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            isDiscovering = false
        }
    }

    fun startDiscovery() {
        if (isDiscovering) return
        try {
            multicastLock = wifiManager.createMulticastLock("ZAtvMulticastLock").apply {
                setReferenceCounted(true)
                acquire()
            }
            nsdManager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        } catch (e: Exception) {
            Log.e("ZAtvDiscovery", "Failed to start discovery", e)
        }
    }

    fun stopDiscovery() {
        if (!isDiscovering) return
        try {
            nsdManager.stopServiceDiscovery(discoveryListener)
            multicastLock?.release()
            multicastLock = null
        } catch (e: Exception) {
            Log.e("ZAtvDiscovery", "Failed to stop discovery", e)
        }
    }
}
