// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.cross

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import helium314.keyboard.latin.utils.Log

/**
 * Zero-dependency mDNS fallback via Android's built-in NsdManager (_crossclip._tcp.).
 * Helps devices find each other on routers that block UDP broadcast.
 */
object CrossMdns {
    private const val TAG = "CrossMdns"
    private const val SERVICE_TYPE = "_crossclip._tcp."
    private var nsd: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null

    fun start(context: Context, serviceName: String, port: Int, onFound: (String) -> Unit) {
        stop()
        try {
            val mgr = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager ?: return
            nsd = mgr
            val info = NsdServiceInfo().apply {
                this.serviceName = "CrossClip-${serviceName.replace(Regex("[^A-Za-z0-9-]"), "").take(16).ifEmpty { "Phone" }}"
                this.serviceType = SERVICE_TYPE
                this.port = port
            }
            val rl = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(s: NsdServiceInfo) {}
                override fun onRegistrationFailed(s: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "mDNS register failed: $errorCode")
                }
                override fun onServiceUnregistered(s: NsdServiceInfo) {}
                override fun onUnregistrationFailed(s: NsdServiceInfo, errorCode: Int) {}
            }
            regListener = rl
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, rl)

            val dl = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}
                override fun onServiceFound(service: NsdServiceInfo) {
                    if (service.serviceType?.startsWith("_crossclip._tcp") != true) return
                    if (service.serviceName == info.serviceName) return
                    try {
                        @Suppress("DEPRECATION")
                        mgr.resolveService(service, object : NsdManager.ResolveListener {
                            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                                @Suppress("DEPRECATION")
                                val host = serviceInfo.host?.hostAddress ?: return
                                onFound(host)
                            }
                        })
                    } catch (_: Exception) { }
                }
                override fun onServiceLost(service: NsdServiceInfo) {}
                override fun onDiscoveryStopped(serviceType: String) {}
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    Log.w(TAG, "mDNS discovery failed: $errorCode")
                }
                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }
            discListener = dl
            mgr.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl)
        } catch (e: Exception) {
            Log.w(TAG, "mDNS unavailable", e)
        }
    }

    fun stop() {
        val mgr = nsd
        nsd = null
        regListener?.let {
            try { mgr?.unregisterService(it) } catch (_: Exception) { }
        }
        regListener = null
        discListener?.let {
            try { mgr?.stopServiceDiscovery(it) } catch (_: Exception) { }
        }
        discListener = null
    }
}
