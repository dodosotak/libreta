package sk.libreta.app

import android.content.Context

/**
 * A scanned run being planned: the shipments, where each one is on the map and the order to drive them. Made by
 * [SheetScanner], checked and corrected on the map in [ScanPreviewActivity] (moving a pin, fixing an address), then saved.
 * The blocking methods ([locate], [reorder]) run off the main thread.
 */
class ScanPlan(
    stops: List<ScannedStop>,
    /** Where the route starts (the phone or the depot); null = unknown, the route starts at its first stop. */
    val start: LatLng?,
    /** "Trasa odtiaľto" / "Trasa od skladu (…)" / "Začiatok nie je známy". */
    val startText: String,
    /** Short name of the start for its pin: "Tu", "Sklad". */
    val startLabel: String,
    /** When the run starts, minutes since midnight. */
    private val startMinute: Int,
    /** The save button's text ("Pridať do zásielok", "Dať vodičovi Peter"…). */
    val saveLabel: String,
) {
    /** Where a shipment is: [approximate] = only its town was found, [manual] = placed by hand, [remembered] = from memory. */
    data class Spot(val point: LatLng, val approximate: Boolean, val manual: Boolean = false, val remembered: Boolean = false)

    /** The shipments as they came from the sheet (before corrections on the map). */
    val original: List<ScannedStop> = stops.toList()
    val stops: MutableList<ScannedStop> = stops.toMutableList()
    val spots: MutableList<Spot?> = MutableList(stops.size) { null }

    /** All shipments, the ones on the map in driving order first, then those not found. */
    @Volatile var order: List<Int> = stops.indices.toList()
        private set
    /** False when the driving times are only guessed (the road router did not answer). */
    @Volatile var roadTimes = true
        private set
    /** Driving time of the whole route in seconds (without the stops themselves). */
    @Volatile var driveSeconds = 0.0
        private set

    val missing: List<Int> get() = stops.indices.filter { spots[it] == null }
    val approximate: List<Int> get() = stops.indices.filter { spots[it]?.approximate == true }

    /** Finds shipment [i] on the map: a remembered point first, else the geocoders. Blocking. */
    fun locate(context: Context, i: Int) {
        val s = stops[i]
        val key = RouteMatrix.placeKey(s.street, s.zip, s.city)
        val remembered = if (s.street.isBlank()) null else Repo.rememberedPlace(key)
        spots[i] = remembered?.let { Spot(it.point, approximate = false, manual = it.manual, remembered = true) }
            ?: RouteMatrix.geocode(context, s.street, s.zip, s.city)?.let { Spot(it.point, it.approximate) }
    }

    /** Shipment [i] placed by hand at [point]. */
    fun move(i: Int, point: LatLng) {
        spots[i] = Spot(point, approximate = false, manual = true)
    }

    /** Works out the best order of the shipments on the map. Blocking (asks the road router). */
    fun reorder() {
        val onMap = stops.indices.filter { spots[it] != null }
        val points = listOfNotNull(start) + onMap.map { spots[it]!!.point }
        val times = RouteMatrix.times(points)
        val route = RoutePlanner.order(
            onMap.map { RoutePlanner.Stop(spots[it]!!.point, stops[it].windowFrom, stops[it].windowTo) },
            hasStart = start != null, seconds = times.seconds, startMinute = startMinute,
        )
        val offset = if (start != null) 1 else 0
        val nodes = (if (start != null) listOf(0) else emptyList()) + route.map { it + offset }
        driveSeconds = nodes.zipWithNext { a, b -> times.seconds[a][b] }.sum()
        roadTimes = times.road
        order = route.map { onMap[it] } + missing
    }

    /** The points on the map in driving order (the start first), for the road line. */
    fun routePoints(): List<LatLng> = listOfNotNull(start) + order.mapNotNull { spots[it]?.point }

    /**
     * Remembers the found and the hand-placed points for next time. Town-only finds are not remembered, nor points taken
     * from memory and left where they were.
     */
    fun remember() {
        stops.forEachIndexed { i, s ->
            val spot = spots[i] ?: return@forEachIndexed
            if (s.street.isBlank() || spot.approximate || spot.remembered) return@forEachIndexed
            Repo.rememberPlace(RouteMatrix.placeKey(s.street, s.zip, s.city), s.address, spot.point, spot.manual)
        }
    }
}
