package dev.decibelle.app.audio

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional notification listener used purely as a *trigger*: whenever another app posts a media
 * (transport / MediaSession) notification, [onMediaActivity] fires so [DecibelleAudioService] can
 * run a fresh session scan. Notification contents are never stored or transmitted.
 */
class DecibelleNotificationListener : NotificationListenerService() {

    override fun onListenerConnected() {
        super.onListenerConnected()
        _isConnected.value = true
        // Pick up players that were already running before we connected.
        val active = try {
            activeNotifications
        } catch (e: RuntimeException) {
            // SecurityException if the listener was revoked in the meantime.
            null
        }
        active?.firstOrNull { isForeignMediaNotification(it) }?.let { dispatch(it.packageName) }
    }

    override fun onListenerDisconnected() {
        _isConnected.value = false
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null && isForeignMediaNotification(sbn)) dispatch(sbn.packageName)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        if (sbn != null && isForeignMediaNotification(sbn)) dispatch(sbn.packageName)
    }

    override fun onDestroy() {
        _isConnected.value = false
        super.onDestroy()
    }

    private fun isForeignMediaNotification(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return false
        val notification = sbn.notification ?: return false
        return try {
            notification.extras?.containsKey(Notification.EXTRA_MEDIA_SESSION) == true ||
                notification.category == Notification.CATEGORY_TRANSPORT
        } catch (e: RuntimeException) {
            // Bundle unparcelling issues from foreign notifications.
            false
        }
    }

    private fun dispatch(packageName: String?) {
        try {
            onMediaActivity?.invoke(packageName)
        } catch (e: RuntimeException) {
            Log.w(TAG, "Media activity hook failed", e)
        }
    }

    companion object {
        private const val TAG = "DecibelleNotifListener"

        private val _isConnected = MutableStateFlow(false)

        /** Whether the system currently has this listener bound. */
        val isConnected: StateFlow<Boolean> = _isConnected.asStateFlow()

        /**
         * Hook invoked (on the listener's main thread) with the package that posted or removed a
         * media notification. Set by [DecibelleAudioService] while it runs; clear it on destroy.
         */
        @Volatile
        var onMediaActivity: ((packageName: String?) -> Unit)? = null
    }
}
