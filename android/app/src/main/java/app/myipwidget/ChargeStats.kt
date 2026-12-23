package app.myipwidget

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager

/** What can be worked out of the charging history: the use between charges and the habit of charging. */
object ChargeStats {
    /** The time the phone ran on its battery: from [fromLevel] to [toLevel] in [ms]. */
    class Gap(val fromLevel: Int, val toLevel: Int, val ms: Long) {
        val drop: Int get() = fromLevel - toLevel
        val perHour: Double get() = drop * 3_600_000.0 / ms
    }

    private fun gap(from: Int, to: Int, ms: Long): Gap? = if (ms >= 10 * 60_000L && from - to >= 1) Gap(from, to, ms) else null

    /** The run on the battery before charge number [index] (the list is newest first), up to its start; null if unknown. */
    fun gapBefore(sessions: List<ChargeLog.Session>, index: Int): Gap? {
        val newer = sessions.getOrNull(index) ?: return null
        val older = sessions.getOrNull(index + 1) ?: return null
        if (older.charging) return null
        return gap(older.to, newer.from, newer.start - older.end)
    }

    /** The run on the battery since the last charge until now. */
    fun gapNow(sessions: List<ChargeLog.Session>, level: Int, now: Long): Gap? {
        val last = sessions.firstOrNull() ?: return null
        if (last.charging) return null
        return gap(last.to, level, now - last.end)
    }

    /** Percent per hour over all the runs together; null when there is nothing to tell. */
    fun averagePerHour(gaps: List<Gap>): Double? {
        val drop = gaps.fold(0) { sum, g -> sum + g.drop }
        val ms = gaps.fold(0L) { sum, g -> sum + g.ms }
        return if (drop > 0 && ms > 0) drop * 3_600_000.0 / ms else null
    }

    fun median(values: List<Int>): Int {
        if (values.isEmpty()) return 0
        val sorted = values.sorted()
        return if (sorted.size % 2 == 1) sorted[sorted.size / 2] else (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
    }

    /** [tips]: bit 1: it is usually charged to 95% or more; bit 2: it is usually plugged in at 15% or less; 0: the habit is good. */
    class Habit(val start: Int, val end: Int, val count: Int, val tips: Int)

    /** The usual levels the charger is plugged in and pulled out at; needs at least 3 finished charges. */
    fun habit(finished: List<ChargeLog.Session>): Habit? {
        if (finished.size < 3) return null
        val start = median(finished.map { it.from })
        val end = median(finished.map { it.to })
        return Habit(start, end, finished.size, (if (end >= 95) 1 else 0) or (if (start <= 15) 2 else 0))
    }
}

/** What the system tells about the battery's health: the state, and (only on some phones) health, cycles and capacity. */
object BatteryHealth {
    class Info(val state: Int, val soh: Int?, val cycles: Int?, val capacityMah: Int?, val tempC: Double?)

    fun read(context: Context): Info? {
        val intent: Intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val manager = context.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val state = intent.getIntExtra(BatteryManager.EXTRA_HEALTH, 0)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val level = (intent.getIntExtra(BatteryManager.EXTRA_LEVEL, 0) * 100 / scale).coerceIn(0, 100)
        // Android 14 and up: the "state of health" (percent) and the number of charge cycles, where the maker provides them
        val soh = if (android.os.Build.VERSION.SDK_INT >= 34) {
            try { manager?.getIntProperty(10) } catch (e: Exception) { null }?.takeIf { it in 1..100 }
        } else null
        val cycles = intent.getIntExtra("android.os.extra.CYCLE_COUNT", -1).takeIf { it > 0 }
        // the charge left (microamp-hours) divided by the level gives the capacity the battery has now (a rough estimate)
        val counter = try { manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER) } catch (e: Exception) { null }
        val capacity = if (counter != null && counter > 0 && level in 20..100) {
            (counter / 1000.0 / (level / 100.0)).takeIf { it in 1000.0..20000.0 }?.let { Math.round(it).toInt() }
        } else null
        val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE).takeIf { it != Int.MIN_VALUE && it != 0 }?.let { it / 10.0 }
        return Info(state, soh, cycles, capacity, temp)
    }

    /** A few words for the battery card ("health 92% • 230 cycles"), or null when the phone gives neither. */
    fun shortText(context: Context): String? {
        val info = read(context) ?: return null
        val parts = ArrayList<String>()
        info.soh?.let { parts.add(context.getString(R.string.bh_card_soh, it)) }
        info.cycles?.let { parts.add(context.getString(R.string.bh_card_cycles, it)) }
        return if (parts.isEmpty()) null else parts.joinToString(" \u2022 ")
    }
}
