package io.github.romanvht.byedpi.core

import android.content.Context
import android.content.SharedPreferences
import io.github.romanvht.byedpi.data.YoutubeWsMode
import io.github.romanvht.byedpi.utility.getYoutubeWsMode

/**
 * The one place that turns the user's ByeDPI arguments into the arguments the engine really runs with.
 * Real connections and the strategy tests both go through it, so a strategy that was tested is exactly
 * what runs afterwards, including the groups the app adds on its own (YouTube WS).
 */
object EngineArguments {
    fun finalize(context: Context, preferences: SharedPreferences, args: List<String>): List<String> {
        val mode = preferences.getYoutubeWsMode()
        val fake = if (mode == YoutubeWsMode.WsFake) YoutubeWs.fakeFile(context).absolutePath else null
        return YoutubeWs.inject(args, mode, fake)
    }
}
