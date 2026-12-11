package io.github.andrewhnn.foldsync.handoff

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.andrewhnn.foldsync.R
import io.github.andrewhnn.foldsync.notif.NotifBridge
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.UUID

/** The current offer and request live only in memory. All entry points run on the main thread. */
internal object MacHandoffInbox {
    const val EXTRA_OFFER = "offer"
    private const val CHANNEL = "mac_handoff"
    private const val NOTIFICATION = 28
    private const val OFFER_TIMEOUT_MS = 70_000L
    private const val REQUEST_TIMEOUT_MS = 5_000L

    private data class Request(val id: UUID, val reply: CompletableDeferred<MacHandoffMessages.Target?>)
    private val current = MutableStateFlow<MacHandoffMessages.Offer?>(null)
    val offer = current.asStateFlow()
    private val handler = Handler(Looper.getMainLooper())
    private var expiresAt = 0L
    private var expiry: Runnable? = null
    private var pending: Request? = null
    private var icon: Bitmap? = null
    private var knownIcon: String? = null
    private var shortcutInitialized = false

    fun receiveOffer(context: Context, body: JSONObject) {
        if (NotifBridge.sink?.macSubscribed != true) return
        val next = MacHandoffMessages.offer(body)
        if (next == null) {
            if (body.length() == 0) clear(context)
            return
        }
        val changed = current.value?.id != next.id || SystemClock.elapsedRealtime() >= expiresAt
        if (changed) finishRequest()
        if (changed || (next.icon != null && next.icon != knownIcon)) {
            knownIcon = next.icon
            icon = MacHandoffShortcut.decodeIcon(knownIcon)
            MacHandoffShortcut.update(context, icon)
            shortcutInitialized = true
        }
        current.value = next
        expiresAt = SystemClock.elapsedRealtime() + OFFER_TIMEOUT_MS
        expiry?.let(handler::removeCallbacks)
        expiry = Runnable { clear(context) }.also { handler.postDelayed(it, OFFER_TIMEOUT_MS) }
        val manager = context.getSystemService(NotificationManager::class.java)
        if (changed || manager.activeNotifications.any { it.id == NOTIFICATION }) notify(context, manager, next, changed)
    }

    fun receiveTarget(body: JSONObject) {
        val request = pending ?: return
        if (MacHandoffMessages.uuid(body.opt("requestId")) == request.id) {
            request.reply.complete(MacHandoffMessages.target(body))
        }
    }

    suspend fun request(offer: MacHandoffMessages.Offer): MacHandoffMessages.Target? {
        val sink = NotifBridge.sink ?: return null
        if (!sink.macSubscribed || current.value?.id != offer.id || SystemClock.elapsedRealtime() >= expiresAt) return null
        finishRequest()
        val request = Request(UUID.randomUUID(), CompletableDeferred())
        pending = request
        return try {
            if (!sink.sendToMac(MacHandoffMessages.open(sink.deviceId, offer, request.id))) return null
            withTimeoutOrNull(REQUEST_TIMEOUT_MS) { request.reply.await() }
        } finally {
            if (pending === request) finishRequest()
        }
    }

    fun clear(context: Context) {
        expiry?.let(handler::removeCallbacks)
        expiry = null
        expiresAt = 0L
        if (current.value != null || !shortcutInitialized) {
            MacHandoffShortcut.update(context, null)
            shortcutInitialized = true
        }
        current.value = null
        icon = null
        knownIcon = null
        finishRequest()
        dismiss(context)
    }

    fun pinShortcut(context: Context): Boolean = MacHandoffShortcut.pin(context, icon)

    fun dismiss(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION)
    }

    private fun finishRequest() {
        pending?.reply?.complete(null)
        pending = null
    }

    private fun notify(
        context: Context,
        manager: NotificationManager,
        offer: MacHandoffMessages.Offer,
        changed: Boolean,
    ) {
        if (!manager.areNotificationsEnabled()) return
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL, context.getString(R.string.mac_handoff_channel), NotificationManager.IMPORTANCE_LOW,
        ).apply { setShowBadge(false) })
        val intent = Intent(context, ContinueFromMacActivity::class.java)
            .putExtra(EXTRA_OFFER, offer.id.toString())
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val open = PendingIntent.getActivity(
            context, 0, intent,
            PendingIntent.FLAG_IMMUTABLE or (if (changed) PendingIntent.FLAG_CANCEL_CURRENT else 0),
        )
        manager.notify(NOTIFICATION, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_sync)
            .setContentTitle(context.getString(R.string.mac_handoff_title))
            .setContentText(offer.app)
            .setLargeIcon(icon)
            .setContentIntent(open)
            .setVisibility(Notification.VISIBILITY_SECRET)
            .setLocalOnly(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(OFFER_TIMEOUT_MS)
            .build())
    }
}
