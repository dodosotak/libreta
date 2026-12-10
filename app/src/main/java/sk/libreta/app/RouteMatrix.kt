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

    /** A street found farther than this from the centre of its town is the same street name in another town. */
    private const val MAX_FROM_TOWN_M = 20_000.0

    /**
     * The key of an address in the remembered places: lower case, single spaces, the zip without its space – so the
     * same address read twice (OCR spacing, capitals) finds the same remembered point.
     */
    fun placeKey(street: String, zip: String, city: String): String {
        val text = listOf(street, zip.filter { it.isDigit() }, city).joinToString("|") {
            it.lowercase(Locale("sk", "SK")).replace(Regex("""\s+"""), " ").replace(Regex("""\s*([,/])\s*"""), "$1").trim(' ', ',')
        }
        return java.security.MessageDigest.getInstance("SHA-1").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
    }

    /** Towns already looked up (a sheet repeats them). */
    private val towns = java.util.Collections.synchronizedMap(HashMap<String, LatLng?>())

    /** A place a geocoder answered: [precise] = a street or a house, not only a town or a region. */
    private data class Hit(val point: LatLng, val precise: Boolean)

    /**
     * Street first, then without the house number's second part ("133/4" → "133"), then only the town.
     * A street hit counts only when the geocoder really found the street: for a street it doesn't know (often a word the
     * OCR misread) it answers with the town or the region instead, and that must not pass for the address. It must also
     * lie near its town – the geocoders like to answer with the same street name elsewhere in Slovakia.
     */
    fun geocode(context: Context, street: String, zip: String, city: String): Found? {
        val town = listOf(zip, city).filter { it.isNotBlank() }.joinToString(" ")
        val townPoint = if (city.isBlank()) null else {
            val q = listOf(town, "Slovensko").joinToString(", ")
            towns[q] ?: find(context, q, null, streetLevel = false)?.point.also { if (it != null) towns[q] = it }
        }
        val exact = listOf(
            listOf(street, town, "Slovensko"),
            listOf(street.replace(Regex("""(\d+)/\d+\w?"""), "$1"), town, "Slovensko"),
            listOf(street, city, "Slovensko"),
        ).map { parts -> parts.filter { it.isNotBlank() }.joinToString(", ") }.distinct()
        if (street.isNotBlank()) for (q in exact) find(context, q, townPoint, streetLevel = true)?.let { return Found(it.point, false) }
        return townPoint?.let { Found(it, true) }
    }

    /**
     * The geocoders' best answer for [query]: the first one (they rank by how well it matches), with [streetLevel] only a
     * street or a house, with [near] only within [MAX_FROM_TOWN_M] of it. Null when none fits.
     */
    private fun find(context: Context, query: String, near: LatLng?, streetLevel: Boolean): Hit? {
        fun pick(found: List<Hit>): Hit? = found.firstOrNull { hit ->
            (!streetLevel || hit.precise) && (near == null || RoutePlanner.meters(hit.point, near) <= MAX_FROM_TOWN_M)
        }
        if (Geocoder.isPresent()) {
            try {
                @Suppress("DEPRECATION")
                Geocoder(context, Locale("sk", "SK")).getFromLocationName(query, 5)
                    ?.let { list -> pick(list.map { Hit(LatLng(it.latitude, it.longitude), it.thoroughfare != null || it.subThoroughfare != null) }) }
                    ?.let { return it }
            } catch (e: Exception) {
                Log.w("Libreta", "geocoder", e)
            }
        }
        return try {
            val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=5&countrycodes=sk,cz&q=" + URLEncoder.encode(query, "UTF-8")
            // Nominatim allows one request a second.
            Thread.sleep(1100)
            val array = JSONArray(get(url))
            // place_rank 26 = a street, 30 = a house; lower ranks are towns, parts of towns and regions.
            pick(List(array.length()) { i ->
                array.getJSONObject(i).let { Hit(LatLng(it.getString("lat").toDouble(), it.getString("lon").toDouble()), it.optInt("place_rank") >= 26) }
            })
        } catch (e: Exception) {
            Log.w("Libreta", "nominatim", e)
            null
        }
    }

    /** Travel times in seconds between points; [road] false = guessed from straight lines (the router did not answer). */
    class Times(val seconds: Array<DoubleArray>, val road: Boolean)

    /** Driving times between all [points]; asks the router twice, then guesses from straight lines. */
    fun times(points: List<LatLng>): Times {
        if (points.size < 2) return Times(RoutePlanner.straightLineSeconds(points), true)
        val straight = RoutePlanner.straightLineSeconds(points)
        repeat(2) { attempt ->
            try {
                val json = JSONObject(get("$OSRM/table/v1/driving/${coords(points)}?annotations=duration"))
                val rows = json.getJSONArray("durations")
                return Times(Array(points.size) { i ->
                    val row = rows.getJSONArray(i)
                    DoubleArray(points.size) { j -> if (row.isNull(j)) straight[i][j] else row.getDouble(j) }
                }, true)
            } catch (e: Exception) {
                Log.w("Libreta", "osrm table (attempt ${attempt + 1})", e)
                if (attempt == 0) Thread.sleep(1500)
            }
        }
        return Times(straight, false)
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
