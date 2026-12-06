package io.github.romanvht.byedpi.core.tunnel

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.system.OsConstants
import android.util.Log
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress

/** Finds the app (uid) that owns a connection seen in the tunnel. Returns -1 when unknown. */
internal class UidResolver(context: Context) {
    private val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var warned = false

    fun find(info: PacketInfo, buf: ByteArray): Int {
        if (!info.hasTransportHeader()) return -1
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) findModern(info, buf) else findProc(info)
    }

    private fun findModern(info: PacketInfo, buf: ByteArray): Int {
        return try {
            val src = InetAddress.getByAddress(buf.copyOfRange(info.srcOff, info.srcOff + info.addrLen))
            val dst = InetAddress.getByAddress(buf.copyOfRange(info.dstOff, info.dstOff + info.addrLen))
            val protocol = if (info.isTcp) OsConstants.IPPROTO_TCP else OsConstants.IPPROTO_UDP
            connectivity.getConnectionOwnerUid(
                protocol,
                InetSocketAddress(src, info.srcPort),
                InetSocketAddress(dst, info.dstPort),
            )
        } catch (e: Exception) {
            if (!warned) {
                warned = true
                Log.w(TAG, "Cannot resolve connection owner", e)
            }
            -1
        }
    }

    /** Android 9 and older: /proc/net is readable. Matches by local port. */
    private fun findProc(info: PacketInfo): Int {
        val names = if (info.isTcp) listOf("tcp", "tcp6") else listOf("udp", "udp6")
        for (name in names) {
            try {
                File("/proc/net/$name").useLines { lines ->
                    for (line in lines.drop(1)) {
                        val fields = line.trim().split(Regex("\\s+"))
                        if (fields.size < 8) continue
                        val port = fields[1].substringAfter(':').toIntOrNull(16) ?: continue
                        if (port == info.srcPort) return fields[7].toIntOrNull() ?: -1
                    }
                }
            } catch (e: Exception) {
                if (!warned) {
                    warned = true
                    Log.w(TAG, "Cannot read /proc/net/$name", e)
                }
            }
        }
        return -1
    }

    private companion object {
        const val TAG = "UidResolver"
    }
}
