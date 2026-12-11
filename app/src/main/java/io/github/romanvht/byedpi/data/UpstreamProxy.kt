package io.github.romanvht.byedpi.data

/**
 * Upstream proxy that selected apps and domains are sent through instead of going straight to ByeDPI.
 * Which apps use it is stored separately (preference [APPS_KEY_PREFIX] + id), the list of domains is part of the profile.
 */
data class UpstreamProxy(
    val id: String,
    val name: String,
    val type: Type,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
    /** Reach the proxy server itself through ByeDPI, useful when the proxy address is blocked by DPI. */
    val viaByeDpi: Boolean = false,
    val enabled: Boolean = true,
    /** Domains (and their subdomains) that use this proxy. */
    val domains: List<String> = emptyList(),
) {
    enum class Type(val label: String) {
        HTTP("HTTP"),
        HTTPS("HTTPS"),
        SOCKS5("SOCKS5");
    }

    companion object {
        const val APPS_KEY_PREFIX = "proxy_apps_"
    }
}

/** A proxy together with the packages that use it; this is what the native process receives. */
data class ProxyRoute(
    val proxy: UpstreamProxy,
    val apps: List<String>,
)
