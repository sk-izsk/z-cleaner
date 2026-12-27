package com.zsk.zcleaner.widget

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.zsk.zcleaner.R
import com.zsk.zcleaner.Schedule
import com.zsk.zcleaner.graph
import com.zsk.zcleaner.ui.MainActivity
import com.zsk.zcleaner.ui.bytes
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

private const val CHANNEL = "clean"
private const val LOW = 5
private const val RULES = 6

fun openApp(context: Context, screen: String? = null): Intent =
    Intent(context, MainActivity::class.java).putExtra("open", screen)
        .setAction("open.$screen").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

/** Appended, not kept: a tap while the last run is just ending would be dropped, and its widget would wait forever. */
fun quickClean(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
    "quick", ExistingWorkPolicy.APPEND_OR_REPLACE,
    OneTimeWorkRequestBuilder<QuickClean>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
)

fun quickClose(context: Context) = WorkManager.getInstance(context).enqueueUniqueWork(
    "close", ExistingWorkPolicy.APPEND_OR_REPLACE,
    OneTimeWorkRequestBuilder<QuickClose>().setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST).build(),
)

fun schedule(context: Context, schedule: Schedule) {
    val work = WorkManager.getInstance(context)
    if (schedule == Schedule.OFF) work.cancelUniqueWork("schedule")
    else work.enqueueUniquePeriodicWork(
        "schedule", ExistingPeriodicWorkPolicy.UPDATE,
        PeriodicWorkRequestBuilder<Scheduled>(schedule.days, TimeUnit.DAYS)
            .setInitialDelay(schedule.days, TimeUnit.DAYS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build(),
    )
}

class QuickClean(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        if (!applicationContext.graph.hasFiles) return Result.failure()
        val freed = runInWidgets(applicationContext, Task.CLEAN) { applicationContext.graph.session.quickClean().freed }
        notify(applicationContext, if (freed > 0) "${bytes(freed)} back" else "Nothing to clean", null)
        return Result.success()
    }

    // Only called before Android 12, where quick work needs a visible notification.
    override suspend fun getForegroundInfo() = ForegroundInfo(2, note(applicationContext, "Cleaning", null))
}

/** Closing many apps can take longer than a tap on a widget may. */
class QuickClose(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val apps = applicationContext.graph.apps
        applicationContext.graph.ready.join()
        runInWidgets(applicationContext, Task.MEMORY) {
            val before = apps.memory().used
            if (applicationContext.graph.sandbox == null) apps.close(apps.running().filter { it.idle }.map { it.pkg })
            delay(1_000)
            (before - apps.memory().used).coerceAtLeast(0)
        }
        return Result.success()
    }

    override suspend fun getForegroundInfo() = ForegroundInfo(2, note(applicationContext, "Closing idle apps", null))
}

/** Runs four times a day, whether or not there is ADB. The heavy part runs once a day. */
fun keepWatch(context: Context) {
    WorkManager.getInstance(context).enqueueUniquePeriodicWork(
        "watch", ExistingPeriodicWorkPolicy.KEEP,
        PeriodicWorkRequestBuilder<Watching>(6, TimeUnit.HOURS)
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build(),
    )
}

class Watching(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        val settings = graph.store.settings.first()
        val free = android.os.StatFs(android.os.Environment.getDataDirectory().path).availableBytes
        val today = java.time.LocalDate.now().toEpochDay()
        if (settings.low > 0 && free < settings.low * 1_000_000_000 && settings.warned != today) {
            graph.store.update { it.copy(warned = today) }
            notify(applicationContext, "Only ${bytes(free)} free", "You asked to hear below ${settings.low} GB.", id = LOW, clean = graph.hasFiles)
        }
        if (!graph.hasFiles) return Result.success()
        graph.bin.deleteExpired()
        val moved = graph.watch.daily()
        if (moved.isNotEmpty())
            notify(applicationContext, "${bytes(moved.values.sum())} of old chat media in the bin", moved.keys.joinToString() + ". You can put it back for 30 days.", "bin", RULES)
        return Result.success()
    }
}

/** The Clean button on the low space warning. */
class CleanReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        NotificationManagerCompat.from(context).cancel(LOW)
        quickClean(context)
    }
}

class Scheduled(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val graph = applicationContext.graph
        if (!graph.hasFiles) return Result.success()
        graph.bin.deleteExpired()
        if (graph.store.settings.first().autoClean) {
            val freed = graph.session.quickClean().freed
            if (freed > 0) notify(applicationContext, "${bytes(freed)} back", "Cleaned caches, logs and leftovers.")
        } else {
            graph.session.quickLook()
            val safe = graph.store.settings.first().safeBytes
            if (safe >= 100_000_000) notify(applicationContext, "${bytes(safe)} can go", "Open z-cleaner to look through it.")
        }
        return Result.success()
    }
}

internal fun note(context: Context, title: String, text: String?, screen: String? = null, clean: Boolean = false) = NotificationCompat.Builder(context, CHANNEL)
    .also {
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Cleaning", NotificationManager.IMPORTANCE_LOW))
    }
    .setSmallIcon(R.drawable.ic_clean).setContentTitle(title).setContentText(text).setAutoCancel(true)
    .setContentIntent(PendingIntent.getActivity(context, 0, openApp(context, screen), PendingIntent.FLAG_IMMUTABLE))
    .also {
        if (clean) it.addAction(R.drawable.ic_clean, "Clean", PendingIntent.getBroadcast(context, 0, Intent(context, CleanReceiver::class.java), PendingIntent.FLAG_IMMUTABLE))
    }.build()

@android.annotation.SuppressLint("MissingPermission")
internal fun notify(context: Context, title: String, text: String?, screen: String? = null, id: Int = 1, clean: Boolean = false) {
    val manager = NotificationManagerCompat.from(context)
    if (manager.areNotificationsEnabled()) manager.notify(id, note(context, title, text, screen, clean))
}
