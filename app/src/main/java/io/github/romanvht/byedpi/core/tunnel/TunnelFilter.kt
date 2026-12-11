package io.github.romanvht.byedpi.core.tunnel

import android.content.Context
import android.content.pm.PackageManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import android.util.Log
import io.github.romanvht.byedpi.core.dns.DnsFilter
import io.github.romanvht.byedpi.core.dns.DnsMessage
import io.github.romanvht.byedpi.core.dns.DnsResolver
import io.github.romanvht.byedpi.core.proxy.FakeIpTable
import io.github.romanvht.byedpi.core.proxy.FakeTarget
import io.github.romanvht.byedpi.core.proxy.ProxyRouter
import io.github.romanvht.byedpi.data.DnsEngineConfig
import java.io.Closeable
import java.io.FileDescriptor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * Packet level filter between the TUN device and hev-socks5-tunnel.
 *
 * The VPN interface is read here and every packet that is not handled locally is handed to the tunnel
 * engine through a datagram socket pair ([tunnelFd]); its answers travel back the same way.
 * This lets the existing VPN service stay the only VPN while adding:
 *  - DNS: queries to the virtual DNS address (or any port 53 when [DnsEngineConfig.interceptAll]) are
 *    answered by [DnsResolver] (custom rules, blocklists, DoH/DoT/UDP upstreams with fallback);
 *  - per-app blocking: connections owned by blocked apps are rejected before they reach the proxy;
 *  - optional dropping of IPv6 when the user keeps IPv6 disabled but blocking needs it routed.
 */
internal class TunnelFilter(
    private val context: Context,
    private val tun: ParcelFileDescriptor,
    blockedPackages: List<String>,
    dnsConfig: DnsEngineConfig?,
    proxyHost: String,
    proxyPort: Int,
    private val dropIpv6: Boolean,
    private val router: ProxyRouter? = null,
    private val fakeIps: FakeIpTable? = null,
) : Closeable {
    private class Flow(
        var blocked: Boolean,
        var unknown: Boolean,
        var expires: Long,
        val proxyId: String? = null,
        /** The owner is not known yet: the packet is dropped so the sender retransmits and the lookup is tried again. */
        val hold: Boolean = false,
        val misses: Int = 0,
    )

    private class DnsRequest(
        val ipv6: Boolean,
        val src: ByteArray,
        val dst: ByteArray,
        val srcPort: Int,
        val dstPort: Int,
        val payload: ByteArray,
    )

    /** Descriptor for hev-socks5-tunnel, used in place of the TUN descriptor. */
    val tunnelFd: ParcelFileDescriptor

    private val ownSide: ParcelFileDescriptor
    private val tunFd: FileDescriptor = tun.fileDescriptor
    private val ownFd: FileDescriptor

    private val blockedUids = HashSet<Int>()
    private val uidResolver = if (blockedPackages.isNotEmpty() || router?.hasApps == true) UidResolver(context) else null
    private val flows = object : LinkedHashMap<Long, Flow>(512, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Flow>?): Boolean = size > MAX_FLOWS
    }

    private val dnsEngine: DnsResolver?
    private val interceptAll = dnsConfig?.interceptAll == true
    private val executor = ThreadPoolExecutor(DNS_THREADS, DNS_THREADS, 30, TimeUnit.SECONDS, LinkedBlockingQueue(256)).apply {
        allowCoreThreadTimeOut(true)
    }

    private val tunLock = Any()

    @Volatile
    private var running = true
    private var thread: Thread? = null

    init {
        val pm = context.packageManager
        for (name in blockedPackages) {
            try {
                blockedUids.add(pm.getApplicationInfo(name, 0).uid)
            } catch (_: PackageManager.NameNotFoundException) {
                Log.w(TAG, "Blocked app is not installed: $name")
            }
        }

        dnsEngine = dnsConfig?.let {
            val filter = DnsFilter(context, it.filtering)
            DnsResolver(it, if (it.viaProxy) proxyHost else null, proxyPort, filter, router, fakeIps)
        }

        val a = FileDescriptor()
        val b = FileDescriptor()
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_DGRAM, 0, a, b)
        ownSide = ParcelFileDescriptor.dup(a)
        tunnelFd = ParcelFileDescriptor.dup(b)
        Os.close(a)
        Os.close(b)
        ownFd = ownSide.fileDescriptor
        for (fd in listOf(ownFd, tunnelFd.fileDescriptor)) {
            try {
                Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, SOCKET_BUFFER)
                Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, SOCKET_BUFFER)
            } catch (e: ErrnoException) {
                Log.w(TAG, "Cannot resize socket buffer", e)
            }
        }
        setNonBlocking(ownFd)
        setNonBlocking(tunFd)
    }

    fun start() {
        thread = Thread({ loop() }, "TunnelFilter").also { it.start() }
    }

    private fun setNonBlocking(fd: FileDescriptor) {
        val flags = Os.fcntlInt(fd, OsConstants.F_GETFL, 0)
        Os.fcntlInt(fd, OsConstants.F_SETFL, flags or OsConstants.O_NONBLOCK)
    }

    private fun loop() {
        val tunPoll = StructPollfd().apply {
            fd = tunFd
            events = OsConstants.POLLIN.toShort()
        }
        val ownPoll = StructPollfd().apply {
            fd = ownFd
            events = OsConstants.POLLIN.toShort()
        }
        val polls = arrayOf(tunPoll, ownPoll)
        val buffer = ByteArray(BUFFER_SIZE)
        val info = PacketInfo()
        val inbound = PacketInfo()
        val errorMask = OsConstants.POLLERR or OsConstants.POLLHUP or OsConstants.POLLNVAL

        try {
            while (running) {
                tunPoll.revents = 0
                ownPoll.revents = 0
                try {
                    if (Os.poll(polls, POLL_TIMEOUT_MS) <= 0) continue
                } catch (e: ErrnoException) {
                    if (e.errno == OsConstants.EINTR) continue
                    throw e
                }
                if ((tunPoll.revents.toInt() and errorMask) != 0) break
                if ((tunPoll.revents.toInt() and OsConstants.POLLIN) != 0) {
                    pump(tunFd, buffer) { len -> onTunPacket(buffer, len, info) }
                }
                if ((ownPoll.revents.toInt() and OsConstants.POLLIN) != 0) {
                    pump(ownFd, buffer) { len -> onTunnelPacket(buffer, len, inbound) }
                }
                if ((ownPoll.revents.toInt() and errorMask) != 0) break
            }
        } catch (e: Throwable) {
            if (running) Log.e(TAG, "Packet filter stopped", e)
        }
    }

    /** Reads up to a batch of packets from [fd] without blocking. */
    private inline fun pump(fd: FileDescriptor, buffer: ByteArray, handle: (Int) -> Unit) {
        repeat(BATCH) {
            val len = try {
                Os.read(fd, buffer, 0, buffer.size)
            } catch (e: ErrnoException) {
                if (e.errno == OsConstants.EAGAIN || e.errno == OsConstants.EINTR) return
                throw e
            }
            if (len <= 0) return
            handle(len)
        }
    }

    private fun onTunPacket(buf: ByteArray, len: Int, info: PacketInfo) {
        if (!info.parse(buf, len)) {
            toTunnel(buf, len)
            return
        }

        if (info.ipv6 && dropIpv6) {
            reject(info, buf)
            return
        }

        val flow = if (uidResolver != null && info.hasTransportHeader()) classify(info, buf) else null
        if (flow != null && flow.hold) return
        if (flow != null && flow.blocked) {
            reject(info, buf)
            return
        }

        if (dnsEngine != null && info.hasTransportHeader()) {
            val toVirtual = isVirtualDns(info, buf)
            if (info.isUdp && info.dstPort == 53 && (toVirtual || interceptAll)) {
                handleDns(info, buf)
                return
            }
            if (info.isTcp && toVirtual) {
                reject(info, buf)
                return
            }
        }

        if (flow?.proxyId != null && sendThroughProxy(info, buf, len, flow.proxyId)) return

        toTunnel(buf, len)
    }

    /** Packets coming back from the tunnel: addresses that were faked for a proxied app get their real value back. */
    private fun onTunnelPacket(buf: ByteArray, len: Int, info: PacketInfo) {
        val table = fakeIps
        if (table != null && info.parse(buf, len) && !info.ipv6 && info.isTcp && FakeIpTable.isFake(buf, info.srcOff)) {
            val target = table.lookup(buf, info.srcOff)
            if (target is FakeTarget.Address) PacketUtils.rewriteIpv4Address(buf, info, info.srcOff, target.ip)
        }
        writeTun(buf, len)
    }

    /**
     * Apps with an upstream proxy: TCP goes to the proxy gateway under a fake destination address that
     * identifies the real one, everything else is dropped so nothing bypasses the proxy.
     * Returns true when the packet was handled.
     */
    private fun sendThroughProxy(info: PacketInfo, buf: ByteArray, len: Int, proxyId: String): Boolean {
        val table = fakeIps ?: return false
        if (info.ipv6 || !info.isTcp) {
            reject(info, buf)
            return true
        }
        if (FakeIpTable.isFake(buf, info.dstOff) || isLocalAddress(buf, info.dstOff)) return false
        val fake = table.forAddress(buf.copyOfRange(info.dstOff, info.dstOff + 4), proxyId)
        if (!PacketUtils.rewriteIpv4Address(buf, info, info.dstOff, fake)) {
            reject(info, buf)
            return true
        }
        toTunnel(buf, len)
        return true
    }

    /** Loopback, private, link-local and multicast ranges are never sent through an upstream proxy. */
    private fun isLocalAddress(buf: ByteArray, offset: Int): Boolean {
        val a = buf[offset].toInt() and 0xFF
        val b = buf[offset + 1].toInt() and 0xFF
        return a == 10 || a == 127 || a >= 224 || (a == 192 && b == 168) || (a == 172 && b in 16..31) || (a == 169 && b == 254)
    }

    private fun isVirtualDns(info: PacketInfo, buf: ByteArray): Boolean {
        val target = if (info.ipv6) DNS_V6 else DNS_V4
        for (i in target.indices) if (buf[info.dstOff + i] != target[i]) return false
        return true
    }

    /** Finds out whether the app that owns this connection is blocked or uses an upstream proxy. */
    private fun classify(info: PacketInfo, buf: ByteArray): Flow? {
        val resolver = uidResolver ?: return null
        val key = info.flowKey(buf)
        val now = SystemClock.elapsedRealtime()
        val timeout = if (info.isTcp) TCP_FLOW_MS else UDP_FLOW_MS
        val flow = flows[key]
        if (flow != null && flow.expires > now) {
            if (!flow.unknown) flow.expires = now + timeout
            return flow
        }

        // The lookup can miss for a moment right after the socket was created: try twice
        val uid = resolver.find(info, buf).takeIf { it >= 0 } ?: resolver.find(info, buf)
        if (uid < 0) {
            // Owner unknown. Letting the packet through could send a blocked or proxied app's connection around
            // the rules, so the first few packets are dropped: TCP retransmits and the lookup runs again.
            // After that the connection is let through, so a device where the lookup never works keeps its network.
            val misses = (flow?.misses ?: 0) + 1
            return Flow(
                blocked = false, unknown = true, expires = now + UNKNOWN_FLOW_MS,
                hold = misses <= MAX_HELD_PACKETS, misses = misses,
            ).also { flows[key] = it }
        }
        return Flow(uid in blockedUids, false, now + timeout, router?.forUid(uid)?.id).also { flows[key] = it }
    }

    /** Fails the connection fast: TCP gets a reset, everything else is dropped. */
    private fun reject(info: PacketInfo, buf: ByteArray) {
        val reset = PacketUtils.buildTcpReset(info, buf) ?: return
        writeTun(reset, reset.size)
    }

    private fun handleDns(info: PacketInfo, buf: ByteArray) {
        val payloadOff = info.l4 + 8
        val payloadLen = info.length - payloadOff
        if (payloadLen < 12) return
        val request = DnsRequest(
            info.ipv6,
            buf.copyOfRange(info.srcOff, info.srcOff + info.addrLen),
            buf.copyOfRange(info.dstOff, info.dstOff + info.addrLen),
            info.srcPort,
            info.dstPort,
            buf.copyOfRange(payloadOff, payloadOff + payloadLen),
        )
        try {
            executor.execute { answerDns(request) }
        } catch (_: RejectedExecutionException) {
            // Overloaded or closing: the client retries.
        }
    }

    private fun answerDns(request: DnsRequest) {
        try {
            var response = dnsEngine?.resolve(request.payload, request.payload.size) ?: return
            var packet = PacketUtils.buildUdp(request.ipv6, request.dst, request.src, request.dstPort, request.srcPort, response)
            if (packet.size > MAX_PACKET) {
                val q = DnsMessage.parseQuestion(request.payload, request.payload.size) ?: return
                response = DnsMessage.truncated(request.payload, q)
                packet = PacketUtils.buildUdp(request.ipv6, request.dst, request.src, request.dstPort, request.srcPort, response)
            }
            writeTun(packet, packet.size)
        } catch (e: Throwable) {
            Log.w(TAG, "DNS query failed", e)
        }
    }

    private fun toTunnel(buf: ByteArray, len: Int) {
        try {
            Os.write(ownFd, buf, 0, len)
        } catch (_: ErrnoException) {
            // Queue full or tunnel gone: dropping a packet is what a congested link does.
        }
    }

    private fun writeTun(buf: ByteArray, len: Int) {
        synchronized(tunLock) {
            try {
                Os.write(tunFd, buf, 0, len)
            } catch (_: ErrnoException) {
            }
        }
    }

    override fun close() {
        running = false
        thread?.let {
            try {
                it.join(2000)
            } catch (_: InterruptedException) {
            }
        }
        executor.shutdownNow()
        dnsEngine?.close()
        try {
            ownSide.close()
            tunnelFd.close()
        } catch (_: Exception) {
        }
    }

    companion object {
        private const val TAG = "TunnelFilter"
        private const val BUFFER_SIZE = 65_536
        private const val BATCH = 64
        private const val POLL_TIMEOUT_MS = 250
        private const val SOCKET_BUFFER = 1 shl 20
        private const val MAX_FLOWS = 8192
        private const val MAX_PACKET = 1400
        private const val DNS_THREADS = 16
        private const val TCP_FLOW_MS = 300_000L
        private const val UDP_FLOW_MS = 60_000L
        private const val UNKNOWN_FLOW_MS = 1_000L
        private const val MAX_HELD_PACKETS = 3

        /** Virtual DNS addresses handed to Android as the VPN DNS servers. */
        const val DNS_V4_TEXT = "10.10.10.2"
        const val DNS_V6_TEXT = "fd00::2"
        private val DNS_V4 = byteArrayOf(10, 10, 10, 2)
        private val DNS_V6 = ByteArray(16).also {
            it[0] = 0xfd.toByte()
            it[15] = 2
        }
    }
}
