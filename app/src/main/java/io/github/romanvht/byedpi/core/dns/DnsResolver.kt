package io.github.romanvht.byedpi.core.dns

import android.os.SystemClock
import android.util.Log
import io.github.romanvht.byedpi.core.WsWindow
import io.github.romanvht.byedpi.core.proxy.FakeIpTable
import io.github.romanvht.byedpi.core.proxy.ProxyRouter
import io.github.romanvht.byedpi.core.YoutubeWs
import io.github.romanvht.byedpi.data.DnsEngineConfig
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.atomic.AtomicLongArray

/**
 * Answers DNS queries: custom rules and blocklists first, then cache, then the upstream servers
 * in configured order (primary first, the others as fallbacks).
 */
internal class DnsResolver(
    private val config: DnsEngineConfig,
    proxyHost: String?,
    proxyPort: Int,
    private val filter: DnsFilter?,
    private val router: ProxyRouter? = null,
    private val fakeIps: FakeIpTable? = null,
) : Closeable {
    private class CacheEntry(val response: ByteArray, val storedAt: Long, val ttl: Long)

    private val transport = DnsTransport(proxyHost, proxyPort, config.timeoutMs)
    private val servers = config.servers.filter { it.enabled }
    private val failedUntil = AtomicLongArray(servers.size)
    private val cache = object : LinkedHashMap<String, CacheEntry>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CacheEntry>?): Boolean = size > CACHE_SIZE
    }

    /** Resolves one query. Returns the response packet, or null when the query must be dropped. */
    fun resolve(buffer: ByteArray, length: Int): ByteArray? {
        val query = buffer.copyOf(length)
        val q = DnsMessage.parseQuestion(query, length) ?: return null

        when (val verdict = filter?.decide(q.name)) {
            DnsVerdict.Block -> return DnsMessage.blocked(query, q, config.blockMode == DnsEngineConfig.BlockMode.NxDomain)
            is DnsVerdict.Mapped -> return DnsMessage.mapped(query, q, verdict.address)
            else -> {}
        }

        // Domains with an upstream proxy get a fake address, the proxy resolves the real one. Other record
        // types get an empty answer so a client can not learn the real address and go around the proxy.
        val proxy = router?.forDomain(q.name)
        if (proxy != null && fakeIps != null) {
            return DnsMessage.mapped(query, q, fakeIps.forDomain(q.name, proxy.id))
        }

        val key = "${q.name}/${q.type}/${q.dnsClass}"
        if (config.cache) cacheGet(key, q.id)?.let { return it }

        val response = askUpstream(query, q) ?: return DnsMessage.failure(query, q)

        if (filter != null && config.checkCname && DnsMessage.rcode(response) == DnsMessage.RCODE_NOERROR) {
            for (target in DnsMessage.cnames(response, response.size)) {
                if (filter.decide(target) == DnsVerdict.Block) {
                    return DnsMessage.blocked(query, q, config.blockMode == DnsEngineConfig.BlockMode.NxDomain)
                }
            }
        }

        if (config.wsWindow && DnsMessage.rcode(response) == DnsMessage.RCODE_NOERROR && YoutubeWs.matches(q.name)) {
            WsWindow.register(response)
        }

        if (config.cache) cachePut(key, response)
        return response
    }

    private fun askUpstream(query: ByteArray, q: DnsQuestion): ByteArray? {
        if (servers.isEmpty()) return null
        val now = SystemClock.elapsedRealtime()
        val order = servers.indices.toList()
        val candidates = order.filter { failedUntil.get(it) <= now }.ifEmpty { order }

        var fallback: ByteArray? = null
        for (index in candidates) {
            try {
                val response = transport.query(servers[index], query)
                if (response.size < 12 || !DnsMessage.isResponse(response, response.size) || DnsMessage.id(response) != q.id) {
                    throw IOException("Invalid DNS response")
                }
                if (DnsMessage.rcode(response) == DnsMessage.RCODE_SERVFAIL && candidates.size > 1) {
                    fallback = response
                    continue
                }
                failedUntil.set(index, 0)
                return response
            } catch (e: IOException) {
                failedUntil.set(index, SystemClock.elapsedRealtime() + COOLDOWN_MS)
                Log.w(TAG, "DNS server ${servers[index].describe()} failed: ${e.message}")
            }
        }
        return fallback
    }

    private fun cacheGet(key: String, id: Int): ByteArray? {
        val entry = synchronized(cache) { cache[key] } ?: return null
        val age = (SystemClock.elapsedRealtime() - entry.storedAt) / 1000
        if (age >= entry.ttl) {
            synchronized(cache) { cache.remove(key) }
            return null
        }
        val copy = DnsMessage.withTtlReduced(entry.response, age)
        DnsMessage.setId(copy, id)
        return copy
    }

    private fun cachePut(key: String, response: ByteArray) {
        val rcode = DnsMessage.rcode(response)
        if ((rcode != DnsMessage.RCODE_NOERROR && rcode != DnsMessage.RCODE_NXDOMAIN) || DnsMessage.isTruncated(response)) return
        val ttl = DnsMessage.minTtl(response, response.size)
        if (ttl <= 0) return
        val entry = CacheEntry(response, SystemClock.elapsedRealtime(), ttl.coerceIn(MIN_TTL, MAX_TTL))
        synchronized(cache) { cache[key] = entry }
    }

    override fun close() {
        transport.close()
    }

    private companion object {
        const val TAG = "DnsResolver"
        const val CACHE_SIZE = 1024
        const val COOLDOWN_MS = 20_000L
        const val MIN_TTL = 5L
        const val MAX_TTL = 3600L
    }
}
