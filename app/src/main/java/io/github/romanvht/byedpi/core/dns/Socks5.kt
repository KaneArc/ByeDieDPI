package io.github.romanvht.byedpi.core.dns

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/** Minimal SOCKS5 CONNECT client (RFC 1928, username/password auth from RFC 1929). */
internal object Socks5 {
    private val ipv4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

    /** Opens a connection to the proxy at [proxyHost]:[proxyPort] and asks it to connect to [host]:[port]. */
    fun connect(
        proxyHost: String,
        proxyPort: Int,
        host: String,
        port: Int,
        timeoutMs: Int,
        username: String? = null,
        password: String? = null,
    ): Socket {
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(proxyHost, proxyPort), timeoutMs)
            socket.soTimeout = timeoutMs
            socket.tcpNoDelay = true
            handshake(socket, host, port, username, password)
            return socket
        } catch (e: Throwable) {
            try {
                socket.close()
            } catch (_: IOException) {
            }
            throw e
        }
    }

    /** Runs the SOCKS5 handshake and CONNECT on a socket that is already connected to a SOCKS5 server. */
    fun handshake(socket: Socket, host: String, port: Int, username: String? = null, password: String? = null) {
        val output = socket.getOutputStream()
        val input = socket.getInputStream()
        val withAuth = !username.isNullOrEmpty()

        output.write(if (withAuth) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        output.flush()
        val greeting = readFully(input, 2)
        if (greeting[0].toInt() != 5) throw IOException("Not a SOCKS5 server")
        when (greeting[1].toInt() and 0xFF) {
            0 -> {}
            2 -> {
                if (!withAuth) throw IOException("SOCKS5 server requires authentication")
                authenticate(input, output, username!!, password.orEmpty())
            }
            else -> throw IOException("SOCKS5 handshake rejected")
        }

        val request = ByteArrayOutputStream()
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
    }

    private fun authenticate(input: InputStream, output: java.io.OutputStream, username: String, password: String) {
        val user = username.toByteArray(Charsets.UTF_8)
        val pass = password.toByteArray(Charsets.UTF_8)
        if (user.size > 255 || pass.size > 255) throw IOException("Credentials too long")
        val message = ByteArrayOutputStream()
        message.write(1)
        message.write(user.size)
        message.write(user)
        message.write(pass.size)
        message.write(pass)
        output.write(message.toByteArray())
        output.flush()
        val reply = readFully(input, 2)
        if (reply[1].toInt() != 0) throw IOException("SOCKS5 authentication failed")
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
