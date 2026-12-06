package dev.underdot.pocketmemory.relay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

/** Starts the relay after reboot or an update when a token is already saved. */
class RelayBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val saved = runCatching { RelaySettingsStore(context).read() }.getOrNull() ?: return
        if (!saved.canReconnect()) return
        val start = Intent(context, RelayService::class.java).setAction(RelayService.ACTION_CONNECT)
        runCatching { ContextCompat.startForegroundService(context, start) }
    }
}
