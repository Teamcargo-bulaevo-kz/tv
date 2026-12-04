package kz.teamcargo.tvcast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.net.Inet4Address
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Поиск телевизоров: mDNS (NSD) + запасной вариант — перебор подсети. */
class Discovery(ctx: Context, private val onFound: (name: String, host: String) -> Unit) {
    private val nsd = ctx.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var listener: NsdManager.DiscoveryListener? = null
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        stop()
        val l = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(s: NsdServiceInfo) { Util.main.post { queue.addLast(s); next() } }
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
        }
        listener = l
        try { nsd.discoverServices(Util.NSD_TYPE, NsdManager.PROTOCOL_DNS_SD, l) } catch (_: Exception) { listener = null }
    }

    fun stop() {
        listener?.let { try { nsd.stopServiceDiscovery(it) } catch (_: Exception) {} }
        listener = null
    }

    @Suppress("DEPRECATION")
    private fun next() {
        if (resolving) return
        val s = queue.removeFirstOrNull() ?: return
        resolving = true
        try {
            nsd.resolveService(s, object : NsdManager.ResolveListener {
                override fun onResolveFailed(si: NsdServiceInfo, code: Int) {
                    Util.main.post { resolving = false; next() }
                }

                override fun onServiceResolved(si: NsdServiceInfo) {
                    val a = si.host
                    Util.main.post {
                        resolving = false
                        if (a is Inet4Address) a.hostAddress?.let { onFound(si.serviceName, it) }
                        next()
                    }
                }
            })
        } catch (e: Exception) {
            resolving = false
        }
    }

    /** Перебор x.x.x.1–254 своей подсети: работает, даже если роутер режет mDNS. */
    fun scan(onDone: () -> Unit) {
        val ips = Util.localIps().filter { it.count { c -> c == '.' } == 3 }
        if (ips.isEmpty()) { onDone(); return }
        val prefix = ips.first().substringBeforeLast('.') + "."
        val self = ips.first()
        val pool = Executors.newFixedThreadPool(40)
        val left = AtomicInteger(254)
        for (i in 1..254) {
            val ip = prefix + i
            pool.execute {
                if (ip != self) {
                    try {
                        val r = TvClient.request(ip, "/api/status", null, 600)
                        val n = r.optString("name")
                        if (n.isNotEmpty()) Util.main.post { onFound(n, ip) }
                    } catch (_: Exception) {
                    }
                }
                if (left.decrementAndGet() == 0) Util.main.post(onDone)
            }
        }
        pool.shutdown()
        Thread { pool.awaitTermination(30, TimeUnit.SECONDS) }.start()
    }
}
