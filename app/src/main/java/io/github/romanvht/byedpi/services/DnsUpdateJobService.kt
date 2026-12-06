package io.github.romanvht.byedpi.services

import android.app.job.JobParameters
import android.app.job.JobService
import android.util.Log
import io.github.romanvht.byedpi.utility.DnsListUtils
import kotlin.concurrent.thread

/** Periodic refresh of the DNS blocklists. Running engines pick up new files without a restart. */
class DnsUpdateJobService : JobService() {
    @Volatile
    private var worker: Thread? = null

    override fun onStartJob(params: JobParameters): Boolean {
        worker = thread(name = "DnsListUpdate") {
            var retry = false
            try {
                DnsListUtils.updateAll(applicationContext, force = false)
            } catch (e: Throwable) {
                Log.w(TAG, "List update failed", e)
                retry = true
            }
            jobFinished(params, retry)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        worker?.interrupt()
        return true
    }

    private companion object {
        const val TAG = "DnsUpdateJob"
    }
}
