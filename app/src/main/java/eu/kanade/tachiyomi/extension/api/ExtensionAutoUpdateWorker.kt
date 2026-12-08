package eu.kanade.tachiyomi.extension.api

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkerParameters
import dev.zacsweers.metro.Inject
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit
import mihon.icons.materialsymbols.R as MaterialSymbolsR

/**
 * Fork: checks the stores for extension updates every few hours and installs the ones of the extensions the
 * user picked for auto-update ([SourcePreferences.autoUpdateExtensions]). Only scheduled while any are picked.
 */
class ExtensionAutoUpdateWorker(context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    @Inject private lateinit var extensionManager: ExtensionManager

    @Inject private lateinit var sourcePreferences: SourcePreferences

    init {
        context.metroGraph<AppGraph>().inject(this)
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val notification = applicationContext.notificationBuilder(Notifications.CHANNEL_EXTENSIONS_UPDATE) {
            setContentTitle("Updating extensions")
            setSmallIcon(MaterialSymbolsR.drawable.rounded_filled_extension)
            setOngoing(true)
            setShowWhen(false)
            setProgress(100, 100, true)
        }.build()
        return ForegroundInfo(
            Notifications.ID_EXTENSION_AUTO_UPDATE_PROGRESS,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }

    override suspend fun doWork(): Result {
        if (sourcePreferences.autoUpdateExtensions.get().isEmpty()) return Result.success()

        return try {
            extensionManager.checkForUpdates(
                awaitAutoUpdates = true,
                // Only shows a notification when there's something to install. Being in the foreground keeps the
                // process alive through the installs, and lets the installer start its own service where Android
                // allows that; where it doesn't, those installs fail and are left to the user.
                beforeAutoUpdates = { setForegroundSafely() },
            )
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Extension auto-update failed" }
            Result.failure()
        }
    }

    companion object {
        private const val WORK_NAME = "ExtensionAutoUpdate"

        private const val INTERVAL_HOURS = 6L

        /**
         * Keeps the periodic check scheduled exactly while any extension is picked for auto-update.
         */
        fun setupTask(context: Context, preferences: SourcePreferences, scope: CoroutineScope) {
            preferences.autoUpdateExtensions.changes()
                .map { it.isNotEmpty() }
                .distinctUntilChanged()
                .onEach { enabled -> schedule(context, enabled) }
                .launchIn(scope)
        }

        private fun schedule(context: Context, enabled: Boolean) {
            if (!enabled) {
                context.workManager.cancelUniqueWork(WORK_NAME)
                return
            }

            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<ExtensionAutoUpdateWorker>(
                INTERVAL_HOURS,
                TimeUnit.HOURS,
                30,
                TimeUnit.MINUTES,
            )
                .addTag(WORK_NAME)
                .setConstraints(constraints)
                .build()
            // KEEP: every process start comes through here, which mustn't push the next run back
            context.workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
