package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/**
 * Shown when a widget is added (and when it is reconfigured): this one widget gets
 * its own layout, background and city. The starting values are the app's current
 * settings, so a new widget first looks exactly like the ones already there.
 */
class WidgetConfigActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private var layout = 0
    private var theme = 0
    private var cityName = ""
    private var cityLat: Double? = null
    private var cityLon: Double? = null

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(Prefs.localized(base))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // if the person backs out, the widget must not be added half-configured
        setResult(RESULT_CANCELED)
        widgetId = intent?.extras?.getInt(
            AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID,
        ) ?: AppWidgetManager.INVALID_APPWIDGET_ID
        if (widgetId == AppWidgetManager.INVALID_APPWIDGET_ID) {
            finish()
            return
        }
        layout = WidgetPrefs.layout(this, widgetId)
        theme = WidgetPrefs.theme(this, widgetId)
        cityName = WidgetPrefs.cityName(this, widgetId)
        cityLat = WidgetPrefs.cityLat(this, widgetId)
        cityLon = WidgetPrefs.cityLon(this, widgetId)

        fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        fun title(text: String, size: Float = 20f) = TextView(this).apply {
            this.text = text
            textSize = size
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            gravity = Gravity.START
        }
        fun choiceButton(label: () -> String, names: Array<String>, current: () -> Int, pick: (Int) -> Unit): Button {
            val button = Button(this).apply { text = label() }
            button.setOnClickListener {
                AlertDialog.Builder(this)
                    .setSingleChoiceItems(names, current()) { dialog, which ->
                        dialog.dismiss()
                        pick(which)
                        button.text = label()
                    }
                    .show()
            }
            return button
        }

        column.addView(title(getString(R.string.widget_config_title)))
        column.addView(TextView(this).apply {
            text = getString(R.string.widget_config_help)
            textSize = 14f
            alpha = 0.75f
            setPadding(0, dp(8), 0, dp(16))
        })

        // the small single-purpose widgets have no layout choice, and the dollar one no city
        val smallKind = SmallWidgetProvider.kindOf(this, widgetId)
        if (smallKind < 0) {
            val layoutNames = resources.getStringArray(R.array.layout_names)
            column.addView(title(getString(R.string.widget_config_layout), 16f))
            column.addView(choiceButton(
                { layoutNames[layout.coerceIn(0, layoutNames.size - 1)] }, layoutNames, { layout },
            ) { layout = it })
        }

        val themeNames = resources.getStringArray(R.array.theme_names)
        column.addView(title(getString(R.string.widget_config_theme), 16f).apply { setPadding(0, dp(16), 0, 0) })
        column.addView(choiceButton(
            { themeNames[theme.coerceIn(0, themeNames.size - 1)] }, themeNames, { theme },
        ) { theme = it })

        val cityButton = Button(this)
        fun paintCity() {
            cityButton.text = getString(
                R.string.widget_config_city,
                cityName.ifEmpty { getString(R.string.widget_config_city_app) },
            )
        }
        paintCity()
        cityButton.setOnClickListener { askCity { paintCity() } }
        if (smallKind != SmallWidgetProvider.KIND_DOLLAR) {
            column.addView(cityButton, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(16) })
        }

        column.addView(Button(this).apply {
            text = getString(R.string.widget_config_save)
            setOnClickListener { save() }
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { topMargin = dp(28) })

        setContentView(ScrollView(this).apply { addView(column) })
        applyInsets()
    }

    /** Android 15 draws edge to edge: keep the content clear of the system bars. */
    private fun applyInsets() {
        val root = findViewById<View>(android.R.id.content)
        root.setOnApplyWindowInsetsListener { view, insets ->
            val bars = insets.getInsets(android.view.WindowInsets.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
    }

    private fun askCity(done: () -> Unit) {
        val input = EditText(this).apply {
            hint = getString(R.string.city_hint)
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.choose_city)
            .setView(input)
            .setPositiveButton(R.string.search) { _, _ -> searchCity(input.text.toString(), done) }
            .setNeutralButton(R.string.widget_config_city_app) { _, _ ->
                cityName = Prefs.cityName(this)
                cityLat = Prefs.cityLat(this)
                cityLon = Prefs.cityLon(this)
                done()
            }
            .show()
    }

    private fun searchCity(query: String, done: () -> Unit) {
        Toast.makeText(this, R.string.searching, Toast.LENGTH_SHORT).show()
        Thread {
            val results = Weather.search(query)
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                when {
                    results == null -> Toast.makeText(this, R.string.search_failed, Toast.LENGTH_LONG).show()
                    results.isEmpty() -> Toast.makeText(this, R.string.no_city_found, Toast.LENGTH_LONG).show()
                    else -> {
                        val labels = results.map { c ->
                            listOf(c.name, c.region, c.country).filter { it.isNotEmpty() }.joinToString(" - ")
                        }.toTypedArray()
                        AlertDialog.Builder(this)
                            .setTitle(R.string.pick_city)
                            .setItems(labels) { _, index ->
                                val city = results[index]
                                cityName = city.name
                                cityLat = city.lat
                                cityLon = city.lon
                                done()
                            }
                            .setNegativeButton(android.R.string.cancel, null)
                            .show()
                    }
                }
            }
        }.start()
    }

    private fun save() {
        WidgetPrefs.save(this, widgetId, layout, theme, cityName, cityLat, cityLon)
        // with a configure screen the system does not call onUpdate for the new widget:
        // draw it here, then report success with its id
        val app = applicationContext
        IpWidget.render(app, IpWidget.describeCached(app))
        IpWidget.refresh(app)
        setResult(RESULT_OK, Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId))
        finish()
    }
}
