package com.tinykey.companion

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class TinyKeyNotificationListener : NotificationListenerService() {

    companion object {
        @Volatile
        var instance: TinyKeyNotificationListener? = null
            private set

        fun isPermissionGranted(context: Context): Boolean {
            val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
            val cn = ComponentName(context, TinyKeyNotificationListener::class.java).flattenToString()
            return flat.contains(cn)
        }

        fun syncActiveSelected(context: Context) {
            instance?.pushCurrentNotifications()
        }
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        pushCurrentNotifications()
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        pushCurrentNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        pushCurrentNotifications()
    }

    fun pushCurrentNotifications() {
        val app = application as? TinyKeyApplication ?: return
        val selectedPkgs = app.getSelectedNotifPackages()
        if (selectedPkgs.isEmpty()) {
            app.pushNotificationsToTinyKey(emptyList())
            return
        }
        val active = try {
            activeNotifications ?: emptyArray()
        } catch (_: Exception) {
            emptyArray()
        }
        val pm = packageManager
        val list = active
            .filter { sbn ->
                sbn.packageName in selectedPkgs &&
                    (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY) == 0
            }
            .sortedByDescending { it.postTime }
            .take(8)
            .map { sbn ->
                val extras = sbn.notification.extras
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
                val body = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim().orEmpty()
                val appLabel = runCatching {
                    val info = pm.getApplicationInfo(sbn.packageName, 0)
                    pm.getApplicationLabel(info).toString()
                }.getOrElse { sbn.packageName.substringAfterLast('.') }
                NotifEntry(
                    app = appLabel.take(12),
                    title = title.ifBlank { appLabel }.take(24),
                    body = body.ifBlank { title }.take(80),
                    pkg = sbn.packageName
                )
            }
        app.pushNotificationsToTinyKey(list)
    }
}
