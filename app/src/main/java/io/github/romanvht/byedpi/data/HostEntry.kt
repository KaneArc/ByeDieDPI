package io.github.romanvht.byedpi.data

/**
 * Custom DNS rule shown in the hosts editor.
 *
 * Stored in the personalDNSfilter syntax so rules can be copied between both apps:
 * `>host 1.2.3.4` maps the host to an address, `host` blocks it and `!host` allows it
 * (overrides blocklists). `*` is a wildcard.
 */
data class HostEntry(
    val type: Type,
    val host: String,
    val address: String = "",
) {
    enum class Type { MAP, BLOCK, ALLOW }

    fun toLine(): String = when (type) {
        Type.MAP -> ">$host $address"
        Type.BLOCK -> host
        Type.ALLOW -> "!$host"
    }

    companion object {
        fun parseLine(raw: String): HostEntry? {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty()) return null
            return when {
                line.startsWith(">") -> {
                    val parts = line.substring(1).trim().split(Regex("\\s+"))
                    if (parts.size < 2 || parts[0].isEmpty()) null
                    else HostEntry(Type.MAP, parts[0].lowercase(), parts[1])
                }
                line.startsWith("!") -> line.substring(1).trim().lowercase().takeIf { it.isNotEmpty() }
                    ?.let { HostEntry(Type.ALLOW, it) }
                else -> line.split(Regex("\\s+")).firstOrNull()?.lowercase()?.takeIf { it.isNotEmpty() }
                    ?.let { HostEntry(Type.BLOCK, it) }
            }
        }
    }
}
