package dev.southstar21.droidtosh.update

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import dev.southstar21.droidtosh.R
import dev.southstar21.droidtosh.ui.MainActivity
import dev.southstar21.droidtosh.ui.Page

/**
 * Tells the user that a background check found a new version. Each version is announced once; tapping
 * the notification opens Settings, where Install is.
 */
object UpdateNotification {
    private const val CHANNEL_ID = "updates"
    private const val NOTIFICATION_ID = 41
    private const val CONFIRM_REQUEST = 42
    private const val PREFERENCES = "droidtosh_updates"
    private const val NOTIFIED_KEY = "notified_version"

    /** Posts the notification for [version] unless it was already shown for that version. */
    fun announce(context: Context, version: String) {
        val preferences = context.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)
        if (preferences.getString(NOTIFIED_KEY, null) == version) return
        val open = PendingIntent.getActivity(
            context,
            NOTIFICATION_ID,
            MainActivity.intent(context, Page.Settings),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val posted = post(
            context,
            context.getString(R.string.update_notification_title, version),
            context.getString(R.string.update_notification_text),
            open,
        )
        if (posted) preferences.edit().putString(NOTIFIED_KEY, version).apply()
    }

    /** Carries Android's install [prompt] when it can't be opened from the background. */
    fun confirm(context: Context, version: String, prompt: Intent) {
        val open = PendingIntent.getActivity(
            context,
            CONFIRM_REQUEST,
            prompt,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        post(
            context,
            context.getString(R.string.update_confirm_title, version),
            context.getString(R.string.update_confirm_text),
            open,
        )
    }

    private fun post(context: Context, title: String, text: String, open: PendingIntent): Boolean {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.update_channel), NotificationManager.IMPORTANCE_DEFAULT)
        )
        val notification = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_brand_glyph)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        return true
    }

    /** Takes the notification down once the update is installing or gone. */
    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }
}
