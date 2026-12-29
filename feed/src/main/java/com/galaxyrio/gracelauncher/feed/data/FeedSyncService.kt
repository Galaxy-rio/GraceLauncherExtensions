package com.galaxyrio.gracelauncher.feed.data

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class FeedSyncService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        // An automatic sync may only use the network chosen by JobScheduler.
        val network = params.network ?: return false
        running[params.jobId] = scope.launch {
            try {
                FeedRepository(applicationContext, network).sync(params.jobId.toLong())
            } catch (_: Exception) {
                // Failure is reflected in the account. The next period will retry.
            } finally {
                if (isActive) {
                    running.remove(params.jobId)
                    jobFinished(params, false)
                }
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal fun schedule(context: Context, account: FeedAccount) {
            val scheduler = checkNotNull(context.getSystemService(JobScheduler::class.java))
            val id = account.id.toInt()
            if (account.intervalMinutes == 0) {
                scheduler.cancel(id)
                return
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            if (account.wifiOnly) request.addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            val info = JobInfo.Builder(id, ComponentName(context, FeedSyncService::class.java))
                .setPersisted(true)
                .setPeriodic(TimeUnit.MINUTES.toMillis(account.intervalMinutes.toLong()))
                .setRequiresCharging(account.chargingOnly)
                .setRequiredNetwork(request.build())
                .build()
            if (scheduler.schedule(info) != JobScheduler.RESULT_SUCCESS) throw FeedException("storage")
        }

        internal fun cancel(context: Context, id: Long) =
            context.getSystemService(JobScheduler::class.java)?.cancel(id.toInt())
    }
}
