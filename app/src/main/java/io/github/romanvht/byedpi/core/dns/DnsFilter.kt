package io.github.romanvht.byedpi.core.dns

import android.content.Context
import android.os.SystemClock
import android.util.Log
import io.github.romanvht.byedpi.data.HostEntry
import io.github.romanvht.byedpi.utility.DnsListUtils
import io.github.romanvht.byedpi.utility.DnsStorage
import io.github.romanvht.byedpi.utility.HostsUtils
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

internal sealed class DnsVerdict {
    object Allow : DnsVerdict()
    object Block : DnsVerdict()
    class Mapped(val address: ByteArray) : DnsVerdict()
}

/**
 * Domain level filter built from the active blocklists and the custom rules of the hosts editor.
 *
 * A rule for a domain also covers its subdomains. When several rules match, the most specific one wins
 * (`!sub.example.com` allows that host even if `example.com` is blocked). For the same domain a custom
 * mapping beats an allow rule, which beats a block rule. Rules with `*` inside the pattern are
 * evaluated last. The data is reloaded in the background when files change, no restart needed.
 */
internal class DnsFilter(private val context: Context, private val useLists: Boolean) {
    private class Snapshot(
        val stamp: Long,
        val lists: DomainSet,
        val map: Map<String, ByteArray>,
        val allow: Set<String>,
        val block: Set<String>,
        val wildAllow: List<Regex>,
        val wildMap: List<Pair<Regex, ByteArray>>,
        val wildBlock: List<Regex>,
    )

    @Volatile
    private var snapshot: Snapshot = load()

    @Volatile
    private var lastCheck = SystemClock.elapsedRealtime()
    private val loading = AtomicBoolean(false)

    fun decide(name: String): DnsVerdict {
        maybeReload()
        val s = snapshot
        val n = name.trimEnd('.')
        var start = 0
        while (true) {
            val suffix = if (start == 0) n else n.substring(start)
            s.map[suffix]?.let { return DnsVerdict.Mapped(it) }
            if (suffix in s.allow) return DnsVerdict.Allow
            if (suffix in s.block || s.lists.contains(n, start)) return DnsVerdict.Block
            val dot = n.indexOf('.', start)
            if (dot < 0) break
            start = dot + 1
        }
        if (s.wildAllow.any { it.matches(n) }) return DnsVerdict.Allow
        s.wildMap.firstOrNull { it.first.matches(n) }?.let { return DnsVerdict.Mapped(it.second) }
        if (s.wildBlock.any { it.matches(n) }) return DnsVerdict.Block
        return DnsVerdict.Allow
    }

    private fun maybeReload() {
        val now = SystemClock.elapsedRealtime()
        if (now - lastCheck < RELOAD_CHECK_MS) return
        lastCheck = now
        if (DnsStorage.stamp(context) == snapshot.stamp) return
        if (!loading.compareAndSet(false, true)) return
        thread(name = "DnsFilterReload", isDaemon = true) {
            try {
                snapshot = load()
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to reload filter data", e)
            } finally {
                loading.set(false)
            }
        }
    }

    private fun load(): Snapshot {
        val stamp = DnsStorage.stamp(context)
        val builder = DomainSet.Builder()
        if (useLists) {
            for (list in DnsListUtils.getLists(context).filter { it.isActive }) {
                val file = DnsStorage.listFile(context, list.id)
                if (!file.exists()) continue
                try {
                    file.bufferedReader().useLines { lines -> lines.forEach { if (it.isNotBlank()) builder.add(it.trim()) } }
                } catch (e: Exception) {
                    Log.w(TAG, "Cannot read list ${list.id}", e)
                }
            }
        }

        val map = HashMap<String, ByteArray>()
        val allow = HashSet<String>()
        val block = HashSet<String>()
        val wildAllow = ArrayList<Regex>()
        val wildMap = ArrayList<Pair<Regex, ByteArray>>()
        val wildBlock = ArrayList<Regex>()

        for (entry in HostsUtils.load(context)) {
            val pattern = entry.host.trim().lowercase()
            val address = if (entry.type == HostEntry.Type.MAP) parseAddress(entry.address) ?: continue else null
            val body = pattern.removePrefix("*.")
            if (body.contains('*')) {
                val regex = Regex(pattern.split('*').joinToString(".*") { Regex.escape(it) })
                when (entry.type) {
                    HostEntry.Type.MAP -> wildMap.add(regex to address!!)
                    HostEntry.Type.ALLOW -> wildAllow.add(regex)
                    HostEntry.Type.BLOCK -> wildBlock.add(regex)
                }
            } else {
                val domain = body.trim('.')
                if (domain.isEmpty()) continue
                when (entry.type) {
                    HostEntry.Type.MAP -> map[domain] = address!!
                    HostEntry.Type.ALLOW -> allow.add(domain)
                    HostEntry.Type.BLOCK -> block.add(domain)
                }
            }
        }
        return Snapshot(stamp, builder.build(), map, allow, block, wildAllow, wildMap, wildBlock)
    }

    private fun parseAddress(text: String): ByteArray? {
        val value = text.trim()
        if (!ListParser.isIpAddress(value)) return null
        return try {
            InetAddress.getByName(value).address
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val TAG = "DnsFilter"
        const val RELOAD_CHECK_MS = 5000L
    }
}
