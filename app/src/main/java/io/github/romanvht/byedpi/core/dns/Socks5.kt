package io.github.romanvht.byedpi.core.dns

import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Minimal SOCKS5 CONNECT client, used to send DNS traffic through the local ByeDPI proxy. */
internal object Socks5 {
    private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    fun connect(proxyHost: String, proxyPort: Int, host: String, port: Int, timeoutMs: Int): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.tcpNoDelay = true
            val output = socket.getOutputStream()
            val input = socket.getInputStream()

            output.write(byteArrayOf(5, 1, 0))
            output.flush()
            val greeting = readFully(input, 2)
            if (greeting[0].toInt() != 5 || greeting[1].toInt() != 0) throw IOException("SOCKS5 handshake rejected")

            val request = java.io.ByteArrayOutputStream()
            request.write(byteArrayOf(5, 1, 0))
            val literal = literal(host)
            when {
                literal != null && literal.size == 4 -> {
                    request.write(1)
                    request.write(literal)
                }
                literal != null -> {
                    request.write(4)
                    request.write(literal)
                }
                else -> {
                    val name = host.toByteArray(Charsets.US_ASCII)
                    if (name.isEmpty() || name.size > 255) throw IOException("Invalid host")
                    request.write(3)
                    request.write(name.size)
                    request.write(name)
                }
            }
            request.write(port shr 8)
            request.write(port and 0xFF)
            output.write(request.toByteArray())
            output.flush()

            val header = readFully(input, 4)
            if (header[0].toInt() != 5 || header[1].toInt() != 0) {
                throw IOException("SOCKS5 connect failed (${header[1].toInt() and 0xFF})")
            }
            val skip = when (header[3].toInt()) {
                1 -> 4
                4 -> 16
                3 -> readFully(input, 1)[0].toInt() and 0xFF
                else -> throw IOException("SOCKS5 bad reply")
            }
            readFully(input, skip + 2)
            return socket
        } catch (e: Throwable) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            throw e
        }
    }

    private fun literal(host: String): ByteArray? = when {
        ipv4.matches(host) -> {
            val parts = host.split('.').map { it.toInt() }
            if (parts.any { it > 255 }) null else ByteArray(4) { parts[it].toByte() }
        }
        host.contains(':') -> try {
            InetAddress.getByName(host).address
        } catch (_: Exception) {
            null
        }
        else -> null
    }

    fun readFully(input: InputStream, count: Int): ByteArray {
        val data = ByteArray(count)
        var done = 0
        while (done < count) {
            val read = input.read(data, done, count - done)
            if (read < 0) throw IOException("Unexpected end of stream")
            done += read
        }
        return data
    }
}
