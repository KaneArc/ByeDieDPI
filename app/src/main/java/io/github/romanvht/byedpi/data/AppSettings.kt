package io.github.romanvht.byedpi.data

data class AppSettings(
    val app: String,
    val version: String,
    val history: List<Command>?,
    val apps: List<String>?,
    val domainLists: List<DomainList>?,
    val settings: Map<String, Any?>?,
    val blockedApps: List<String>? = null,
    val dnsHosts: List<String>? = null,
    val filterLists: List<FilterList>? = null,
    /** Application id of the fork that wrote the file, absent in files of the original ByeByeDPI. */
    val fork: String? = null,
    /** Upstream proxies with their apps. Passwords are never exported. */
    val proxies: List<ProxyRoute>? = null,
)
