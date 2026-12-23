package app.myipwidget

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject

/**
 * The charging history: one record for every time the charger is plugged in, completed when it is pulled out.
 * The last [KEEP] records are kept (the 11th removes the oldest), in the app's storage, so they survive closing the
 * app and restarting the phone. A record that is not finished yet is the one that is "Charging" now.
 */
object ChargeLog {
    /** [end] is 0 while the phone is still charging; [to] is the last level seen (the final one once it is finished). */
    class Session(val start: Long, val end: Long, val from: Int, val to: Int, val source: Int) {
        val charging: Boolean get() = end == 0L
    }

    private const val KEEP = 10
    private const val DUPLICATE_MS = 10_000L          // a second "plugged in" within 10 seconds is the same event
    private const val LATE_MS = 10 * 60_000L          // a state that is looked at this long after the last one is "late"

    private fun prefs(context: Context) = context.getSharedPreferences("charge_log", Context.MODE_PRIVATE)

    /**
     * The saved records, keeping every record that is still readable: one corrupt
     * record is skipped, it must not crash the history or throw the rest away.
     * If the whole text is unreadable it is kept aside under "log_corrupt" instead
     * of being silently overwritten by the next write.
     */
    private fun read(context: Context): MutableList<JSONObject> {
        val raw = prefs(context).getString("log", "[]") ?: "[]"
        val array = try {
            JSONArray(raw)
        } catch (e: Exception) {
            try {
                if (raw.isNotEmpty() && raw != "[]" && !prefs(context).contains("log_corrupt")) {
                    prefs(context).edit().putString("log_corrupt", raw).commit()
                }
            } catch (e2: Exception) { }
            return mutableListOf()
        }
        val out = ArrayList<JSONObject>()
        for (i in 0 until array.length()) {
            val record = array.optJSONObject(i) ?: continue
            if (valid(record)) out.add(record)
        }
        return out
    }

    /** A record is usable only with a real start time and levels inside 0..100. */
    private fun valid(record: JSONObject): Boolean {
        val start = record.optLong("s", 0L)
        if (start <= 0L) return false
        if (!record.has("f") || !record.has("t")) return false
        val from = record.optInt("f", -1)
        val to = record.optInt("t", -1)
        if (from !in 0..100 || to !in 0..100) return false
        if (record.optLong("e", 0L) < 0L) return false
        return true
    }

    private fun write(context: Context, list: List<JSONObject>) {
        val array = JSONArray()
        list.forEach { array.put(it) }
        // commit, not apply: this often runs in a broadcast receiver whose process
        // may be killed right after, and the record must not be lost
        prefs(context).edit().putString("log", array.toString()).commit()
    }

    /** The level (percent) and the plug type of the battery, from [intent] or, when it has none, from the current state. */
    private fun battery(context: Context, intent: Intent?): Pair<Int, Int>? {
        val b = intent?.takeIf { it.hasExtra(BatteryManager.EXTRA_LEVEL) }
            ?: context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val scale = b.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val rawLevel = b.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        if (rawLevel < 0) return null
        val level = (rawLevel * 100 / scale).coerceIn(0, 100)
        return Pair(level, b.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0))
    }

    private fun activeIndex(list: List<JSONObject>): Int = list.indexOfLast { it.optLong("e", 0L) == 0L }

    private fun complete(record: JSONObject, level: Int, time: Long) {
        val start = record.optLong("s", 1L)
        record.put("e", maxOf(time, start, 1L)).put("t", level.coerceIn(0, 100))
    }

    private fun begin(list: MutableList<JSONObject>, level: Int, plugged: Int, now: Long) {
        list.add(JSONObject().put("s", now).put("e", 0L).put("f", level).put("t", level).put("u", now).put("p", plugged))
        while (list.size > KEEP) list.removeAt(0)   // the 11th removes the oldest
    }

    /** The system says: the charger was plugged in. */
    @Synchronized
    fun onConnected(context: Context) {
        val (level, plugged) = battery(context, null) ?: return
        val now = System.currentTimeMillis()
        val list = read(context)
        val i = activeIndex(list)
        if (i >= 0) {
            val open = list[i]
            if (now - open.optLong("s", 0L) < DUPLICATE_MS) {   // the same plug-in seen twice: nothing new
                open.put("t", level).put("u", now)
                write(context, list)
                return
            }
            // the unplug was missed (phone off, app stopped): close that record with the last thing that was seen
            complete(open, open.optInt("t", level), open.optLong("u", open.optLong("s", now)))
        }
        begin(list, level, if (plugged != 0) plugged else BatteryManager.BATTERY_PLUGGED_AC, now)
        write(context, list)
    }

    /** The system says: the charger was pulled out. */
    @Synchronized
    fun onDisconnected(context: Context) {
        val list = read(context)
        val i = activeIndex(list)
        if (i < 0) return   // nothing was recorded as charging: no incomplete record is made
        val level = battery(context, null)?.first ?: list[i].optInt("t", 0)
        complete(list[i], level, System.currentTimeMillis())
        write(context, list)
    }

    /**
     * The battery's state, from a battery broadcast ([intent]) or the current state. It keeps the record of a charge
     * that is going on up to date, starts one the app saw begin without the broadcast, and completes one whose charger
     * is gone. [late]: the state is only looked at now (the app opened, the phone started), so a finished charge is
     * closed with the last level that was seen, not with now.
     */
    @Synchronized
    fun observe(context: Context, intent: Intent? = null, late: Boolean = false) {
        val (level, plugged) = battery(context, intent) ?: return
        val now = System.currentTimeMillis()
        val list = read(context)
        val i = activeIndex(list)
        if (plugged != 0) {
            if (i < 0) {
                begin(list, level, plugged, now)
            } else {
                val open = list[i]
                if (open.optInt("t", -1) == level && now - open.optLong("u", 0L) < 60_000L) return
                open.put("t", level).put("u", now).put("p", plugged)
            }
        } else if (i >= 0) {
            val open = list[i]
            val seen = open.optLong("u", open.optLong("s", now))
            val fresh = !late || now - seen <= LATE_MS
            complete(open, if (fresh) level else open.optInt("t", level), if (fresh) now else seen)
        } else {
            return
        }
        write(context, list)
    }

    /** The records, the newest first (the one that is charging now, if any, is the first). */
    fun list(context: Context): List<Session> {
        return read(context).reversed().map {
            Session(
                it.optLong("s", 0L), it.optLong("e", 0L),
                it.optInt("f", 0).coerceIn(0, 100), it.optInt("t", 0).coerceIn(0, 100),
                it.optInt("p", 0),
            )
        }
    }

    fun clear(context: Context) {
        prefs(context).edit().remove("log").commit()
    }
}
