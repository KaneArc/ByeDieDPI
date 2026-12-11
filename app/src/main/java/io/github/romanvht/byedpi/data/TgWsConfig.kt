package io.github.romanvht.byedpi.data

/** Settings of the Telegram WebSocket proxy engine. The field names are what the Rust engine reads. */
data class TgWsConfig(
    val port: Int,
    /** 32 hex characters. */
    val secret: String,
    /** DC number to the address of its WebSocket endpoint; empty uses the engine's defaults. */
    val dcIps: Map<String, String> = emptyMap(),
    val viaByedpi: Boolean = true,
    val byedpiHost: String = "",
    val byedpiPort: Int = 0,
    val poolSize: Int = 2,
)
