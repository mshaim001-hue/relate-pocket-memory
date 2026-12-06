package dev.underdot.pocketmemory.relay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import dev.underdot.pocketmemory.MainActivity
import dev.underdot.pocketmemory.PocketApplication
import java.io.File
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/** Keeps the phone socket up. The token stays in encrypted prefs, never in the notification. */
class RelayService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val uploads = Executors.newSingleThreadExecutor()
    private var client: RelayClient? = null
    private var attempt = 0
    private var linked = false
    private var rush = false
    private var uploadRetried = false
    private val notifiedAuth = mutableMapOf<String, Int>()
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val retry = Runnable { connectFromPrefs() }
    private val upload = Runnable { publishSnapshot() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val store = (application as PocketApplication).store
        scope.launch {
            store.updates.collect {
                if (linked) scheduleUpload()
            }
        }
        watchNetwork()
        scope.launch {
            RelayCoordinator.auth.pending.collect { showAuthNotifications(it) }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_DISCONNECT) {
            stopRelay()
            return START_NOT_STICKY
        }
        val settings = RelaySettingsStore(this).read()
        if (!settings.canReconnect()) {
            stopRelay()
            return START_NOT_STICKY
        }
        promote()
        connectFromPrefs()
        return START_STICKY
    }

    override fun onDestroy() {
        linked = false
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        uploads.shutdownNow()
        val callback = networkCallback
        if (callback != null) {
            runCatching { connectivity().unregisterNetworkCallback(callback) }
        }
        networkCallback = null
        client?.stop()
        client = null
        RelayCoordinator.detachDecisionSink()
        super.onDestroy()
    }

    private fun connectFromPrefs() {
        val settings = RelaySettingsStore(this).read()
        if (!settings.canReconnect()) {
            stopRelay()
            return
        }
        val current = client
        if (current != null && current.isConnected) return
        promote()
        val store = (application as PocketApplication).store
        val relay = current ?: RelayClient(store) { event -> handler.post { onEvent(event) } }.also { created ->
            RelayCoordinator.attachDecisionSink { id, allow -> created.sendAuthDecision(id, allow) }
        }
        client = relay
        relay.start(settings.url, settings.token)
    }

    private fun onEvent(event: RelayEvent) {
        when (event) {
            RelayEvent.Connecting -> {
                RelayCoordinator.update(RelayPhase.CONNECTING, "Connecting…")
                notify("Connecting", CHANNEL_ID, NOTIFICATION_ID)
            }
            RelayEvent.Connected -> {
                linked = true
                attempt = 0
                rush = false
                handler.removeCallbacks(retry)
                RelayCoordinator.update(RelayPhase.CONNECTED, "Connected")
                notify("Connected", CHANNEL_ID, NOTIFICATION_ID)
                scheduleUpload()
            }
            is RelayEvent.Disconnected -> {
                linked = false
                handler.removeCallbacks(upload)
                val keep = runCatching { RelaySettingsStore(this).read().canReconnect() }.getOrDefault(false)
                if (keep) {
                    val delay = if (rush) {
                        rush = false
                        attempt = 0
                        NETWORK_RETRY_MS
                    } else {
                        retryDelayMs(attempt).also { attempt += 1 }
                    }
                    handler.removeCallbacks(retry)
                    handler.postDelayed(retry, delay)
                    RelayCoordinator.update(RelayPhase.CONNECTING, event.detail)
                    notify("Connecting", CHANNEL_ID, NOTIFICATION_ID)
                } else {
                    RelayCoordinator.update(RelayPhase.DISCONNECTED, event.detail)
                    notify("Offline", CHANNEL_ID, NOTIFICATION_ID)
                }
            }
            is RelayEvent.Quiet -> notify(event.detail, QUIET_CHANNEL_ID, QUIET_NOTIFICATION_ID)
            is RelayEvent.AuthAsked -> RelayCoordinator.auth.add(event.request)
            is RelayEvent.AuthCancelled -> RelayCoordinator.auth.remove(event.id)
        }
    }

    private fun scheduleUpload() {
        uploadRetried = false
        handler.removeCallbacks(upload)
        handler.postDelayed(upload, UPLOAD_DELAY_MS)
    }

    private fun publishSnapshot() {
        if (!linked) return
        val relay = client ?: return
        val settings = RelaySettingsStore(this).read()
        if (!settings.canReconnect()) return
        val store = (application as PocketApplication).store
        val file = File(filesDir, "pocket.rl")
        uploads.execute {
            if (!linked) return@execute
            val ok = runCatching {
                relay.uploadSnapshot(
                    settings.url,
                    settings.token,
                    store,
                    file,
                    DeviceSnapshotKey.getOrCreate(),
                )
            }.onFailure { error ->
                Log.i(TAG, "Snapshot upload failed: ${error.message}")
            }.isSuccess
            if (ok) {
                Log.i(TAG, "Snapshot uploaded")
                return@execute
            }
            if (linked && !uploadRetried) {
                uploadRetried = true
                handler.postDelayed({ if (linked) publishSnapshot() }, UPLOAD_RETRY_MS)
            }
        }
    }

    private fun watchNetwork() {
        if (networkCallback != null) return
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                handler.post { onNetworkUp() }
            }

            override fun onLost(network: Network) {
                handler.post { onNetworkLost() }
            }
        }
        val registered = runCatching { connectivity().registerDefaultNetworkCallback(callback) }.isSuccess
        if (registered) networkCallback = callback
    }

    private fun onNetworkUp() {
        rush = true
        if (!runCatching { RelaySettingsStore(this).read().canReconnect() }.getOrDefault(false)) return
        if (linked && client?.isConnected == true) return
        attempt = 0
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, NETWORK_RETRY_MS)
    }

    private fun onNetworkLost() {
        rush = false
        if (!linked) return
        client?.drop()
    }

    private fun connectivity(): ConnectivityManager =
        getSystemService(ConnectivityManager::class.java)

    private fun stopRelay() {
        linked = false
        handler.removeCallbacks(retry)
        handler.removeCallbacks(upload)
        client?.stop()
        client = null
        RelayCoordinator.detachDecisionSink()
        RelayCoordinator.update(RelayPhase.DISCONNECTED, "Not connected")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun promote() {
        val notification = notification("Connecting", CHANNEL_ID)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun notify(text: String, channelId: String, id: Int) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(id, notification(text, channelId))
    }

    private fun notification(text: String, channelId: String): Notification {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Relay", NotificationManager.IMPORTANCE_LOW),
            )
        }
        if (manager.getNotificationChannel(QUIET_CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(QUIET_CHANNEL_ID, "Auto-approved", NotificationManager.IMPORTANCE_MIN),
            )
        }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, channelId)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Pocket Memory")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(channelId == CHANNEL_ID)
            .setOnlyAlertOnce(true)
            .build()
    }

    /**
     * One notification per waiting sign-in. Tapping it opens Approvals. There
     * are no buttons on it: a decision that gives an agent access should be
     * made with the app open, not from the lock screen.
     */
    private fun showAuthNotifications(pending: List<AuthRequest>) {
        val manager = getSystemService(NotificationManager::class.java)
        if (manager.getNotificationChannel(AUTH_CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                AUTH_CHANNEL_ID,
                "Agent access requests",
                NotificationManager.IMPORTANCE_HIGH,
            )
            channel.description = "An agent asks to connect and waits for your answer."
            manager.createNotificationChannel(channel)
        }
        val live = pending.map { it.id }.toSet()
        notifiedAuth.keys.filter { it !in live }.toList().forEach { id ->
            notifiedAuth.remove(id)?.let(manager::cancel)
        }
        for (request in pending) {
            if (request.id in notifiedAuth) continue
            val notificationId = AUTH_ID_BASE + (request.id.hashCode() and 0xFFFF)
            notifiedAuth[request.id] = notificationId
            val open = PendingIntent.getActivity(
                this,
                notificationId,
                Intent(this, MainActivity::class.java)
                    .putExtra(MainActivity.EXTRA_ROUTE, "approvals")
                    .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            val remaining = (request.deadlineMs - System.currentTimeMillis()).coerceAtLeast(1_000L)
            val notification = NotificationCompat.Builder(this, AUTH_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.stat_notify_sync)
                .setContentTitle("${request.clientName} asks for access")
                .setContentText("Open Approvals to allow or reject.")
                .setContentIntent(open)
                .setAutoCancel(true)
                .setTimeoutAfter(remaining)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            manager.notify(notificationId, notification)
        }
    }

    companion object {
        const val ACTION_CONNECT = "dev.underdot.pocketmemory.CONNECT"
        const val ACTION_DISCONNECT = "dev.underdot.pocketmemory.DISCONNECT"
        private const val CHANNEL_ID = "relay"
        private const val QUIET_CHANNEL_ID = "relay-quiet"
        private const val NOTIFICATION_ID = 41
        private const val QUIET_NOTIFICATION_ID = 42
        private const val AUTH_CHANNEL_ID = "relay-auth"
        private const val AUTH_ID_BASE = 1000
        private const val UPLOAD_DELAY_MS = 1_500L
        private const val UPLOAD_RETRY_MS = 30_000L
        private const val NETWORK_RETRY_MS = 1_000L
        private const val TAG = "PocketMemory"
    }
}
