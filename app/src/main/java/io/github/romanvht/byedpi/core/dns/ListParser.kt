package io.github.romanvht.byedpi.core.dns

/** Parses the formats found in public blocklists: hosts files, plain domains, wildcards, AdBlock `||domain^`. */
internal object ListParser {
    private val localNames = setOf(
        "localhost", "localhost.localdomain", "local", "broadcasthost", "ip6-localhost",
        "ip6-loopback", "ip6-localnet", "ip6-mcastprefix", "ip6-allnodes", "ip6-allrouters", "ip6-allhosts",
    )
    private val blockAddresses = setOf("0.0.0.0", "127.0.0.1", "::", "::1", "0:0:0:0:0:0:0:0", "::0")
    private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val whitespace = Regex("\\s+")

    fun isIpAddress(text: String): Boolean =
        ipv4.matches(text) || (text.count { it == ':' } >= 2 && text.all { it in "0123456789abcdefABCDEF:." })

    /** Validates and normalizes a host name for lists: lowercase, no wildcard prefix, at least one dot. */
    fun normalizeDomain(raw: String): String? {
        var domain = raw.trim().lowercase()
        if (domain.startsWith("*.")) domain = domain.substring(2)
        domain = domain.trim('.')
        if (domain.length !in 3..253 || !domain.contains('.')) return null
        for (label in domain.split('.')) {
            if (label.isEmpty() || label.length > 63) return null
            if (!label.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return null
        }
        return if (domain in localNames) null else domain
    }

    /** Domains that a single list line asks to block. */
    fun blockedDomains(line: String): List<String> {
        var text = line.trim()
        if (text.isEmpty()) return emptyList()
        when (text[0]) {
            '#', '!', '[', ';' -> return emptyList()
        }
        if (text.startsWith("@@") || text.contains("##") || text.contains("#@#") || text.contains("#?#")) {
            return emptyList()
        }
        val comment = text.indexOf('#')
        if (comment >= 0) text = text.substring(0, comment).trim()
        if (text.isEmpty()) return emptyList()

        if (text.startsWith("||")) {
            val body = text.substring(2)
            val end = body.indexOf('^')
            if (end < 0) return emptyList()
            val tail = body.substring(end + 1)
            if (tail.isNotEmpty() && tail != "|") return emptyList()
            return listOfNotNull(normalizeDomain(body.substring(0, end)))
        }

        val tokens = text.split(whitespace)
        if (tokens.size >= 2 && isIpAddress(tokens[0])) {
            if (tokens[0] !in blockAddresses) return emptyList()
            return tokens.drop(1).mapNotNull { normalizeDomain(it) }
        }
        if (tokens.size == 1) {
            val token = tokens[0]
            if (token.contains('/') || token.contains(':') || token.contains('*') && !token.startsWith("*.")) {
                return emptyList()
            }
            if (token.removePrefix("*.").contains('*')) return emptyList()
            return listOfNotNull(normalizeDomain(token))
        }
        return emptyList()
    }
}
