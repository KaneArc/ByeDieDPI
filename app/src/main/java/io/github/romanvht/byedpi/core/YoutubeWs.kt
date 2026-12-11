package io.github.romanvht.byedpi.core

import android.content.Context
import io.github.romanvht.byedpi.data.YoutubeWsMode
import java.io.File

/**
 * YouTube WS: a ByeDPI group in front of the user's own groups that only matches TLS on port 443 to
 * googlevideo.com and its subdomains (ByeDPI matches the SNI, so no addresses are hardcoded).
 *
 * The ClientHello is cut like zapret2 does for its GooglevideoWS profile
 * (`multidisorder:pos=1,midsld-1`), using ByeDPI's own desync methods. Offsets are relative to the end
 * of the SNI: for a host ending in `googlevideo.com` the middle of the second level domain `googlevideo`
 * minus one is always 11 bytes before the end, which is `-11+se`.
 *
 * What is NOT the same as zapret2: ByeDPI's `--disorder` makes the first part get lost with a low TTL and
 * lets TCP retransmit it, zapret2 sends all parts in reverse order itself; `ip_id=zero` has no equivalent.
 * `ws-fake` and `ws-disorder2` were described upstream only as "disorder plus a fake of four zero bytes"
 * and "another set of cut points"; their exact parameters could not be read, the cut points used here are
 * this project's own choice.
 */
object YoutubeWs {
    const val DOMAIN = "googlevideo.com"
    const val FAKE_FILE = "ws_fake_4zeros.bin"

    /** Cut after the first byte and in the middle of the second level domain minus one. */
    private const val MID_SLD_MINUS_1 = "-11+se"

    /** True for googlevideo.com and its subdomains. [name] must be lowercase. */
    fun matches(name: String): Boolean = name == DOMAIN || name.endsWith(".$DOMAIN")

    /** Four zero bytes used as the fake payload of `ws-fake`. */
    fun fakeFile(context: Context): File {
        val file = File(context.filesDir, FAKE_FILE)
        if (!file.exists() || file.length() != 4L) file.writeBytes(ByteArray(4))
        return file
    }

    /** Options of the YouTube WS group, ending with `-An` like every other group the app builds. */
    fun groupArgs(mode: YoutubeWsMode, fakeFilePath: String? = null): List<String> {
        val cuts = when (mode) {
            YoutubeWsMode.Disabled -> return emptyList()
            YoutubeWsMode.WsDisorder -> listOf("-d1", "-d$MID_SLD_MINUS_1")
            YoutubeWsMode.WsDisorder2 -> listOf("-d1", "-d0+sm")
            YoutubeWsMode.WsFake -> buildList {
                add("-f1")
                add("-d$MID_SLD_MINUS_1")
                if (fakeFilePath != null) add("-l$fakeFilePath")
            }
        }
        return listOf("-Kt", "-V443", "-H:$DOMAIN") + cuts + "-An"
    }

    /** Puts the group right after the program name so it is tried before the user's groups. */
    fun inject(args: List<String>, mode: YoutubeWsMode, fakeFilePath: String? = null): List<String> {
        if (mode == YoutubeWsMode.Disabled || args.isEmpty()) return args
        if (args.contains("-H:$DOMAIN")) return args
        return listOf(args.first()) + groupArgs(mode, fakeFilePath) + args.drop(1)
    }
}
