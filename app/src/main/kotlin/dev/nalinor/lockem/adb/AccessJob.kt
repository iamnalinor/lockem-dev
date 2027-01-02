package dev.nalinor.lockem.adb

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import dev.nalinor.lockem.daemon.AccessProblem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Starts the daemon when nobody opens Lockem: after a reboot and after an update. Android keeps the
 * job until there is Wi-Fi, and keeps the process awake while the job runs.
 */
class AccessJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var work: Job? = null

    override fun onStartJob(parameters: JobParameters): Boolean {
        val keeper = AdbAccess.current?.keeper ?: return false
        work =
            scope.launch {
                keeper.settle()
                // Other reasons need the person: trying again would only show them Android's question.
                jobFinished(parameters, keeper.problem.value in PASSING)
            }
        return true
    }

    /** Wi-Fi is gone. Android starts the job again when it is back. */
    override fun onStopJob(parameters: JobParameters): Boolean {
        work?.cancel()
        return true
    }

    companion object {
        private val PASSING =
            setOf(AccessProblem.NO_WIFI, AccessProblem.CONNECTION_LOST, AccessProblem.DAEMON_FAILED)
        private const val ID = 1

        internal fun schedule(context: Context) {
            context.getSystemService(JobScheduler::class.java).schedule(
                JobInfo
                    .Builder(ID, ComponentName(context, AccessJob::class.java))
                    .setRequiredNetwork(AdbAccess.wifi())
                    .build(),
            )
        }
    }
}

/** The daemon does not survive a reboot, and after an update the old one has to be replaced. */
class StartReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        if (intent.action in STARTS) AccessJob.schedule(context)
    }

    private companion object {
        val STARTS = setOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)
    }
}
