package io.github.romanvht.byedpi.data

import java.net.URI

/**
 * Upstream DNS server.
 *
 * Canonical text form (compatible with the personalDNSfilter format):
 * `[address]::port::PROTOCOL::endpoint`, optionally prefixed with `~` when the entry is disabled.
 * Short forms are accepted when parsing: `1.1.1.1`, `1.1.1.1:5353`, `tls://dns.google`,
 * `https://dns.google/dns-query`, `udp://9.9.9.9`.
 */
data class DnsServer(
    val address: String,
    val port: Int,
    val protocol: Protocol,
    val endpoint: String = "",
    val enabled: Boolean = true,
) {
    enum class Protocol(val label: String, val defaultPort: Int) {
        UDP("UDP", 53),
        DOT("DOT", 853),
        DOH("DOH", 443);

        companion object {
            fun fromName(name: String): Protocol? = entries.firstOrNull { it.label.equals(name.trim(), ignoreCase = true) }
        }
    }

    /** Host name used for TLS (SNI and certificate verification). */
    val tlsHost: String
        get() = when (protocol) {
            Protocol.UDP -> address
            Protocol.DOT -> endpoint.ifBlank { address }
            Protocol.DOH -> runCatching { URI(dohUrl).host }.getOrNull().orEmpty().ifBlank { address }
        }

    /** Full DoH URL, `https://address/dns-query` when no endpoint was configured. */
    val dohUrl: String
        get() = endpoint.ifBlank { "https://${hostForUrl(address)}/dns-query" }

    /** Request target (path and query) for DoH. */
    val dohPath: String
        get() {
            val uri = runCatching { URI(dohUrl) }.getOrNull() ?: return "/dns-query"
            val path = uri.rawPath.orEmpty().ifEmpty { "/" }
            val query = uri.rawQuery
            return if (query.isNullOrEmpty()) path else "$path?$query"
        }

    val key: String get() = "${protocol.label}|$address|$port|$endpoint"

    fun toSpec(): String {
        val prefix = if (enabled) "" else "~"
        val tail = if (endpoint.isNotBlank()) "::$endpoint" else ""
        return "$prefix[$address]::$port::${protocol.label}$tail"
    }

    fun describe(): String {
        val kind = when (protocol) {
            Protocol.UDP -> "DNS"
            Protocol.DOT -> "DoT"
            Protocol.DOH -> "DoH"
        }
        val name = when (protocol) {
            Protocol.UDP -> address
            else -> tlsHost.takeIf { it != address }?.let { "$it ($address)" } ?: address
        }
        return "$kind · $name" + if (port != protocol.defaultPort) ":$port" else ""
    }

    companion object {
        /** Default upstream chain: encrypted primary, encrypted fallbacks, plain DNS as last resort. */
        val DEFAULTS: List<DnsServer> = listOf(
            DnsServer("1.1.1.1", 443, Protocol.DOH, "https://cloudflare-dns.com/dns-query"),
            DnsServer("8.8.8.8", 443, Protocol.DOH, "https://dns.google/dns-query"),
            DnsServer("9.9.9.9", 853, Protocol.DOT, "dns.quad9.net"),
            DnsServer("1.1.1.1", 53, Protocol.UDP),
        )

        /** Presets offered in the editor: label to server. */
        val PRESETS: List<Pair<String, DnsServer>> = listOf(
            "Cloudflare (DoH)" to DnsServer("1.1.1.1", 443, Protocol.DOH, "https://cloudflare-dns.com/dns-query"),
            "Cloudflare (DoT)" to DnsServer("1.1.1.1", 853, Protocol.DOT, "one.one.one.one"),
            "Google (DoH)" to DnsServer("8.8.8.8", 443, Protocol.DOH, "https://dns.google/dns-query"),
            "Google (DoT)" to DnsServer("8.8.8.8", 853, Protocol.DOT, "dns.google"),
            "Quad9 (DoH)" to DnsServer("9.9.9.9", 443, Protocol.DOH, "https://dns.quad9.net/dns-query"),
            "Quad9 (DoT)" to DnsServer("9.9.9.9", 853, Protocol.DOT, "dns.quad9.net"),
            "AdGuard (DoH)" to DnsServer("94.140.14.14", 443, Protocol.DOH, "https://dns.adguard-dns.com/dns-query"),
            "AdGuard (DoT)" to DnsServer("94.140.14.14", 853, Protocol.DOT, "dns.adguard-dns.com"),
            "Mullvad (DoH)" to DnsServer("194.242.2.2", 443, Protocol.DOH, "https://dns.mullvad.net/dns-query"),
            "Yandex (UDP)" to DnsServer("77.88.8.8", 53, Protocol.UDP),
        )

        private fun hostForUrl(address: String): String =
            if (address.contains(':') && !address.startsWith("[")) "[$address]" else address

        private fun isIpv6Literal(text: String): Boolean =
            text.count { it == ':' } >= 2 && text.all { it in "0123456789abcdefABCDEF:." }

        fun parseList(text: String?): List<DnsServer> =
            text.orEmpty().lines().mapNotNull { parse(it) }

        fun serializeList(servers: List<DnsServer>): String =
            servers.joinToString("\n") { it.toSpec() }

        fun parse(raw: String): DnsServer? {
            var text = raw.trim()
            if (text.isEmpty() || text.startsWith("#")) return null

            var enabled = true
            if (text.startsWith("~")) {
                enabled = false
                text = text.substring(1).trim()
            }

            val lower = text.lowercase()
            return when {
                lower.startsWith("https://") -> fromUrl(text, enabled)
                lower.startsWith("tls://") -> fromHostUrl(text.substring(6), Protocol.DOT, enabled)
                lower.startsWith("udp://") -> fromHostUrl(text.substring(6), Protocol.UDP, enabled)
                else -> fromSpec(text, enabled)
            }
        }

        private fun fromUrl(url: String, enabled: Boolean): DnsServer? {
            val uri = runCatching { URI(url) }.getOrNull() ?: return null
            val host = uri.host?.removeSurrounding("[", "]")?.takeIf { it.isNotBlank() } ?: return null
            val port = if (uri.port > 0) uri.port else Protocol.DOH.defaultPort
            return DnsServer(host, port, Protocol.DOH, url, enabled)
        }

        private fun fromHostUrl(rest: String, protocol: Protocol, enabled: Boolean): DnsServer? {
            val (host, port) = splitHostPort(rest.trimEnd('/')) ?: return null
            val endpoint = if (protocol == Protocol.DOT && !isIp(host)) host else ""
            return DnsServer(host, port ?: protocol.defaultPort, protocol, endpoint, enabled)
        }

        private fun isIp(host: String): Boolean =
            isIpv6Literal(host) || host.matches(Regex("""\d{1,3}(\.\d{1,3}){3}"""))

        private fun splitHostPort(text: String): Pair<String, Int?>? {
            if (text.isBlank()) return null
            if (text.startsWith("[")) {
                val end = text.indexOf(']')
                if (end < 0) return null
                val port = text.substring(end + 1).removePrefix(":").takeIf { it.isNotEmpty() }
                val parsed = port?.let { it.toIntOrNull() ?: return null }
                return text.substring(1, end) to parsed
            }
            if (isIpv6Literal(text)) return text to null
            val colon = text.indexOf(':')
            if (colon < 0) return text to null
            if (text.indexOf(':', colon + 1) >= 0) return null
            val port = text.substring(colon + 1).toIntOrNull() ?: return null
            return text.substring(0, colon) to port
        }

        private fun fromSpec(text: String, enabled: Boolean): DnsServer? {
            val address: String
            val rest: String
            when {
                text.startsWith("[") -> {
                    val end = text.indexOf(']')
                    if (end < 0) return null
                    address = text.substring(1, end)
                    rest = text.substring(end + 1)
                }
                isIpv6Literal(text) -> {
                    address = text
                    rest = ""
                }
                text.contains("::") -> {
                    val index = text.indexOf("::")
                    address = text.substring(0, index)
                    rest = text.substring(index)
                }
                else -> {
                    val (host, port) = splitHostPort(text) ?: return null
                    return build(host, port, Protocol.UDP, "", enabled)
                }
            }

            val tokens = rest.split("::").filter { it.isNotEmpty() }
            val port = tokens.getOrNull(0)?.trim()?.let { it.toIntOrNull() ?: return null }
            val protocol = tokens.getOrNull(1)?.let { Protocol.fromName(it) ?: return null } ?: Protocol.UDP
            val endpoint = tokens.drop(2).joinToString("::").trim()
            return build(address.trim(), port, protocol, endpoint, enabled)
        }

        private fun build(address: String, port: Int?, protocol: Protocol, endpoint: String, enabled: Boolean): DnsServer? {
            if (address.isBlank() || address.any { it.isWhitespace() }) return null
            val finalPort = port ?: protocol.defaultPort
            if (finalPort !in 1..65535) return null
            if (protocol == Protocol.DOH && endpoint.isNotBlank() && !endpoint.startsWith("https://", true)) return null
            return DnsServer(address, finalPort, protocol, endpoint, enabled)
        }
    }
}
