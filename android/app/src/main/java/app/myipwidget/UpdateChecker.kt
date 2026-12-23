package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Asking GitHub for the latest release, split out of MainActivity.
 * The quiet check only reports through [onUpdateAvailable] (the small red dot on
 * the home screen); the manual check in settings shows every answer.
 */
class UpdateChecker(
    private val activity: Activity,
    private val onUpdateAvailable: (Boolean) -> Unit,
) {
    @Volatile private var pendingUpdate: Pair<Latest, String>? = null

    private fun gone(): Boolean = activity.isFinishing || activity.isDestroyed

    companion object {
        // one check and one download at a time, across checker instances too
        private val checking = AtomicBoolean(false)
        private val downloading = AtomicBoolean(false)
        private val manualQueued = AtomicBoolean(false)
    }

    private class Latest(val tag: String, val page: String, val apkUrl: String, val notes: String)

    fun checkUpdate() {
        val known = pendingUpdate
        if (known != null) {   // the check already found it: show the changes and the buttons at once
            showUpdateDialog(known.first, known.second)
            return
        }
        if (gone()) return
        Toast.makeText(activity, R.string.update_checking, Toast.LENGTH_SHORT).show()
        lookForUpdate(manual = true)
    }

    private fun mineVersion(): String =
        try { activity.packageManager.getPackageInfo(activity.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    private fun lookForUpdate(manual: Boolean) {
        if (!checking.compareAndSet(false, true)) {
            if (manual) manualQueued.set(true)   // run once more, with dialogs, after the quiet check
            return
        }
        Thread {
            var latest: Latest? = null
            try {
                val body = IpLookup.httpGet("https://api.github.com/repos/coxvpn/Mostafa-MultiWidget/releases/latest", 400000)
                if (body != null) {
                    val o = org.json.JSONObject(body)
                    var apk = ""
                    val assets = o.optJSONArray("assets")
                    if (assets != null) {
                        for (i in 0 until assets.length()) {
                            val a = assets.getJSONObject(i)
                            val name = a.optString("name", "")
                            val url = a.optString("browser_download_url", "")
                            if (name.lowercase().endsWith(".apk") && Updater.isAllowedApkUrl(url)) { apk = url; break }
                        }
                    }
                    latest = Latest(o.optString("tag_name", ""), o.optString("html_url", ""), apk, plainNotes(o.optString("body", "")))
                }
            } catch (e: Exception) {
                // no answer
            }
            checking.set(false)
            if (!manual && manualQueued.getAndSet(false)) lookForUpdate(manual = true)
            activity.runOnUiThread {
                if (gone()) return@runOnUiThread
                val mine = mineVersion()
                val found = latest
                if (found == null || found.tag.isEmpty()) {
                    if (manual) Toast.makeText(activity, R.string.update_failed, Toast.LENGTH_LONG).show()
                } else if (versionNewer(found.tag, mine)) {
                    pendingUpdate = Pair(found, mine)
                    onUpdateAvailable(true)
                    if (manual) showUpdateDialog(found, mine)
                } else {
                    pendingUpdate = null
                    onUpdateAvailable(false)
                    if (manual) Toast.makeText(activity, activity.getString(R.string.update_none, mine), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    private fun plainNotes(markdown: String): String {
        val out = ArrayList<String>()
        for (raw in markdown.replace("\r", "").lines()) {
            var line = raw.trim()
            if (line.startsWith("## ")) continue
            line = line.trimStart('#').trim().replace("**", "").replace("`", "")
            if (line.startsWith("- ") || line.startsWith("* ")) line = "\u2022 " + line.substring(2)
            out.add(line)
        }
        var text = out.joinToString("\n").replace(Regex("\n{3,}"), "\n\n").trim()
        if (text.length > 3000) text = text.substring(0, 3000).trimEnd() + "\u2026"
        return text
    }

    private fun showUpdateDialog(latest: Latest, mine: String) {
        if (gone()) return
        AlertDialog.Builder(activity)
            .setTitle(R.string.update_title)
            .setMessage(activity.getString(R.string.update_found, latest.tag.trimStart('v', 'V'), mine) +
                (if (latest.notes.isNotEmpty()) "\n\n" + activity.getString(R.string.update_changes) + "\n" + latest.notes else ""))
            .setPositiveButton(if (latest.apkUrl.isNotEmpty()) R.string.update_install else R.string.update_open) { _, _ ->
                if (latest.apkUrl.isNotEmpty()) downloadAndInstall(latest.apkUrl) else openPage(latest.page)
            }
            .setNeutralButton(R.string.update_open) { _, _ -> openPage(latest.page) }
            .setNegativeButton(R.string.update_later, null)
            .show()
    }

    fun quietUpdateCheck() {
        val prefs = activity.getSharedPreferences("update_check", android.content.Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong("last", 0L) < 2 * 60_000L) return
        prefs.edit().putLong("last", now).apply()
        lookForUpdate(manual = false)
    }

    private fun versionNewer(a: String, b: String): Boolean {
        val x = a.trimStart('v', 'V').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.trimStart('v', 'V').split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val p = x.getOrElse(i) { 0 }
            val q = y.getOrElse(i) { 0 }
            if (p != q) return p > q
        }
        return false
    }

    private fun openPage(page: String) {
        val ok = try {
            val u = java.net.URL(page)
            u.protocol == "https" && u.host.lowercase() == "github.com" &&
                u.path.startsWith("/coxvpn/Mostafa-MultiWidget")
        } catch (e: Exception) { false }
        val url = if (ok) page else "https://github.com/coxvpn/Mostafa-MultiWidget" + "/releases/latest"
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) } catch (e: Exception) { }
    }

    private fun downloadAndInstall(apkUrl: String) {
        if (gone() || !Updater.isAllowedApkUrl(apkUrl)) return
        if (!downloading.compareAndSet(false, true)) return   // already downloading
        // the phone must allow activity app to install apps: a switch on its own settings page
        if (Build.VERSION.SDK_INT >= 26 && !activity.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(activity, R.string.update_allow_install, Toast.LENGTH_LONG).show()
            try {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, android.net.Uri.parse("package:${activity.packageName}")))
            } catch (e: Exception) { }
            downloading.set(false)
            return
        }
        val bar = android.widget.ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal).apply { max = 100; isIndeterminate = true }
        val label = TextView(activity).apply { text = activity.getString(R.string.update_downloading, 0); setPadding(0, 0, 0, 16) }
        val box = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 32, 48, 8)
            addView(label); addView(bar)
        }
        val dialog = AlertDialog.Builder(activity).setTitle(R.string.update_title).setView(box).setCancelable(false).show()
        Thread {
            val file = Updater.download(activity.applicationContext, apkUrl) { percent ->
                activity.runOnUiThread {
                    if (gone()) return@runOnUiThread
                    if (percent >= 0) {
                        bar.isIndeterminate = false
                        bar.progress = percent
                        label.text = activity.getString(R.string.update_downloading, percent)
                    }
                }
            }
            val started = file != null && Updater.install(activity.applicationContext, file)
            downloading.set(false)
            activity.runOnUiThread {
                try { dialog.dismiss() } catch (e: Exception) { }
                if (!gone() && !started) Toast.makeText(activity, R.string.update_download_failed, Toast.LENGTH_LONG).show()
            }
        }.start()
    }
}
