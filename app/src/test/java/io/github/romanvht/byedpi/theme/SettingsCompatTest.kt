package io.github.romanvht.byedpi.theme

import com.google.gson.Gson
import io.github.romanvht.byedpi.data.AppSettings
import io.github.romanvht.byedpi.utility.SettingsUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsCompatTest {
    private val ours = "app.byediedpi"

    @Test
    fun acceptsFilesFromBothApps() {
        assertTrue(SettingsUtils.isAcceptedApp("io.github.romanvht.byedpi", ours))
        assertTrue(SettingsUtils.isAcceptedApp(ours, ours))
        assertFalse(SettingsUtils.isAcceptedApp("com.example.other", ours))
        assertFalse(SettingsUtils.isAcceptedApp(null, ours))
    }

    @Test
    fun readsAFileOfTheOriginalApp() {
        val json = """{"app":"io.github.romanvht.byedpi","version":"1.7.0","history":[],"apps":["a.b"],
            "domainLists":[],"settings":{"byedpi_mode":"vpn","dns_ip":"8.8.8.8"}}"""
        val parsed = Gson().fromJson(json, AppSettings::class.java)
        assertEquals("io.github.romanvht.byedpi", parsed.app)
        assertNull(parsed.fork)
        assertNull(parsed.proxies)
        assertEquals("8.8.8.8", parsed.settings?.get("dns_ip"))
    }

    @Test
    fun ourFilesStayReadableByTheOriginalAppFormat() {
        // the original app reads the same fields and ignores the ones it does not know
        val ours = AppSettings(
            app = SettingsUtils.LEGACY_APP_ID, version = "1", history = emptyList(), apps = listOf("a.b"),
            domainLists = emptyList(), settings = mapOf("byedpi_mode" to "vpn"), fork = "app.byediedpi",
        )
        val json = Gson().toJson(ours)
        val asMap = Gson().fromJson(json, Map::class.java)
        assertEquals("io.github.romanvht.byedpi", asMap["app"])
        assertEquals("app.byediedpi", asMap["fork"])
        for (key in listOf("version", "history", "apps", "domainLists", "settings")) assertTrue(key, asMap.containsKey(key))
    }
}
