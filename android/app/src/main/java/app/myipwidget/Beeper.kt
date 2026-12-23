package app.myipwidget

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import android.net.Uri
import android.os.Build
import java.util.Calendar

/** The beeps: up to five times of day, each on the weekdays the person ticked. */
object Beeper {
    const val SLOTS = 5
    const val ACTION = "app.myipwidget.BEEP"

    /** The next moment any ticked beep is due, or null when none is on. */
    fun nextTime(context: Context, now: Long = System.currentTimeMillis()): Long? {
        if (!Prefs.beepEnabled(context)) return null
        var best: Long? = null
        for (slot in 0 until SLOTS) {
            if (!Prefs.beepOn(context, slot)) continue
            val mask = Prefs.beepDays(context, slot)
            if (mask == 0) continue
            for (offset in 0..7) {
                val c = Calendar.getInstance()
                c.timeInMillis = now
                c.add(Calendar.DAY_OF_YEAR, offset)
                c.set(Calendar.HOUR_OF_DAY, Prefs.beepHour(context, slot).coerceIn(0, 23))
                c.set(Calendar.MINUTE, Prefs.beepMinute(context, slot).coerceIn(0, 59))
                c.set(Calendar.SECOND, 0)
                c.set(Calendar.MILLISECOND, 0)
                // Calendar.SUNDAY is 1 ... SATURDAY is 7
                val bit = 1 shl (c.get(Calendar.DAY_OF_WEEK) - 1)
                if (mask and bit != 0 && c.timeInMillis > now) {   // even <1s ahead: not skipped to tomorrow
                    if (best == null || c.timeInMillis < best) best = c.timeInMillis
                    break
                }
            }
        }
        return best
    }

    private fun pending(context: Context, at: Long = 0L): PendingIntent = PendingIntent.getBroadcast(
        context, 11,
        Intent(context, BeepReceiver::class.java).setAction(ACTION).putExtra("at", at),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    /**
     * True when a beep is on but the phone will not let the app set exact
     * alarms, so the beep may come late. The settings screen shows the same
     * warning for the beep as it already does for the azan sound.
     */
    fun exactAlarmWarningNeeded(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31 || !Prefs.beepEnabled(context)) return false
        if ((0 until SLOTS).none { Prefs.beepOn(context, it) && Prefs.beepDays(context, it) != 0 }) return false
        val alarms = context.getSystemService(AlarmManager::class.java) ?: return false
        return !alarms.canScheduleExactAlarms()
    }

    /** Sets one alarm for the next beep (or removes it when there is none). Call after any change. */
    fun schedule(context: Context) = scheduleFrom(context, System.currentTimeMillis())

    /**
     * As [schedule], but the next beep is searched after [after]. The receiver
     * passes the intended time of the beep that just fired, so scheduling the
     * next one before playback can never re-arm the same beep.
     */
    fun scheduleFrom(context: Context, after: Long) {
        val app = context.applicationContext
        try {
            val alarms = app.getSystemService(AlarmManager::class.java) ?: return
            alarms.cancel(pending(app))
            val at = nextTime(app, maxOf(after, System.currentTimeMillis())) ?: return
            val alarmPending = pending(app, at)   // intended time rides along: a very late alarm stays silent
            val exactOk = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
            if (exactOk) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmPending)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, alarmPending)
        } catch (e: Exception) {
            // without an alarm there is simply no beep
        }
    }

    // each melody: pairs of (frequency in Hz, length in ms); 0 Hz is a short rest
    private val MELODIES = arrayOf(
        intArrayOf(1568, 120, 2093, 120, 2637, 420),
        intArrayOf(1760, 350),
        intArrayOf(1319, 200, 1760, 400),
        intArrayOf(988, 500),
        intArrayOf(1568, 100, 1760, 100, 2093, 100, 2349, 350),
        intArrayOf(880, 180, 1175, 420),
        intArrayOf(1047, 130, 1319, 130, 1568, 130, 2093, 380),
        intArrayOf(2093, 260),
        intArrayOf(1175, 160, 988, 160, 1175, 400),
        intArrayOf(2349, 90, 2637, 90, 3136, 380),
        intArrayOf(523, 110, 659, 110, 784, 110, 1047, 380),
        intArrayOf(784, 220, 988, 420),
        intArrayOf(1397, 150, 1760, 450),
        intArrayOf(659, 200, 880, 200, 1319, 420),
        intArrayOf(523, 200, 784, 500),
        intArrayOf(1175, 120, 1397, 120, 1175, 120, 1568, 380),
        intArrayOf(1319, 100, 1568, 320),
        intArrayOf(880, 260, 1109, 420),
        intArrayOf(1047, 180, 880, 180, 1047, 480),
        intArrayOf(2093, 110, 1760, 110, 2349, 400),
    )

    const val ACTION_AZAN = "app.myipwidget.AZAN_SOUND"
    private val AZAN_KEYS = listOf("azan_fajr", "azan_dhuhr", "azan_maghrib")

    /** True when at least one prayer-call sound is ticked. */
    fun anyAzanSound(context: Context) = AZAN_KEYS.any { Prefs.azanSound(context, it) }

    /** The next prayer call whose sound is ticked, after [from]; disabled calls are skipped entirely. */
    fun nextEnabledAzan(context: Context, from: Long): Pair<Azan, String>? {
        val app = context.applicationContext
        var cursor = from
        repeat(12) {   // at most a few days of calls
            val azan = Prayer.next(app, cursor) ?: return null
            val key = app.resources.getResourceEntryName(azan.nameRes)
            if (Prefs.azanSound(app, key)) return azan to key
            cursor = azan.time + 60_000L
        }
        return null
    }

    /** One alarm for the next ticked prayer call (never wakes for a disabled one). Call after any change. */
    fun scheduleAzan(context: Context) = scheduleAzanFrom(context, System.currentTimeMillis())

    /** As [scheduleAzan], searching after [after] (the receiver passes the fired call's intended time). */
    fun scheduleAzanFrom(context: Context, after: Long) {
        val app = context.applicationContext
        try {
            val alarms = app.getSystemService(AlarmManager::class.java) ?: return
            val base = PendingIntent.getBroadcast(
                app, 12, Intent(app, AzanReceiver::class.java).setAction(ACTION_AZAN),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            alarms.cancel(base)
            Prefs.setAzanAlarm(app, 0L, "")
            if (!anyAzanSound(app)) return
            val (azan, key) = nextEnabledAzan(app, maxOf(after, System.currentTimeMillis()) + 3000L) ?: return
            val withKey = PendingIntent.getBroadcast(
                app, 12,
                Intent(app, AzanReceiver::class.java).setAction(ACTION_AZAN)
                    .putExtra("key", key).putExtra("at", azan.time),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val exactOk = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()
            if (exactOk) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, azan.time, withKey)
            else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, azan.time, withKey)
            Prefs.setAzanAlarm(app, azan.time, key)
        } catch (e: Exception) {
            // no sound at the call
        }
    }

    // Android drops alarms when the app is updated, but the saved record survives, so the
    // first check in a fresh process re-arms the alarm once instead of trusting the record.
    @Volatile private var azanVerifiedInProcess = false

    /**
     * Self-heal for the prayer-call alarm, piggybacking on a check that already runs:
     * no timer, wakeup or network of its own. Re-arms only when the armed alarm is
     * missing, in the past, or no longer the next call.
     */
    fun ensureAzanScheduled(context: Context) {
        val app = context.applicationContext
        if (!anyAzanSound(app)) {
            if (Prefs.azanAlarmTime(app) != 0L) scheduleAzan(app)
            return
        }
        if (!azanVerifiedInProcess) {
            azanVerifiedInProcess = true
            scheduleAzan(app)
            return
        }
        val now = System.currentTimeMillis()
        val armed = Prefs.azanAlarmTime(app)
        val next = nextEnabledAzan(app, now + 3000L)?.first
        if (next == null) {
            if (armed != 0L) scheduleAzan(app)
        } else if (armed != next.time || armed <= now) {
            scheduleAzan(app)
        }
    }

    /** Says "Allahu Akbar" with the phone's own voice (Arabic). False when the phone has no such voice. */
    fun sayAllahuAkbar(context: Context): Boolean {
        val latch = CountDownLatch(1)
        val spoken = AtomicBoolean(false)
        val ttsRef = AtomicReference<TextToSpeech?>(null)
        Handler(Looper.getMainLooper()).post {
            val engine = TextToSpeech(context.applicationContext) { status ->
                val tts = ttsRef.get()
                if (status != TextToSpeech.SUCCESS || tts == null) {
                    latch.countDown()
                } else if (tts.setLanguage(Locale("ar")) < TextToSpeech.LANG_AVAILABLE) {
                    latch.countDown()
                } else {
                    tts.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ALARM)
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
                    val params = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, Prefs.azanVolume(context) / 100f) }
                    // a failed speak() must fall through to the melody at once, not after the timeout
                    if (tts.speak("الله أكبر، الله أكبر", TextToSpeech.QUEUE_FLUSH, params, "azan") != TextToSpeech.SUCCESS) {
                        latch.countDown()
                    }
                }
            }
            ttsRef.set(engine)
        }
        val finished = latch.await(8, TimeUnit.SECONDS)
        // stop a wedged/late engine synchronously, before returning, so it can
        // never talk over the fallback melody that starts right after this
        try { if (!finished || !spoken.get()) ttsRef.get()?.stop() } catch (e: Exception) { }
        Handler(Looper.getMainLooper()).post {
            try { ttsRef.get()?.shutdown() } catch (e: Exception) { }
        }
        return spoken.get()
    }

    private fun synth(melody: IntArray): ShortArray {
        val rate = 22050
        val out = ArrayList<Short>()
        var i = 0
        while (i < melody.size) {
            val freq = melody[i].toDouble()
            val ms = melody[i + 1]
            val n = rate * ms / 1000
            for (k in 0 until n) {
                val t = k.toDouble() / rate
                // a soft attack and a slow fade, a little third harmonic for a bell-like colour
                val attack = minOf(1.0, k / (rate * 0.015))
                val fade = Math.exp(-4.5 * k / n)
                val wave = Math.sin(2 * Math.PI * freq * t) + 0.12 * Math.sin(2 * Math.PI * freq * 3 * t)
                out.add((wave * attack * fade * 0.4 * 16000).toInt().toShort())
            }
            i += 2
        }
        return out.toShortArray()
    }

    /** Plays the 3-second "Allahu Akbar" recording that is inside the app. False when it could not be played. */
    fun playAzanRecording(context: Context): Boolean {
        var player: MediaPlayer? = null
        return try {
            val mp = MediaPlayer()
            player = mp
            val failed = AtomicBoolean(false)
            mp.setOnErrorListener { _, _, _ -> failed.set(true); true }
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build(),
            )
            val file = context.applicationContext.resources.openRawResourceFd(R.raw.azan_allahu_akbar)
            try {
                mp.setDataSource(file.fileDescriptor, file.startOffset, file.length)
            } finally {
                file.close()
            }
            mp.prepare()
            val volume = Prefs.azanVolume(context) / 100f
            mp.setVolume(volume, volume)
            mp.start()
            val end = System.currentTimeMillis() + 8000L
            while (!failed.get() && mp.isPlaying && System.currentTimeMillis() < end) Thread.sleep(100)
            !failed.get()
        } catch (e: Exception) {
            false
        } finally {
            try { player?.release() } catch (e: Exception) { }
        }
    }

    /** The sound file picked from the phone; at most 15 seconds. False when it is missing/unplayable. */
    private fun playFile(context: Context): Boolean {
        var player: MediaPlayer? = null
        return try {
            val uri = Prefs.beepCustomUri(context)
            if (uri.isEmpty()) return false
            val mp = MediaPlayer()
            player = mp
            val failed = AtomicBoolean(false)
            mp.setOnErrorListener { _, _, _ -> failed.set(true); true }
            mp.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            mp.setDataSource(context.applicationContext, Uri.parse(uri))
            mp.prepare()
            mp.start()
            val end = System.currentTimeMillis() + 15000L
            while (!failed.get() && mp.isPlaying && System.currentTimeMillis() < end) Thread.sleep(200)
            !failed.get()
        } catch (e: Exception) {
            false   // the file is gone or cannot be played: caller falls back to a melody
        } finally {
            try { player?.release() } catch (e: Exception) { }
        }
    }

    /** Plays one melody and waits until it ends. Runs on its own thread. */
    fun play(context: Context, sound: Int) {
        if (sound >= MELODIES.size) {
            // custom file chosen: if it vanished, a built-in melody instead of silence
            if (!playFile(context)) play(context, 0)
            return
        }
        var track: AudioTrack? = null
        try {
            val data = synth(MELODIES[sound.coerceIn(0, MELODIES.size - 1)])
            val t = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(22050)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                )
                .setBufferSizeInBytes(data.size * 2)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()
            track = t
            t.write(data, 0, data.size)
            t.play()
            Thread.sleep(data.size * 1000L / 22050 + 200)
        } catch (e: Exception) {
            // no sound this time
        } finally {
            try { track?.release() } catch (e: Exception) { }
        }
    }

    /** Short partial wake lock held only while a beep/azan actually plays. */
    fun wakeLock(context: Context): android.os.PowerManager.WakeLock? = try {
        context.applicationContext.getSystemService(android.os.PowerManager::class.java)
            ?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "myipwidget:beep")
            ?.apply { setReferenceCounted(false); acquire(30_000L) }
    } catch (e: Exception) {
        null
    }
}

class BeepReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val intended = intent.getLongExtra("at", 0L)
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            // next alarm first: playback (or a crash in it) must never lose it
            Beeper.scheduleFrom(app, intended)
            val lock = Beeper.wakeLock(app)
            try {
                // more than 3 minutes late (phone was off/asleep): stay silent
                val late = intended > 0L && System.currentTimeMillis() - intended > 3 * 60_000L
                if (!late) Beeper.play(app, Prefs.beepSound(app))
            } finally {
                try { if (lock?.isHeld == true) lock.release() } catch (e: Exception) { }
                pending.finish()
            }
        }.start()
    }
}

class AzanReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra("key") ?: ""
        val intended = intent.getLongExtra("at", 0L)
        val pending = goAsync()
        val app = context.applicationContext
        Thread {
            Beeper.scheduleAzanFrom(app, intended)
            val lock = Beeper.wakeLock(app)
            try {
                val late = intended > 0L && System.currentTimeMillis() - intended > 3 * 60_000L
                if (!late && key.isNotEmpty() && Prefs.azanSound(app, key)) {
                    // the recording of "Allahu Akbar"; if it cannot play, the phone's own voice, then the chosen melody
                    if (!Beeper.playAzanRecording(app) && !Beeper.sayAllahuAkbar(app)) Beeper.play(app, Prefs.beepSound(app))
                }
            } finally {
                try { if (lock?.isHeld == true) lock.release() } catch (e: Exception) { }
                pending.finish()
            }
        }.start()
    }
}
