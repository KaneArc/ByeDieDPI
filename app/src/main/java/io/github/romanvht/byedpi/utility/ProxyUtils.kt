package io.github.romanvht.byedpi.utility

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import io.github.romanvht.byedpi.data.ProxyRoute
import io.github.romanvht.byedpi.data.UpstreamProxy
import java.io.File

/** Storage of upstream proxy profiles. Profiles are kept in the app private files directory. */
object ProxyUtils {
    private val gson = Gson()

    private fun file(context: Context) = File(context.filesDir, "proxies.json")

    fun appsKey(id: String) = UpstreamProxy.APPS_KEY_PREFIX + id

    /** Profiles with their passwords decrypted. A password that can not be decrypted comes back empty. */
    @Synchronized
    fun getProfiles(context: Context): List<UpstreamProxy> {
        val file = file(context)
        if (!file.exists()) return emptyList()
        val stored = try {
            gson.fromJson<List<UpstreamProxy>>(file.readText(), object : TypeToken<List<UpstreamProxy>>() {}.type).orEmpty()
        } catch (_: Exception) {
            return emptyList()
        }
        val profiles = stored.map {
            it.copy(
                domains = it.domains.orEmpty(),
                username = it.username.orEmpty(),
                password = SecretStore.decrypt(it.password.orEmpty()).orEmpty(),
            )
        }
        // Passwords written by older versions are plain text: encrypt them now
        if (SecretStore.isSupported && stored.any { it.password.orEmpty().isNotEmpty() && !SecretStore.isEncrypted(it.password) }) {
            saveProfiles(context, profiles)
        }
        return profiles
    }

    /** Writes the profiles, passwords encrypted. */
    @Synchronized
    fun saveProfiles(context: Context, profiles: List<UpstreamProxy>) {
        val protected = profiles.map { it.copy(password = SecretStore.encrypt(it.password)) }
        DnsStorage.writeAtomic(file(context)) { it.writeText(gson.toJson(protected)) }
    }

    fun newId(): String = "p" + System.currentTimeMillis()

    fun upsert(context: Context, profile: UpstreamProxy) {
        val current = getProfiles(context)
        val index = current.indexOfFirst { it.id == profile.id }
        saveProfiles(context, if (index >= 0) current.toMutableList().also { it[index] = profile } else current + profile)
    }

    fun remove(context: Context, id: String) {
        saveProfiles(context, getProfiles(context).filterNot { it.id == id })
        context.getPreferences().edit { remove(appsKey(id)) }
    }

    fun getApps(preferences: SharedPreferences, id: String): List<String> =
        preferences.getStringSet(appsKey(id), emptySet())?.toList().orEmpty()

    /** Enabled profiles that have at least one app or domain. */
    fun getRoutes(context: Context, preferences: SharedPreferences): List<ProxyRoute> =
        getProfiles(context).filter { it.enabled }.mapNotNull { profile ->
            val apps = getApps(preferences, profile.id)
            if (apps.isEmpty() && profile.domains.isEmpty()) null else ProxyRoute(profile, apps)
        }
}
