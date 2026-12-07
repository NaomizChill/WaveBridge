package com.ilya.tvstream.sender.network

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean

data class DiscoveredLanReceiver(
    val name: String,
    val host: String,
    val port: Int
)

internal interface NsdBackend {
    fun discoverServices(serviceType: String, listener: NsdManager.DiscoveryListener)
    fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener)
}

/**
 * Discovers WaveBridge TV receivers advertised on the local subnet via mDNS (_wavebridge._tcp.).
 */
class NsdReceiverDiscovery internal constructor(
    context: Context,
    private val backendOverride: NsdBackend?,
    private val onReceiversChanged: (List<DiscoveredLanReceiver>) -> Unit
) {
    constructor(
        context: Context,
        onReceiversChanged: (List<DiscoveredLanReceiver>) -> Unit
    ) : this(context, null, onReceiversChanged)

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val backend: NsdBackend? = backendOverride ?: nsdManager?.let { mgr ->
        object : NsdBackend {
            override fun discoverServices(serviceType: String, listener: NsdManager.DiscoveryListener) {
                mgr.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
            }

            override fun stopServiceDiscovery(listener: NsdManager.DiscoveryListener) {
                mgr.stopServiceDiscovery(listener)
            }
        }
    }
    private val discovered = ConcurrentHashMap<String, DiscoveredLanReceiver>()
    private val pendingResolves = ConcurrentLinkedQueue<NsdServiceInfo>()
    private val resolving = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    private val discoveryListener = object : NsdManager.DiscoveryListener {
        override fun onDiscoveryStarted(regType: String) = Unit

        override fun onServiceFound(serviceInfo: NsdServiceInfo) {
            if (!serviceInfo.serviceType.contains("wavebridge", ignoreCase = true)) return
            pendingResolves.offer(serviceInfo)
            drainNextResolve()
        }

        override fun onServiceLost(serviceInfo: NsdServiceInfo) {
            if (discovered.remove(serviceInfo.serviceName) != null) {
                emitSorted()
            }
        }

        override fun onDiscoveryStopped(serviceType: String) = Unit

        override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
            started.set(false)
        }

        override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
            started.set(false)
        }
    }

    fun start() {
        val activeBackend = backend ?: return
        if (!started.compareAndSet(false, true)) return
        runCatching {
            activeBackend.discoverServices(SERVICE_TYPE, discoveryListener)
        }.onFailure {
            started.set(false)
        }
    }

    fun stop() {
        val activeBackend = backend ?: return
        pendingResolves.clear()
        resolving.set(false)
        if (started.compareAndSet(true, false)) {
            runCatching { activeBackend.stopServiceDiscovery(discoveryListener) }
        }
    }

    internal fun isStartedForTest(): Boolean = started.get()

    @Suppress("DEPRECATION")
    private fun drainNextResolve() {
        val mgr = nsdManager ?: return
        if (!started.get()) return
        if (!resolving.compareAndSet(false, true)) return
        val next = pendingResolves.poll()
        if (next == null) {
            resolving.set(false)
            return
        }
        runCatching {
            mgr.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        resolving.set(false)
                        if (!started.get()) return
                        drainNextResolve()
                    }

                    override fun onServiceResolved(resolved: NsdServiceInfo) {
                        if (!started.get()) {
                            resolving.set(false)
                            return
                        }
                        val hostAddr = resolved.host
                        val ipv4 = (hostAddr as? Inet4Address)?.hostAddress
                            ?: hostAddr?.hostAddress?.takeIf { !it.contains(':') }
                        if (!ipv4.isNullOrBlank() && resolved.port in 1..65535) {
                            val cleanName = resolved.serviceName
                                .removePrefix("WaveBridge-")
                                .ifBlank { resolved.serviceName }
                            discovered[resolved.serviceName] = DiscoveredLanReceiver(
                                name = cleanName,
                                host = ipv4,
                                port = resolved.port
                            )
                            emitSorted()
                        }
                        resolving.set(false)
                        drainNextResolve()
                    }
                }
            )
        }.onFailure {
            resolving.set(false)
        }
    }

    private fun emitSorted() {
        onReceiversChanged(discovered.values.sortedBy { it.name.lowercase() })
    }

    companion object {
        const val SERVICE_TYPE = "_wavebridge._tcp."
    }
}
