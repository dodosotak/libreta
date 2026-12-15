package sk.libreta.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputLayout
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth

fun showDriverDialog(context: Context, existing: Driver?) {
    val view = LayoutInflater.from(context).inflate(R.layout.dialog_driver, null)
    val nameLayout = view.findViewById<TextInputLayout>(R.id.name_layout)
    val name = view.findViewById<EditText>(R.id.name)
    val phone = view.findViewById<EditText>(R.id.phone)
    val rate = view.findViewById<EditText>(R.id.rate)
    val rateLayout = view.findViewById<TextInputLayout>(R.id.rate_layout)
    val nightRateLayout = view.findViewById<TextInputLayout>(R.id.night_rate_layout)
    val nightRate = view.findViewById<EditText>(R.id.night_rate)
    val dayHourly = view.findViewById<CheckBox>(R.id.day_hourly)
    val rateHint = view.findViewById<TextView>(R.id.rate_hint)
    val type = view.findViewById<RadioGroup>(R.id.type)
    val active = view.findViewById<CheckBox>(R.id.active)
    val employeeFields = view.findViewById<View>(R.id.employee_fields)
    val weeklyHours = view.findViewById<EditText>(R.id.weekly_hours)
    val vacationPerYear = view.findViewById<EditText>(R.id.vacation_per_year)
    val vacationBalance = view.findViewById<EditText>(R.id.vacation_balance)
    val asOfButton = view.findViewById<Button>(R.id.vacation_as_of)
    val birthYear = view.findViewById<EditText>(R.id.birth_year)
    val caresForChild = view.findViewById<CheckBox>(R.id.cares_for_child)
    val entitlement = view.findViewById<TextView>(R.id.entitlement)
    val defaults = existing ?: Driver(name = "", type = WorkerType.EMPLOYEE, hourlyRate = 0.0)
    var asOf: LocalDate = defaults.vacationAsOf ?: LocalDate.now().withDayOfMonth(1).minusDays(1)

    // The first rate field is the hourly rate of a part-time worker or the day rate of an employee.
    var employee = defaults.type == WorkerType.EMPLOYEE
    fun money(e: EditText) = e.text.toString().replace(',', '.').toDoubleOrNull()
    var hourly: Double = defaults.hourlyRate
    var day: Double? = defaults.dayRate

    fun showRateKind() {
        val byHour = dayHourly.isChecked
        rateLayout.hint = if (!employee) "Hodinová sadzba" else if (byHour) "Denná smena" else "Denná suma (fix)"
        rateLayout.suffixText = if (employee && !byHour) "€" else "€/h"
        dayHourly.visibility = if (employee) View.VISIBLE else View.GONE
        rateHint.text = if (employee) {
            "Vodič pri začatí smeny vyberie, či je denná alebo nočná. " +
                (if (byHour) "Denná – každá hodina dennou sadzbou. " else "Denná – pevná suma za deň, bez ohľadu na počet hodín. ") +
                "Nočná – každá hodina nočnou sadzbou."
        } else {
            "Všetky hodiny brigádnika sa platia hodinovou sadzbou."
        }
    }

    fun showRates() {
        rate.setText((if (employee) day else hourly.takeIf { existing != null })?.let(Fmt::money).orEmpty())
        showRateKind()
        nightRateLayout.visibility = if (employee) View.VISIBLE else View.GONE
    }

    fun refresh() {
        asOfButton.text = "k ${asOf.format(Fmt.DATE)}"
        val nowEmployee = type.checkedRadioButtonId == R.id.type_employee
        if (nowEmployee != employee) {
            if (employee) day = money(rate) else hourly = money(rate) ?: 0.0
            employee = nowEmployee
            showRates()
        }
        employeeFields.visibility = if (employee) View.VISIBLE else View.GONE
    }

    fun year() = birthYear.text.toString().toIntOrNull()?.takeIf { it in 1900..LocalDate.now().year }
    fun showEntitlement() {
        val now = LocalDate.now().year
        val d = defaults.copy(
            vacationPerYear = vacationPerYear.text.toString().toIntOrNull() ?: 20,
            birthYear = year(),
            caresForChild = caresForChild.isChecked,
        )
        val turns33 = d.birthYear?.let { it + 33 }?.takeIf { it > now && !d.caresForChild }
        entitlement.text = "Nárok $now: ${d.vacationEntitlement(now)} dní" +
            (d.vacationReason(now)?.let { " ($it)" } ?: "") +
            (turns33?.let { " · od $it ${d.vacationEntitlement(it)} dní" } ?: "") +
            "\nLekár ${Doctor.DAYS_PER_YEAR} dní + sprevádzanie ${Doctor.DAYS_PER_YEAR} dní ročne"
    }
    birthYear.setText(defaults.birthYear?.toString().orEmpty())
    caresForChild.isChecked = defaults.caresForChild
    caresForChild.setOnCheckedChangeListener { _, _ -> showEntitlement() }
    listOf(birthYear, vacationPerYear).forEach { it.doAfterTextChanged { showEntitlement() } }

    weeklyHours.setText(Fmt.decimal(defaults.weeklyHours))
    vacationPerYear.setText(defaults.vacationPerYear.toString())
    showEntitlement()
    vacationBalance.setText(defaults.vacationBalance?.let(Fmt::decimal).orEmpty())
    if (existing != null) {
        name.setText(existing.name)
        phone.setText(existing.phone)
        nightRate.setText(existing.nightRate?.let(Fmt::money).orEmpty())
        type.check(if (existing.type == WorkerType.EMPLOYEE) R.id.type_employee else R.id.type_part_time)
        active.isChecked = existing.active
    } else {
        active.visibility = View.GONE
    }
    dayHourly.isChecked = defaults.dayHourly
    dayHourly.setOnCheckedChangeListener { _, _ -> showRateKind() }
    showRates()
    type.setOnCheckedChangeListener { _, _ -> refresh() }
    asOfButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d -> asOf = LocalDate.of(y, m + 1, d); refresh() }, asOf.year, asOf.monthValue - 1, asOf.dayOfMonth).show()
    }
    refresh()

    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(if (existing == null) "Nový zamestnanec" else "Upraviť zamestnanca")
        .setIcon(R.drawable.ic_people)
        .setView(ScrollView(context).apply { addView(view) })
        .setPositiveButton("Uložiť", null)
        .setNegativeButton("Zrušiť", null)
    // Only the owner deletes a driver; the warehouse manager unticks "Aktívny" instead.
    if (existing != null && Session.canEdit(context)) {
        builder.setNeutralButton("Odstrániť") { _, _ ->
            Repo.deleteDriver(existing) { deleted ->
                if (!deleted) {
                    Toast.makeText(
                        context, "Vodič má zapísané smeny – namiesto odstránenia odškrtnite „Aktívny“.", Toast.LENGTH_LONG
                    ).show()
                }
            }
        }
    }
    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val trimmed = name.text.toString().trim()
        if (trimmed.isEmpty()) {
            nameLayout.error = "Zadajte meno"
            return@setOnClickListener
        }
        val balance = vacationBalance.text.toString().replace(',', '.').toDoubleOrNull()
        if (employee) day = money(rate) else hourly = money(rate) ?: 0.0
        val entered = Driver(
            id = existing?.id.orEmpty(),
            name = trimmed,
            type = if (type.checkedRadioButtonId == R.id.type_part_time) WorkerType.PART_TIME else WorkerType.EMPLOYEE,
            hourlyRate = hourly,
            dayRate = day,
            dayHourly = dayHourly.isChecked,
            nightRate = money(nightRate),
            active = existing == null || active.isChecked,
            phone = phone.text.toString().trim(),
            weeklyHours = weeklyHours.text.toString().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it <= 60 } ?: 40.0,
            vacationPerYear = vacationPerYear.text.toString().toIntOrNull() ?: 20,
            vacationBalance = balance,
            vacationAsOf = if (balance != null) asOf else null,
            birthYear = year(),
            caresForChild = caresForChild.isChecked,
            pastRates = existing?.pastRates.orEmpty(),
        )
        fun save(driver: Driver) {
            Repo.saveDriver(driver)
            dialog.dismiss()
        }
        if (entered.rates == existing?.rates) return@setOnClickListener save(entered)
        confirmRates(context, entered.rates) {
            if (existing == null) save(entered)
            else askRatesFrom(context, existing) { from -> save(entered.copy(pastRates = existing.changeRates(entered.rates, from).pastRates)) }
        }
    }
}

/** Asks once more when the new [rates] look like a typing mistake or a rate is missing. */
private fun confirmRates(context: Context, rates: Rates, onOk: () -> Unit) {
    val problem = rates.suspicious
        ?: rates.missing(dayShifts = true, nightShifts = true)?.let { "$it – také smeny sa budú počítať za 0 €" }
        ?: return onOk()
    MaterialAlertDialogBuilder(context)
        .setTitle("Je sadzba správna?")
        .setMessage("${rates.text}\n\n⚠ ${problem.replaceFirstChar { it.uppercase() }}")
        .setPositiveButton("Áno, uložiť") { _, _ -> onOk() }
        .setNegativeButton("Opraviť", null)
        .show()
}

/**
 * From which day the changed rates are valid, so that the months already paid keep theirs; null = a correction of a
 * mistake, valid also backwards. Asks again when the change touches closed months.
 */
private fun askRatesFrom(context: Context, existing: Driver, onChosen: (LocalDate?) -> Unit) {
    fun checked(from: LocalDate?) {
        val first = from ?: existing.pastRates.lastOrNull()?.before
        Repo.getClosedMonths(first?.let { YearMonth.from(it) }) { closed ->
            if (!context.isOpen) return@getClosedMonths
            if (closed != null && closed.isEmpty()) return@getClosedMonths onChosen(from)
            MaterialAlertDialogBuilder(context)
                .setTitle("Zmeniť aj uzavreté mesiace?")
                .setMessage(
                    if (closed == null) "Nepodarilo sa overiť, či zmena nezasiahne uzavreté mesiace."
                    else "Táto zmena prepočíta sumy aj v uzavretých mesiacoch: ${closed.joinToString(", ") { Fmt.month(it) }}."
                )
                .setPositiveButton("Zmeniť") { _, _ -> onChosen(from) }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
    }
    val today = LocalDate.now()
    val thisMonth = today.withDayOfMonth(1)
    val nextMonth = thisMonth.plusMonths(1)
    MaterialAlertDialogBuilder(context)
        .setTitle("Od kedy platí nová sadzba?")
        .setItems(
            arrayOf(
                "Od ${thisMonth.format(Fmt.DATE)} (tento mesiac)", "Od ${nextMonth.format(Fmt.DATE)} (budúci mesiac)", "Od iného dňa…",
                "Oprava chyby – prepočítať aj spätne",
            )
        ) { _, which ->
            when (which) {
                0 -> checked(thisMonth)
                1 -> checked(nextMonth)
                2 -> DatePickerDialog(context, { _, y, m, d -> checked(LocalDate.of(y, m + 1, d)) }, today.year, today.monthValue - 1, today.dayOfMonth).show()
                else -> checked(null)
            }
        }
        .setNegativeButton("Zrušiť", null)
        .show()
}

/** The driver's own profile on their phone: name and type are read-only, the phone number is editable. */
fun showProfileDialog(context: Context, driver: Driver) {
    val phone = textField(context, "Telefónne číslo", InputType.TYPE_CLASS_PHONE, driver.phone)
    MaterialAlertDialogBuilder(context)
        .setTitle("Môj profil")
        .setIcon(R.drawable.ic_people)
        .setMessage("${driver.name} · ${driver.type.label}\n\nTvoje telefónne číslo uvidí majiteľ.")
        .setView(dialogForm(context, phone))
        .setPositiveButton("Uložiť") { _, _ -> Repo.savePhone(driver, phone.value.trim().take(30)) }
        .setNegativeButton("Zrušiť", null)
        .show()
}

/** The code a driver types into Libreta on their phone; the owner can send it or unlink a lost phone. */
fun showJoinCodeDialog(context: Context, driver: Driver) {
    val linked = driver.uid != null
    val code = TextView(context).apply {
        text = driver.joinCode.chunked(4).joinToString(" ")
        textSize = 32f
        letterSpacing = 0.1f
        typeface = android.graphics.Typeface.MONOSPACE
        gravity = android.view.Gravity.CENTER
        setTextIsSelectable(true)
    }
    val hint = TextView(context).apply {
        text = if (linked) "✓ Telefón zamestnanca je prepojený." else "Zamestnanec si nainštaluje Libretu, zvolí „Som vodič“ a zadá tento kód."
        gravity = android.view.Gravity.CENTER
        setPadding(0, 16, 0, 0)
    }
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(driver.name)
        .setIcon(R.drawable.ic_key)
        .setView(dialogForm(context, code, hint))
        .setPositiveButton("Poslať kód") { _, _ ->
            val text = "Ahoj ${driver.name.substringBefore(' ')}, nainštaluj si aplikáciu Libreta, " +
                "zvoľ „Som vodič“ a zadaj kód: ${driver.joinCode}"
            context.startActivity(
                Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text), "Poslať kód")
            )
        }
        .setNegativeButton("Zavrieť", null)
    if (linked && Session.canEdit(context)) {
        builder.setNeutralButton("Odpojiť telefón") { _, _ ->
            MaterialAlertDialogBuilder(context)
                .setTitle("Odpojiť telefón?")
                .setMessage("Doterajší kód prestane platiť. Nový kód pre ${driver.name} sa zobrazí hneď po odpojení.")
                .setPositiveButton("Odpojiť") { _, _ -> Repo.unlinkPhone(driver) { if (context.isOpen) showJoinCodeDialog(context, it) } }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
    }
    builder.show()
}

/** Lets the driver pick the vehicle and its odometer when starting a shift. */
/** Day or night shift – nothing pre-selected, the driver has to choose. */
private fun shiftTypeChoice(context: Context, night: Boolean?): RadioGroup = RadioGroup(context).apply {
    orientation = RadioGroup.HORIZONTAL
    listOf(false to "☀ Denná", true to "🌙 Nočná").forEach { (value, label) ->
        addView(RadioButton(context).apply {
            id = View.generateViewId()
            tag = value
            text = label
            textSize = 17f
            isChecked = value == night
        }, RadioGroup.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
    }
}

private val RadioGroup.chosenNight: Boolean?
    get() = findViewById<RadioButton>(checkedRadioButtonId)?.tag as? Boolean

/** Start of a shift: day or night (always), then the vehicle and km when there are vehicles. */
fun showStartShiftDialog(context: Context, vehicles: List<Vehicle>, onStart: (vehicle: String, kmStart: Int?, night: Boolean) -> Unit) {
    val active = vehicles.filter { it.active }
    val labels = (active.map { it.label } + "Bez vozidla").toTypedArray()
    var chosen = 0
    val type = shiftTypeChoice(context, null)
    val hint = TextView(context).apply {
        text = "Aká je to smena?"
        setPadding(0, 0, 0, MapUi.dp(context, 4))
    }
    val km = textField(context, "Stav tachometra (nepovinné)", InputType.TYPE_CLASS_NUMBER).apply { suffixText = "km" }
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(if (active.isEmpty()) "Začať smenu" else "Začať smenu – ktorým vozidlom ideš?")
        .setIcon(R.drawable.ic_play)
        .setPositiveButton("Začať smenu", null)
        .setNegativeButton("Zrušiť", null)
    if (active.isEmpty()) builder.setView(dialogForm(context, hint, type))
    else builder.setSingleChoiceItems(labels, chosen) { _, which -> chosen = which }.setView(dialogForm(context, hint, type, km))
    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val night = type.chosenNight
        if (night == null) {
            hint.text = "Vyber, či je to denná alebo nočná smena."
            hint.setTextColor(ContextCompat.getColor(context, android.R.color.holo_red_dark))
            return@setOnClickListener
        }
        onStart(active.getOrNull(chosen)?.plate.orEmpty(), km.value.toIntOrNull(), night)
        dialog.dismiss()
    }
}

/**
 * Ends a running shift; with a vehicle the driver also enters the km at the end.
 * [onEndedEarlier]: offers entering the real end instead of now (the driver forgot to end the shift).
 */
fun showEndShiftDialog(context: Context, title: String, shift: Shift, byDriver: Boolean, onEndedEarlier: (() -> Unit)? = null) {
    val now = LocalDateTime.now()
    val kmField = textField(context, "Km na konci", InputType.TYPE_CLASS_NUMBER).apply {
        suffixText = "km"
        helperText = shift.kmStart?.let { "Na začiatku: $it km" }
    }
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(title)
        .setIcon(R.drawable.ic_stop)
        .setMessage("${shift.start.format(Fmt.TIME)} – ${now.format(Fmt.TIME)} · ${Fmt.hm(shift.minutesSoFar(now))} h" +
            if (onEndedEarlier != null && shift.isOverdue(now)) "\n\n⚠ Smena beží nezvyčajne dlho. Ak si skončil skôr, zadaj skutočný čas." else "")
        .setPositiveButton("Ukončiť", null)
        .setNegativeButton("Zrušiť", null)
    if (onEndedEarlier != null) builder.setNeutralButton("Skončil som skôr") { _, _ -> onEndedEarlier() }
    if (shift.vehicle.isNotEmpty()) builder.setView(dialogForm(context, kmField))
    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val kmEnd = kmField.value.toIntOrNull()
        if (kmEnd != null && shift.kmStart != null && kmEnd < shift.kmStart) {
            kmField.error = "Menej ako na začiatku (${shift.kmStart})"
            return@setOnClickListener
        }
        Repo.endShift(shift, kmEnd, byDriver)
        dialog.dismiss()
    }
}

/** "2,5" -> 2.5; only a part of a working day (more than 0, at most 24 h). */
private fun parseHours(text: String): Double? = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it > 0 && it <= 24 }

/** Doctor's visits left for [type] this year, e.g. "Zostáva 45,5 h z 56 h → po schválení 43 h". */
private fun doctorInfo(driver: Driver, absences: List<Absence>, type: AbsenceType, minutes: Long): String {
    val left = Doctor.leftMinutes(driver, absences, type, LocalDate.now().year)
    return "Zostáva ${Fmt.hoursShort(left)} h z ${Fmt.hoursShort(Doctor.allowanceMinutes(driver))} h" +
        (if (minutes > 0) " → po schválení ${Fmt.hoursShort(left - minutes)} h" else "") +
        (if (left - minutes < 0) "\n⚠ Nad ročný nárok – zvyšok by bol neplatené voľno." else "")
}

/**
 * The driver asks for a vacation or a doctor's visit on the phone; the owner sees the request in the Dovolenky tab.
 * A doctor's visit can be a few hours of one day (or whole days when the hours are left empty).
 * [vacationLeft] is the vacation balance after the approved vacations; [absences] this year's absences (doctor balance).
 */
fun showAbsenceRequestDialog(context: Context, driver: Driver, vacationLeft: Double?, absences: List<Absence>) {
    var type = AbsenceType.VACATION
    var from = LocalDate.now().plusDays(1)
    var to = from
    val typeButton = pickerButton(context, R.drawable.ic_label)
    val fromButton = pickerButton(context, R.drawable.ic_event)
    val toButton = pickerButton(context, R.drawable.ic_event)
    val hours = textField(context, "Hodiny (napr. 2,5) – prázdne = celý deň", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL)
    val note = textField(context, "Poznámka (nepovinné)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES)
    val info = TextView(context).apply {
        setPadding(0, 24, 0, 0)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    fun hoursValue() = if (type.byHours) parseHours(hours.value) else null
    fun days() = Payroll.workingDays(from, to)
    fun refresh() {
        val h = hoursValue()
        if (h != null) to = from
        typeButton.text = type.label
        fromButton.text = (if (h != null) "Dňa " else "Od ") + "${from.format(Fmt.DAY)} ${from.year}"
        toButton.text = "Do ${to.format(Fmt.DAY)} ${to.year}"
        toButton.visibility = if (h != null) View.GONE else View.VISIBLE
        hours.visibility = if (type.byHours) View.VISIBLE else View.GONE
        info.text = when {
            to.isBefore(from) -> "Koniec je pred začiatkom"
            type.byHours -> {
                val minutes = h?.let { Math.round(it * 60) } ?: (days() * driver.dailyMinutes)
                (if (h != null) "${Fmt.decimal(h)} h" else "Pracovných dní: ${days()}") + "\n" +
                    doctorInfo(driver, absences, type, minutes)
            }
            else -> "Pracovných dní: ${days()}" +
                (vacationLeft?.let { "\nZostatok dovolenky: ${Vacation.days(it)} → po schválení ${Vacation.days(it - days())}" } ?: "")
        }
    }
    typeButton.setOnClickListener {
        val types = AbsenceType.entries.filter { it.requestable }
        MaterialAlertDialogBuilder(context)
            .setTitle("O čo žiadaš?")
            .setItems(types.map { it.label }.toTypedArray()) { _, which -> type = types[which]; refresh() }
            .show()
    }
    fromButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d ->
            from = LocalDate.of(y, m + 1, d)
            if (to.isBefore(from)) to = from
            refresh()
        }, from.year, from.monthValue - 1, from.dayOfMonth).show()
    }
    toButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d -> to = LocalDate.of(y, m + 1, d); refresh() }, to.year, to.monthValue - 1, to.dayOfMonth).show()
    }
    hours.editText?.doAfterTextChanged { refresh() }
    refresh()
    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle("Žiadosť o voľno")
        .setIcon(R.drawable.ic_beach)
        .setMessage("Dovolenku alebo lekára pošleš majiteľovi na schválenie.")
        .setView(dialogForm(context, typeButton, fromButton, toButton, hours, note, info))
        .setPositiveButton("Poslať žiadosť", null)
        .setNegativeButton("Zrušiť", null)
        .show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        if (to.isBefore(from)) return@setOnClickListener
        if (type.byHours && hours.value.isNotBlank() && hoursValue() == null) {
            hours.error = "Zadaj hodiny, napr. 2,5"
            return@setOnClickListener
        }
        hours.error = null
        val h = hoursValue()
        if (h == null && days() == 0) {
            info.text = "V zvolenom období nie je žiadny pracovný deň."
            return@setOnClickListener
        }
        Repo.requestAbsence(driver.id, type, from, if (h != null) from else to, note.value.trim().take(200), h)
        Toast.makeText(context, "Žiadosť odoslaná", Toast.LENGTH_SHORT).show()
        dialog.dismiss()
    }
}

/** The driver withdraws a waiting request or clears away a rejected one. */
fun showOwnRequestDialog(context: Context, absence: Absence) {
    val waiting = absence.status == AbsenceStatus.PENDING
    MaterialAlertDialogBuilder(context)
        .setTitle(if (waiting) "Zrušiť žiadosť?" else "Žiadosť bola zamietnutá")
        .setIcon(R.drawable.ic_beach)
        .setMessage("${absence.type.label} ${dateRange(absence)} · ${absence.amountText()}")
        .setPositiveButton(if (waiting) "Zrušiť žiadosť" else "Odstrániť zo zoznamu") { _, _ -> Repo.deleteAbsence(absence) }
        .setNegativeButton("Späť", null)
        .show()
}

/**
 * The owner approves or rejects a driver's request; shows what it does to the vacation balance ([left]) or, for a
 * doctor's visit, to the yearly doctor allowance ([absences] = the driver's absences this year).
 */
fun showRequestDecisionDialog(context: Context, absence: Absence, driver: Driver?, left: Double?, absences: List<Absence>) {
    val days = absence.workingDays
    val driverName = driver?.name.orEmpty()
    val message = listOfNotNull(
        "${dateRange(absence)} · " + (absence.hours?.let { "${Fmt.decimal(it)} h" }
            ?: Fmt.count(days, "pracovný deň", "pracovné dni", "pracovných dní")),
        absence.note.ifBlank { null }?.let { "„$it“" },
        if (absence.type.byHours) {
            driver?.let { doctorInfo(it, absences.filter { a -> a.id != absence.id }, absence.type, absence.minutesBetween(absence.from, absence.to, it.dailyMinutes)) }
        } else {
            left?.let { "Zostatok dovolenky: ${Vacation.days(it)} → po schválení ${Vacation.days(it - days)}" }
        },
    ).joinToString("\n")
    MaterialAlertDialogBuilder(context)
        .setTitle("$driverName – ${absence.type.label.lowercase()}")
        .setIcon(R.drawable.ic_beach)
        .setMessage(message)
        .setPositiveButton("Schváliť") { _, _ -> Repo.decideRequest(absence, approve = true) }
        .setNegativeButton("Zamietnuť") { _, _ ->
            MaterialAlertDialogBuilder(context)
                .setMessage("Zamietnuť žiadosť? $driverName to uvidí v aplikácii.")
                .setPositiveButton("Zamietnuť") { _, _ -> Repo.decideRequest(absence, approve = false) }
                .setNegativeButton("Späť", null)
                .show()
        }
        .setNeutralButton("Neskôr", null)
        .show()
}

fun dateRange(absence: Absence): String =
    if (absence.from == absence.to) absence.from.format(Fmt.DATE) else "${absence.from.format(Fmt.DATE)} – ${absence.to.format(Fmt.DATE)}"

/**
 * The owner records a vacation, sick leave etc. for a range of days. [driver] limits the choice ([Driver.absenceTypes]):
 * a brigádnik has no vacation and no doctor's visits.
 */
fun showAbsenceDialog(context: Context, driverId: String, driver: Driver?, existing: Absence?, defaultDate: LocalDate) {
    val types = driver?.absenceTypes ?: AbsenceType.entries
    var type = existing?.type ?: types.first()
    var from = existing?.from ?: defaultDate
    var to = existing?.to ?: defaultDate
    val typeButton = pickerButton(context, R.drawable.ic_label)
    val fromButton = pickerButton(context, R.drawable.ic_event)
    val toButton = pickerButton(context, R.drawable.ic_event)
    val note = textField(context, "Poznámka", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, existing?.note.orEmpty())
    val hours = textField(
        context, "Hodiny (napr. 2,5) – prázdne = celé dni", InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL,
        existing?.hours?.let(Fmt::decimal).orEmpty(),
    )
    val info = TextView(context).apply {
        setPadding(0, 24, 0, 0)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
    }
    fun hoursValue() = if (type.byHours) parseHours(hours.value) else null
    fun refresh() {
        val h = hoursValue()
        if (h != null) to = from
        typeButton.text = type.label
        fromButton.text = (if (h != null) "Dňa " else "Od ") + "${from.format(Fmt.DAY)} ${from.year}"
        toButton.text = "Do ${to.format(Fmt.DAY)} ${to.year}"
        toButton.visibility = if (h != null) View.GONE else View.VISIBLE
        hours.visibility = if (type.byHours) View.VISIBLE else View.GONE
        val days = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(to) }.count { Payroll.isWorkingDay(it) }
        info.text = when {
            to.isBefore(from) -> "Koniec je pred začiatkom"
            h != null -> "${Fmt.decimal(h)} h"
            else -> "Pracovných dní: $days"
        }
    }
    hours.editText?.doAfterTextChanged { refresh() }
    typeButton.setOnClickListener {
        MaterialAlertDialogBuilder(context)
            .setTitle("Druh neprítomnosti")
            .setItems(types.map { it.label }.toTypedArray()) { _, which -> type = types[which]; refresh() }
            .show()
    }
    fromButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d ->
            from = LocalDate.of(y, m + 1, d)
            if (to.isBefore(from)) to = from
            refresh()
        }, from.year, from.monthValue - 1, from.dayOfMonth).show()
    }
    toButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d -> to = LocalDate.of(y, m + 1, d); refresh() }, to.year, to.monthValue - 1, to.dayOfMonth).show()
    }
    refresh()
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(if (existing == null) "Neprítomnosť" else "Upraviť neprítomnosť")
        .setIcon(R.drawable.ic_event_busy)
        .setView(dialogForm(context, typeButton, fromButton, toButton, hours, note, info))
        .setPositiveButton("Uložiť", null)
        .setNegativeButton("Zrušiť", null)
    if (existing != null) builder.setNeutralButton("Vymazať") { _, _ -> Repo.deleteAbsence(existing) }
    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        if (to.isBefore(from)) return@setOnClickListener
        if (type.byHours && hours.value.isNotBlank() && hoursValue() == null) {
            hours.error = "Zadajte hodiny, napr. 2,5"
            return@setOnClickListener
        }
        val h = hoursValue()
        val status = existing?.status ?: AbsenceStatus.APPROVED
        Repo.saveAbsence(Absence(existing?.id.orEmpty(), driverId, type, from, if (h != null) from else to, note.value.trim(), status, h))
        dialog.dismiss()
    }
}

/**
 * The driver corrects the times of an own shift – typically one they forgot to end. An end time earlier than the start
 * means the next day, so a shift left running for days gets back under 24 hours. A running shift may stay running.
 * "Vymazať" deletes a shift that shouldn't be there at all (after a confirmation).
 */
fun showEditTimesDialog(context: Context, shift: Shift) {
    val view = LayoutInflater.from(context).inflate(R.layout.dialog_shift, null)
    val dateButton = view.findViewById<Button>(R.id.date)
    val startButton = view.findViewById<Button>(R.id.start)
    val endButton = view.findViewById<Button>(R.id.end)
    val info = view.findViewById<TextView>(R.id.info)
    val kmEndInput = view.findViewById<EditText>(R.id.km_end)
    val asksKm = shift.end == null && shift.vehicle.isNotEmpty()
    for (id in listOf(R.id.shift_type, R.id.vehicle, R.id.km_start_box, R.id.note_box)) view.findViewById<View>(id).visibility = View.GONE
    if (!asksKm) view.findViewById<View>(R.id.km_row).visibility = View.GONE

    var date = shift.start.toLocalDate()
    var start = shift.start.toLocalTime()
    var end = shift.end?.toLocalTime()
    // A shift over 24 hours keeps its end day until a new end is picked.
    var endDays = shift.longEndDays

    fun build(): Shift {
        val startAt = date.atTime(start)
        return shift.copy(
            start = startAt,
            end = end?.let { Shift.endAt(startAt, it, endDays) },
            kmEnd = if (asksKm && end != null) kmEndInput.text.toString().toIntOrNull() else shift.kmEnd,
        )
    }

    fun refresh() {
        dateButton.text = "${date.format(Fmt.DAY)} ${date.year}"
        startButton.text = "Od ${start.format(Fmt.TIME)}"
        endButton.text = "Do ${end?.format(Fmt.TIME) ?: "–"}"
        val edited = build()
        info.text = when (val e = edited.end) {
            null -> "Smena ešte prebieha. Ak už skončila, ťukni na „Do“ a zadaj čas."
            else -> "Odpracované: ${Fmt.hm(edited.workedMinutes)} h" + endDayText(date, e)
        }
    }

    dateButton.setOnClickListener {
        DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); refresh() }, date.year, date.monthValue - 1, date.dayOfMonth)
            .apply { datePicker.maxDate = System.currentTimeMillis() }
            .show()
    }
    startButton.setOnClickListener {
        TimePickerDialog(context, { _, h, min -> start = LocalTime.of(h, min); refresh() }, start.hour, start.minute, true).show()
    }
    endButton.setOnClickListener {
        val initial = end ?: LocalTime.now()
        TimePickerDialog(context, { _, h, min -> end = LocalTime.of(h, min); endDays = null; refresh() }, initial.hour, initial.minute, true).show()
    }
    refresh()

    val dialog = MaterialAlertDialogBuilder(context)
        .setTitle("Upraviť smenu")
        .setIcon(R.drawable.ic_today)
        .setMessage("Majiteľ uvidí, že si čas zmenil, aj pôvodný čas.")
        .setView(view)
        .setPositiveButton("Uložiť", null)
        .setNegativeButton("Zrušiť", null)
        .setNeutralButton("Vymazať") { _, _ ->
            MaterialAlertDialogBuilder(context)
                .setTitle("Vymazať smenu?")
                .setMessage(
                    "${shift.start.format(Fmt.DAY)} ${shift.start.format(Fmt.TIME)} – ${shift.end?.format(Fmt.TIME) ?: "prebieha"}" +
                        "\n\nSmena sa nezaráta do odpracovaných hodín a nedá sa vrátiť späť."
                )
                .setPositiveButton("Vymazať") { _, _ -> Repo.deleteOwnShift(shift) }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
        .show()
    val save = dialog.getButton(DialogInterface.BUTTON_POSITIVE)
    save.setOnClickListener {
        val edited = build()
        val now = LocalDateTime.now()
        if (edited.start == shift.start && edited.end == shift.end) return@setOnClickListener dialog.dismiss()
        if (edited.start.isAfter(now) || edited.end?.isAfter(now) == true) {
            info.text = "Čas smeny nemôže byť v budúcnosti."
            return@setOnClickListener
        }
        if (edited.end != null && edited.workedMinutes <= 0) {
            info.text = "Skontroluj časy – odpracovaný čas musí byť väčší ako 0."
            return@setOnClickListener
        }
        if (asksKm && edited.kmEnd != null && shift.kmStart != null && edited.kmEnd < shift.kmStart) {
            kmEndInput.error = "Menej ako na začiatku (${shift.kmStart})"
            return@setOnClickListener
        }
        save.isEnabled = false
        Repo.editShiftTimes(edited, shift) { error ->
            save.isEnabled = true
            if (error != null) info.text = error else dialog.dismiss()
        }
    }
}

/**
 * Manual entry or correction of a shift. An end time earlier than the start means the shift ended the next day.
 * [byDriver]: the driver adds a past shift they forgot to start – only new ones, not in the future, one per day.
 */
fun showShiftDialog(
    context: Context,
    driverId: String,
    existing: Shift?,
    defaultDate: LocalDate,
    vehicles: List<Vehicle>,
    byDriver: Boolean = false,
) {
    val view = LayoutInflater.from(context).inflate(R.layout.dialog_shift, null)
    val dateButton = view.findViewById<Button>(R.id.date)
    val startButton = view.findViewById<Button>(R.id.start)
    val endButton = view.findViewById<Button>(R.id.end)
    val noteInput = view.findViewById<EditText>(R.id.note)
    val info = view.findViewById<TextView>(R.id.info)
    val vehicleButton = view.findViewById<Button>(R.id.vehicle)
    val kmStartInput = view.findViewById<EditText>(R.id.km_start)
    val kmEndInput = view.findViewById<EditText>(R.id.km_end)
    var vehicle = existing?.vehicle.orEmpty()
    kmStartInput.setText(existing?.kmStart?.toString().orEmpty())
    kmEndInput.setText(existing?.kmEnd?.toString().orEmpty())

    var date = existing?.start?.toLocalDate() ?: defaultDate
    var start: LocalTime = existing?.start?.toLocalTime() ?: LocalTime.of(6, 0)
    var end: LocalTime? = if (existing == null) LocalTime.of(14, 0) else existing.end?.toLocalTime()
    // A shift over 24 hours keeps its end day until a new end is picked.
    var endDays = existing?.longEndDays
    noteInput.setText(existing?.note.orEmpty())
    val type = shiftTypeChoice(context, existing?.let { Payroll.isNightShift(it) } ?: if (byDriver) null else Payroll.guessNight(start))
    view.findViewById<ViewGroup>(R.id.shift_type).addView(type)

    fun build(): Shift {
        val startAt = date.atTime(start)
        val endAt: LocalDateTime? = end?.let { Shift.endAt(startAt, it, endDays) }
        return Shift(
            id = existing?.id.orEmpty(),
            driverId = driverId,
            start = startAt,
            end = endAt,
            note = noteInput.text.toString().trim(),
            startLoggedAt = existing?.startLoggedAt,
            endLoggedAt = existing?.endLoggedAt,
            vehicle = vehicle,
            kmStart = kmStartInput.text.toString().toIntOrNull(),
            kmEnd = kmEndInput.text.toString().toIntOrNull(),
            night = type.chosenNight,
        )
    }

    fun refresh() {
        vehicleButton.text = vehicle.ifEmpty { "Bez vozidla" }
        dateButton.text = "${date.format(Fmt.DAY)} ${date.year}"
        startButton.text = "Od ${start.format(Fmt.TIME)}"
        endButton.text = "Do ${end?.format(Fmt.TIME) ?: "–"}"
        val shift = build()
        info.text = when (val e = shift.end) {
            null -> "Smena ešte prebieha"
            else -> "Odpracované: ${Fmt.hm(shift.workedMinutes)} h" +
                endDayText(date, e)
        }
    }

    dateButton.setOnClickListener {
        val picker = DatePickerDialog(context, { _, y, m, d -> date = LocalDate.of(y, m + 1, d); refresh() }, date.year, date.monthValue - 1, date.dayOfMonth)
        if (byDriver) picker.datePicker.maxDate = System.currentTimeMillis()
        picker.show()
    }
    startButton.setOnClickListener {
        TimePickerDialog(context, { _, h, min -> start = LocalTime.of(h, min); refresh() }, start.hour, start.minute, true).show()
    }
    endButton.setOnClickListener {
        val initial = end ?: LocalTime.now()
        TimePickerDialog(context, { _, h, min -> end = LocalTime.of(h, min); endDays = null; refresh() }, initial.hour, initial.minute, true).show()
    }
    vehicleButton.setOnClickListener {
        val plates = vehicles.filter { it.active || it.plate == vehicle }.map { it.plate }
        MaterialAlertDialogBuilder(context)
            .setTitle("Vozidlo")
            .setItems((plates + "Bez vozidla").toTypedArray()) { _, which -> vehicle = plates.getOrElse(which) { "" }; refresh() }
            .show()
    }
    refresh()

    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(if (byDriver) "Doplniť smenu" else if (existing == null) "Nová smena" else "Upraviť smenu")
        .setIcon(R.drawable.ic_today)
        .setView(view)
        .setMessage(if (byDriver) "Smena, ktorú si zabudol začať v aplikácii. Majiteľ uvidí, že je doplnená dodatočne." else null)
        .setPositiveButton("Uložiť", null)
        .setNegativeButton("Zrušiť", null)
    if (existing != null && !byDriver) {
        builder.setNeutralButton("Vymazať") { _, _ ->
            MaterialAlertDialogBuilder(context)
                .setTitle("Vymazať smenu?")
                .setMessage("${existing.start.format(Fmt.DAY)} ${existing.start.format(Fmt.TIME)} – ${existing.end?.format(Fmt.TIME) ?: "…"}")
                .setPositiveButton("Vymazať") { _, _ -> Repo.deleteShift(existing) }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
    }
    val dialog = builder.show()
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
        val shift = build()
        if (shift.night == null) {
            info.text = "Vyber, či to bola denná alebo nočná smena."
            return@setOnClickListener
        }
        if (shift.end != null && shift.workedMinutes <= 0) {
            info.text = "Skontrolujte časy – odpracovaný čas musí byť väčší ako 0"
            return@setOnClickListener
        }
        if (shift.kmStart != null && shift.kmEnd != null && shift.kmEnd < shift.kmStart) {
            kmEndInput.error = "Menej ako na začiatku"
            return@setOnClickListener
        }
        if (!byDriver) {
            Repo.saveShift(shift, existing) { error -> if (error != null) info.text = error else dialog.dismiss() }
            return@setOnClickListener
        }
        val end = shift.end
        if (end == null || end.isAfter(LocalDateTime.now())) {
            info.text = "Smena ešte neskončila – doplniť sa dá len odpracovaná smena. Dnešnú začni tlačidlom Začať smenu."
            return@setOnClickListener
        }
        Repo.addPastShift(shift) { error ->
            if (error != null) {
                info.text = error
            } else {
                Toast.makeText(context, "Smena doplnená", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
    }
}

private fun endDayText(date: LocalDate, end: LocalDateTime) = when (end.toLocalDate()) {
    date -> ""
    date.plusDays(1) -> " (koniec nasledujúci deň)"
    else -> " (koniec ${end.format(Fmt.DATE)})"
}

/** False when the screen was closed while the server was answering – a dialog can't be shown any more. */
private val Context.isOpen: Boolean get() = (this as? android.app.Activity)?.let { !it.isFinishing && !it.isDestroyed } ?: true
