package io.github.romanvht.byedpi.core

import android.util.Log
import io.github.romanvht.byedpi.core.dns.DnsMessage

/**
 * Bridge to the native window limit (`ws_window.c`). Connections the proxy opens to a registered
 * address on port 443 get a small TCP_WINDOW_CLAMP before connect(), which makes the kernel send a
 * small window in the SYN. This is the closest an unprivileged Android app gets to zapret2's wssize:
 * it can not rewrite TCP headers on the wire. See ws_window.c for what is and is not achieved.
 */
object WsWindow {
    private const val TAG = "WsWindow"
    private const val MIN_TTL_SECONDS = 300L
    private const val MAX_TTL_SECONDS = 3600L

    @Volatile
    private var broken = false

    init {
        System.loadLibrary("byedpi")
    }

    fun setEnabled(enabled: Boolean) = guarded { nativeSetEnabled(enabled) }

    /** Registers the addresses of a DNS answer for a googlevideo.com name. */
    internal fun register(response: ByteArray) {
        val ttl = DnsMessage.minTtl(response, response.size).coerceIn(MIN_TTL_SECONDS, MAX_TTL_SECONDS).toInt()
        for (address in DnsMessage.addresses(response, response.size)) {
            guarded { nativeAddAddress(address, ttl) }
        }
    }

    private inline fun guarded(block: () -> Unit) {
        if (broken) return
        try {
            block()
        } catch (e: UnsatisfiedLinkError) {
            broken = true
            Log.w(TAG, "Native window limit is not available", e)
        }
    }

    private external fun nativeSetEnabled(enabled: Boolean)
    private external fun nativeAddAddress(address: ByteArray, ttlSeconds: Int)
}
