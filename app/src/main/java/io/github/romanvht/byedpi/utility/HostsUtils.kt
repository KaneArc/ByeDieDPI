package io.github.romanvht.byedpi.utility

import android.content.Context
import io.github.romanvht.byedpi.core.dns.ListParser
import io.github.romanvht.byedpi.data.HostEntry

/** Custom DNS rules edited in the hosts editor. */
object HostsUtils {
    private val blockAddresses = setOf("0.0.0.0", "127.0.0.1", "::", "::1")
    private val whitespace = Regex("\\s+")

    fun load(context: Context): List<HostEntry> {
        val file = DnsStorage.hostsFile(context)
        if (!file.exists()) return emptyList()
        return file.readLines().mapNotNull { HostEntry.parseLine(it) }
    }

    fun save(context: Context, entries: List<HostEntry>) {
        DnsStorage.writeAtomic(DnsStorage.hostsFile(context)) { temp ->
            temp.writeText(entries.joinToString("\n", postfix = "\n") { it.toLine() })
        }
    }

    fun isValidHost(host: String): Boolean {
        val text = host.trim().removePrefix("*.")
        return text.isNotEmpty() && text.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' || it == '*' }
    }

    fun isValidAddress(address: String): Boolean = ListParser.isIpAddress(address.trim())

    /**
     * Parses hosts file or domain list text into entries.
     * `0.0.0.0 host` and plain domains become BLOCK, `1.2.3.4 host` becomes MAP,
     * personalDNSfilter syntax (`>host ip`, `!host`) is kept as is.
     */
    fun parse(text: String): List<HostEntry> {
        val result = LinkedHashSet<HostEntry>()
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith("!!") ) continue
            if (line.startsWith(">") || line.startsWith("!")) {
                HostEntry.parseLine(line)?.let { entry ->
                    if (entry.type != HostEntry.Type.MAP || isValidAddress(entry.address)) result.add(entry)
                }
                continue
            }
            val tokens = line.split(whitespace)
            if (tokens.size >= 2 && ListParser.isIpAddress(tokens[0])) {
                for (host in tokens.drop(1)) {
                    if (host.equals("localhost", true) || !isValidHost(host)) continue
                    val entry = if (tokens[0] in blockAddresses) {
                        HostEntry(HostEntry.Type.BLOCK, host.lowercase())
                    } else {
                        HostEntry(HostEntry.Type.MAP, host.lowercase(), tokens[0])
                    }
                    result.add(entry)
                }
            } else if (tokens.size == 1 && isValidHost(tokens[0])) {
                result.add(HostEntry(HostEntry.Type.BLOCK, tokens[0].lowercase()))
            }
        }
        return result.toList()
    }

    /** Merges imported entries into the stored ones. Returns the number of new entries. */
    fun importText(context: Context, text: String): Int {
        val current = load(context)
        val known = current.map { it.type to it.host }.toMutableSet()
        val added = parse(text).filter { known.add(it.type to it.host) }
        if (added.isNotEmpty()) save(context, current + added)
        return added.size
    }
}
