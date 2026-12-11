package com.example.server

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.net.NetworkInterface

class LanDiscoveryHelper(private val context: Context) {

    private var registrationListener: NsdManager.RegistrationListener? = null

    fun resolveLocalLanIp(): String {
        val candidates = mutableListOf<Pair<Int, String>>()
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            for (iface in interfaces) {
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val name = iface.name.lowercase()
                val addresses = iface.inetAddresses?.toList().orEmpty()
                for (addr in addresses) {
                    if (addr is Inet4Address && !addr.isLoopbackAddress && !addr.isLinkLocalAddress) {
                        val ip = addr.hostAddress ?: continue
                        val priority = when {
                            name.startsWith("wlan") || name.startsWith("eth") -> 1
                            addr.isSiteLocalAddress -> 2
                            else -> 3
                        }
                        candidates.add(priority to ip)
                    }
                }
            }
        } catch (_: Exception) {
            // Fallback below
        }
        return candidates.minByOrNull { it.first }?.second ?: "127.0.0.1"
    }

    fun registerNsd(port: Int, onResult: (Boolean) -> Unit) {
        unregisterNsd()
        try {
            val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: run {
                onResult(false)
                return
            }
            val info = NsdServiceInfo().apply {
                serviceName = "StreamBridge"
                serviceType = "_http._tcp."
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    onResult(true)
                }

                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    onResult(false)
                }

                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {
                    onResult(false)
                }

                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    onResult(false)
                }
            }
            registrationListener = listener
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        } catch (_: Exception) {
            onResult(false)
        }
    }

    fun unregisterNsd() {
        val listener = registrationListener ?: return
        registrationListener = null
        runCatching {
            val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            nsdManager?.unregisterService(listener)
        }
    }
}
