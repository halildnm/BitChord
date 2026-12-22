package com.music.bitchord.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import com.music.bitchord.MainActivity
import com.music.bitchord.R
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Deep-link relay for [QuickDiscoverWidget] taps (D4).
 * Consumed from [MainActivity.onCreate] and [MainActivity.onNewIntent].
 */
object QuickLaunchDeepLink {

    const val EXTRA_QUICK_LAUNCH = "com.music.bitchord.EXTRA_QUICK_LAUNCH"

    enum class Target {
        CLIP_DISCOVER,
        NIGHT_MODE,
    }

    private val _pending = MutableStateFlow<Target?>(null)
    val pending: StateFlow<Target?> = _pending.asStateFlow()

    fun consume(intent: Intent?) {
        val raw = intent?.getStringExtra(EXTRA_QUICK_LAUNCH) ?: return
        intent.removeExtra(EXTRA_QUICK_LAUNCH)
        val parsed = runCatching { Target.valueOf(raw) }.getOrNull() ?: return
        _pending.value = parsed
    }

    fun clear() {
        _pending.value = null
    }
}

/**
 * Compact 4x1 home-screen shortcut widget launching Quick Clip Discover or
 * Night Mode Smart Playlist with a single tap (D4).
 */
class QuickDiscoverWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        val views = buildViews(context)
        appWidgetIds.forEach { id ->
            runCatching { appWidgetManager.updateAppWidget(id, views) }
        }
    }

    companion object {
        private const val REQ_CLIP_DISCOVER = 9101
        private const val REQ_NIGHT_MODE = 9102

        private fun buildViews(context: Context): RemoteViews {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_discover)
            views.setOnClickPendingIntent(
                R.id.widget_quick_clip_btn,
                launchPendingIntent(context, QuickLaunchDeepLink.Target.CLIP_DISCOVER, REQ_CLIP_DISCOVER),
            )
            views.setOnClickPendingIntent(
                R.id.widget_quick_night_btn,
                launchPendingIntent(context, QuickLaunchDeepLink.Target.NIGHT_MODE, REQ_NIGHT_MODE),
            )
            return views
        }

        private fun launchPendingIntent(
            context: Context,
            target: QuickLaunchDeepLink.Target,
            requestCode: Int,
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_MAIN
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                putExtra(QuickLaunchDeepLink.EXTRA_QUICK_LAUNCH, target.name)
            }
            return PendingIntent.getActivity(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }
    }
}
