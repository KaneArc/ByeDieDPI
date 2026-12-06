package io.github.romanvht.byedpi.fragments

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.utility.DnsUpdateScheduler
import io.github.romanvht.byedpi.utility.findPreferenceNotNull
import io.github.romanvht.byedpi.utility.getDnsServers
import io.github.romanvht.byedpi.utility.setEditTestPreferenceListenerInt
import io.github.romanvht.byedpi.utility.sharedPreferences

class DnsSettingsFragment : PreferenceFragmentCompat() {
    private val preferenceListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key?.startsWith("dns_") == true) DnsUpdateScheduler.schedule(requireContext().applicationContext)
            updateSummaries()
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.dns_settings, rootKey)
        setEditTestPreferenceListenerInt("dns_timeout", 500, 30_000)
        setEditTestPreferenceListenerInt("dns_update_interval", 1, 365)
        updateSummaries()
    }

    override fun onResume() {
        super.onResume()
        sharedPreferences?.registerOnSharedPreferenceChangeListener(preferenceListener)
        updateSummaries()
    }

    override fun onPause() {
        super.onPause()
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(preferenceListener)
    }

    private fun updateSummaries() {
        val servers = sharedPreferences?.getDnsServers().orEmpty().filter { it.enabled }
        val editor = findPreferenceNotNull<Preference>("dns_servers_editor")
        editor.summary = servers.firstOrNull()?.let {
            getString(R.string.dns_servers_summary, it.describe(), servers.size - 1)
        } ?: getString(R.string.dns_servers_none)
    }
}
