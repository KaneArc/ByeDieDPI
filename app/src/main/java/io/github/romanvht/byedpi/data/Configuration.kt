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
) {
    /** The tunnel needs the packet filter when DNS is handled by the app or some apps are blocked. */
    val needsPacketFilter: Boolean
        get() = blockedApps.isNotEmpty() || dnsEngine != null
}
