package eu.kanade.tachiyomi.data.transfer

import android.app.Notification
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.text.format.Formatter
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import dev.zacsweers.metro.Inject
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.backup.create.MANUAL_BACKUP_WORK_NAME
import eu.kanade.tachiyomi.data.backup.restore.RESTORE_WORK_NAME
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.isRunning
import eu.kanade.tachiyomi.util.system.notificationBuilder
import eu.kanade.tachiyomi.util.system.notify
import eu.kanade.tachiyomi.util.system.setForegroundSafely
import eu.kanade.tachiyomi.util.system.workManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.util.system.logcat

/** Exports or imports the "Move to new phone" file in the background, see [TransferArchive]. */
class TransferWorker(private val context: Context, workerParams: WorkerParameters) :
    CoroutineWorker(context, workerParams) {

    private val graph: AppGraph = context.metroGraph()

    @Inject private lateinit var exporter: TransferExporter

    @Inject private lateinit var importer: TransferImporter

    private val isImport = inputData.getBoolean(IS_IMPORT_KEY, false)
    private val title = if (isImport) "Importing from old phone" else "Exporting for new phone"
    private val progressId = if (isImport) Notifications.ID_RESTORE_PROGRESS else Notifications.ID_BACKUP_PROGRESS

    private var lastProgressTime = 0L
    private var lastStep: String? = null

    override suspend fun doWork(): Result {
        graph.inject(this)
        val uri = inputData.getString(URI_KEY)?.toUri() ?: return Result.failure()

        setForegroundSafely()

        return try {
            withContext(Dispatchers.IO) {
                if (isImport) import(uri) else export(uri)
            }
            Result.success()
        } catch (e: CancellationException) {
            showResult("$title was stopped", "Start it again to finish it.")
            throw e
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            showResult("$title failed", e.message ?: e.toString())
            Result.failure()
        } finally {
            context.cancelNotification(progressId)
        }
    }

    private suspend fun export(uri: Uri) {
        exporter.export(uri, inputData.getBoolean(INCLUDE_DOWNLOADS_KEY, false), ::showProgress)
        showResult("Export finished", "Copy the file to the new phone, then import it there.")
    }

    private suspend fun import(uri: Uri) {
        val problems = importer.import(uri, ::showProgress)
        if (problems.isEmpty()) {
            showResult("Import finished", "Everything from the file is on this phone now.")
        } else {
            showResult("Import finished with ${problems.size} problems", problems.take(8).joinToString("\n"))
        }
    }

    private fun showProgress(step: String, current: Long, total: Long) {
        val now = SystemClock.elapsedRealtime()
        if (step == lastStep && now - lastProgressTime < PROGRESS_INTERVAL_MS) return
        lastProgressTime = now
        lastStep = step
        context.notify(progressId, progressNotification(step, current, total))
    }

    private fun progressNotification(step: String?, current: Long, total: Long): Notification =
        context.notificationBuilder(Notifications.CHANNEL_BACKUP_RESTORE_PROGRESS) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(title)
            if (total > 0) {
                val sizes = listOf(current, total).joinToString(" / ") { Formatter.formatFileSize(context, it) }
                setContentText("$step · $sizes")
                setProgress(100, (current * 100 / total).toInt().coerceIn(0, 100), false)
            } else {
                setContentText(step)
                setProgress(0, 0, true)
            }
            setOngoing(true)
            setOnlyAlertOnce(true)
        }.build()

    private fun showResult(title: String, text: String) {
        context.notify(Notifications.ID_BACKUP_COMPLETE, Notifications.CHANNEL_BACKUP_RESTORE_COMPLETE) {
            setSmallIcon(R.drawable.ic_mihon)
            setContentTitle(title)
            setContentText(text)
            setStyle(NotificationCompat.BigTextStyle().bigText(text))
        }
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(
        progressId,
        progressNotification(null, 0, 0),
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0,
    )

    companion object {
        /** Whether a backup, restore or transfer is running already. */
        suspend fun isBusy(context: Context): Boolean =
            context.workManager.isRunning(MANUAL_BACKUP_WORK_NAME) || context.workManager.isRunning(RESTORE_WORK_NAME)

        fun startExport(context: Context, uri: Uri, includeDownloads: Boolean) =
            start(context, MANUAL_BACKUP_WORK_NAME, uri, isImport = false, includeDownloads = includeDownloads)

        fun startImport(context: Context, uri: Uri) =
            start(context, RESTORE_WORK_NAME, uri, isImport = true, includeDownloads = false)

        // Shares the name of the manual backup or restore, so the two never run at the same time
        private fun start(context: Context, name: String, uri: Uri, isImport: Boolean, includeDownloads: Boolean) {
            val request = OneTimeWorkRequestBuilder<TransferWorker>()
                .addTag(name)
                .setInputData(
                    workDataOf(
                        URI_KEY to uri.toString(),
                        IS_IMPORT_KEY to isImport,
                        INCLUDE_DOWNLOADS_KEY to includeDownloads,
                    ),
                )
                .build()
            context.workManager.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request)
        }
    }
}

private const val URI_KEY = "uri"
private const val IS_IMPORT_KEY = "is_import"
private const val INCLUDE_DOWNLOADS_KEY = "include_downloads"
private const val PROGRESS_INTERVAL_MS = 500L
