package fr.clonefast.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import java.io.Closeable

/** Découverte automatique sur le réseau local (DNS-SD), pour n'avoir aucune adresse à saisir. */
object Discovery {
    private const val TYPE = "_clonefast._tcp."

    private fun nsd(ctx: Context) = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager

    fun advertise(ctx: Context, name: String, port: Int): Closeable {
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(i: NsdServiceInfo) {}
            override fun onRegistrationFailed(i: NsdServiceInfo, e: Int) {}
            override fun onServiceUnregistered(i: NsdServiceInfo) {}
            override fun onUnregistrationFailed(i: NsdServiceInfo, e: Int) {}
        }
        val info = NsdServiceInfo().apply {
            serviceName = name.take(40)
            serviceType = TYPE
            setPort(port)
        }
        val lock = multicast(ctx)
        nsd(ctx).registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        return Closeable {
            runCatching { nsd(ctx).unregisterService(listener) }
            lock.close()
        }
    }

    @Suppress("DEPRECATION") // resolveService reste le seul moyen commun à Android 6 → 15
    fun search(ctx: Context, onFound: (Peer) -> Unit): Closeable {
        val manager = nsd(ctx)
        val queue = ArrayDeque<NsdServiceInfo>()
        var busy = false
        var closed = false

        // Android ne sait résoudre qu'un service à la fois.
        fun next() {
            val info = synchronized(queue) {
                if (busy || closed) return
                queue.removeFirstOrNull()?.also { busy = true }
            } ?: return
            val done = {
                synchronized(queue) { busy = false }
                next()
            }
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, e: Int) = done()
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val host = i.host?.hostAddress
                    if (host != null && !closed) onFound(Peer(i.serviceName, host, i.port))
                    done()
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(i: NsdServiceInfo) {
                synchronized(queue) { queue += i }
                next()
            }
            override fun onServiceLost(i: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        val lock = multicast(ctx)
        manager.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
        return Closeable {
            closed = true
            runCatching { manager.stopServiceDiscovery(listener) }
            lock.close()
        }
    }

    private fun multicast(ctx: Context): Closeable {
        val wifi = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val lock = runCatching { wifi?.createMulticastLock("transfert")?.apply { acquire() } }.getOrNull()
        return Closeable { runCatching { lock?.release() } }
    }
}
