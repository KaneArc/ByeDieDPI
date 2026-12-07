package io.github.romanvht.byedpi.data

import android.os.Bundle

/**
 * Settings of the DNS engine that runs inside the native process.
 * Large data (filter lists, custom hosts) is not part of this object, the engine reads it from files.
 */
data class DnsEngineConfig(
    val servers: List<DnsServer>,
    val viaProxy: Boolean = true,
    val interceptAll: Boolean = false,
    val filtering: Boolean = true,
    val blockMode: BlockMode = BlockMode.Zero,
    val cache: Boolean = true,
    val timeoutMs: Int = 4000,
    val checkCname: Boolean = true,
    /** Register addresses of googlevideo.com answers for the native YouTube WS window limit. */
    val wsWindow: Boolean = false,
) {
    enum class BlockMode(val value: String) {
        /** Answer with 0.0.0.0 / :: */
        Zero("zero"),

        /** Answer with NXDOMAIN */
        NxDomain("nxdomain");

        companion object {
            fun fromValue(value: String?): BlockMode = entries.firstOrNull { it.value == value } ?: Zero
        }
    }

    fun toBundle(): Bundle = Bundle().apply {
        putStringArray(SERVERS, servers.map { it.toSpec() }.toTypedArray())
        putBoolean(VIA_PROXY, viaProxy)
        putBoolean(INTERCEPT_ALL, interceptAll)
        putBoolean(FILTERING, filtering)
        putString(BLOCK_MODE, blockMode.value)
        putBoolean(CACHE, cache)
        putInt(TIMEOUT, timeoutMs)
        putBoolean(CHECK_CNAME, checkCname)
        putBoolean(WS_WINDOW, wsWindow)
    }

    companion object {
        private const val SERVERS = "servers"
        private const val VIA_PROXY = "via_proxy"
        private const val INTERCEPT_ALL = "intercept_all"
        private const val FILTERING = "filtering"
        private const val BLOCK_MODE = "block_mode"
        private const val CACHE = "cache"
        private const val TIMEOUT = "timeout"
        private const val CHECK_CNAME = "check_cname"
        private const val WS_WINDOW = "ws_window"

        fun fromBundle(bundle: Bundle): DnsEngineConfig = DnsEngineConfig(
            servers = bundle.getStringArray(SERVERS).orEmpty().mapNotNull { DnsServer.parse(it) },
            viaProxy = bundle.getBoolean(VIA_PROXY, true),
            interceptAll = bundle.getBoolean(INTERCEPT_ALL),
            filtering = bundle.getBoolean(FILTERING, true),
            blockMode = BlockMode.fromValue(bundle.getString(BLOCK_MODE)),
            cache = bundle.getBoolean(CACHE, true),
            timeoutMs = bundle.getInt(TIMEOUT, 4000).coerceIn(500, 30_000),
            checkCname = bundle.getBoolean(CHECK_CNAME, true),
            wsWindow = bundle.getBoolean(WS_WINDOW),
        )
    }
}
