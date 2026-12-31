package com.user

import android.app.Application
import android.os.Build
import android.os.StrictMode
import android.util.Log
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.user.data.ChatDatabase
import com.user.data.LegacyCredentials
import com.user.data.PrefsManager
import com.user.repository.ChatRepository
import com.user.service.InterventionPollService
import com.user.service.OrchestratorApiClient
import com.user.service.ProviderStatusWorker
import com.user.service.RoomMaintenanceWorker
import com.user.service.StatusMonitorWorker
import com.user.service.Transport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

class ClawMobileApplication : Application() {

    override fun onCreate() {
        super.onCreate()
        enableDebugStrictMode()
        LegacyCredentials.move(this)
        CoroutineScope(Dispatchers.IO).launch {
            // Tried again at the next start.
            runCatching { LegacyCredentials.clearDatabaseCopy(database) }
                .onFailure { Log.w("ClawMobile", "Old GitHub token row not removed: ${it.javaClass.simpleName}") }
        }
        Transport.unencryptedAllowed = { it in prefsManager.unencryptedOrigins }
        PDFBoxResourceLoader.init(this)
        // Installations before the approval feature was removed still have its job.
        WorkManager.getInstance(this).cancelUniqueWork("permission_poll")
        scheduleInterventionPolling()
        scheduleProviderStatusRefresh()
        scheduleStatusMonitor()
        scheduleRoomMaintenance()
    }

    private fun enableDebugStrictMode() {
        if (!BuildConfig.DEBUG) return
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectAll()
                .penaltyLog()
                .build()
        )
        val vmPolicyBuilder = StrictMode.VmPolicy.Builder()
            .detectLeakedSqlLiteObjects()
            .penaltyLog()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vmPolicyBuilder.detectCredentialProtectedWhileLocked()
        }
        StrictMode.setVmPolicy(vmPolicyBuilder.build())
    }

    private fun scheduleInterventionPolling() {
        val request = PeriodicWorkRequestBuilder<InterventionPollService>(
            15, TimeUnit.MINUTES
        ).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            InterventionPollService.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    val database by lazy { ChatDatabase.getDatabase(this) }
    val prefsManager by lazy { PrefsManager(this) }

    /** Null until an Orchestrator address and key are saved. */
    fun orchestratorClient(): OrchestratorApiClient? =
        if (prefsManager.isOrchestratorConfigured()) OrchestratorApiClient(prefsManager) else null

    // DAO instances for use in activities
    val chatDao by lazy { database.chatDao() }
    val noteDao by lazy { database.noteDao() }
    val providerStatusDao by lazy { database.providerStatusDao() }
    val gatewaySessionDao by lazy { database.gatewaySessionDao() }

    private fun scheduleProviderStatusRefresh() {
        val request = PeriodicWorkRequestBuilder<ProviderStatusWorker>(
            30, TimeUnit.MINUTES
        ).setConstraints(
            androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()
        ).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            ProviderStatusWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun scheduleStatusMonitor() {
        val request = PeriodicWorkRequestBuilder<StatusMonitorWorker>(
            30, TimeUnit.MINUTES
        ).setConstraints(
            androidx.work.Constraints.Builder()
                .setRequiredNetworkType(androidx.work.NetworkType.CONNECTED)
                .build()
        ).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            StatusMonitorWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    private fun scheduleRoomMaintenance() {
        val request = PeriodicWorkRequestBuilder<RoomMaintenanceWorker>(
            24, TimeUnit.HOURS
        ).build()
        WorkManager.getInstance(this).enqueueUniquePeriodicWork(
            RoomMaintenanceWorker.WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    val repository by lazy {
        ChatRepository(chatDao)
    }
}
