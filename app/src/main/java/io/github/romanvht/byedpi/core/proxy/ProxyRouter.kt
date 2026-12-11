package io.github.romanvht.byedpi.core.proxy

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import io.github.romanvht.byedpi.data.ProxyRoute
import io.github.romanvht.byedpi.data.UpstreamProxy

/** Decides which upstream proxy, if any, a domain or an app uses. */
internal class ProxyRouter(context: Context, routes: List<ProxyRoute>) {
    private val profiles = routes.associate { it.proxy.id to it.proxy }
    private val domains = HashMap<String, UpstreamProxy>()
    private val uids = HashMap<Int, UpstreamProxy>()

    init {
        val pm = context.packageManager
        for (route in routes) {
            for (raw in route.proxy.domains) {
                val domain = raw.trim().lowercase().removePrefix("*.").trim('.')
                if (domain.isNotEmpty()) domains.putIfAbsent(domain, route.proxy)
            }
            for (name in route.apps) {
                try {
                    uids.putIfAbsent(pm.getApplicationInfo(name, 0).uid, route.proxy)
                } catch (_: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Proxied app is not installed: $name")
                }
            }
        }
    }

    val hasApps: Boolean get() = uids.isNotEmpty()
    val hasDomains: Boolean get() = domains.isNotEmpty()

    fun profile(id: String): UpstreamProxy? = profiles[id]

    fun forUid(uid: Int): UpstreamProxy? = uids[uid]

    /** The rule for a domain or its closest parent. [name] must be lowercase. */
    fun forDomain(name: String): UpstreamProxy? {
        if (domains.isEmpty()) return null
        var start = 0
        while (true) {
            domains[if (start == 0) name else name.substring(start)]?.let { return it }
            val dot = name.indexOf('.', start)
            if (dot < 0) return null
            start = dot + 1
        }
    }

    private companion object {
        const val TAG = "ProxyRouter"
    }
}
