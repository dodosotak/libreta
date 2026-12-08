package sk.libreta.app

import android.content.Context
import android.location.Geocoder
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

/**
 * Addresses to map points and travel times between points. Blocking network calls – run them off the main thread.
 * Points: the phone's geocoder (Google's on most phones), OpenStreetMap Nominatim when that one gives nothing.
 * Times and the road line on the map: the public OSRM router (OpenStreetMap roads); without it straight lines.
 * Only addresses and coordinates are sent, never names or phone numbers.
 */
object RouteMatrix {

    private const val OSRM = "https://router.project-osrm.org"
    private const val USER_AGENT = "Libreta-Android"

    /** A found place; [approximate] when only the town (not the street) was found. */
    data class Found(val point: LatLng, val approximate: Boolean)

    /** Street first, then without the house number's second part ("133/4" → "133"), then only the town. */
    fun geocode(context: Context, street: String, zip: String, city: String): Found? {
        val town = listOf(zip, city).filter { it.isNotBlank() }.joinToString(" ")
        val exact = listOf(
            listOf(street, town, "Slovensko"),
            listOf(street.replace(Regex("""(\d+)/\d+\w?"""), "$1"), town, "Slovensko"),
            listOf(street, city, "Slovensko"),
        ).map { parts -> parts.filter { it.isNotBlank() }.joinToString(", ") }.distinct()
        if (street.isNotBlank()) for (q in exact) find(context, q)?.let { return Found(it, false) }
        if (city.isNotBlank()) find(context, listOf(town, "Slovensko").joinToString(", "))?.let { return Found(it, true) }
        return null
    }

    private fun find(context: Context, query: String): LatLng? {
        if (Geocoder.isPresent()) {
            try {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale("sk", "SK")).getFromLocationName(query, 1)?.firstOrNull()
                    ?.let { return LatLng(it.latitude, it.longitude) }
            } catch (e: Exception) {
                Log.w("Libreta", "geocoder", e)
            }
        }
        return try {
            val url = "https://nominatim.openstreetmap.org/search?format=json&limit=1&countrycodes=sk,cz&q=" + URLEncoder.encode(query, "UTF-8")
            // Nominatim allows one request a second.
            Thread.sleep(1100)
            val array = JSONArray(get(url))
            if (array.length() == 0) null
            else array.getJSONObject(0).let { LatLng(it.getString("lat").toDouble(), it.getString("lon").toDouble()) }
        } catch (e: Exception) {
            Log.w("Libreta", "nominatim", e)
            null
        }
    }

    /** Driving times in seconds between all [points]; straight-line guesses when the router can't be reached. */
    fun seconds(points: List<LatLng>): Array<DoubleArray> {
        if (points.size < 2) return RoutePlanner.straightLineSeconds(points)
        return try {
            val json = JSONObject(get("$OSRM/table/v1/driving/${coords(points)}?annotations=duration"))
            val rows = json.getJSONArray("durations")
            val straight = RoutePlanner.straightLineSeconds(points)
            Array(points.size) { i ->
                val row = rows.getJSONArray(i)
                DoubleArray(points.size) { j -> if (row.isNull(j)) straight[i][j] else row.getDouble(j) }
            }
        } catch (e: Exception) {
            Log.w("Libreta", "osrm table", e)
            RoutePlanner.straightLineSeconds(points)
        }
    }

    /** The road line through [points] in order, for drawing; null without the router (the map draws straight lines). */
    fun roadLine(points: List<LatLng>): List<LatLng>? {
        if (points.size < 2) return null
        return try {
            val json = JSONObject(get("$OSRM/route/v1/driving/${coords(points)}?overview=full&geometries=geojson"))
            val line = json.getJSONArray("routes").getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
            List(line.length()) { i -> line.getJSONArray(i).let { LatLng(it.getDouble(1), it.getDouble(0)) } }
        } catch (e: Exception) {
            Log.w("Libreta", "osrm route", e)
            null
        }
    }

    private fun coords(points: List<LatLng>) = points.joinToString(";") { "%.6f,%.6f".format(Locale.US, it.lng, it.lat) }

    private fun get(url: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 8000
        connection.readTimeout = 12000
        connection.setRequestProperty("User-Agent", USER_AGENT)
        try {
            if (connection.responseCode != 200) throw java.io.IOException("HTTP ${connection.responseCode}")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
