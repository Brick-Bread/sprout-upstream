package me.zephrynis.sprout

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Keeps the app up to date by itself, if its build says where newer versions are. */
class UpdateJob : JobService() {
    /** By the job they run for. Both jobs can run at once. */
    private val running = mutableMapOf<Int, Fetcher>()

    override fun onStartJob(parameters: JobParameters): Boolean {
        if (!isOn) return false
        val fetcher = Fetcher()
        running[parameters.jobId] = fetcher
        thread(name = "update") {
            val outcome = Updater(applicationContext, BuildConfig.UPDATE_URL, fetcher).look(isAsked = false)
            // Runs again a little later, and then less and less often, until the app is no longer on the screen.
            if (!fetcher.isStopped) jobFinished(parameters, outcome == Updater.Outcome.WAITING)
        }
        return true
    }

    override fun onStopJob(parameters: JobParameters): Boolean {
        running.remove(parameters.jobId)?.stop()
        return true
    }

    companion object {
        private const val REGULAR = 2
        private const val SOON = 3
        private val INTERVAL_MS = TimeUnit.HOURS.toMillis(6)
        private val REST_MS = TimeUnit.HOURS.toMillis(1)

        /** So that it does not slow down the start of the app. */
        private val DELAY_MS = TimeUnit.SECONDS.toMillis(10)

        /** Whether this build updates itself. */
        val isOn get() = BuildConfig.UPDATE_URL.isNotEmpty()

        /** Has newer versions looked for from now on, and soon if that was a while ago. For every start of the app. */
        fun schedule(context: Context) = schedule(context, isOn)

        internal fun schedule(context: Context, isOn: Boolean) {
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (!isOn) {
                // The version before this one may have had an address.
                scheduler.cancel(REGULAR)
                scheduler.cancel(SOON)
                return
            }
            fun job(id: Int) = JobInfo.Builder(id, ComponentName(context, UpdateJob::class.java)).setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            // Scheduling it again would start the interval anew.
            if (scheduler.getPendingJob(REGULAR) == null) {
                scheduler.schedule(job(REGULAR).setPeriodic(INTERVAL_MS).setPersisted(true).build())
            }
            if (scheduler.getPendingJob(SOON) == null && Updater.sinceLastLook(context) !in 0..REST_MS) {
                scheduler.schedule(job(SOON).setMinimumLatency(DELAY_MS).build())
            }
        }

        /** Looks right now because someone asked, installs what there is, and says how it went. */
        fun checkNow(context: Context) {
            if (!isOn) return
            val app = context.applicationContext
            thread(name = "update") {
                val outcome = Updater(app, BuildConfig.UPDATE_URL).look(isAsked = true)
                val message = when (outcome) {
                    Updater.Outcome.UP_TO_DATE -> R.string.update_none
                    Updater.Outcome.UNREACHABLE -> R.string.update_unreachable
                    // Without it, Android asks for the permission next, and the receiver explains that.
                    Updater.Outcome.INSTALLING -> if (app.packageManager.canRequestPackageInstalls()) R.string.update_installing else return@thread
                    else -> R.string.update_failed
                }
                Handler(Looper.getMainLooper()).post { Toast.makeText(app, message, Toast.LENGTH_LONG).show() }
            }
        }
    }
}

/** Hears from Android how an installation goes on, and that the app was updated. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Updater.PROGRESS -> Updater.onProgress(context, intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> {
                Updater.tidyUp(context)
                // Android keeps the jobs of an app that it updates. This is for when it did not, or this build does not update itself.
                UpdateJob.schedule(context)
                if (Server.address(context) != null) InboxJob.schedule(context)
            }
        }
    }
}
