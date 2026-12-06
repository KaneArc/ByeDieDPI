package io.github.romanvht.byedpi.utility

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import io.github.romanvht.byedpi.services.DnsUpdateJobService
import kotlin.concurrent.thread

object DnsUpdateScheduler {
    private const val JOB_ID = 4101

    /** Schedules or cancels the periodic update according to the settings. */
    fun schedule(context: Context) {
        val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as JobScheduler
        val prefs = context.getPreferences()
        val enabled = prefs.getBoolean("dns_engine_enable", false) &&
                prefs.getBoolean("dns_filter_enable", true) &&
                prefs.getBoolean("dns_auto_update", true)

        if (!enabled) {
            scheduler.cancel(JOB_ID)
            return
        }

        val days = prefs.getIntStringNotNull("dns_update_interval", 7).coerceAtLeast(1)
        val job = JobInfo.Builder(JOB_ID, ComponentName(context, DnsUpdateJobService::class.java))
            .setPeriodic(days * 24L * 3600_000L)
            .setRequiredNetworkType(
                if (prefs.getBoolean("dns_update_unmetered", false)) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
            )
            .setPersisted(true)
            .build()
        scheduler.schedule(job)
    }

    /** Downloads missing or outdated lists right away, in the background. */
    fun updateIfStale(context: Context) {
        val app = context.applicationContext
        val prefs = app.getPreferences()
        if (!prefs.getBoolean("dns_engine_enable", false) || !prefs.getBoolean("dns_filter_enable", true)) return
        thread(name = "DnsListUpdate") {
            try {
                if (DnsListUtils.isStale(app)) DnsListUtils.updateAll(app, force = false)
            } catch (_: Exception) {
            }
        }
    }
}
