package io.github.romanvht.byedpi.core.proxy

import io.github.romanvht.byedpi.core.RustNet
import io.github.romanvht.byedpi.data.ProxyRoute
import java.io.Closeable
import java.security.SecureRandom

/**
 * The local SOCKS5 server hev-socks5-tunnel talks to while upstream proxies are configured. The networking
 * lives in Rust (`native/byedie-net`): connections to a fake address (see [FakeIpTable]) go through the proxy
 * that owns it, everything else is handed to ByeDPI untouched.
 */
internal class ProxyGateway(routes: List<ProxyRoute>, byedpiHost: String, byedpiPort: Int) : Closeable {
    /** Random per session: only the tunnel engine, which gets it in its configuration, can use the gateway. */
    val token: String = ByteArray(16).also { SecureRandom().nextBytes(it) }.joinToString("") { "%02x".format(it) }

    private val handle: Long = RustNet.startGateway(routes, byedpiHost, byedpiPort, token)

    val isRunning: Boolean get() = handle != 0L
    val port: Int = if (handle != 0L) RustNet.gatewayPort(handle) else 0

    /** Why it did not start. */
    fun error(): String = RustNet.lastError()

    override fun close() = RustNet.stop(handle)
}
