package app.myipwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Hears "charger plugged in" and "charger pulled out" (and the phone starting, and this
 * app being updated) and writes them in the charging history. The update case matters:
 * a charge record left open before the update must be closed (or refreshed) even if the
 * app itself is never opened again. (The manifest must list MY_PACKAGE_REPLACED for
 * this receiver for that broadcast to arrive.)
 */
class BatteryHistoryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> ChargeLog.onConnected(app)
            Intent.ACTION_POWER_DISCONNECTED -> ChargeLog.onDisconnected(app)
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            "android.intent.action.QUICKBOOT_POWERON" ->
                ChargeLog.observe(app, null, late = true)   // bring the history up to date
            else -> Unit   // not ours: never guess from an unknown broadcast
        }
    }
}
