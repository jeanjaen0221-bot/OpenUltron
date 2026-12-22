package com.ultron.phone

import android.app.Notification
import android.service.notification.NotificationListenerService

/** No passive notification storage or network access: read only on explicit request. */
class UltronNotifications : NotificationListenerService() {
    companion object { @Volatile var instance: UltronNotifications? = null }
    override fun onListenerConnected() { instance = this }
    override fun onListenerDisconnected() { if (instance === this) instance = null }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    fun summary(): String {
        val items = activeNotifications.orEmpty().filter {
            it.packageName != packageName &&
            !it.isOngoing &&
            (it.notification.visibility != Notification.VISIBILITY_SECRET)
        }.sortedByDescending { it.postTime }.take(8)
        return if (items.isEmpty()) "Aucune notification récente." else items.joinToString("\n") {
            val label = try { packageManager.getApplicationLabel(packageManager.getApplicationInfo(it.packageName, 0)).toString() } catch (_: Exception) { it.packageName }
            val title = it.notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.take(100).orEmpty()
            // No notification body, especially one-time codes, is retained or exported.
            "$label : $title"
        }
    }
}