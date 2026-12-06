package io.github.romanvht.byedpi.utility

import android.content.Context
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.github.romanvht.byedpi.core.dns.ListParser
import io.github.romanvht.byedpi.data.AppStatus
import io.github.romanvht.byedpi.data.FilterList
import io.github.romanvht.byedpi.services.appStatus
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL

/** Management and automatic updates of DNS blocklists. */
object DnsListUtils {
    private val gson = Gson()

    private const val RAW = "https://raw.githubusercontent.com"

    private val catalog = listOf(
        FilterList("1hosts_lite", "1Hosts Lite", "$RAW/badmojr/1Hosts/master/Lite/domains.wildcards", "ads, trackers", isActive = true),
        FilterList("stevenblack", "StevenBlack Unified", "$RAW/StevenBlack/hosts/master/hosts", "ads, malware", isActive = true),
        FilterList("hagezi_pro", "HaGeZi Pro", "$RAW/hagezi/dns-blocklists/main/domains/pro.txt", "ads, trackers, malware", isActive = true),
        FilterList("hagezi_light", "HaGeZi Light", "$RAW/hagezi/dns-blocklists/main/domains/light.txt", "ads, trackers"),
        FilterList("hagezi_ultimate", "HaGeZi Ultimate", "$RAW/hagezi/dns-blocklists/main/domains/ultimate.txt", "aggressive"),
        FilterList("hagezi_tif", "HaGeZi Threat Intelligence", "$RAW/hagezi/dns-blocklists/main/domains/tif.txt", "malware, phishing"),
        FilterList("1hosts_pro", "1Hosts Pro", "$RAW/badmojr/1Hosts/master/Pro/domains.wildcards", "ads, trackers, malware"),
        FilterList("oisd_small", "OISD Small", "https://small.oisd.nl/domainswild", "ads, trackers"),
        FilterList("oisd_big", "OISD Big", "https://big.oisd.nl/domainswild", "ads, trackers, malware"),
        FilterList("adaway", "AdAway", "https://adaway.org/hosts.txt", "ads"),
        FilterList("peter_lowe", "Peter Lowe's ad servers", "https://pgl.yoyo.org/adservers/serverlist.php?hostformat=hosts&showintro=0&mimetype=plaintext", "ads"),
        FilterList("urlhaus", "URLhaus malware", "https://urlhaus.abuse.ch/downloads/hostfile/", "malware"),
        FilterList("phishing_army", "Phishing Army", "https://phishing.army/download/phishing_army_blocklist.txt", "phishing"),
    ).map { it.copy(isBuiltIn = true) }

    @Synchronized
    fun getLists(context: Context): List<FilterList> {
        val file = DnsStorage.indexFile(context)
        val stored: List<FilterList> = try {
            if (file.exists()) {
                gson.fromJson<List<FilterList>>(file.readText(), object : TypeToken<List<FilterList>>() {}.type) ?: emptyList()
            } else emptyList()
        } catch (_: Exception) {
            emptyList()
        }
        if (stored.isEmpty()) return catalog

        // Built-in entries added by newer app versions show up automatically.
        val known = stored.map { it.id }.toSet()
        return stored + catalog.filter { it.id !in known }.map { it.copy(isActive = false) }
    }

    @Synchronized
    fun saveLists(context: Context, lists: List<FilterList>) {
        DnsStorage.writeAtomic(DnsStorage.indexFile(context)) { it.writeText(gson.toJson(lists)) }
    }

    @Synchronized
    fun updateList(context: Context, id: String, transform: (FilterList) -> FilterList) {
        saveLists(context, getLists(context).map { if (it.id == id) transform(it) else it })
    }

    fun addList(context: Context, name: String, url: String) {
        val id = "custom_" + System.currentTimeMillis()
        saveLists(context, getLists(context) + FilterList(id, name, url, isActive = true))
    }

    fun removeList(context: Context, id: String) {
        saveLists(context, getLists(context).filterNot { it.id == id })
        DnsStorage.listFile(context, id).delete()
    }

    fun resetToDefaults(context: Context) {
        getLists(context).forEach { DnsStorage.listFile(context, it.id).delete() }
        DnsStorage.indexFile(context).delete()
    }

    /**
     * Downloads every active list that is stale. Returns the number of lists that were refreshed.
     * Blocks, call from a worker thread.
     */
    fun updateAll(context: Context, force: Boolean): Int {
        val prefs = context.getPreferences()
        val maxAge = prefs.getIntStringNotNull("dns_update_interval", 7).coerceAtLeast(1) * 24L * 3600_000L
        val now = System.currentTimeMillis()
        var refreshed = 0

        for (list in getLists(context).filter { it.isActive }) {
            val fileExists = DnsStorage.listFile(context, list.id).exists()
            if (!force && fileExists && now - list.updatedAt < maxAge) continue
            val result = download(context, list)
            updateList(context, list.id) { result }
            if (result.error == null) refreshed++
        }
        return refreshed
    }

    /** True when any active list was never downloaded or is older than the update interval. */
    fun isStale(context: Context): Boolean {
        val maxAge = context.getPreferences().getIntStringNotNull("dns_update_interval", 7).coerceAtLeast(1) * 24L * 3600_000L
        val now = System.currentTimeMillis()
        return getLists(context).any {
            it.isActive && it.url.isNotBlank() && (!DnsStorage.listFile(context, it.id).exists() || now - it.updatedAt > maxAge)
        }
    }

    fun download(context: Context, list: FilterList): FilterList {
        val target = DnsStorage.listFile(context, list.id)
        return try {
            val url = URL(list.url)
            var count = 0
            var etag: String? = null

            if (url.protocol.equals("file", true)) {
                val source = File(url.path)
                count = importStream(target, source.inputStream())
            } else {
                val connection = (if (useProxy()) openThroughProxy(context, url) else url.openConnection()) as HttpURLConnection
                try {
                    connection.connectTimeout = 15_000
                    connection.readTimeout = 30_000
                    connection.setRequestProperty("User-Agent", "ByeByeDPI")
                    if (target.exists() && !list.etag.isNullOrEmpty()) {
                        connection.setRequestProperty("If-None-Match", list.etag)
                    }
                    val code = connection.responseCode
                    if (code == HttpURLConnection.HTTP_NOT_MODIFIED) {
                        return list.copy(updatedAt = System.currentTimeMillis(), error = null)
                    }
                    if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                    etag = connection.getHeaderField("ETag")
                    count = importStream(target, connection.inputStream)
                } finally {
                    connection.disconnect()
                }
            }
            if (count == 0) throw IOException("No domains found")
            list.copy(updatedAt = System.currentTimeMillis(), count = count, etag = etag, error = null)
        } catch (e: Exception) {
            list.copy(error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun useProxy(): Boolean = appStatus.first == AppStatus.Running

    private fun openThroughProxy(context: Context, url: URL): java.net.URLConnection {
        val (host, port) = context.getPreferences().getProxyIpAndPort()
        val proxyHost = when (host) {
            "0.0.0.0" -> "127.0.0.1"
            "::" -> "::1"
            else -> host
        }
        return url.openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(proxyHost, port.toIntOrNull() ?: 1080)))
    }

    /** Converts a downloaded list to one normalized domain per line. Returns the number of domains. */
    private fun importStream(target: File, input: java.io.InputStream): Int {
        var count = 0
        DnsStorage.writeAtomic(target) { temp ->
            input.bufferedReader().use { reader ->
                temp.bufferedWriter().use { writer ->
                    reader.forEachLine { line ->
                        for (domain in ListParser.blockedDomains(line)) {
                            writer.write(domain)
                            writer.write("\n")
                            count++
                        }
                    }
                }
            }
        }
        return count
    }
}
