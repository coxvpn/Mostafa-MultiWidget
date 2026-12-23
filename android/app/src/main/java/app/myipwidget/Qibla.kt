package app.myipwidget

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Qibla compass: bearing from the chosen city to the Kaaba, shown on a live compass. Fully offline. */
object Qibla {
    private const val KAABA_LAT = 21.4225
    private const val KAABA_LON = 39.8262

    /** Great-circle initial bearing in degrees from north, 0..360. */
    fun bearing(lat: Double, lon: Double): Double {
        val phi1 = Math.toRadians(lat)
        val phi2 = Math.toRadians(KAABA_LAT)
        val dLon = Math.toRadians(KAABA_LON - lon)
        val y = sin(dLon) * cos(phi2)
        val x = cos(phi1) * sin(phi2) - sin(phi1) * cos(phi2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** A bearing as shown to the person: 0..359, never 360. */
    private fun displayDegrees(bearing: Double): Int =
        ((Math.round(bearing) % 360L) + 360L).toInt() % 360

    fun show(activity: Activity) {
        if (activity.isFinishing || activity.isDestroyed) return
        val lat = Prefs.cityLat(activity)
        val lon = Prefs.cityLon(activity)
        if (lat == null || lon == null) {
            Toast.makeText(activity, R.string.qibla_no_city, Toast.LENGTH_LONG).show()
            return
        }
        val bearing = bearing(lat, lon)
        // the sensors point at magnetic north; the bearing is from true north, so
        // the local magnetic declination has to be added to the phone's heading
        val declination = try {
            android.hardware.GeomagneticField(
                lat.toFloat(), lon.toFloat(), 0f, System.currentTimeMillis(),
            ).declination.toDouble()
        } catch (e: Exception) {
            0.0
        }
        val dp = { v: Int -> (v * activity.resources.displayMetrics.density).toInt() }
        val compass = CompassView(activity, bearing, declination)
        val status = TextView(activity).apply {
            gravity = Gravity.CENTER
            textSize = 14f
            setPadding(dp(16), dp(8), dp(16), 0)
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(16), dp(16), dp(16), dp(8))
            addView(TextView(activity).apply {
                text = activity.getString(
                    R.string.qibla_bearing,
                    Prefs.cityLabel(activity).ifEmpty { Prefs.cityName(activity) },
                    displayDegrees(bearing),
                )
                textSize = 16f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
            })
            addView(compass, LinearLayout.LayoutParams(dp(260), dp(260)).apply { topMargin = dp(12) })
            addView(status)
            addView(TextView(activity).apply {
                text = activity.getString(R.string.qibla_hint)
                textSize = 13f
                alpha = 0.75f
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(8), dp(16), 0)
            })
        }
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.qibla_title)
            .setView(column)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        dialog.setOnDismissListener { compass.stop() }
        dialog.show()
        compass.start { accuracy ->
            status.text = if (accuracy in 0..1) activity.getString(R.string.qibla_calibrate) else ""
        }
        if (!compass.hasSensor) {
            status.text = activity.getString(R.string.qibla_no_sensor, displayDegrees(bearing))
        }
    }

    /** A round compass: the dial turns with the phone, the arrow keeps pointing at the qibla. */
    private class CompassView(context: Context, private val bearing: Double, private val declination: Double = 0.0) : View(context), SensorEventListener {
        private val manager = context.getSystemService(SensorManager::class.java)
        private val rotation = manager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        private val accel = manager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        private val magnet = manager?.getDefaultSensor(Sensor.TYPE_MAGNETIC_FIELD)
        val hasSensor: Boolean = rotation != null || (accel != null && magnet != null)

        private var azimuth = 0f          // where the top of the phone points, degrees from north
        private var smoothed = Float.NaN  // circular smoothing, kept as a unit vector
        private var smoothX = 0f
        private var smoothY = 0f
        private var gravity: FloatArray? = null
        private var geomagnetic: FloatArray? = null
        private var onAccuracy: (Int) -> Unit = {}

        private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF3D6FE0.toInt(); style = Paint.Style.STROKE; strokeWidth = 4f
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF2E9E6B.toInt() }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER; isFakeBoldText = true
        }

        fun start(onAccuracy: (Int) -> Unit) {
            this.onAccuracy = onAccuracy
            val delay = SensorManager.SENSOR_DELAY_UI
            if (rotation != null) manager?.registerListener(this, rotation, delay)
            else {
                accel?.let { manager?.registerListener(this, it, delay) }
                magnet?.let { manager?.registerListener(this, it, delay) }
            }
        }

        fun stop() {
            manager?.unregisterListener(this)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
            if (sensor?.type == Sensor.TYPE_MAGNETIC_FIELD || sensor?.type == Sensor.TYPE_ROTATION_VECTOR) {
                onAccuracy(accuracy)
            }
        }

        override fun onSensorChanged(event: SensorEvent) {
            val matrix = FloatArray(9)
            val ok = when (event.sensor.type) {
                Sensor.TYPE_ROTATION_VECTOR -> {
                    SensorManager.getRotationMatrixFromVector(matrix, event.values); true
                }
                Sensor.TYPE_ACCELEROMETER -> { gravity = event.values.clone(); false }
                Sensor.TYPE_MAGNETIC_FIELD -> { geomagnetic = event.values.clone(); false }
                else -> false
            }
            val ready = if (ok) true else {
                val g = gravity; val m = geomagnetic
                g != null && m != null && SensorManager.getRotationMatrix(matrix, null, g, m)
            }
            if (!ready) return
            val orientation = FloatArray(3)
            SensorManager.getOrientation(matrix, orientation)
            val raw = Math.toDegrees(orientation[0].toDouble()).toFloat()
            // smooth on the circle so 359 -> 0 does not swing the long way round
            val rad = Math.toRadians(raw.toDouble())
            val x = sin(rad).toFloat(); val y = cos(rad).toFloat()
            if (smoothed.isNaN()) { smoothX = x; smoothY = y; smoothed = raw }
            smoothX += (x - smoothX) * 0.15f
            smoothY += (y - smoothY) * 0.15f
            // magnetic heading -> true heading
            azimuth = (Math.toDegrees(atan2(smoothX.toDouble(), smoothY.toDouble())) + declination).toFloat()
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = minOf(cx, cy) - 24f
            textPaint.color = currentTextColor()
            canvas.drawCircle(cx, cy, radius, ink)
            // dial: north marker turns against the phone heading
            canvas.save()
            canvas.rotate(-azimuth, cx, cy)
            textPaint.textSize = radius * 0.18f
            canvas.drawText("N", cx, cy - radius + textPaint.textSize, textPaint)
            canvas.drawText("S", cx, cy + radius - 6f, textPaint)
            canvas.drawText("E", cx + radius - textPaint.textSize * 0.7f, cy + textPaint.textSize * 0.35f, textPaint)
            canvas.drawText("W", cx - radius + textPaint.textSize * 0.7f, cy + textPaint.textSize * 0.35f, textPaint)
            canvas.restore()
            // qibla arrow: bearing relative to where the phone points
            canvas.save()
            canvas.rotate((bearing - azimuth).toFloat(), cx, cy)
            val tipY = cy - radius + 14f
            val path = android.graphics.Path().apply {
                moveTo(cx, tipY)
                lineTo(cx - radius * 0.11f, cy + radius * 0.12f)
                lineTo(cx, cy + radius * 0.02f)
                lineTo(cx + radius * 0.11f, cy + radius * 0.12f)
                close()
            }
            canvas.drawPath(path, arrowPaint)
            canvas.drawText("🕋", cx, tipY - 8f, textPaint.apply { textSize = radius * 0.2f })
            canvas.restore()
            // degree readout in the middle
            textPaint.textSize = radius * 0.2f
            canvas.drawText("${displayDegrees(bearing)}°", cx, cy + radius * 0.42f, textPaint)
        }

        private fun currentTextColor(): Int {
            val typed = context.obtainStyledAttributes(intArrayOf(android.R.attr.textColorPrimary))
            val color = typed.getColor(0, 0xFF888888.toInt())
            typed.recycle()
            return color
        }
    }
}
