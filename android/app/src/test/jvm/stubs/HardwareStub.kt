package android.hardware

class Sensor {
    var type: Int = 0
    companion object {
        const val TYPE_ROTATION_VECTOR = 11
        const val TYPE_ACCELEROMETER = 1
        const val TYPE_MAGNETIC_FIELD = 2
    }
}

class SensorEvent {
    val sensor: Sensor = Sensor()
    val values: FloatArray = FloatArray(3)
}

interface SensorEventListener {
    fun onSensorChanged(event: SensorEvent)
    fun onAccuracyChanged(sensor: Sensor?, accuracy: Int)
}

class SensorManager {
    fun getDefaultSensor(type: Int): Sensor? = null
    fun registerListener(listener: SensorEventListener, sensor: Sensor, delay: Int): Boolean = false
    fun unregisterListener(listener: SensorEventListener) {}
    companion object {
        const val SENSOR_DELAY_UI = 2
        fun getRotationMatrixFromVector(matrix: FloatArray, values: FloatArray) {}
        fun getRotationMatrix(matrix: FloatArray, inclination: FloatArray?, gravity: FloatArray, geomagnetic: FloatArray): Boolean = false
        fun getOrientation(matrix: FloatArray, values: FloatArray): FloatArray = values
    }
}

class GeomagneticField(lat: Float, lon: Float, altitude: Float, time: Long) {
    val declination: Float = 0f
}
