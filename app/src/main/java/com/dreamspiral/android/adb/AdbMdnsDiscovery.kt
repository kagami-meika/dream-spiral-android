package com.dreamspiral.android.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class MdnsEndpoint(val host: String, val port: Int, val serviceName: String)

data class MdnsDiscoveryState(
    val isScanning: Boolean = false,
    val pairing: MdnsEndpoint? = null,
    val connect: MdnsEndpoint? = null
)

class AdbMdnsDiscovery(context: Context) {
    companion object {
        private const val SERVICE_PAIRING = "_adb-tls-pairing._tcp."
        private const val SERVICE_CONNECT = "_adb-tls-connect._tcp."
    }

    private val appContext = context.applicationContext
    private val nsdManager = appContext.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _state = MutableStateFlow(MdnsDiscoveryState())
    val state: StateFlow<MdnsDiscoveryState> = _state.asStateFlow()

    private var pairingListener: NsdManager.DiscoveryListener? = null
    private var connectListener: NsdManager.DiscoveryListener? = null
    @Volatile
    private var running = false

    fun start() {
        if (running) return
        running = true
        try {
            multicastLock = wifiManager?.createMulticastLock("dream_spiral_adb_mdns")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (_: Throwable) {
        }

        _state.update { it.copy(isScanning = true) }

        pairingListener = makeListener(isPairing = true).also {
            try {
                nsdManager.discoverServices(SERVICE_PAIRING, NsdManager.PROTOCOL_DNS_SD, it)
            } catch (_: Throwable) {
            }
        }
        connectListener = makeListener(isPairing = false).also {
            try {
                nsdManager.discoverServices(SERVICE_CONNECT, NsdManager.PROTOCOL_DNS_SD, it)
            } catch (_: Throwable) {
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        pairingListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Throwable) {
            }
        }
        connectListener?.let {
            try {
                nsdManager.stopServiceDiscovery(it)
            } catch (_: Throwable) {
            }
        }
        pairingListener = null
        connectListener = null
        try {
            if (multicastLock?.isHeld == true) multicastLock?.release()
        } catch (_: Throwable) {
        }
        multicastLock = null
        _state.update { it.copy(isScanning = false) }
    }

    private fun makeListener(isPairing: Boolean): NsdManager.DiscoveryListener =
        object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!running) return
                @Suppress("DEPRECATION")
                nsdManager.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {}

                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val host = info.host?.hostAddress ?: "127.0.0.1"
                        val port = info.port
                        if (port <= 0) return
                        val ep = MdnsEndpoint(host, port, info.serviceName ?: "")
                        _state.update { cur ->
                            if (isPairing) cur.copy(pairing = ep) else cur.copy(connect = ep)
                        }
                    }
                })
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                val lostName = serviceInfo.serviceName ?: return
                _state.update { cur ->
                    if (isPairing && cur.pairing?.serviceName == lostName) {
                        cur.copy(pairing = null)
                    } else if (!isPairing && cur.connect?.serviceName == lostName) {
                        cur.copy(connect = null)
                    } else {
                        cur
                    }
                }
            }
        }
}
