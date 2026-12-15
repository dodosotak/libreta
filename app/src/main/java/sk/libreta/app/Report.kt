package sk.libreta.app

import java.text.Collator
import java.time.YearMonth
import kotlin.math.roundToLong

data class DriverSummary(
    val driver: Driver,
    val days: Int,
    val minutes: Long,
    val surcharges: Surcharges = Surcharges(),
    /** Worked minutes of the night shifts ([Payroll.nightShiftMinutes]). */
    val nightShiftMinutes: Long = 0,
    /** Days with a day shift ([Payroll.isNightShift]), each paid with the employee's fixed day rate. */
    val dayShifts: Int = 0,
    /** Working days of each absence type in the month (absences entered in hours not included). */
    val absenceDays: Map<AbsenceType, Int> = emptyMap(),
    /** Minutes of each absence type in the month: hours as entered, days × the contract's day. */
    val absenceMinutesByType: Map<AbsenceType, Long> = emptyMap(),
    val km: Int = 0,
    /** Fund of working time (fond pracovného času) under the driver's contract; 0 for workers on an agreement. */
    val fundDays: Int = 0,
    val fundMinutes: Long = 0,
    /** Pay in euros, each shift by the rates valid on the day it started ([Report.pay]). */
    val amount: Double = 0.0,
    /** The rates valid during the month – more than one if they changed in it. */
    val rates: List<Rates> = listOf(driver.rates),
    /** A missing or suspicious rate of the shifts in the month; null if fine. */
    val rateProblem: String? = null,
) {
    /** Absence days converted to hours of the contract, as on the payslip ("Dovolenka 2 d 16 h"). */
    fun absenceMinutes(type: AbsenceType): Long = absenceMinutesByType[type] ?: 0

    /** Worked minutes of the day shifts. */
    val dayShiftMinutes: Long get() = minutes - nightShiftMinutes

    /** "deň 80,00 € · noc 10,00 €/h", after a change in the month "… → …". */
    val rateText: String get() = rates.joinToString(" → ") { it.text }

    /** "8 dní", with the hours if the employee's day shifts are paid by the hour: "8 dní (92:43 h)". */
    val dayShiftsText: String
        get() = Fmt.count(dayShifts, "deň", "dni", "dní") + if (rates.any { it.dayHourly }) " (${Fmt.hm(dayShiftMinutes)} h)" else ""
}

/** Monthly totals and the payroll CSV export (semicolon separated, decimal comma – opens directly in Slovak Excel). */
object Report {

    /**
     * Only finished shifts and approved absences count.
     * Inactive drivers are listed only if they worked or were absent that month.
     */
    fun summarize(
        month: YearMonth,
        drivers: List<Driver>,
        shifts: List<Shift>,
        absences: List<Absence> = emptyList(),
    ): List<DriverSummary> {
        val finished = shifts.filter { it.end != null }.groupBy { it.driverId }
        val absent = absences.filter { it.approved }.groupBy { it.driverId }
        val collator = Collator.getInstance(Fmt.SK)
        return drivers
            .filter { it.active || finished.containsKey(it.id) || absent.containsKey(it.id) }
            .map { driver -> summarize(month, driver, finished[driver.id].orEmpty(), absent[driver.id].orEmpty()) }
            .sortedWith(compareBy<DriverSummary> { it.driver.type }.thenBy(collator) { it.driver.name })
    }

    /**
     * Pay for [finished] shifts in euros, each by the rates valid on the day it started. Part-time worker: all hours at the
     * hourly rate. Employee: the fixed day rate for each day with a day shift (however many hours) – or every hour of day
     * shifts if [Rates.dayHourly] – plus every hour of night shifts (the driver's choice) at the night rate.
     */
    private fun pay(driver: Driver, finished: List<Shift>): Double {
        val euros = byRates(driver, finished).sumOf { (rates, shifts) ->
            val minutes = shifts.sumOf { it.workedMinutes }
            val night = shifts.sumOf { Payroll.nightShiftMinutes(it) }
            when (rates.type) {
                WorkerType.PART_TIME -> minutes * rates.hourlyRate / 60.0
                WorkerType.EMPLOYEE ->
                    (if (rates.dayHourly) (minutes - night) / 60.0 else Payroll.dayShiftDays(shifts).toDouble()) * (rates.dayRate ?: 0.0) +
                        night * (rates.nightRate ?: 0.0) / 60.0
            }
        }
        return (euros * 100).roundToLong() / 100.0
    }

    private fun byRates(driver: Driver, finished: List<Shift>): List<Pair<Rates, List<Shift>>> =
        finished.sortedBy { it.start }.groupBy { driver.ratesAt(it.start.toLocalDate()) }.toList()

    private fun rateProblem(driver: Driver, finished: List<Shift>): String? =
        byRates(driver, finished).firstNotNullOfOrNull { (rates, shifts) ->
            rates.missing(shifts.any { !Payroll.isNightShift(it) }, shifts.any { Payroll.isNightShift(it) }) ?: rates.suspicious
        }

    /**
     * What to check before paying or closing the month, one line each. [shifts] and [absences] of the month; requests
     * that wait are in [absences] too.
     */
    fun problems(summaries: List<DriverSummary>, shifts: List<Shift>, absences: List<Absence>): List<String> {
        val names = summaries.associate { it.driver.id to it.driver.name }
        fun line(text: String, list: List<Shift>): String? {
            val counts = list.groupingBy { it.driverId }.eachCount()
            return names.filterKeys { it in counts }.map { (id, name) -> name + if (counts.getValue(id) > 1) " ${counts[id]}×" else "" }
                .ifEmpty { null }?.joinToString(", ", prefix = "$text: ")
        }
        val pending = absences.count { it.status == AbsenceStatus.PENDING && it.driverId in names }
        return listOfNotNull(
            if (pending > 0) "⚠ Žiadosti o voľno čakajú na schválenie: $pending" else null,
            line("⚠ Neukončené smeny (nezapočítavajú sa)", shifts.filter { it.end == null }),
        ) + summaries.mapNotNull { s -> s.rateProblem?.let { "⚠ ${s.driver.name}: $it" } } + listOfNotNull(
            line("⚠ Smeny dlhšie ako ${Shift.LONG_MINUTES / 60} h", shifts.filter { it.isLong }),
            line("⚠ Smeny zapísané s iným časom ako na serveri", shifts.filter { it.loggedLate }),
            line("✎ Smeny, ktorým vodič opravil čas", shifts.filter { it.editedAt != null }),
        )
    }

    /** The summary's driver has the type and rates valid at the end of the month; the pay goes by each shift's day. */
    fun summarize(month: YearMonth, fullDriver: Driver, shifts: List<Shift>, absences: List<Absence>): DriverSummary {
        val driver = fullDriver.asOf(month.atEndOfMonth())
        val finished = shifts.filter { it.end != null }
        val fundDays = if (driver.type == WorkerType.EMPLOYEE) Payroll.workingDays(month) else 0
        return DriverSummary(
            driver = driver,
            days = finished.map { it.start.toLocalDate() }.distinct().size,
            minutes = finished.sumOf { it.workedMinutes },
            surcharges = Payroll.surcharges(finished),
            nightShiftMinutes = finished.sumOf { Payroll.nightShiftMinutes(it) },
            dayShifts = Payroll.dayShiftDays(finished),
            absenceDays = absences.filter { it.approved && it.hours == null }.groupBy { it.type }
                .mapValues { (_, list) -> list.sumOf { it.workingDaysIn(month) } },
            absenceMinutesByType = absences.filter { it.approved }.groupBy { it.type }
                .mapValues { (_, list) -> list.sumOf { it.minutesIn(month, driver.dailyMinutes) } },
            km = finished.sumOf { it.km ?: 0 },
            fundDays = fundDays,
            fundMinutes = fundDays * driver.dailyMinutes,
            amount = pay(fullDriver, finished),
            rates = fullDriver.ratesIn(month),
            rateProblem = rateProblem(fullDriver, finished),
        )
    }

    /** [vacationLeft]: vacation days left at the end of the month per driver id (see [Vacation.left]). */
    fun csv(
        month: YearMonth,
        summaries: List<DriverSummary>,
        shifts: List<Shift>,
        absences: List<Absence> = emptyList(),
        vacationLeft: Map<String, Double?> = emptyMap(),
    ): String {
        val out = StringBuilder()
        fun row(vararg cells: Any) {
            out.append(cells.joinToString(";") { escape(it.toString()) }).append("\r\n")
        }
        fun summaryCells(items: List<DriverSummary>): Array<Any> {
            val s = items.fold(Surcharges()) { acc, it -> acc + it.surcharges }
            val minutes = items.sumOf { it.minutes }
            return arrayOf(
                items.sumOf { it.days }, Fmt.hm(minutes), Fmt.hours(minutes),
                Fmt.hours(s.night), Fmt.hours(s.saturday), Fmt.hours(s.sunday), Fmt.hours(s.holiday), Fmt.hours(s.overtime),
                Fmt.hours(items.sumOf { it.nightShiftMinutes }), items.sumOf { it.dayShifts },
                *AbsenceType.entries.map { type ->
                    if (type.byHours) Fmt.hours(items.sumOf { it.absenceMinutes(type) }) else items.sumOf { it.absenceDays[type] ?: 0 }
                }.toTypedArray(),
                items.sumOf { it.km },
            )
        }

        row("Výkaz odpracovaných hodín", Fmt.month(month))
        row("")
        row("SÚHRN")
        row(
            "Meno", "Typ", "Odpracované dni", "Hodiny (h:mm)", "Hodiny",
            "Noc (h)", "Sobota (h)", "Nedeľa (h)", "Sviatok (h)", "Nadčas nad 8 h/smenu (h)", "Nočné smeny (h)", "Denné smeny (dni)",
            *AbsenceType.entries.map { if (it.byHours) "${it.label} (h)" else "${it.label} (dni)" }.toTypedArray(),
            "Km", "Sadzba €/h (brigádnik / denná smena)", "Denná suma €", "Nočná €/h", "Suma €",
            "Úväzok (h/týždeň)", "Fond (dni)", "Fond (h)", "Dovolenka (h)", "Zostatok dovolenky (dni)",
        )
        for (s in summaries) {
            val employee = s.driver.type == WorkerType.EMPLOYEE
            row(
                s.driver.name, s.driver.type.label, *summaryCells(listOf(s)), *rateCells(s.rates), Fmt.money(s.amount),
                if (employee) Fmt.decimal(s.driver.weeklyHours) else "",
                if (employee) s.fundDays else "",
                if (employee) Fmt.hours(s.fundMinutes) else "",
                if (employee) Fmt.hours(s.absenceMinutes(AbsenceType.VACATION)) else "",
                vacationLeft[s.driver.id]?.let(Vacation::days).orEmpty(),
            )
        }
        row("")
        for (type in WorkerType.entries) {
            val ofType = summaries.filter { it.driver.type == type }
            if (ofType.isNotEmpty()) {
                row("Spolu ${type.plural.lowercase()}", "", *summaryCells(ofType), "", "", "", Fmt.money(ofType.sumOf { it.amount }))
            }
        }
        row("SPOLU", "", *summaryCells(summaries), "", "", "", Fmt.money(summaries.sumOf { it.amount }))

        val order = summaries.withIndex().associate { (i, s) -> s.driver.id to i }
        val drivers = summaries.associate { it.driver.id to it.driver }

        row("")
        row("DETAIL SMIEN")
        row(
            "Meno", "Typ", "Dátum", "Začiatok", "Koniec", "Hodiny (h:mm)", "Hodiny",
            "Noc (h)", "Sobota (h)", "Nedeľa (h)", "Sviatok (h)", "Nočná smena (h)", "Vozidlo", "Km začiatok", "Km koniec", "Km", "Upozornenie", "Poznámka",
        )
        for (shift in shifts.filter { it.driverId in order }.sortedWith(compareBy({ order[it.driverId] }, { it.start }))) {
            val driver = drivers.getValue(shift.driverId)
            val end = shift.end
            val endText = when {
                end == null -> "neukončená"
                end.toLocalDate() != shift.start.toLocalDate() -> "${end.format(Fmt.DATE)} ${end.format(Fmt.TIME)}"
                else -> end.format(Fmt.TIME)
            }
            val s = Payroll.clockSurcharges(shift)
            val warnings = listOfNotNull(
                if (shift.loggedLate) "čas v telefóne nesedí so serverom" else null,
                shift.enteredAt?.let { "doplnil vodič dodatočne ${it.format(Fmt.DATE)}" },
                shift.editedText,
                if (shift.isLong) "dlhá smena" else null,
            ).joinToString(", ")
            row(
                driver.name, driver.type.label, shift.start.format(Fmt.DATE), shift.start.format(Fmt.TIME), endText,
                Fmt.hm(shift.workedMinutes), Fmt.hours(shift.workedMinutes),
                Fmt.hours(s.night), Fmt.hours(s.saturday), Fmt.hours(s.sunday), Fmt.hours(s.holiday),
                Fmt.hours(Payroll.nightShiftMinutes(shift)), shift.vehicle, shift.kmStart ?: "", shift.kmEnd ?: "", shift.km ?: "", warnings, shift.note,
            )
        }

        val ownAbsences = absences.filter { it.driverId in order && it.approved }
        if (ownAbsences.isNotEmpty()) {
            row("")
            row("NEPRÍTOMNOSTI")
            row("Meno", "Typ", "Druh", "Od", "Do", "Pracovné dni v mesiaci", "Hodiny", "Poznámka")
            for (a in ownAbsences.sortedWith(compareBy({ order[it.driverId] }, { it.from }))) {
                val driver = drivers.getValue(a.driverId)
                row(
                    driver.name, driver.type.label, a.type.label, a.from.format(Fmt.DATE), a.to.format(Fmt.DATE),
                    if (a.hours == null) a.workingDaysIn(month) else "", Fmt.hours(a.minutesIn(month, driver.dailyMinutes)), a.note,
                )
            }
        }
        return out.toString()
    }

    /** Sadzba €/h (part-time, or employees' day shifts paid by the hour), Denná suma €, Nočná €/h (employees); "a / b" after a change. */
    private fun rateCells(rates: List<Rates>): Array<Any> {
        fun cell(value: (Rates) -> Double?) = rates.mapNotNull(value).distinct().joinToString(" / ") { Fmt.money(it) }
        return arrayOf(
            cell { if (it.type == WorkerType.PART_TIME) it.hourlyRate else if (it.dayHourly) it.dayRate else null },
            cell { if (it.type == WorkerType.EMPLOYEE && !it.dayHourly) it.dayRate else null },
            cell { if (it.type == WorkerType.EMPLOYEE) it.nightRate else null },
        )
    }

    private fun escape(cell: String): String =
        if (cell.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + cell.replace("\"", "\"\"") + "\"" else cell
}
