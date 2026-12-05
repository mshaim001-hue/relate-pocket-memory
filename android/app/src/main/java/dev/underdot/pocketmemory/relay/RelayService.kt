package dev.underdot.pocketmemory.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import dev.underdot.pocketmemory.MainActivity
import dev.underdot.pocketmemory.PocketApplication
import dev.underdot.pocketmemory.R

/**
 * Keeps the phone socket open while the screen is off. The token is read from
 * encrypted preferences and is not placed in the notification or the intent.
 */
class RelayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var client: RelayClient? = null
    private var foreground = false
    private val retry = Runnable {
        if (RelaySettingsStore(this).read().wanted) connectFromPrefs()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            stopRelay()
            return START_NOT_STICKY
        }
        val settings = RelaySettingsStore(this).read()
        if (!settings.wanted || settings.token.isBlank()) {
            stopRelay()
            return START_NOT_STICKY
        }
        promote("Connecting to the relay")
        connectFromPrefs()
        return START_STICKY
    }

    override fun onDestroy() {
        handler.removeCallbacks(retry)
        client?.stop()
        client = null
        super.onDestroy()
    }

    private fun connectFromPrefs() {
        val settings = RelaySettingsStore(this).read()
        if (!settings.wanted || settings.token.isBlank()) {
            stopRelay()
            return
        }
        val store = (application as PocketApplication).store
        val relay = client ?: RelayClient(store, onEvent = ::onEvent).also { client = it }
        relay.start(settings.url, settings.token)
    }

    private fun onEvent(event: RelayEvent) {
        when (event) {
            RelayEvent.Connecting -> {
                RelayCoordinator.update(RelayPhase.CONNECTING, "Connecting…")
                promote("Connecting to the relay")
            }
            RelayEvent.Connected -> {
                handler.removeCallbacks(retry)
                RelayCoordinator.update(RelayPhase.CONNECTED, "Connected")
                promote("Connected to the relay")
            }
            is RelayEvent.Disconnected -> {
                RelayCoordinator.update(RelayPhase.DISCONNECTED, event.detail)
                if (RelaySettingsStore(this).read().wanted) {
                    handler.removeCallbacks(retry)
                    handler.postDelayed(retry, RETRY_MS)
                }
            }
            is RelayEvent.Quiet -> notifyQuiet(event.detail)
        }
    }

    private fun stopRelay() {
        handler.removeCallbacks(retry)
        client?.stop()
        client = null
        RelayCoordinator.update(RelayPhase.DISCONNECTED, "Not connected")
        if (foreground) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            foreground = false
        }
        stopSelf()
    }

    private fun promote(text: String) {
        ensureChannels()
        val notification = ongoing(text)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(ONGOING_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(ONGOING_ID, notification)
        }
        foreground = true
    }

    private fun ongoing(text: String): Notification {
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return NotificationCompat.Builder(this, CHANNEL_ONGOING)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setContentTitle("Pocket Memory")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    private fun notifyQuiet(text: String) {
        ensureChannels()
        val notification = NotificationCompat.Builder(this, CHANNEL_QUIET)
            .setSmallIcon(R.drawable.ic_stat_relay)
            .setContentTitle("Pocket Memory")
            .setContentText(text)
            .setSilent(true)
            .build()
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(QUIET_ID, notification)
    }

    private fun ensureChannels() {
        val manager = getSystemService(NotificationManager::class.java)
        val ongoing = NotificationChannel(
            CHANNEL_ONGOING,
            "Relay connection",
            NotificationManager.IMPORTANCE_LOW,
        )
        ongoing.description = "Shown while the phone is connected to the relay."
        val quiet = NotificationChannel(
            CHANNEL_QUIET,
            "Auto-approved writes",
            NotificationManager.IMPORTANCE_MIN,
        )
        quiet.description = "A quiet note when a saved rule applies a write."
        quiet.setSound(null, null)
        manager.createNotificationChannel(ongoing)
        manager.createNotificationChannel(quiet)
    }

    companion object {
        const val ACTION_CONNECT = "dev.underdot.pocketmemory.relay.CONNECT"
        const val ACTION_DISCONNECT = "dev.underdot.pocketmemory.relay.DISCONNECT"
        private const val CHANNEL_ONGOING = "relay"
        private const val CHANNEL_QUIET = "relay-quiet"
        private const val ONGOING_ID = 41
        private const val QUIET_ID = 42
        private const val RETRY_MS = 10_000L
    }
}
