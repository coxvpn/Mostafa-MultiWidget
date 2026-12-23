package app.myipwidget

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale

/**
 * The dollar rate, read from the newest post of a public channel page that mentions "دلار"
 * (the page has no fixed layout we can rely on, so the page text is searched, not its tags).
 * TGJU's JSON feed is the fallback source when the channel page does not answer.
 */
class PriceLine(val label: String, val value: String, val unit: String)
class PriceGroup(val titleRes: Int, val lines: List<PriceLine>)
class Prices(val updated: String?, val groups: List<PriceGroup>) {
    fun isEmpty() = groups.all { it.lines.isEmpty() }
    fun lineCount() = groups.sumOf { it.lines.size }
}

object Rate {
    const val URL = "https://eitaa.com/talaclinic1"

    /** After a failed fetch, wait this long before trying again: no 20-second
     *  retry loop re-downloading the channel page while offline. */
    const val FAILURE_BACKOFF_MS = 5 * 60 * 1000L

    private const val SOURCE_CHANNEL = "channel"
    private const val SOURCE_TGJU = "tgju"

    /** Single-flight: one rate fetch at a time, so a slow answer cannot race a newer one. */
    private val lock = Any()

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("rate", Context.MODE_PRIVATE)

    private fun latinDigits(text: String): String = buildString(text.length) {
        for (c in text) {
            append(
                when (c) {
                    in '۰'..'۹' -> '0' + (c - '۰')
                    in '٠'..'٩' -> '0' + (c - '٠')
                    '٬', '،' -> ','
                    // bidi/format marks in remote text must not reorder what is shown
                    '\u202A', '\u202B', '\u202C', '\u202D', '\u202E',
                    '\u2066', '\u2067', '\u2068', '\u2069',
                    '\u200E', '\u200F', '\u061C', '\uFEFF', '\u200B' -> ' '
                    else -> if (c.isISOControl() && c != '\n' && c != '\t') ' ' else c
                },
            )
        }
    }

    private fun cleanText(html: String): String = latinDigits(
        html.replace(Regex("<[^>]*>"), " ").replace("&nbsp;", " ").replace(Regex("&[a-zA-Z#0-9]+;"), " "),
    )

    // ------------------------------------------------------------ number guards
    /**
     * A written number as plain digits, or null when its thousand separators
     * are malformed. "268,300" and "268.300" (dot as thousand separator) both
     * give "268300"; "26,83,00" is rejected instead of being silently glued
     * into a wrong value. A decimal part ("41.32", silver ounce) is kept only
     * when [allowDecimal] and returned with its dot.
     */
    internal fun parseGroupedNumber(raw: String, allowDecimal: Boolean = false): String? {
        val text = raw.trim()
        if (text.isEmpty() || !text[0].isDigit()) return null
        if (text.contains(',')) {
            val dot = text.indexOf('.')
            val intPart = if (dot >= 0) text.substring(0, dot) else text
            val frac = if (dot >= 0) text.substring(dot + 1) else null
            if (frac != null && (!allowDecimal || frac.isEmpty() || !frac.all { it.isDigit() })) return null
            val groups = intPart.split(',')
            if (groups[0].length !in 1..3 || !groups[0].all { it.isDigit() }) return null
            if (groups.drop(1).any { it.length != 3 || !it.all { c -> c.isDigit() } }) return null
            val digits = groups.joinToString("")
            return if (frac != null) "$digits.$frac" else digits
        }
        if (text.contains('.')) {
            val parts = text.split('.')
            if (parts.any { it.isEmpty() || !it.all { c -> c.isDigit() } }) return null
            // dots as thousand separators: every group after the first has 3 digits
            if (parts.size > 1 && parts.drop(1).all { it.length == 3 } && parts[0].length in 1..3 &&
                !(allowDecimal && parts.size == 2 && parts[1].length != 3)
            ) {
                // "41.320" for a decimal-priced line is a decimal, not 41320
                if (allowDecimal && parts.size == 2 && parts[0].toLong() < 1000L) return text
                return parts.joinToString("")
            }
            return if (allowDecimal && parts.size == 2) text else null
        }
        return if (text.all { it.isDigit() }) text else null
    }

    /** Plausible Toman ranges; a value outside is a parse error or a Rial value read as Toman (or the reverse). */
    private fun plausibleDollar(value: Long) = value in 5_000L..10_000_000L
    private fun plausibleGoldGram(value: Long) = value in 500_000L..1_000_000_000L

    /**
     * Rejects an absurd jump from the saved value: a mis-parse (a dropped digit,
     * Rial read as Toman) is typically 10x off, and even a genuine crisis move
     * does not pass 25% between refreshes. The 25% rule only applies while the
     * saved value is younger than two days, so a real large move is accepted
     * once the saved value is old instead of being rejected forever.
     */
    internal fun plausibleJump(newValue: Long, savedValue: Long?, savedAtMs: Long, nowMs: Long): Boolean {
        if (savedValue == null || savedValue <= 0L) return true
        val ratio = newValue.toDouble() / savedValue.toDouble()
        if (ratio < 0.5 || ratio > 2.0) return false
        val savedAge = nowMs - savedAtMs
        if (savedAge in 0 until 48L * 60 * 60 * 1000 && (ratio < 0.75 || ratio > 1.25)) return false
        return true
    }

    /** Every rate written after the word "دلار" in the page (as digits only), the oldest post first. */
    fun history(html: String): List<String> {
        val text = cleanText(html)
        // the line looks like "دلار: 268,300 تومان"; a number after the word is the fallback
        var found = Regex("دلار\\s*[:：]\\s*([0-9][0-9,.]{3,})").findAll(text).toList()
        if (found.isEmpty()) found = Regex("دلار[^0-9]{0,40}([0-9][0-9,.]{3,})").findAll(text).toList()
        return found.mapNotNull { m ->
            val digits = parseGroupedNumber(m.groupValues[1].trimEnd(',', '.')) ?: return@mapNotNull null
            digits.takeIf { it.toLongOrNull()?.let { v -> plausibleDollar(v) } == true }
        }
    }

    /** The newest number written after the word "دلار" (as digits only), or null. */
    fun parse(html: String): String? = history(html).lastOrNull()

    fun cached(context: Context): String? = prefs(context).getString("digits", null)

    /** When the saved rate was read (0 = never), for the "10 minutes ago" line. */
    fun cachedAt(context: Context): Long = prefs(context).getLong("time", 0L)

    /** When the saved rate was read (epoch ms, 0 = never), for a staleness indicator. */
    fun rateUpdatedAt(context: Context): Long = cachedAt(context)

    private const val GOLD_LABEL = "گرم 18 تهران"
    private val TGJU_FEEDS = listOf("https://call1.tgju.org/ajax.json", "https://call3.tgju.org/ajax.json")

    /** Every value written for [label] ("label: number") in the page, oldest first, as digits. */
    private fun series(text: String, label: String): List<String> {
        val words = label.split(" ").joinToString("[\\s\\u200c]+") { Regex.escape(it) }
        return Regex(words + "\\s*[:：]\\s*([0-9][0-9,.]*)").findAll(text)
            .mapNotNull { m ->
                val digits = parseGroupedNumber(m.groupValues[1].trimEnd(',', '.')) ?: return@mapNotNull null
                digits.takeIf { it.toLongOrNull()?.let { v -> plausibleGoldGram(v) } == true }
            }.toList()
    }

    /**
     * Saves a new value from [source]; a value that differs from the saved one makes the saved
     * one the "previous" (the arrow/percent compares with it). When the source switches
     * (channel <-> TGJU) the previous is cleared instead: the two sources quote slightly
     * different prices, so comparing across them would fake a change percent that never
     * happened. The percent reappears at the next change from the same source.
     */
    private fun store(
        p: SharedPreferences, edit: SharedPreferences.Editor, key: String, prevKey: String,
        sourceKey: String, source: String, digits: String, olderSeed: String?,
    ) {
        val before = p.getString(key, null)
        val beforeSource = p.getString(sourceKey, null)
        edit.putString(key, digits)
        edit.putString(sourceKey, source)
        when {
            before != null && beforeSource != null && beforeSource != source -> edit.remove(prevKey)
            before != null && before != digits -> edit.putString(prevKey, before)
            p.getString(prevKey, null) == null && olderSeed != null -> edit.putString(prevKey, olderSeed)
            // first read: the page lists older posts, so the arrow shows at once
        }
    }

    fun cachedGold(context: Context): String? = prefs(context).getString("gold_digits", null)

    fun formatGold(digits: String?): String {
        val value = digits?.toLongOrNull() ?: return "…"
        return "%,d".format(Locale.US, value)
    }

    /** True when the last fetch attempt failed and the backoff has not run out yet. */
    private fun backingOff(p: SharedPreferences): Boolean {
        val attempt = p.getLong("attempt", 0L)
        return attempt > p.getLong("time", 0L) &&
            System.currentTimeMillis() - attempt in 0 until FAILURE_BACKOFF_MS
    }

    /** Reads the page again if the saved rate is older than [maxAgeMs]. Call from a background thread. */
    fun refreshIfStale(context: Context, maxAgeMs: Long) {
        synchronized(lock) {
            if (!Prefs.showRate(context) && !Prefs.showGold(context)) return
            val p = prefs(context)
            val age = System.currentTimeMillis() - p.getLong("time", 0L)
            if (p.contains("digits") && age in 0..maxAgeMs) return
            if (backingOff(p)) return
            fetchLocked(context, p)
        }
    }

    /**
     * One fetch attempt (channel first, TGJU fallback), recording the attempt
     * time first so a failure backs off instead of retrying on every check.
     * The saved timestamp only moves when a dollar value was actually accepted,
     * so an old price is never presented as fresh. Caller holds [lock].
     */
    private fun fetchLocked(context: Context, p: SharedPreferences): ChannelRead? {
        p.edit().putLong("attempt", System.currentTimeMillis()).apply()
        val result = IpLookup.httpGetChecked(URL, 600_000)
        // a truncated page is missing its newest posts: parsing it would stamp
        // an older price as current, so it counts as no answer at all
        val read = if (result != null && !result.truncated) readChannel(p, result.body) else null
        if (read?.dollarAccepted != true) {
            readFallback(p, needGold = read?.goldAccepted != true)
        }
        return read
    }

    private class ChannelRead(val prices: Prices, val history: List<String>, val dollarAccepted: Boolean, val goldAccepted: Boolean)

    /**
     * Fresh price table for the rate tab, fetched through the same gate as the
     * background refresh (single-flight, failure backoff, truncation check):
     * reopening the tab does not re-download the page in a loop. Returns the
     * parsed table (possibly partial — only the newest post's lines), or null
     * when no fresh table could be read and the saved one should stay.
     * Call from a background thread.
     */
    fun fetchChannelPrices(context: Context): Prices? = synchronized(lock) {
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("time", 0L)
        if (age in 0 until 60_000L) return savedPrices(context).takeIf { !it.isEmpty() }
        if (backingOff(p)) return null
        fetchLocked(context, p)?.prices?.takeIf { !it.isEmpty() }
    }

    /** Fresh intraday dollar history for the chart, through the same gate as [fetchChannelPrices]. Background thread. */
    fun fetchChannelHistory(context: Context): List<String> = synchronized(lock) {
        val p = prefs(context)
        val age = System.currentTimeMillis() - p.getLong("time", 0L)
        if (age in 0 until 60_000L) return savedHistory(context).map { it.toString() }
        if (backingOff(p)) return emptyList()
        fetchLocked(context, p)?.history.orEmpty()
    }

    private fun readChannel(p: SharedPreferences, body: String): ChannelRead {
        val list = history(body)
        val gold = series(cleanText(body), GOLD_LABEL)
        val now = System.currentTimeMillis()
        val edit = p.edit()
        var dollarAccepted = false
        var goldAccepted = false
        val digits = list.lastOrNull()
        if (digits != null && plausibleJump(digits.toLong(), p.getString("digits", null)?.toLongOrNull(), p.getLong("time", 0L), now)) {
            dollarAccepted = true
            recordDaily(edit, p, digits)
            edit.putString("history", list.takeLast(40).joinToString(","))
            store(p, edit, "digits", "prev", "src", SOURCE_CHANNEL, digits, list.dropLast(1).lastOrNull { it != digits })
            edit.putLong("time", now)
        }
        if (gold.isNotEmpty()) {
            val g = gold.last()
            if (plausibleJump(g.toLong(), p.getString("gold_digits", null)?.toLongOrNull(), p.getLong("time", 0L), now)) {
                goldAccepted = true
                store(p, edit, "gold_digits", "gold_prev", "gold_src", SOURCE_CHANNEL, g, gold.dropLast(1).lastOrNull { it != g })
            }
        }
        edit.apply()
        val fresh = prices(body)
        if (!fresh.isEmpty()) savePricesInto(p, fresh)
        return ChannelRead(fresh, list, dollarAccepted, goldAccepted)
    }

    /** The dollar and the 18-carat gram (Toman) from the JSON feed of tgju.org (prices there are in Rial). */
    fun parseTgju(json: String): Pair<String?, String?> {
        val (dollarRaw, goldRaw) = parseTgjuRaw(json)
        return Pair(
            dollarRaw?.let { rialToToman(it, 1_000_000L)?.takeIf { v -> plausibleDollar(v) }?.toString() },
            goldRaw?.let { rialToToman(it, 100_000_000L)?.takeIf { v -> plausibleGoldGram(v) }?.toString() },
        )
    }

    /** The raw "p" values of the TGJU feed, before the Rial/Toman decision. */
    private fun parseTgjuRaw(json: String): Pair<Long?, Long?> {
        return try {
            val current = JSONObject(json).getJSONObject("current")
            fun raw(key: String): Long? =
                current.optJSONObject(key)?.optString("p")?.let { parseGroupedNumber(it.filter { c -> c.isDigit() || c == ',' }) }
                    ?.toLongOrNull()
            Pair(raw("price_dollar_rl"), raw("geram18"))
        } catch (e: Exception) {
            Pair(null, null)
        }
    }

    /**
     * TGJU quotes in Rial, so the value is divided by 10 — unless it is already
     * below [rialFloor], which means the feed has switched to Toman and dividing
     * would shrink the price tenfold.
     */
    private fun rialToToman(raw: Long, rialFloor: Long): Long = if (raw >= rialFloor) raw / 10 else raw

    /** Picks the Rial or Toman reading of a TGJU value, whichever is closer to the saved price. */
    private fun tgjuToman(raw: Long, saved: Long?, rialFloor: Long): Long {
        if (saved == null || saved <= 0L) return rialToToman(raw, rialFloor)
        val asRial = raw / 10
        val ratioRial = Math.abs(Math.log(asRial.toDouble() / saved.toDouble()))
        val ratioToman = Math.abs(Math.log(raw.toDouble() / saved.toDouble()))
        return if (ratioRial <= ratioToman) asRial else raw
    }

    private fun readFallback(p: SharedPreferences, needGold: Boolean = true): Boolean {
        for (url in TGJU_FEEDS) {
            val result = IpLookup.httpGetChecked(url, 3_000_000) ?: continue
            if (result.truncated) continue
            val (dollarRaw, goldRaw) = parseTgjuRaw(result.body)
            if (dollarRaw == null && goldRaw == null) continue
            val now = System.currentTimeMillis()
            val edit = p.edit()
            var dollarAccepted = false
            if (dollarRaw != null) {
                val saved = p.getString("digits", null)?.toLongOrNull()
                val dollar = tgjuToman(dollarRaw, saved, 1_000_000L)
                if (plausibleDollar(dollar) && plausibleJump(dollar, saved, p.getLong("time", 0L), now)) {
                    dollarAccepted = true
                    recordDaily(edit, p, dollar.toString())
                    store(p, edit, "digits", "prev", "src", SOURCE_TGJU, dollar.toString(), null)
                    edit.putLong("time", now)
                }
            }
            if (needGold && goldRaw != null) {
                val savedGold = p.getString("gold_digits", null)?.toLongOrNull()
                val gold = tgjuToman(goldRaw, savedGold, 100_000_000L)
                if (plausibleGoldGram(gold) && plausibleJump(gold, savedGold, p.getLong("time", 0L), now)) {
                    store(p, edit, "gold_digits", "gold_prev", "gold_src", SOURCE_TGJU, gold.toString(), null)
                }
            }
            edit.apply()
            if (dollarAccepted) return true
            // this feed answered but its dollar was rejected: the other feed
            // would quote the same, so do not download it too
            if (dollarRaw != null) return false
        }
        return false
    }

    /** Lines the source writes in thousand Toman (coins and mazneh), scaled to Toman for display. */
    private val THOUSAND_LABELS = setOf(
        "مظنه تهران", "ربع سکه", "نیم سکه", "سکه طرح جدید", "سکه طرح قدیم", "سکه یک گرمی",
    )

    /** Multiplies a thousand-Toman line by 1000; the magnitude guard avoids double-scaling
     *  if the source ever writes full Toman (a coin is then already in the hundreds of millions). */
    fun displayValue(label: String, value: String): String {
        if (label !in THOUSAND_LABELS) return value
        val number = value.replace(",", "").toLongOrNull() ?: return value
        if (number !in 1_000L until 10_000_000L) return value
        return String.format(Locale.US, "%,d", number * 1000)
    }

    private val PRICE_SPEC = listOf(
        R.string.prices_gold to listOf(
            "گرم 18 تهران", "خرید متفرقه", "انس طلا", "یک گرم طلای 24 عیار", "یک گرم طلای 20 عیار",
            "یک گرم طلای 21 عیار", "مظنه تهران", "انس نقره",
        ),
        R.string.prices_currency to listOf("دلار", "یورو", "درهم"),
        R.string.prices_coin to listOf("ربع سکه", "نیم سکه", "سکه طرح جدید", "سکه طرح قدیم", "سکه یک گرمی"),
    )

    /** Plausible range (Toman, before thousand-scaling) for a price-table line, or null for no check. */
    private fun plausibleLine(label: String, value: Double): Boolean = when (label) {
        "دلار", "یورو" -> value in 5_000.0..10_000_000.0
        "درهم" -> value in 1_000.0..2_000_000.0
        "انس طلا" -> value in 100.0..100_000.0
        "انس نقره" -> value in 1.0..10_000.0
        in THOUSAND_LABELS -> value in 1_000.0..10_000_000.0
        else -> value in 100_000.0..2_000_000_000.0   // gold gram lines
    }

    /**
     * The text of the newest price post only. Each post starts with its
     * "آخرین بروزرسانی: HH:MM" header, so the newest post is everything from
     * the last header on. Without a header, only the tail around the last
     * price lines is used. Lines the newest post does not have stay absent
     * instead of being filled in from an older post and shown as current.
     */
    internal fun newestPostText(text: String): String {
        val header = Regex("آخرین[\\s\\u200c]+بروزرسانی").findAll(text).lastOrNull()
        if (header != null) return text.substring(header.range.first)
        return text.takeLast(1500)
    }

    /** The gold, currency and coin lines of the newest post ("label: number unit"). */
    fun prices(html: String): Prices {
        val text = newestPostText(cleanText(html))
        val time = Regex("آخرین\\s+بروزرسانی\\s*[:：]\\s*([0-9]{1,2})\\s*[:：]\\s*([0-9]{2})").find(text)
            ?.let { it.groupValues[1] + ":" + it.groupValues[2] }
        val groups = PRICE_SPEC.map { (title, labels) ->
            PriceGroup(
                title,
                labels.mapNotNull { label ->
                    val words = label.split(" ").joinToString("[\\s\\u200c]+") { Regex.escape(it) }
                    val match = Regex(words + "\\s*[:：]\\s*([0-9][0-9,]*(?:\\.[0-9]+)?)\\s*(تومان|دلار|ریال)?")
                        .find(text) ?: return@mapNotNull null
                    val unit = match.groupValues[2]
                    // only the ounce lines are decimal-priced; elsewhere a dot is a thousand separator
                    val parsed = parseGroupedNumber(match.groupValues[1], allowDecimal = label == "انس طلا" || label == "انس نقره")
                        ?: return@mapNotNull null
                    var number = parsed.toDoubleOrNull() ?: return@mapNotNull null
                    // a line written in Rial is shown in Toman like the others
                    if (unit == "ریال") number /= 10.0
                    if (!plausibleLine(label, number)) return@mapNotNull null
                    val shown = if (parsed.contains('.') && unit != "ریال") parsed
                        else String.format(Locale.US, "%,d", Math.round(number))
                    PriceLine(label, displayValue(label, shown), if (unit == "ریال") "تومان" else unit)
                },
            )
        }
        return Prices(time, groups)
    }

    private fun encodePrices(p: Prices): String = buildString {
        append("U|").append(p.updated ?: "").append('\n')
        p.groups.forEachIndexed { gi, g ->
            for (l in g.lines) append(gi).append('|').append(l.label).append('|').append(l.value).append('|').append(l.unit).append('\n')
        }
    }

    private fun decodePrices(text: String): Prices {
        var updated: String? = null
        val lists = PRICE_SPEC.map { ArrayList<PriceLine>() }
        for (line in text.lines()) {
            val parts = line.split('|')
            if (parts.size >= 2 && parts[0] == "U") { updated = parts[1].ifEmpty { null }; continue }
            if (parts.size == 4) {
                val gi = parts[0].toIntOrNull() ?: continue
                if (gi in lists.indices) lists[gi].add(PriceLine(parts[1], displayValue(parts[1], parts[2]), parts[3]))
            }
        }
        return Prices(updated, PRICE_SPEC.mapIndexed { i, spec -> PriceGroup(spec.first, lists[i]) })
    }

    fun savedPrices(context: Context): Prices = decodePrices(prefs(context).getString("prices", "") ?: "")

    /**
     * Saves a price table only when it is at least as complete as the saved
     * one: a partial newest post (or a half-parsed page) must not overwrite a
     * complete table, or the missing lines would vanish from the cache.
     */
    private fun savePricesInto(p: SharedPreferences, fresh: Prices) {
        if (fresh.isEmpty()) return
        val saved = decodePrices(p.getString("prices", "") ?: "")
        if (fresh.lineCount() < saved.lineCount()) return
        p.edit().putString("prices", encodePrices(fresh)).putLong("prices_time", System.currentTimeMillis()).apply()
    }

    fun savePrices(context: Context, p: Prices) = savePricesInto(prefs(context), p)

    /** One dollar value per calendar day ("yyyyMMdd:value,..."), for the weekly/monthly chart. */
    private fun dayKey(cal: Calendar): String =
        String.format(Locale.US, "%04d%02d%02d", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH))

    private fun todayKey(): String = dayKey(Calendar.getInstance())

    private fun recordDaily(edit: SharedPreferences.Editor, p: SharedPreferences, digits: String) {
        val value = digits.toLongOrNull() ?: return
        val days = LinkedHashMap<String, Long>()
        for (part in (p.getString("daily", "") ?: "").split(',')) {
            val kv = part.split(':')
            if (kv.size == 2) kv[1].toLongOrNull()?.let { days[kv[0]] = it }
        }
        // only a freshly read value is recorded for today (callers guarantee this)
        days[todayKey()] = value
        val kept = days.entries.sortedBy { it.key }.takeLast(90)
        edit.putString("daily", kept.joinToString(",") { it.key + ":" + it.value })
    }

    /**
     * Seeds today's daily value from the cached rate — only when the cached
     * rate was actually read today. A days-old cached value must not be
     * written into the chart as today's price.
     */
    fun seedToday(context: Context) {
        val p = prefs(context)
        val digits = p.getString("digits", null) ?: return
        val readAt = p.getLong("time", 0L)
        if (readAt == 0L) return
        val readDay = Calendar.getInstance().apply { timeInMillis = readAt }
        if (dayKey(readDay) != todayKey()) return
        val edit = p.edit()
        recordDaily(edit, p, digits)
        edit.apply()
    }

    /** The recorded daily dollar values of the last [days] recorded days, oldest first. */
    fun dailySeries(context: Context, days: Int): List<Long> =
        (prefs(context).getString("daily", "") ?: "").split(',')
            .mapNotNull { part ->
                val kv = part.split(':')
                if (kv.size == 2) kv[0] to (kv[1].toLongOrNull() ?: return@mapNotNull null) else null
            }
            .sortedBy { it.first }.takeLast(days).map { it.second }

    /**
     * The last [days] calendar days ending today, oldest first, with null for
     * days nothing was recorded: a week/month chart shows the real time span
     * with gaps, not the recorded days compressed together.
     */
    fun dailySeriesCalendar(context: Context, days: Int): List<Long?> =
        calendarSeriesFrom(prefs(context).getString("daily", "") ?: "", days, Calendar.getInstance())

    internal fun calendarSeriesFrom(raw: String, days: Int, today: Calendar): List<Long?> {
        val recorded = HashMap<String, Long>()
        for (part in raw.split(',')) {
            val kv = part.split(':')
            if (kv.size == 2) kv[1].toLongOrNull()?.let { recorded[kv[0]] = it }
        }
        val cal = today.clone() as Calendar
        cal.add(Calendar.DAY_OF_YEAR, -(days - 1))
        return (0 until days).map {
            val value = recorded[dayKey(cal)]
            cal.add(Calendar.DAY_OF_YEAR, 1)
            value
        }
    }

    /** The rates of the last posts the page showed (the oldest first), kept for the chart when there is no network. */
    fun savedHistory(context: Context): List<Long> =
        (prefs(context).getString("history", "") ?: "").split(',').mapNotNull { it.toLongOrNull() }

    fun saveHistory(context: Context, list: List<String>) {
        if (list.isEmpty()) return
        prefs(context).edit().putString("history", list.takeLast(40).joinToString(",")).apply()
    }

    /** 1 when the last change of the gold price was a rise, -1 a fall, 0 when none is known. */
    fun goldTrend(context: Context): Int {
        val p = prefs(context)
        val now = p.getString("gold_digits", null)?.toLongOrNull() ?: return 0
        val before = p.getString("gold_prev", null)?.toLongOrNull() ?: return 0
        return now.compareTo(before).coerceIn(-1, 1)
    }

    /** How many percent the last change was (positive: a rise), or null when no change is known. */
    fun changePercent(context: Context): Double? {
        val p = prefs(context)
        val now = p.getString("digits", null)?.toDoubleOrNull() ?: return null
        val before = p.getString("prev", null)?.toDoubleOrNull() ?: return null
        if (before <= 0) return null
        val percent = (now - before) * 100.0 / before
        // a leftover baseline from before the source-switch guard: not a real change
        return if (Math.abs(percent) > 50.0) null else percent
    }

    /** How many percent the gold gram last changed (positive: a rise), or null when unknown. */
    fun goldChangePercent(context: Context): Double? {
        val p = prefs(context)
        val now = p.getString("gold_digits", null)?.toDoubleOrNull() ?: return null
        val before = p.getString("gold_prev", null)?.toDoubleOrNull() ?: return null
        if (before <= 0) return null
        val percent = (now - before) * 100.0 / before
        return if (Math.abs(percent) > 50.0) null else percent
    }

    /** 1 when the last change was a rise, -1 a fall, 0 when no change has been seen yet. */
    fun trend(context: Context): Int {
        val p = prefs(context)
        val now = p.getString("digits", null)?.toLongOrNull() ?: return 0
        val before = p.getString("prev", null)?.toLongOrNull() ?: return 0
        return now.compareTo(before).coerceIn(-1, 1)
    }

    /** "$ 98,500" */
    fun format(digits: String?): String {
        val value = digits?.toLongOrNull() ?: return "$ …"
        return "$ " + "%,d".format(Locale.US, value)
    }
}
