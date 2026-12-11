package io.github.romanvht.byedpi.utility

import android.content.SharedPreferences
import androidx.core.content.edit
import io.github.romanvht.byedpi.data.TgWsConfig
import java.security.SecureRandom

/** Settings of the Telegram WebSocket proxy. The engine itself is the Rust library, see `RustNet`. */
object TgWsUtils {
    const val DEFAULT_PORT = 1082
    private const val SECRET_KEY = "tg_ws_secret"
    private val ipv4 = Regex("""(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})""")

    private fun isHexSecret(value: String?): Boolean = value != null && value.length == 32 && value.all { it in "0123456789abcdef" }

    private fun randomSecret(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    /** The proxy secret, created on first use. Clients must use it, so other apps on the phone can not use the proxy. */
    fun getSecret(preferences: SharedPreferences): String {
        preferences.getString(SECRET_KEY, null)?.takeIf { isHexSecret(it) }?.let { return it }
        return randomSecret().also { preferences.edit { putString(SECRET_KEY, it) } }
    }

    fun regenerateSecret(preferences: SharedPreferences) {
        preferences.edit { putString(SECRET_KEY, randomSecret()) }
    }

    fun getPort(preferences: SharedPreferences): Int =
        preferences.getIntStringNotNull("tg_ws_port", DEFAULT_PORT).coerceIn(1024, 65535)

    /** The link that adds this proxy to Telegram. `dd` asks the client for the padded transport. */
    fun getLink(preferences: SharedPreferences): String =
        "tg://proxy?server=127.0.0.1&port=${getPort(preferences)}&secret=dd${getSecret(preferences)}"

    /** `2:149.154.167.220, 4:149.154.167.220`: one DC address per entry, separated by commas or lines. */
    fun parseDcIps(text: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        for (entry in text.split(',', '\n', ';')) {
            val (dc, ip) = entry.trim().split(':', limit = 2).let { it.getOrNull(0)?.trim() to it.getOrNull(1)?.trim() }
            if (dc == null || ip == null || dc.toIntOrNull() == null || !isIpv4(ip)) continue
            result[dc] = ip
        }
        return result
    }

    fun isValidDcIps(text: String): Boolean {
        val entries = text.split(',', '\n', ';').map { it.trim() }.filter { it.isNotEmpty() }
        return entries.all { parseDcIps(it).isNotEmpty() }
    }

    private fun isIpv4(text: String): Boolean {
        val match = ipv4.matchEntire(text) ?: return false
        return match.groupValues.drop(1).all { it.toInt() in 0..255 }
    }

    /** The engine settings, or null when the proxy is off. The ByeDPI address is filled in when the engine starts. */
    fun getConfig(preferences: SharedPreferences): TgWsConfig? {
        if (!preferences.getBoolean("tg_ws_enable", false)) return null
        return TgWsConfig(
            port = getPort(preferences),
            secret = getSecret(preferences),
            dcIps = parseDcIps(preferences.getString("tg_ws_dc_ips", "").orEmpty()),
            viaByedpi = preferences.getBoolean("tg_ws_via_byedpi", true),
            poolSize = preferences.getIntStringNotNull("tg_ws_pool", 2).coerceIn(0, 8),
        )
    }
}
