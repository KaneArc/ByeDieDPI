package io.github.romanvht.byedpi.utility

import android.content.Context
import io.github.romanvht.byedpi.core.ByeDpiProxyCmdPreferences
import io.github.romanvht.byedpi.core.EngineArguments
import io.github.romanvht.byedpi.data.Configuration

fun testConfiguration(context: Context, command: String, host: String, port: Int): Configuration {
    // Same pipeline as a real run, so the tested command is what actually runs afterwards
    val args = EngineArguments.finalize(
        context,
        context.getPreferences(),
        ByeDpiProxyCmdPreferences(context, command, host, port).args.toList(),
    )
    val (commandHost, commandPort) = args.checkIpAndPortInArgs()
    return Configuration(args, commandHost ?: host, commandPort?.toInt() ?: port)
}
