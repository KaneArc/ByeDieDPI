package io.github.romanvht.byedpi.fragments

import android.content.Intent
import android.content.SharedPreferences
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.core.content.edit
import androidx.preference.*
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.BuildConfig
import io.github.romanvht.byedpi.activities.TestActivity
import io.github.romanvht.byedpi.data.Mode
import io.github.romanvht.byedpi.data.PrivateDnsState
import io.github.romanvht.byedpi.utility.*
import androidx.core.net.toUri

class MainSettingsFragment : PreferenceFragmentCompat() {
    companion object {
        private val TAG: String = MainSettingsFragment::class.java.simpleName
    }

    private val preferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, _ ->
            updatePreferences()
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.main_settings, rootKey)

        setEditTextPreferenceListener("byedpi_proxy_ip") { checkIp(it) }
        setEditTestPreferenceListenerPort("byedpi_proxy_port")
        setEditTextPreferenceListener("dns_ip") { it.isBlank() || checkNotLocalIp(it) }

        findPreferenceNotNull<SwitchPreference>("dns_engine_enable")
            .setOnPreferenceChangeListener { _, newValue ->
                val context = requireContext().applicationContext
                // The change is stored after this callback returns, so the scheduler reads it a moment later
                view?.post {
                    DnsUpdateScheduler.schedule(context)
                    if (newValue == true) DnsUpdateScheduler.updateIfStale(context)
                }
                true
            }

        findPreferenceNotNull<ListPreference>("language")
            .setOnPreferenceChangeListener { _, newValue ->
                SettingsUtils.setLang(newValue as String)
                true
            }

        findPreferenceNotNull<ListPreference>("app_theme")
            .setOnPreferenceChangeListener { _, newValue ->
                SettingsUtils.setTheme(newValue as String)
                true
            }

        // Look: changes are applied by recreating the screen once the new value is stored
        for (key in listOf("app_theme_style", "app_accent", "app_background_dim")) {
            findPreferenceNotNull<Preference>(key).setOnPreferenceChangeListener { _, _ ->
                view?.post { activity?.recreate() }
                true
            }
        }

        findPreferenceNotNull<Preference>("app_background")
            .setOnPreferenceClickListener {
                showBackgroundDialog()
                true
            }

        setEditTestPreferenceListenerInt("tg_ws_port", 1024, 65535)
        setEditTestPreferenceListenerInt("tg_ws_pool", 0, 8)
        setEditTextPreferenceListener("tg_ws_dc_ips") { it.isBlank() || TgWsUtils.isValidDcIps(it) }

        findPreferenceNotNull<Preference>("tg_ws_connect").setOnPreferenceClickListener {
            openTelegramProxy()
            true
        }
        findPreferenceNotNull<Preference>("tg_ws_secret_reset").setOnPreferenceClickListener {
            AlertDialog.Builder(requireContext())
                .setMessage(R.string.tg_ws_secret_reset_confirm)
                .setPositiveButton(android.R.string.ok) { _, _ ->
                    TgWsUtils.regenerateSecret(requireContext().getPreferences())
                    Toast.makeText(requireContext(), R.string.tg_ws_secret_reset_done, Toast.LENGTH_LONG).show()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        findPreferenceNotNull<Preference>("proxy_test")
            .setOnPreferenceClickListener {
                val intent = Intent(context, TestActivity::class.java)
                startActivity(intent)
                true
            }

        findPreferenceNotNull<Preference>("battery_optimization")
            .setOnPreferenceClickListener {
                PermissionUtils.requestBatteryOptimization(requireContext())
                true
            }

        findPreferenceNotNull<Preference>("storage_access")
            .setOnPreferenceClickListener {
                PermissionUtils.requestStorageAccess(this)
                true
            }

        findPreferenceNotNull<Preference>("donate")
            .setOnPreferenceClickListener {
                showDonateDialog()
                true
            }

        findPreferenceNotNull<Preference>("dns_ip_picker")
            .setOnPreferenceClickListener {
                if (PrivateDnsUtils.getState(requireContext()) is PrivateDnsState.Configured) {
                    updatePreferences()
                    PrivateDnsUtils.openSettings(requireContext())
                } else {
                    showDnsDialog()
                }
                true
            }

        findPreferenceNotNull<Preference>("private_dns")
            .setOnPreferenceClickListener {
                PrivateDnsUtils.openSettings(requireContext())
                true
            }

        findPreferenceNotNull<Preference>("version").summary = BuildConfig.VERSION_NAME
        findPreferenceNotNull<Preference>("byedpi_version").summary = "0.17.3 (ba53229)"

        updatePreferences()
    }

    override fun onResume() {
        super.onResume()
        sharedPreferences?.registerOnSharedPreferenceChangeListener(preferenceListener)
        updatePreferences()
    }

    override fun onPause() {
        super.onPause()
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
    }

    private fun updatePreferences() {
        val cmdEnable = findPreferenceNotNull<SwitchPreference>("byedpi_enable_cmd_settings").isChecked
        val mode = findPreferenceNotNull<ListPreference>("byedpi_mode").value.let { Mode.fromString(it) }
        val dns = findPreferenceNotNull<Preference>("dns_ip_picker")
        val dnsEdit = findPreferenceNotNull<EditTextPreference>("dns_ip")
        val privateDns = findPreferenceNotNull<Preference>("private_dns")
        val privateDnsState = PrivateDnsUtils.getState(requireContext())
        val ipv6 = findPreferenceNotNull<SwitchPreference>("ipv6_enable")
        val proxy = findPreferenceNotNull<PreferenceCategory>("byedpi_proxy_category")

        val dnsCategory = findPreferenceNotNull<PreferenceCategory>("dns_filter_category")
        val dnsEngine = findPreferenceNotNull<SwitchPreference>("dns_engine_enable")
        val dnsSettings = findPreferenceNotNull<Preference>("dns_settings")
        val dnsFilterLists = findPreferenceNotNull<Preference>("dns_filter_lists")
        val dnsHosts = findPreferenceNotNull<Preference>("dns_hosts_editor")
        val blockedApps = findPreferenceNotNull<Preference>("blocked_apps")
        val proxyCategory = findPreferenceNotNull<PreferenceCategory>("proxy_category")
        val proxies = findPreferenceNotNull<Preference>("upstream_proxies")
        val wsMode = findPreferenceNotNull<ListPreference>("youtube_ws_mode")
        val wsWindow = findPreferenceNotNull<SwitchPreference>("youtube_ws_window")

        val applistType = findPreferenceNotNull<ListPreference>("applist_type")
        val selectedApps = findPreferenceNotNull<Preference>("selected_apps")
        val batteryOptimization = findPreferenceNotNull<Preference>("battery_optimization")
        val storageAccess = findPreferenceNotNull<Preference>("storage_access")

        val uiSettings = findPreferenceNotNull<Preference>("byedpi_ui_settings")
        val cmdSettings = findPreferenceNotNull<Preference>("byedpi_cmd_settings")
        val proxyTest = findPreferenceNotNull<Preference>("proxy_test")

        if (cmdEnable) {
            val (cmdIp, cmdPort) = sharedPreferences?.checkIpAndPortInCmd() ?: Pair(null, null)
            proxy.isVisible = cmdIp == null && cmdPort == null
        } else {
            proxy.isVisible = true
        }

        uiSettings.isEnabled = !cmdEnable
        cmdSettings.isEnabled = cmdEnable
        proxyTest.isEnabled = cmdEnable

        dns.summary = dnsSummary()
        dnsEdit.isVisible = false
        privateDns.summary = (privateDnsState as? PrivateDnsState.Configured)?.hostname
        privateDns.isVisible = mode == Mode.VPN && privateDnsState is PrivateDnsState.Configured

        val engineActive = dnsEngine.isChecked && privateDnsState !is PrivateDnsState.Configured
        dnsCategory.isVisible = mode == Mode.VPN
        dnsEngine.summary = getString(
            if (dnsEngine.isChecked && privateDnsState is PrivateDnsState.Configured) R.string.dns_engine_private_dns
            else R.string.dns_engine_summary
        )
        dnsSettings.isEnabled = dnsEngine.isChecked
        dnsFilterLists.isEnabled = dnsEngine.isChecked
        dnsHosts.isEnabled = dnsEngine.isChecked
        blockedApps.summary = getString(
            R.string.blocked_apps_summary,
            sharedPreferences?.getBlockedApps()?.size ?: 0
        )

        val background = findPreferenceNotNull<Preference>("app_background")
        val hasBackground = ThemeUtils.hasBackground(requireContext())
        background.summary = getString(if (hasBackground) R.string.theme_background_set else R.string.theme_background_none)
        findPreferenceNotNull<Preference>("app_background_dim").isEnabled = hasBackground

        findPreferenceNotNull<Preference>("tg_ws_connect").summary =
            getString(R.string.tg_ws_connect_summary, TgWsUtils.getPort(requireContext().getPreferences()))

        // Upstream proxies route through the VPN; domain rules also need the DNS engine
        proxyCategory.isVisible = mode == Mode.VPN
        proxies.summary = getString(R.string.proxy_summary, requireContext().getProxyProfileCount())

        // The window limit needs the DNS engine: it learns the googlevideo.com addresses from DNS answers
        wsWindow.isVisible = mode == Mode.VPN
        wsWindow.isEnabled = wsMode.value != "disabled" && engineActive
        wsWindow.summary = getString(
            if (engineActive) R.string.youtube_ws_window_summary else R.string.youtube_ws_window_needs_dns
        )

        when (mode) {
            Mode.VPN -> {
                // The DNS engine replaces the single DNS server of the VPN
                dns.isVisible = privateDnsState !is PrivateDnsState.Configured && !engineActive
                ipv6.isVisible = true
                blockedApps.isVisible = true

                when (applistType.value) {
                    "disable" -> {
                        applistType.isVisible = true
                        selectedApps.isVisible = false
                    }
                    "blacklist", "whitelist" -> {
                        applistType.isVisible = true
                        selectedApps.isVisible = true
                    }
                    else -> {
                        applistType.isVisible = true
                        selectedApps.isVisible = false
                        Log.w(TAG, "Unexpected applistType value: ${applistType.value}")
                    }
                }
            }

            Mode.Proxy -> {
                dns.isVisible = false
                ipv6.isVisible = false
                blockedApps.isVisible = false
                applistType.isVisible = false
                selectedApps.isVisible = false
            }
        }

        if (PermissionUtils.isBatteryOptimizationDisabled(requireContext())) {
            batteryOptimization.summary = getString(R.string.battery_optimization_disabled_summary)
        } else {
            batteryOptimization.summary = getString(R.string.battery_optimization_summary)
        }

        if (PermissionUtils.hasStorageAccess(requireContext())) {
            storageAccess.summary = getString(R.string.storage_access_allowed_summary)
        } else {
            storageAccess.summary = getString(R.string.storage_access_summary)
        }
    }

    private val dnsPresets: List<Pair<String, String>>
        get() = listOf(
            "" to getString(R.string.dns_system),
            "8.8.8.8" to getString(R.string.dns_google),
            "1.1.1.1" to getString(R.string.dns_cloudflare),
            "9.9.9.9" to getString(R.string.dns_quad9),
            "77.88.8.8" to getString(R.string.dns_yandex),
        )

    private fun dnsSummary(): String {
        val ip = sharedPreferences?.getStringNotNull("dns_ip", "1.1.1.1") ?: "1.1.1.1"
        val preset = dnsPresets.firstOrNull { it.first == ip } ?: return ip
        return if (preset.first.isBlank()) preset.second else "${preset.second} ($ip)"
    }

    private fun showDnsDialog() {
        val context = requireContext()
        val presets = dnsPresets

        val items = (presets.map { it.second } + getString(R.string.dns_custom)).toTypedArray()
        val dnsPref = findPreferenceNotNull<EditTextPreference>("dns_ip")

        AlertDialog.Builder(context)
            .setTitle(getString(R.string.dbs_ip_setting))
            .setItems(items) { _, which ->
                if (which < presets.size) {
                    sharedPreferences?.edit { putString("dns_ip", presets[which].first) }
                } else {
                    onDisplayPreferenceDialog(dnsPref)
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showDonateDialog() {
        val context = requireContext()

        val items = arrayOf(
            getString(R.string.donate_message),
            getString(R.string.donate_cloudtips),
            getString(R.string.donate_boosty),
            getString(R.string.donate_telegram_bot),
            getString(R.string.donate_thanks),
        )

        AlertDialog.Builder(context)
            .setTitle(getString(R.string.donate))
            .setItems(items) { _, which ->
                when (which) {
                    1 -> openUrl("https://pay.cloudtips.ru/p/92c754db")
                    2 -> openUrl("https://boosty.to/romanvht/donate")
                    3 -> openUrl("https://t.me/romanvht_donate_bot")
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun openUrl(url: String) {
        val intent = Intent(Intent.ACTION_VIEW, url.toUri())
        startActivity(intent)
    }

    private val pickBackground = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri == null) return@registerForActivityResult
        val context = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val saved = withContext(Dispatchers.IO) { ThemeUtils.saveBackground(context, uri) }
            if (saved) {
                activity?.recreate()
            } else {
                Toast.makeText(context, R.string.theme_background_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showBackgroundDialog() {
        val context = requireContext()
        val items = buildList {
            add(getString(R.string.theme_background_choose))
            if (ThemeUtils.hasBackground(context)) add(getString(R.string.theme_background_remove))
        }
        AlertDialog.Builder(context)
            .setTitle(R.string.theme_background)
            .setItems(items.toTypedArray()) { _, which ->
                if (which == 0) {
                    pickBackground.launch("image/*")
                } else {
                    ThemeUtils.clearBackground(context)
                    activity?.recreate()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Opens Telegram with the proxy link, or copies the link when no app handles it. */
    private fun openTelegramProxy() {
        val context = requireContext()
        val link = TgWsUtils.getLink(context.getPreferences())
        try {
            startActivity(Intent(Intent.ACTION_VIEW, link.toUri()))
        } catch (_: android.content.ActivityNotFoundException) {
            val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Telegram proxy", link))
            Toast.makeText(context, R.string.tg_ws_link_copied, Toast.LENGTH_LONG).show()
        }
    }
}
