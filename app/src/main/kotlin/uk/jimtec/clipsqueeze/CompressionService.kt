package uk.jimtec.clipsqueeze

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Runs the queue so compression continues with the screen off or the app closed.
 * The start intent carries the videos' URIs, which keeps read access alive after the
 * activity that received them is gone.
 */
class CompressionService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var worker: Job? = null
    private var running: Pair<String, Job>? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var lastNotified = -1
    private var latestStartId = 0
    private var timedOut = false
    private var failedByTimeout = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == ACTION_CANCEL_ALL) {
            CompressionQueue.cancelAll()
            if (worker?.isActive != true) stopSelf(startId)
            return START_NOT_STICKY
        }
        createChannels()
        val type = when {
            Build.VERSION.SDK_INT >= 35 -> ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROCESSING
            else -> ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        // Platform call on purpose: ServiceCompat masked mediaProcessing to 0 on Android 16, which the
        // system refuses with InvalidForegroundServiceTypeException.
        startForeground(NOTIFY_PROGRESS, progressNotification(null), type)
        // Checks isActive because a queue that fails at once is finished before launch even returns.
        if (worker?.isActive != true) worker = scope.launch { runQueue() }
        return START_NOT_STICKY
    }

    private suspend fun runQueue() {
        val lock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "clipsqueeze:compress")
        lock.acquire(6 * 60 * 60 * 1000L)
        wakeLock = lock
        CompressionQueue.cancelRunning = { id -> if (running?.first == id) running?.second?.cancel() }
        var saved = 0
        var failed = 0
        var skipped = 0
        try {
            while (true) {
                val job = CompressionQueue.next() ?: break
                when (process(job)) {
                    is JobState.Done -> saved++
                    is JobState.Failed -> failed++
                    is JobState.Skipped -> skipped++
                    else -> Unit
                }
            }
        } finally {
            CompressionQueue.cancelRunning = null
            if (lock.isHeld) lock.release()
            wakeLock = null
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        finishedNotification(saved, failed + failedByTimeout, skipped)
        // With the id, a start that is already on its way keeps the service alive to receive it.
        stopSelf(latestStartId)
    }

    private suspend fun process(job: CompressJob): JobState {
        CompressionQueue.set(job.id, JobState.Running(0f, 1))
        lastNotified = -1
        val task = scope.async {
            Compressor.compress(this@CompressionService, job.info, job.settings) { fraction, pass ->
                CompressionQueue.set(job.id, JobState.Running(fraction, pass))
                updateProgress(job, fraction)
            }
        }
        running = job.id to task
        val state = try {
            when (val outcome = task.await()) {
                is CompressOutcome.Saved -> JobState.Done(outcome.uri, outcome.bytes, outcome.overTarget, outcome.note)
                is CompressOutcome.NothingGained -> JobState.Skipped(outcome.reason)
            }
        } catch (_: CancellationException) {
            if (timedOut) JobState.Failed(TIMEOUT_MESSAGE) else JobState.Cancelled
        } catch (e: Exception) {
            Log.e("ClipSqueeze", "Compression failed", e)
            JobState.Failed(Compressor.describe(e, job.settings))
        }
        running = null
        CompressionQueue.set(job.id, state)
        return state
    }

    /** Android 15 ends media processing services after six hours. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        timedOut = true
        failedByTimeout = CompressionQueue.failQueued(TIMEOUT_MESSAGE)
        CompressionQueue.cancelAll()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        wakeLock?.takeIf { it.isHeld }?.release()
        CompressionQueue.cancelRunning = null
        super.onDestroy()
    }

    private fun updateProgress(job: CompressJob, fraction: Float) {
        val percent = (fraction * 100).toInt()
        if (percent == lastNotified) return
        lastNotified = percent
        if (!canNotify()) return
        getSystemService(NotificationManager::class.java)
            .notify(NOTIFY_PROGRESS, progressNotification(job.info.name to percent))
    }

    private fun canNotify() = Build.VERSION.SDK_INT < 33 ||
        ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun progressNotification(progress: Pair<String, Int>?) =
        NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(progress?.first ?: "Compressing")
            .setContentText(progress?.let { "${it.second}%" })
            .setProgress(100, progress?.second ?: 0, progress == null)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openApp())
            .addAction(
                0, "Cancel",
                PendingIntent.getService(
                    this, 1,
                    Intent(this, CompressionService::class.java).setAction(ACTION_CANCEL_ALL),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    private fun finishedNotification(saved: Int, failed: Int, skipped: Int) {
        if (!canNotify() || saved + failed + skipped == 0) return
        val title = when {
            saved + failed == 0 -> if (skipped == 1) "Video left as it is" else "$skipped videos left as they are"
            failed == 0 && saved == 1 -> "Video compressed"
            failed == 0 -> "$saved videos compressed"
            saved == 0 -> if (failed == 1) "Video couldn't be compressed" else "$failed videos couldn't be compressed"
            else -> "$saved compressed, $failed failed"
        }
        val notification = NotificationCompat.Builder(this, CHANNEL_DONE)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(if (saved > 0) "Saved to Movies/ClipSqueeze" else "Open ClipSqueeze to see why")
            .setAutoCancel(true)
            .setContentIntent(openApp())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIFY_DONE, notification)
    }

    private fun createChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_PROGRESS, "Compression progress", NotificationManager.IMPORTANCE_LOW),
        )
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_DONE, "Compression finished", NotificationManager.IMPORTANCE_DEFAULT),
        )
    }

    companion object {
        private const val ACTION_CANCEL_ALL = "uk.jimtec.clipsqueeze.CANCEL_ALL"
        private const val CHANNEL_PROGRESS = "progress"
        private const val CHANNEL_DONE = "done"
        private const val TIMEOUT_MESSAGE = "Android stops long jobs after six hours. Try again with fewer videos."
        private const val NOTIFY_PROGRESS = 1
        private const val NOTIFY_DONE = 2

        fun enqueue(context: Context, jobs: List<CompressJob>) {
            if (jobs.isEmpty()) return
            CompressionQueue.add(jobs)
            val uris = jobs.map { it.info.uri }
            try {
                ContextCompat.startForegroundService(context, startIntent(context, uris))
            } catch (_: SecurityException) {
                // Access to a video has gone, and one of those refuses the whole start. Leave it out:
                // it then fails with a message, and the others keep their access.
                val readable = uris.filter { uri ->
                    runCatching { context.contentResolver.openAssetFileDescriptor(uri, "r")?.close() }.isSuccess
                }
                try {
                    ContextCompat.startForegroundService(context, startIntent(context, readable))
                } catch (_: SecurityException) {
                    ContextCompat.startForegroundService(context, startIntent(context, emptyList()))
                }
            }
        }

        private fun startIntent(context: Context, uris: List<Uri>): Intent {
            val intent = Intent(context, CompressionService::class.java)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (uris.isNotEmpty()) {
                intent.clipData = ClipData.newRawUri("videos", uris.first()).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
            return intent
        }

        /** Clears exports left behind if the app was killed mid-compression. */
        fun cleanLeftovers(context: Context) {
            if (CompressionQueue.jobs.value.none { !it.finished }) {
                java.io.File(context.cacheDir, "exports").listFiles()?.forEach { it.delete() }
            }
        }
    }
}
