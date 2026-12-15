package sk.libreta.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

/** The cases in tests/payroll-cases.json, which the web app's payroll.js is checked against too (tests/payroll.test.js). */
class SharedPayrollTest {

    private fun JSONObject.number(key: String): Double? = if (has(key) && !isNull(key)) getDouble(key) else null

    private fun rates(o: JSONObject) =
        Rates(WorkerType.valueOf(o.getString("type")), o.number("rate") ?: 0.0, o.number("dayRate"), o.number("nightRate"), o.optBoolean("dayHourly"))

    private fun driver(o: JSONObject): Driver {
        val r = rates(o)
        val past = o.optJSONArray("pastRates") ?: JSONArray()
        return Driver(
            "d", "Anna", r.type, r.hourlyRate, r.dayRate, r.dayHourly, r.nightRate,
            pastRates = List(past.length()) { i -> past.getJSONObject(i).let { PastRates(LocalDate.parse(it.getString("before")), rates(it)) } },
        )
    }

    @Test
    fun sameResultsAsTheWebApp() {
        val cases = JSONArray(listOf("../tests", "tests").map { File(it, "payroll-cases.json") }.first { it.exists() }.readText())
        assertTrue(cases.length() > 0)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val name = c.getString("name")
            val list = c.getJSONArray("shifts")
            val shifts = List(list.length()) { n ->
                list.getJSONArray(n).let {
                    Shift("$n", "d", LocalDateTime.parse(it.getString(0)), LocalDateTime.parse(it.getString(1)), night = if (it.length() > 2) it.getBoolean(2) else null)
                }
            }
            val s = Report.summarize(YearMonth.parse(c.getString("month")), driver(c.getJSONObject("driver")), shifts, emptyList())
            assertEquals(name, c.getDouble("amount"), s.amount, 0.0001)
            assertEquals(name, c.getInt("dayShifts"), s.dayShifts)
            assertEquals(name, c.getLong("nightMinutes"), s.nightShiftMinutes)
            assertEquals(name, c.getLong("minutes"), s.minutes)
            assertEquals(name, if (c.has("problem")) c.getString("problem") else null, s.rateProblem)
        }
    }

    @Test
    fun changedRatesKeepTheOldOnesBeforeTheirDay() {
        val d = Driver(name = "Anna", type = WorkerType.PART_TIME, hourlyRate = 6.0)
        val raised = d.changeRates(d.rates.copy(hourlyRate = 7.0), LocalDate.of(2027, 1, 1))
        assertEquals(6.0, raised.ratesAt(LocalDate.of(2026, 12, 31)).hourlyRate, 0.0)
        assertEquals(7.0, raised.ratesAt(LocalDate.of(2027, 1, 1)).hourlyRate, 0.0)
        // A correction counts backwards; an earlier change replaces the planned one
        assertTrue(d.changeRates(d.rates.copy(hourlyRate = 7.0), null).pastRates.isEmpty())
        val earlier = raised.changeRates(d.rates.copy(hourlyRate = 8.0), LocalDate.of(2026, 12, 1))
        assertEquals(listOf(6.0, 8.0, 8.0), listOf("2026-11-30", "2026-12-01", "2027-01-01").map { earlier.ratesAt(LocalDate.parse(it)).hourlyRate })
    }

    @Test
    fun shiftOver24HoursKeepsItsEnd() {
        val start = LocalDateTime.of(2026, 12, 8, 6, 0)
        val long = Shift(driverId = "d", start = start, end = LocalDateTime.of(2026, 12, 11, 0, 10))
        assertEquals(3L, long.longEndDays)
        assertEquals(long.end, Shift.endAt(start, LocalTime.of(0, 10), long.longEndDays))
        assertEquals(LocalDateTime.of(2026, 12, 9, 0, 10), Shift.endAt(start, LocalTime.of(0, 10)))
        assertNull(Shift(driverId = "d", start = start, end = start.plusHours(19)).longEndDays)
        assertEquals(1L, Shift(driverId = "d", start = start, end = start.plusHours(26)).longEndDays)
    }

    @Test
    fun reminderComesThreeTimes() {
        val start = LocalDateTime.of(2026, 12, 8, 6, 0)
        assertEquals(start.plusHours(12), ShiftReminder.next(start, start))
        assertEquals(start.plusHours(14), ShiftReminder.next(start, start.plusHours(12)))
        assertEquals(start.plusHours(16), ShiftReminder.next(start, start.plusHours(15)))
        assertNull(ShiftReminder.next(start, start.plusHours(16)))
    }

    @Test
    fun problemsListPeople() {
        val d = Driver("d", "Anna", WorkerType.PART_TIME, 5.0)
        val start = LocalDateTime.of(2026, 12, 3, 7, 5)
        val shifts = listOf(Shift("1", "d", start, start.plusHours(19)), Shift("2", "d", start.plusDays(5), null))
        val month = YearMonth.of(2026, 12)
        assertEquals(
            listOf("⚠ Neukončené smeny (nezapočítavajú sa): Anna", "⚠ Smeny dlhšie ako 14 h: Anna"),
            Report.problems(Report.summarize(month, listOf(d), shifts), shifts, emptyList()),
        )
    }
}
