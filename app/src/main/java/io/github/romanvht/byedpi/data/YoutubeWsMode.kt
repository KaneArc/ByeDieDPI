package io.github.romanvht.byedpi.data

/** Handling of the TLS ClientHello for googlevideo.com. Values are what is stored in the preferences. */
enum class YoutubeWsMode(val value: String) {
    Disabled("disabled"),
    WsFake("ws-fake"),
    WsDisorder("ws-disorder"),
    WsDisorder2("ws-disorder2");

    companion object {
        val DEFAULT = WsDisorder

        fun fromValue(value: String?): YoutubeWsMode = entries.firstOrNull { it.value == value } ?: DEFAULT
    }
}
