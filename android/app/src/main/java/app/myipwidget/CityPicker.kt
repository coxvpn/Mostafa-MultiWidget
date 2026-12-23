package app.myipwidget

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.widget.EditText
import android.widget.Toast

/**
 * Choosing the city (search by name, or the phone's own position), split out of
 * MainActivity. [onChosen] redraws the main screen; [onFinished] continues whatever
 * flow asked for the city (it also runs when no position could be found).
 */
class CityPicker(
    private val activity: Activity,
    private val onChosen: () -> Unit,
    private val onFinished: () -> Unit,
) {
    // onFinished runs exactly once per flow, also when the person cancels or the
    // search/GPS fails, so the caller can undo ticks that need a city
    private var finished = true

    private fun finishOnce() {
        if (finished) return
        finished = true
        onFinished()
    }

    fun askCity() {
        finished = false
        val input = EditText(activity)
        input.hint = activity.getString(R.string.city_hint)
        input.setSingleLine()
        AlertDialog.Builder(activity)
            .setTitle(R.string.choose_city)
            .setView(input)
            .setPositiveButton(R.string.search) { _, _ -> searchCity(input.text.toString()) }
            .setNeutralButton(R.string.use_gps) { _, _ -> useGps() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishOnce() }
            .setOnCancelListener { finishOnce() }
            .show()
    }

    fun useGps() {
        if (finished) finished = false   // called directly (e.g. after the permission answer)
        val coarse = activity.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val fine = activity.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!coarse && !fine) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION), 6)
            return
        }
        val manager = activity.getSystemService(LocationManager::class.java)
        // the GPS provider needs the fine permission; with only the coarse one the
        // network provider is used, and asking GPS anyway would throw
        val wanted = ArrayList<String>()
        if (coarse || fine) wanted.add(LocationManager.NETWORK_PROVIDER)
        if (fine) wanted.add(LocationManager.GPS_PROVIDER)
        val providers = wanted.filter {
            try { manager.isProviderEnabled(it) } catch (e: Exception) { false }
        }
        if (providers.isEmpty()) {
            Toast.makeText(activity, R.string.gps_off, Toast.LENGTH_LONG).show()
            finishOnce()
            return
        }
        Toast.makeText(activity, R.string.gps_waiting, Toast.LENGTH_LONG).show()
        val handler = Handler(Looper.getMainLooper())
        var done = false
        lateinit var listener: LocationListener
        fun finish(location: Location?) {
            if (done) return
            done = true
            handler.removeCallbacksAndMessages(null)
            try { manager.removeUpdates(listener) } catch (e: Exception) { }
            if (location == null) { Toast.makeText(activity, R.string.gps_failed, Toast.LENGTH_LONG).show(); finishOnce() }
            else gotLocation(location)
        }
        listener = object : LocationListener {
            override fun onLocationChanged(location: Location) = finish(location)
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
            override fun onProviderEnabled(provider: String) {}
            override fun onProviderDisabled(provider: String) {}
        }
        // each provider on its own: one throwing (permission, missing provider)
        // must not stop the other from answering
        var started = 0
        for (provider in providers) {
            try {
                manager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                started++
            } catch (e: Exception) {
                // this provider cannot be used; the other one may still answer
            }
        }
        if (started == 0) {
            finish(null)
            return
        }
        // after 25 seconds, take the last position the phone knew
        handler.postDelayed({
            val last = providers.mapNotNull { provider ->
                try { manager.getLastKnownLocation(provider) } catch (e: Exception) { null }
            }.maxByOrNull { it.time }
            finish(last)
        }, 25000L)
    }

    private fun gotLocation(location: Location) {
        Thread {
            var name = NearCity.nearest(location.latitude, location.longitude) ?: ""
            try {
                if (name.isEmpty() && Geocoder.isPresent()) {
                    val found = Geocoder(activity, java.util.Locale("fa")).getFromLocation(location.latitude, location.longitude, 1)
                    val a = found?.firstOrNull()
                    name = a?.locality ?: a?.subAdminArea ?: a?.adminArea ?: ""
                }
            } catch (e: Exception) {
                // no map service: use the fixed name
            }
            if (name.isEmpty()) {
                try {
                    val url = "https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=10&accept-language=fa&lat=" +
                        location.latitude + "&lon=" + location.longitude
                    val body = IpLookup.httpGet(url, 20000)
                    if (body != null) {
                        val a = org.json.JSONObject(body).optJSONObject("address")
                        if (a != null) {
                            for (key in arrayOf("city", "town", "village", "county", "state")) {
                                val v = a.optString(key, "")
                                if (v.isNotEmpty()) { name = v; break }
                            }
                        }
                    }
                } catch (e: Exception) {
                    // offline: the fixed name below
                }
            }
            if (name.isEmpty()) {
                // a second map service
                try {
                    val url = "https://api.bigdatacloud.net/data/reverse-geocode-client?localityLanguage=fa&latitude=" +
                        location.latitude + "&longitude=" + location.longitude
                    val body = IpLookup.httpGet(url, 20000)
                    if (body != null) {
                        val o = org.json.JSONObject(body)
                        for (key in arrayOf("city", "locality", "principalSubdivision")) {
                            val v = o.optString(key, "")
                            if (v.isNotEmpty()) { name = v; break }
                        }
                    }
                } catch (e: Exception) {
                    // offline
                }
            }
            // no internet service answered: the closest known city, from the list inside the app
            if (name.isEmpty()) name = NearCity.name(location.latitude, location.longitude)
            name = IpLookup.clean(name)
            if (name.isEmpty()) name = activity.getString(R.string.my_location)
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    chooseCity(City(name, "", "", location.latitude, location.longitude))
                }
                // destroyed (e.g. rotated): the new screen owns the ticks now
            }
        }.start()
    }

    private fun searchCity(query: String) {
        Toast.makeText(activity, R.string.searching, Toast.LENGTH_SHORT).show()
        Thread {
            val results = Weather.search(query)
            activity.runOnUiThread {
                if (activity.isFinishing || activity.isDestroyed) return@runOnUiThread
                when {
                    results == null -> { Toast.makeText(activity, R.string.search_failed, Toast.LENGTH_LONG).show(); finishOnce() }
                    results.isEmpty() -> { Toast.makeText(activity, R.string.no_city_found, Toast.LENGTH_LONG).show(); finishOnce() }
                    else -> showCityList(results)
                }
            }
        }.start()
    }

    private fun showCityList(cities: List<City>) {
        val labels = cities.map { c ->
            listOf(c.name, c.region, c.country).filter { it.isNotEmpty() }.joinToString(" - ")
        }.toTypedArray()
        AlertDialog.Builder(activity)
            .setTitle(R.string.pick_city)
            .setItems(labels) { _, index -> chooseCity(cities[index]) }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finishOnce() }
            .setOnCancelListener { finishOnce() }
            .show()
    }

    private fun chooseCity(city: City) {
        // only the city is stored: picking a city must not force the weather on
        // (the tick that asked for the city, if any, is already on)
        Prefs.setCity(activity, city.name, city.lat, city.lon)
        onChosen()
        finishOnce()
    }
}
