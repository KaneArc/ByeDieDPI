package io.github.romanvht.byedpi.core

import android.util.Log
import com.google.gson.Gson
import io.github.romanvht.byedpi.data.ProxyRoute
import io.github.romanvht.byedpi.data.TgWsConfig
import io.github.romanvht.byedpi.data.UpstreamProxy

/**
 * Bridge to the Rust networking library (`native/byedie-net`): the upstream proxy gateway and the Telegram
 * WebSocket proxy. Handles are plain numbers, 0 means failure and [lastError] says why.
 */
object RustNet {
    private const val TAG = "RustNet"
    private val gson = Gson()

    /** False when the library could not be loaded, features that need it then report an error instead of crashing. */
    val available: Boolean = try {
        System.loadLibrary("byedie_net")
        nativeInit()
        true
    } catch (e: UnsatisfiedLinkError) {
        Log.e(TAG, "The networking library is not available", e)
        false
    }

    class ProxyCheck(val ok: Boolean, val millis: Long, val error: String)

    fun lastError(): String = if (available) nativeLastError() else "networking library is not available"

    fun startGateway(routes: List<ProxyRoute>, hopHost: String, hopPort: Int, token: String): Long =
        if (available) nativeGatewayStart(gson.toJson(routes), hopHost, hopPort, token) else 0L

    fun gatewayPort(handle: Long): Int = if (available) nativeGatewayPort(handle) else 0

    /** Registers what a fake address stands for: a domain, or the real address when [domain] is empty. */
    fun fakeSet(slot: Int, domain: String, ip: ByteArray, proxyId: String) {
        if (available) nativeFakeSet(slot, domain, ip, proxyId)
    }

    /** Connects to [host]:[port] through the proxy. Blocks, call from a worker thread. */
    fun checkProxy(profile: UpstreamProxy, host: String, port: Int, timeoutMs: Int): ProxyCheck {
        if (!available) return ProxyCheck(false, 0, lastError())
        val answer = nativeProxyTest(gson.toJson(profile), host, port, timeoutMs)
        return if (answer.startsWith("OK:")) {
            ProxyCheck(true, answer.removePrefix("OK:").toLongOrNull() ?: 0, "")
        } else {
            ProxyCheck(false, 0, answer.removePrefix("ERR:"))
        }
    }

    fun startTelegram(config: TgWsConfig): Long = if (available) nativeTgStart(gson.toJson(config)) else 0L

    fun telegramPort(handle: Long): Int = if (available) nativeTgPort(handle) else 0

    /** Stops a gateway or Telegram engine and closes everything it has open. */
    fun stop(handle: Long) {
        if (available && handle != 0L) nativeStop(handle)
    }

    private external fun nativeInit()
    private external fun nativeLastError(): String
    private external fun nativeGatewayStart(routesJson: String, hopHost: String, hopPort: Int, token: String): Long
    private external fun nativeGatewayPort(handle: Long): Int
    private external fun nativeFakeSet(slot: Int, name: String, ip: ByteArray, proxyId: String)
    private external fun nativeProxyTest(profileJson: String, host: String, port: Int, timeoutMs: Int): String
    private external fun nativeTgStart(configJson: String): Long
    private external fun nativeTgPort(handle: Long): Int
    private external fun nativeStop(handle: Long)
}
