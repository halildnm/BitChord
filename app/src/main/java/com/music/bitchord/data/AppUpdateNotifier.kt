package com.music.bitchord.data

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.music.bitchord.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/**
 * Background OTA update checker and notification relay for sideloaded builds.
 *
 * Schedules a low-cost periodic [WorkManager] check every 6 hours and a
 * foreground catch-up check (throttled to 30 min) so long-lived playback
 * sessions still hear about new GitHub Releases without restarting the app.
 *
 * On unmetered Wi-Fi, the verified APK is pre-downloaded into the app cache
 * before notifying, so tapping the notification opens BitChord straight onto
 * "Install Now". On cellular networks it notifies without spending data.
 */
object AppUpdateNotifier {

    private const val TAG = "AppUpdateNotifier"
    private const val PERIODIC_WORK = "bitchord_app_update_check"
    private const val PREFS = "bitchord_app_updates"
    private const val KEY_NOTIFIED_VERSION = "notified_version"
    private const val KEY_NOTIFIED_READY_VERSION = "notified_ready_version"
    private const val CHANNEL_ID = "app_updates"
    private const val NOTIFICATION_ID = 4201

    /** Intent extra attached to update notifications so tapping opens the update sheet. */
    const val EXTRA_OPEN_UPDATE = "com.music.bitchord.EXTRA_OPEN_UPDATE"

    private const val PERIOD_HOURS = 6L
    private const val FLEX_HOURS = 1L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var initialized = false

    /**
     * Call once from [com.music.bitchord.BitChordApplication.onCreate] on the
     * main thread (ProcessLifecycleOwner requires main-thread registration).
     */
    fun init(app: Application) {
        if (initialized) return
        initialized = true

        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    scope.launch {
                        AppUpdateChecker.checkIfStale(app)
                    }
                }
            },
        )

        scope.launch {
            schedulePeriodicCheck(app)
        }
    }

    /**
     * Handles a launch or [android.app.Activity.onNewIntent] triggered from an
     * update notification tap. Clears the extra so configuration changes do not
     * replay it.
     */
    fun consumeIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_OPEN_UPDATE, false) != true) return
        intent.removeExtra(EXTRA_OPEN_UPDATE)
        AppUpdateChecker.requestOpenDialog()
    }

    internal fun schedulePeriodicCheck(context: Context) {
        runCatching {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val request = PeriodicWorkRequestBuilder<AppUpdateCheckWorker>(
                PERIOD_HOURS,
                TimeUnit.HOURS,
                FLEX_HOURS,
                TimeUnit.HOURS,
            )
                .setConstraints(constraints)
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                PERIODIC_WORK,
                ExistingPeriodicWorkPolicy.KEEP,
                request,
            )
        }.onFailure { Log.w(TAG, "could not schedule periodic update check: ${it.message}") }
    }

    internal fun isUnmeteredNetwork(context: Context): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val network = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(network) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    internal fun shouldPostNotification(
        version: String,
        isReadyToInstall: Boolean,
        lastNotifiedVersion: String?,
        lastNotifiedReadyVersion: String?,
    ): Boolean {
        if (isReadyToInstall) return lastNotifiedReadyVersion != version
        return lastNotifiedVersion != version && lastNotifiedReadyVersion != version
    }

    fun notifyUpdate(
        context: Context,
        info: AppUpdateChecker.UpdateInfo,
        isReadyToInstall: Boolean,
    ) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val lastNotified = prefs.getString(KEY_NOTIFIED_VERSION, null)
        val lastReady = prefs.getString(KEY_NOTIFIED_READY_VERSION, null)
        if (!shouldPostNotification(info.version, isReadyToInstall, lastNotified, lastReady)) {
            return
        }

        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.app_updates_channel),
                NotificationManager.IMPORTANCE_DEFAULT,
            ),
        )

        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(context.packageName)
            ?.apply {
                putExtra(EXTRA_OPEN_UPDATE, true)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            } ?: return

        val pendingIntent = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = if (isReadyToInstall) {
            context.getString(R.string.update_notif_ready_title, info.version)
        } else {
            context.getString(R.string.update_notif_available_title, info.version)
        }
        val body = if (isReadyToInstall) {
            context.getString(R.string.update_notif_ready_text)
        } else {
            context.getString(R.string.update_notif_available_text)
        }

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_logo)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .build()

        val posted = runCatching { manager.notify(NOTIFICATION_ID, notification) }
            .onFailure { Log.w(TAG, "update notification not posted: ${it.message}") }
            .isSuccess
        if (posted) {
            prefs.edit().apply {
                putString(KEY_NOTIFIED_VERSION, info.version)
                if (isReadyToInstall) putString(KEY_NOTIFIED_READY_VERSION, info.version)
            }.apply()
        }
    }

    fun cancelNotification(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(NOTIFICATION_ID) }
    }
}

/**
 * Periodic background worker that checks GitHub Releases, pre-downloads and
 * verifies the APK on unmetered Wi-Fi, and posts a notification to the user.
 */
class AppUpdateCheckWorker(
    appContext: Context,
    params: WorkerParameters,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val info = AppUpdateChecker.check(applicationContext) ?: return Result.success()

        if (AppUpdateChecker.download.value is AppUpdateChecker.DownloadState.Ready) {
            AppUpdateNotifier.notifyUpdate(applicationContext, info, isReadyToInstall = true)
            return Result.success()
        }

        if (info.apkUrl != null && AppUpdateNotifier.isUnmeteredNetwork(applicationContext)) {
            AppUpdateChecker.downloadApk(applicationContext)
            val ready = AppUpdateChecker.download.value is AppUpdateChecker.DownloadState.Ready
            AppUpdateNotifier.notifyUpdate(applicationContext, info, isReadyToInstall = ready)
        } else {
            AppUpdateNotifier.notifyUpdate(applicationContext, info, isReadyToInstall = false)
        }
        return Result.success()
    }
}
