package app.myipwidget

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** The two alerts (battery full, rain or snow coming): a notification and a spoken sentence, in the language chosen in the app. */
object Alerts {
    private const val CHANNEL = "alerts"
    private const val ID_CHARGE = 7001
    private const val ID_RAIN = 7002

    private fun text(context: Context): Context = Prefs.localized(context.applicationContext)

    /** True when a notification can actually reach the person right now. */
    fun canPost(context: Context, channelId: String = CHANNEL): Boolean {
        val app = context.applicationContext
        if (Build.VERSION.SDK_INT >= 33 &&
            app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        if (!manager.areNotificationsEnabled()) return false
        val channel = manager.getNotificationChannel(channelId)
        return channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** Posts the alert; true only when it was really handed to the system. */
    private fun show(context: Context, id: Int, title: String, body: String): Boolean {
        val app = context.applicationContext
        if (!canPost(app)) return false
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, text(app).getString(R.string.alert_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        if (!canPost(app)) return false   // the channel itself may be switched off
        val openIntent = Intent(app, MainActivity::class.java).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP,
        )
        val open = PendingIntent.getActivity(
            app, 0, openIntent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = android.app.Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        return try { manager.notify(id, notification); true } catch (e: Exception) { false }
    }

    /** Says the sentence with the phone's own voice, in the app's language. False when the phone has no such voice. */
    fun speak(context: Context, sentence: String): Boolean {
        val latch = CountDownLatch(1)
        val spoken = AtomicBoolean(false)
        val ttsRef = java.util.concurrent.atomic.AtomicReference<TextToSpeech?>(null)
        val locale = Locale(Prefs.language(context))
        Handler(Looper.getMainLooper()).post {
            val engine = TextToSpeech(context.applicationContext) { status ->
                val tts = ttsRef.get()
                if (status != TextToSpeech.SUCCESS || tts == null || tts.setLanguage(locale) < TextToSpeech.LANG_AVAILABLE) {
                    latch.countDown()
                } else {
                    tts.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build(),
                    )
                    tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) { spoken.set(true); latch.countDown() }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { latch.countDown() }
                        override fun onError(utteranceId: String?, errorCode: Int) { latch.countDown() }
                    })
                    if (tts.speak(sentence, TextToSpeech.QUEUE_FLUSH, null, "alert") != TextToSpeech.SUCCESS) {
                        latch.countDown()
                    }
                }
            }
            ttsRef.set(engine)
        }
        // capped: a wedged voice engine must not hold the alert thread (or a wake lock) for long
        val finished = latch.await(10, TimeUnit.SECONDS)
        try { if (!finished) ttsRef.get()?.stop() } catch (e: Exception) { }
        Handler(Looper.getMainLooper()).post {
            try { ttsRef.get()?.shutdown() } catch (e: Exception) { }
        }
        return spoken.get()
    }

    // ------------------------------------------------------------------ battery full
    private val sticky = android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED)

    /**
     * Called with every battery change: alerts once when the charger is plugged
     * and the battery has reached 100%. The "done" mark is written only after
     * the notification was really delivered, so a missing notification
     * permission does not silently swallow the alert for good; the voice is
     * throttled separately so it does not repeat on every battery tick while
     * permission is missing. Dropping back to 95-99% (still plugged in)
     * re-arms the alert, so reaching full again alerts again.
     */
    fun checkCharge(context: Context, battery: Intent?) {
        battery ?: return
        val app = context.applicationContext
        val level = battery.getIntExtra(android.os.BatteryManager.EXTRA_LEVEL, -1)
        val scale = battery.getIntExtra(android.os.BatteryManager.EXTRA_SCALE, 100)
        val plugged = battery.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        val status = battery.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1)
        val percent = if (level >= 0 && scale > 0) level * 100 / scale else -1
        val full = plugged && (percent >= 100 || status == android.os.BatteryManager.BATTERY_STATUS_FULL)
        val p = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        if (!full) {
            if (!plugged || percent in 0..99) {
                if (p.getBoolean("charge_done", false)) p.edit().putBoolean("charge_done", false).apply()
            }
            return
        }
        if (p.getBoolean("charge_done", false) || !Prefs.chargeAlert(app)) return
        val t = text(app)
        val title = t.getString(R.string.alert_charge_title)
        val body = t.getString(R.string.alert_charge_text)
        if (show(app, ID_CHARGE, title, body)) {
            p.edit().putBoolean("charge_done", true).apply()
            Thread { speak(app, body) }.start()
        } else {
            // not delivered (no permission): leave charge_done off so a later
            // check can still deliver it; speak at most once an hour meanwhile
            val now = System.currentTimeMillis()
            if (now - p.getLong("charge_spoken_at", 0L) >= 60 * 60 * 1000L) {
                p.edit().putLong("charge_spoken_at", now).apply()
                Thread { speak(app, body) }.start()
            }
        }
    }

    fun currentBattery(context: Context): Intent? = context.registerReceiver(null, sticky)

    // ------------------------------------------------------------------ rain or snow
    /**
     * [kind] 1 = rain, 2 = snow; [hours] = how many hours from now. Alerts at
     * most once in four hours - counted from a delivered notification, so a
     * missing permission does not suppress the next attempt.
     */
    fun rain(context: Context, kind: Int, hours: Int) {
        val app = context.applicationContext
        if (!Prefs.rainAlert(app)) return
        val p = app.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - p.getLong("rain_time", 0L) < 4 * 60 * 60 * 1000L) return
        val t = text(app)
        val title = t.getString(if (kind == 2) R.string.alert_snow_title else R.string.alert_rain_title)
        val body = t.getString(if (kind == 2) R.string.alert_snow_text else R.string.alert_rain_text, hours)
        if (show(app, ID_RAIN, title, body)) {
            p.edit().putLong("rain_time", now).apply()
            Thread { speak(app, body) }.start()
        } else if (now - p.getLong("rain_spoken_at", 0L) >= 4 * 60 * 60 * 1000L) {
            p.edit().putLong("rain_spoken_at", now).apply()
            Thread { speak(app, body) }.start()
        }
    }

    // ------------------------------------------------- independent of the speed notification
    // The alerts used to be checked only inside SpeedService, so turning the
    // speed notification off silently turned both alerts off too. They now
    // have their own minimal checks: while the charger is plugged in, a look
    // every ten minutes (stops at full/unplugged); for rain, a look every
    // half hour (Weather.checkPrecip itself throttles the network fetch).
    // No foreground service and no per-second ticking is involved.
    const val ACTION_CHECK = "app.myipwidget.ALERT_CHECK"
    private const val CHARGE_CHECK_MS = 10 * 60 * 1000L
    private const val RAIN_CHECK_MS = 30 * 60 * 1000L

    private fun checkPending(context: Context, kind: String, code: Int): PendingIntent =
        PendingIntent.getBroadcast(
            context, code,
            Intent(context, AlertReceiver::class.java).setAction(ACTION_CHECK).putExtra("kind", kind),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun scheduleCheck(context: Context, kind: String, code: Int, delayMs: Long, force: Boolean = false) {
        // sync() runs on many app visits: without this guard each visit would
        // push the next check another half hour into the future, forever.
        // The armed time is remembered, so an alarm lost to an update is re-armed.
        val prefs = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (!force && prefs.getLong(kind + "_next_at", 0L) > now) return
        prefs.edit().putLong(kind + "_next_at", now + delayMs).apply()
        try {
            context.getSystemService(AlarmManager::class.java)?.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP, now + delayMs, checkPending(context, kind, code),
            )
        } catch (e: Exception) { }
    }

    private fun cancelCheck(context: Context, kind: String, code: Int) {
        context.getSharedPreferences("alerts", Context.MODE_PRIVATE).edit().remove(kind + "_next_at").apply()
        try { context.getSystemService(AlarmManager::class.java)?.cancel(checkPending(context, kind, code)) }
        catch (e: Exception) { }
    }

    /** Arms/disarms the two independent checks to match the settings. Safe to call often. */
    fun sync(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (Prefs.rainAlert(app) && Prefs.hasCity(app)) {
            scheduleCheck(app, "rain", 71, RAIN_CHECK_MS, force = force)
        } else {
            cancelCheck(app, "rain", 71)
        }
        val battery = currentBattery(app)
        val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
        if (Prefs.chargeAlert(app) && plugged) {
            checkCharge(app, battery)
            // stay armed while plugged even after the alert: dropping to
            // 95-99% must be noticed so the next full charge alerts again
            scheduleCheck(app, "charge", 72, CHARGE_CHECK_MS, force = force)
        } else {
            cancelCheck(app, "charge", 72)
        }
    }

    /** One independent check, called by [AlertReceiver]; reschedules itself while still needed. */
    fun runCheck(context: Context, kind: String?) {
        val app = context.applicationContext
        when (kind) {
            "rain" -> {
                if (!Prefs.rainAlert(app) || !Prefs.hasCity(app)) return
                Thread {
                    try { Weather.checkPrecip(app) } catch (e: Exception) { }
                }.start()
                scheduleCheck(app, "rain", 71, RAIN_CHECK_MS, force = true)
            }
            "charge" -> {
                val battery = currentBattery(app)
                checkCharge(app, battery)
                val plugged = battery?.getIntExtra(android.os.BatteryManager.EXTRA_PLUGGED, 0) != 0
                if (Prefs.chargeAlert(app) && plugged) {
                    scheduleCheck(app, "charge", 72, CHARGE_CHECK_MS, force = true)
                }
            }
        }
    }

    /** Charger plugged/unplugged (from the manifest receiver): check now, arm/disarm the periodic look. */
    fun onPowerChanged(context: Context, connected: Boolean) {
        val app = context.applicationContext
        checkCharge(app, currentBattery(app))
        if (connected && Prefs.chargeAlert(app)) {
            scheduleCheck(app, "charge", 72, CHARGE_CHECK_MS)
        } else if (!connected) {
            cancelCheck(app, "charge", 72)
        }
    }
}

/** Hears the charger and the alert-check alarms; declared in the manifest, not exported. */
class AlertReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> Alerts.onPowerChanged(context, connected = true)
            Intent.ACTION_POWER_DISCONNECTED -> Alerts.onPowerChanged(context, connected = false)
            Intent.ACTION_BOOT_COMPLETED -> Alerts.sync(context, force = true)
            Alerts.ACTION_CHECK -> Alerts.runCheck(context, intent.getStringExtra("kind"))
        }
    }
}
