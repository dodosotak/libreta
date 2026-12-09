package sk.libreta.app

import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

data class LatLng(val lat: Double, val lng: Double)

/**
 * Orders the stops of a run: the shortest drive from the start (the driver's position) through all stops, keeping the
 * delivery windows where it can – a stop reached after its window counts as much longer, one reached before it waits.
 * Pure (no Android), so it is unit-tested; the travel times come from [RouteMatrix].
 */
object RoutePlanner {

    /** A stop to visit: its window in minutes since midnight (null = any time). */
    data class Stop(val point: LatLng, val windowFrom: Int? = null, val windowTo: Int? = null)

    /** Time spent at each stop (unloading, signature). */
    const val SERVICE_MIN = 10
    /** A minute late costs as much as this many minutes of driving. */
    private const val LATE_WEIGHT = 5.0
    /** Up to this many stops every order is tried; above it a good order is searched for. */
    private const val EXACT_UP_TO = 9

    /**
     * The best order of [stops] as indices into [stops].
     * [seconds]: travel times; with [hasStart] index 0 is the driver's position and stop i is index i + 1, else stop i is i.
     * [startMinute]: now, in minutes since midnight.
     */
    fun order(stops: List<Stop>, hasStart: Boolean, seconds: Array<DoubleArray>, startMinute: Int): List<Int> {
        if (stops.size <= 1) return stops.indices.toList()
        val offset = if (hasStart) 1 else 0

        fun cost(route: IntArray): Double {
            var t = startMinute * 60.0
            var penalty = 0.0
            var at = if (hasStart) 0 else -1
            for (i in route) {
                val node = i + offset
                if (at >= 0) t += seconds[at][node]
                val s = stops[i]
                s.windowFrom?.let { if (t < it * 60.0) t = it * 60.0 }
                s.windowTo?.let { if (t > it * 60.0) penalty += (t - it * 60.0) * LATE_WEIGHT }
                t += SERVICE_MIN * 60.0
                at = node
            }
            return t - startMinute * 60.0 + penalty
        }

        if (stops.size <= EXACT_UP_TO) {
            var best = stops.indices.toList().toIntArray()
            var bestCost = cost(best)
            permutations(stops.size) { p ->
                val c = cost(p)
                if (c < bestCost) {
                    bestCost = c
                    best = p.copyOf()
                }
            }
            return best.toList()
        }

        // Several starting orders (nearest neighbour and a few shuffles), each improved until nothing helps; the best wins.
        // One start alone often gets stuck in a local optimum, which shows as a route that is visibly not the shortest.
        val nearest = run {
            val left = stops.indices.toMutableSet()
            val route = mutableListOf<Int>()
            var at = if (hasStart) 0 else -1
            while (left.isNotEmpty()) {
                val next = if (at < 0) left.first() else left.minBy { seconds[at][it + offset] }
                route += next
                left -= next
                at = next + offset
            }
            route.toIntArray()
        }
        val random = java.util.Random(stops.size.toLong())
        val starts = listOf(nearest) + List(if (stops.size <= 30) 7 else 3) {
            stops.indices.shuffled(random).toIntArray()
        }
        var best = nearest
        var bestCost = Double.MAX_VALUE
        for (s in starts) {
            val route = improve(s, ::cost)
            val c = cost(route)
            if (c < bestCost) { best = route; bestCost = c }
        }
        return best.toList()
    }

    /**
     * Local search: reverse a piece (2-opt) and move a piece of 1–3 stops elsewhere, as is or reversed (or-opt),
     * as long as the route gets shorter.
     */
    private fun improve(start: IntArray, cost: (IntArray) -> Double): IntArray {
        var best = start
        var bestCost = cost(best)
        val n = best.size
        var improved = true
        var rounds = 0
        while (improved && rounds++ < 200) {
            improved = false
            for (i in 0 until n - 1) for (j in i + 1 until n) {
                val candidate = best.copyOf().also { it.reverse(i, j + 1) }
                val c = cost(candidate)
                if (c < bestCost - 0.5) { best = candidate; bestCost = c; improved = true }
            }
            for (len in 1..minOf(3, n - 1)) for (i in 0..n - len) for (j in 0..n - len) {
                if (i == j) continue
                for (flip in if (len == 1) listOf(false) else listOf(false, true)) {
                    val list = best.toMutableList()
                    val piece = List(len) { list.removeAt(i) }.let { if (flip) it.reversed() else it }
                    list.addAll(j, piece)
                    val candidate = list.toIntArray()
                    val c = cost(candidate)
                    if (c < bestCost - 0.5) { best = candidate; bestCost = c; improved = true }
                }
            }
        }
        return best
    }

    /** Heap's algorithm – calls [visit] with every order of 0 until [n] (the array is reused). */
    private fun permutations(n: Int, visit: (IntArray) -> Unit) {
        val a = IntArray(n) { it }
        val c = IntArray(n)
        visit(a)
        var i = 0
        while (i < n) {
            if (c[i] < i) {
                val k = if (i % 2 == 0) 0 else c[i]
                val tmp = a[k]; a[k] = a[i]; a[i] = tmp
                visit(a)
                c[i]++
                i = 0
            } else {
                c[i] = 0
                i++
            }
        }
    }

    /** Straight-line distance in metres. */
    fun meters(a: LatLng, b: LatLng): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLng = Math.toRadians(b.lng - a.lng)
        val h = sin(dLat / 2).pow(2) + cos(Math.toRadians(a.lat)) * cos(Math.toRadians(b.lat)) * sin(dLng / 2).pow(2)
        return 2 * r * asin(sqrt(h))
    }

    /** Travel times guessed from straight lines (roads ~1.35× longer, ~55 km/h) – when the road router can't be reached. */
    fun straightLineSeconds(points: List<LatLng>): Array<DoubleArray> =
        Array(points.size) { i -> DoubleArray(points.size) { j -> meters(points[i], points[j]) * 1.35 / (55_000.0 / 3600) } }
}
