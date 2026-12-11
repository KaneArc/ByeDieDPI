package io.github.romanvht.byedpi.data

data class Configuration(
    val args: List<String>,
    val host: String,
    val port: Int,
    val dns: String = "",
    val ipv6: Boolean = false,
    val appListType: String = "disable",
    val apps: List<String> = emptyList(),
    val blockedApps: List<String> = emptyList(),
    val dnsEngine: DnsEngineConfig? = null,
    val proxyRoutes: List<ProxyRoute> = emptyList(),
    val tgWs: TgWsConfig? = null,
) {
    /** The tunnel needs the packet filter when DNS is handled by the app or some apps are blocked. */
    val needsPacketFilter: Boolean
        get() = blockedApps.isNotEmpty() || dnsEngine != null || proxyRoutes.isNotEmpty()

    /** Apps that must enter the VPN even if the app list would let them bypass it. */
    val appsInVpn: List<String>
        get() = (blockedApps + proxyRoutes.flatMap { it.apps }).distinct()

    /** IPv6 has to be routed into the tunnel so blocked or proxied apps can not use it to get around the rules. */
    val capturesIpv6: Boolean
        get() = ipv6 || appsInVpn.isNotEmpty()
}
