package app.myipwidget

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Hears "charger plugged in" and "charger pulled out" (and the phone starting) and writes them in the charging history. */
class BatteryHistoryReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> ChargeLog.onConnected(app)
            Intent.ACTION_POWER_DISCONNECTED -> ChargeLog.onDisconnected(app)
            else -> ChargeLog.observe(app, null, late = true)   // the phone just started: bring the history up to date
        }
    }
}
