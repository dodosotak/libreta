package sk.libreta.app

import org.junit.Assert.assertEquals
import org.junit.Test

class RoutePlannerTest {

    private val kosice = LatLng(48.7164, 21.2611)
    private val slanec = LatLng(48.6380, 21.4890)
    private val valaliky = LatLng(48.6190, 21.2830)
    private val drnava = LatLng(48.6420, 20.6430)
    private val betliar = LatLng(48.7050, 20.5110)
    private val revuca = LatLng(48.6830, 20.1170)

    private fun plan(start: LatLng?, stops: List<RoutePlanner.Stop>, minute: Int = 7 * 60 + 15): List<Int> {
        val points = listOfNotNull(start) + stops.map { it.point }
        return RoutePlanner.order(stops, start != null, RoutePlanner.straightLineSeconds(points), minute)
    }

    @Test
    fun goesOutwardsFromTheStart() {
        // Given in a jumbled order; from Košice west the shortest is Drnava, Betliar, Revúca.
        val stops = listOf(revuca, drnava, betliar).map { RoutePlanner.Stop(it) }
        assertEquals(listOf(1, 2, 0), plan(kosice, stops))
    }

    @Test
    fun keepsMorningWindows() {
        // Revúca must be reached by 12:00, the eastern stops by 16:00 – so the far west goes first.
        val stops = listOf(
            RoutePlanner.Stop(slanec, 8 * 60, 16 * 60),
            RoutePlanner.Stop(valaliky, 8 * 60, 16 * 60),
            RoutePlanner.Stop(revuca, 8 * 60, 9 * 60),
        )
        assertEquals(2, plan(kosice, stops).first())
    }

    @Test
    fun manyStopsVisitEachOnce() {
        val stops = (0 until 14).map { RoutePlanner.Stop(LatLng(48.5 + (it % 4) * 0.1, 20.0 + it * 0.1)) }
        val order = plan(kosice, stops)
        assertEquals(stops.indices.toSet(), order.toSet())
        assertEquals(stops.size, order.size)
        // Spread west to east from Košice (21.26°E): the route should end in the far west, not zig-zag.
        assertEquals(true, stops[order.last()].point.lng < 20.6)
    }

    @Test
    fun manyStopsFindTheShortest() {
        // 10 stops: more than are all tried, few enough to check against every order.
        for (seed in 1..6) {
            val random = java.util.Random(seed.toLong())
            val stops = List(10) { RoutePlanner.Stop(LatLng(48.4 + random.nextDouble() * 0.6, 20.2 + random.nextDouble() * 1.4)) }
            val points = listOf(kosice) + stops.map { it.point }
            val seconds = RoutePlanner.straightLineSeconds(points)
            fun length(order: List<Int>) = (listOf(-1) + order).zipWithNext { a, b -> seconds[a + 1][b + 1] }.sum()
            var shortest = Double.MAX_VALUE
            fun all(prefix: List<Int>, left: List<Int>) {
                if (left.isEmpty()) { shortest = minOf(shortest, length(prefix)); return }
                for (x in left) all(prefix + x, left - x)
            }
            all(emptyList(), stops.indices.toList())
            val found = length(RoutePlanner.order(stops, true, seconds, 7 * 60))
            assertEquals("seed $seed", shortest, found, 1.0)
        }
    }

    @Test
    fun withoutStartAnyOrderIsValid() {
        val stops = listOf(slanec, revuca, valaliky).map { RoutePlanner.Stop(it) }
        val order = plan(null, stops)
        // Open path: Revúca at one end, Slanec at the other.
        assertEquals(setOf(0, 1), setOf(order.first(), order.last()))
    }

    @Test
    fun sameAddressReadTwiceHasTheSameKey() {
        val key = RouteMatrix.placeKey("Kostolná 133/4", "044 13", "Valaliky")
        assertEquals(key, RouteMatrix.placeKey(" kostolná  133 / 4", "04413", "VALALIKY "))
        assertEquals(false, key == RouteMatrix.placeKey("Kostolná 133/5", "044 13", "Valaliky"))
    }

    @Test
    fun readsTheWindowFromTheTitle() {
        assertEquals(8 * 60 to 12 * 60, deliveryWindow("Revúca · 8:00–12:00"))
        assertEquals(null, deliveryWindow("Sinsay, Cropp"))
    }
}
