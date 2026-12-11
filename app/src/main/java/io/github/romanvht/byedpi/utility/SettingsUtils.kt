package io.github.romanvht.byedpi.utility

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.edit
import androidx.core.os.LocaleListCompat
import com.google.gson.Gson
import io.github.romanvht.byedpi.BuildConfig
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.data.AppSettings
import io.github.romanvht.byedpi.data.HostEntry
import io.github.romanvht.byedpi.data.ProxyRoute
import io.github.romanvht.byedpi.data.UpstreamProxy
import java.io.File

object SettingsUtils {
    private const val TAG = "SettingsUtils"
    /**
     * Kept out of the plain settings map: they have their own section, or must not leave the device
     * (the Telegram proxy secret is what stops other apps from using the local proxy).
     */
    private val separatePreferenceKeys = setOf("byedpi_command_history", "selected_apps", "blocked_apps", "tg_ws_secret")

    /**
     * Files carry the application id of the original ByeByeDPI in `app`, so the original app accepts them too,
     * and this fork accepts files from both. The fork's own id is in `fork`.
     */
    const val LEGACY_APP_ID = "io.github.romanvht.byedpi"

    /** Settings that only this fork has. A file from the original app does not know them, so importing it keeps them. */
    private val forkPreferenceKeys = setOf(
        "dns_engine_enable", "dns_servers", "dns_via_proxy", "dns_intercept_all", "dns_timeout", "dns_cache",
        "dns_check_cname", "dns_filter_enable", "dns_block_mode", "dns_auto_update", "dns_update_interval",
        "dns_update_unmetered", "youtube_ws_mode", "youtube_ws_window",
        "app_theme_style", "app_accent", "app_accent_picture", "app_background_dim",
        "tg_ws_enable", "tg_ws_port", "tg_ws_dc_ips", "tg_ws_via_byedpi", "tg_ws_pool",
    )

    private fun isProxyAppsKey(key: String) = key.startsWith(UpstreamProxy.APPS_KEY_PREFIX)

    enum class Section {
        SETTINGS,
        HISTORY,
        APPS,
        DOMAIN_LISTS,
        DNS_RULES,
        PROXIES
    }

    fun getCurrentLanguage(context: Context): String {
        val lang = context.getPreferences().getStringNotNull("language", "system")
        if (lang != "system") return lang

        val locales = AppCompatDelegate.getApplicationLocales()
        return locales[0]?.language ?: java.util.Locale.getDefault().language
    }

    fun setLang(lang: String) {
        val appLocale = localeByName(lang) ?: LocaleListCompat.getEmptyLocaleList()

        if (AppCompatDelegate.getApplicationLocales().toLanguageTags() != appLocale.toLanguageTags()) {
            AppCompatDelegate.setApplicationLocales(appLocale)
        }
    }

    private fun localeByName(lang: String): LocaleListCompat? = when (lang) {
        "system" -> LocaleListCompat.getEmptyLocaleList()
        "ru" -> LocaleListCompat.forLanguageTags("ru")
        "en" -> LocaleListCompat.forLanguageTags("en")
        "tr" -> LocaleListCompat.forLanguageTags("tr")
        "kk" -> LocaleListCompat.forLanguageTags("kk")
        "vi" -> LocaleListCompat.forLanguageTags("vi")
        else -> {
            Log.w(TAG, "Invalid value for language: $lang")
            null
        }
    }

    fun setTheme(name: String) {
        val appTheme = themeByName(name) ?: AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM

        if (AppCompatDelegate.getDefaultNightMode() != appTheme) {
            AppCompatDelegate.setDefaultNightMode(appTheme)
        }
    }

    private fun themeByName(name: String): Int? = when (name) {
        "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
        "light" -> AppCompatDelegate.MODE_NIGHT_NO
        "dark" -> AppCompatDelegate.MODE_NIGHT_YES
        else -> {
            Log.w(TAG, "Invalid value for app_theme: $name")
            null
        }
    }

    fun exportSettings(context: Context, uri: Uri, sections: Set<Section>) {
        try {
            context.contentResolver.openOutputStream(uri)?.use { outputStream ->
                outputStream.write(settingsJson(context, sections).toByteArray())
            }
        } catch (e: Exception) {
            exportFailed(context, e)
        }
    }

    fun exportSettings(context: Context, file: File, sections: Set<Section>) {
        try {
            file.writeText(settingsJson(context, sections))
        } catch (e: Exception) {
            exportFailed(context, e)
        }
    }

    fun readSettings(context: Context, uri: Uri): AppSettings? {
        return try {
            val json = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                inputStream.bufferedReader().readText()
            } ?: return null

            parseSettings(context, json)
        } catch (e: Exception) {
            importFailed(context, e)
            null
        }
    }

    fun readSettings(context: Context, file: File): AppSettings? {
        return try {
            parseSettings(context, file.readText())
        } catch (e: Exception) {
            importFailed(context, e)
            null
        }
    }

    private fun settingsJson(context: Context, sections: Set<Section>): String {
        val prefs = context.getPreferences()
        val export = AppSettings(
            app = LEGACY_APP_ID,
            fork = BuildConfig.APPLICATION_ID,
            version = BuildConfig.VERSION_NAME,
            history = if (Section.HISTORY in sections) {
                HistoryUtils(context).getHistory()
            } else {
                null
            },
            apps = if (Section.APPS in sections) prefs.getSelectedApps() else null,
            blockedApps = if (Section.APPS in sections) prefs.getBlockedApps() else null,
            dnsHosts = if (Section.DNS_RULES in sections) {
                HostsUtils.load(context).map { it.toLine() }
            } else {
                null
            },
            filterLists = if (Section.DNS_RULES in sections) DnsListUtils.getLists(context) else null,
            proxies = if (Section.PROXIES in sections) {
                ProxyUtils.getProfiles(context).map {
                    ProxyRoute(it.copy(password = ""), ProxyUtils.getApps(prefs, it.id))
                }
            } else {
                null
            },
            domainLists = if (Section.DOMAIN_LISTS in sections) {
                DomainListUtils.getAllLists(context)
            } else {
                null
            },
            settings = if (Section.SETTINGS in sections) {
                prefs.all.filterKeys { it !in separatePreferenceKeys && !isProxyAppsKey(it) }
            } else {
                null
            }
        )
        return Gson().toJson(export)
    }

    /** Files of this fork and of the original ByeByeDPI are accepted. */
    internal fun isAcceptedApp(app: String?, ownId: String): Boolean = app == ownId || app == LEGACY_APP_ID

    private fun parseSettings(context: Context, json: String): AppSettings? {
        val settings = Gson().fromJson(json, AppSettings::class.java)
        if (isAcceptedApp(settings?.app, BuildConfig.APPLICATION_ID)) return settings

        Toast.makeText(context, R.string.import_failed, Toast.LENGTH_LONG).show()
        return null
    }

    private fun exportFailed(context: Context, exception: Exception) {
        Log.e(TAG, "Failed to export settings", exception)
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, R.string.export_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun importFailed(context: Context, exception: Exception) {
        Log.e(TAG, "Failed to read settings", exception)
        Toast.makeText(context, R.string.import_failed, Toast.LENGTH_SHORT).show()
    }

    fun getAvailableSections(settings: AppSettings): Set<Section> = buildSet {
        if (settings.settings != null) add(Section.SETTINGS)
        if (settings.history != null) add(Section.HISTORY)
        if (settings.apps != null || settings.blockedApps != null) add(Section.APPS)
        if (settings.dnsHosts != null || settings.filterLists != null) add(Section.DNS_RULES)
        if (settings.proxies != null) add(Section.PROXIES)
        if (settings.domainLists != null) add(Section.DOMAIN_LISTS)
    }

    fun importSettings(
        context: Context,
        import: AppSettings,
        sections: Set<Section>,
        onRestart: () -> Unit
    ) {
        try {
            val prefs = context.getPreferences()

            if (Section.SETTINGS in sections && import.settings != null) {
                prefs.edit(commit = true) {
                    // A file from the original app knows nothing about this fork's settings: keep them
                    val fromOriginal = import.fork == null
                    prefs.all.keys
                        .filter { it !in separatePreferenceKeys && !isProxyAppsKey(it) }
                        .filter { !(fromOriginal && it in forkPreferenceKeys) }
                        .forEach { remove(it) }

                    import.settings
                        .filterKeys { it !in separatePreferenceKeys && !isProxyAppsKey(it) }
                        .forEach { (key, value) ->
                            when (value) {
                                is Int -> putInt(key, value)
                                is Boolean -> putBoolean(key, value)
                                is String -> putString(key, value)
                                is Float -> putFloat(key, value)
                                is Long -> putLong(key, value)
                                is Double -> {
                                    when (value) {
                                        value.toInt().toDouble() -> {
                                            putInt(key, value.toInt())
                                        }
                                        value.toLong().toDouble() -> {
                                            putLong(key, value.toLong())
                                        }
                                        else -> {
                                            putFloat(key, value.toFloat())
                                        }
                                    }
                                }
                                is Collection<*> -> {
                                    if (value.all { it is String }) {
                                        @Suppress("UNCHECKED_CAST")
                                        putStringSet(key, (value as Collection<String>).toSet())
                                    }
                                }
                            }
                        }
                }
            }

            if (Section.APPS in sections) {
                prefs.edit(commit = true) {
                    import.apps?.let { putStringSet("selected_apps", it.toSet()) }
                    import.blockedApps?.let { putStringSet("blocked_apps", it.toSet()) }
                }
            }

            if (Section.DNS_RULES in sections) {
                import.dnsHosts?.let { lines ->
                    HostsUtils.save(context, lines.mapNotNull { HostEntry.parseLine(it) })
                }
                import.filterLists?.let { lists ->
                    // List contents are not part of a backup, they are downloaded again
                    DnsListUtils.saveLists(
                        context,
                        lists.map { it.copy(updatedAt = 0L, count = 0, etag = null, error = null) }
                    )
                }
            }

            if (Section.PROXIES in sections && import.proxies != null) {
                importProxies(context, prefs, import.proxies)
            }

            if (Section.HISTORY in sections && import.history != null) {
                HistoryUtils(context).saveHistory(import.history)
            }

            if (Section.DOMAIN_LISTS in sections && import.domainLists != null) {
                val normalized = import.domainLists.map {
                    if (it.isBuiltIn) {
                        it.copy(
                            isModified = it.isModified,
                            isDeleted = it.isDeleted
                        )
                    } else {
                        it.copy(
                            isModified = false,
                            isDeleted = false
                        )
                    }
                }

                DomainListUtils.saveLists(context, normalized)
            }

            if (Section.SETTINGS in sections) {
                val newLang = prefs.getString("language", "system") ?: "system"
                val newTheme = prefs.getString("app_theme", "system") ?: "system"
                setLang(newLang)
                setTheme(newTheme)
            }

            Handler(Looper.getMainLooper()).post {
                onRestart()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to import settings", e)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, R.string.import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Replaces the proxy profiles. A password is kept when the same profile exists here, files never carry one. */
    private fun importProxies(context: Context, prefs: android.content.SharedPreferences, routes: List<ProxyRoute>) {
        val current = ProxyUtils.getProfiles(context).associateBy { it.id }
        ProxyUtils.saveProfiles(
            context,
            routes.map { route -> route.proxy.copy(password = current[route.proxy.id]?.password.orEmpty()) }
        )
        prefs.edit(commit = true) {
            prefs.all.keys.filter { isProxyAppsKey(it) }.forEach { remove(it) }
            routes.forEach { putStringSet(ProxyUtils.appsKey(it.proxy.id), it.apps.toSet()) }
        }
    }

    fun resetSettings(context: Context, onRestart: () -> Unit) {
        try {
            val prefs = context.getPreferences()

            prefs.edit(commit = true) {
                clear()
            }

            HistoryUtils(context).saveHistory(emptyList())
            DomainListUtils.resetLists(context)
            DnsListUtils.resetToDefaults(context)
            HostsUtils.save(context, emptyList())
            ThemeUtils.clearBackground(context)
            DnsUpdateScheduler.schedule(context)

            setLang("system")
            setTheme("system")

            Handler(Looper.getMainLooper()).post {
                onRestart()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to reset settings", e)
            Handler(Looper.getMainLooper()).post {
                Toast.makeText(context, "Failed to reset settings", Toast.LENGTH_SHORT).show()
            }
        }
    }
}
