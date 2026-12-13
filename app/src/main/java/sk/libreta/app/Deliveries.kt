package sk.libreta.app

import android.app.DatePickerDialog
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipDrawable
import com.google.android.material.chip.ChipGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import java.time.LocalDate

/** Colours the status: free = default, on the way = blue, delivered = green and greyed out. */
fun bindDeliveryRow(row: RowHolder, delivery: Delivery, extra: String? = null) {
    row.title.text = delivery.title
    row.subtitle.text = listOfNotNull(
        extra,
        delivery.place.ifBlank { null },
        delivery.note.ifBlank { null },
        delivery.phone.ifBlank { null }?.let { "📞 $it" },
        delivery.statusText,
    ).joinToString(" · ")
    row.value.text = ""
    row.itemView.alpha = if (delivery.status == DeliveryStatus.DONE) 0.55f else 1f
}

/** "5 zásielok · 2 voľné · 1 sa vezie · 2 doručené" */
fun deliveryCounts(deliveries: List<Delivery>): String {
    if (deliveries.isEmpty()) return ""
    val by = deliveries.groupingBy { it.status }.eachCount()
    return listOfNotNull(
        Fmt.count(deliveries.size, "zásielka", "zásielky", "zásielok"),
        by[DeliveryStatus.OPEN]?.let { "voľné $it" },
        by[DeliveryStatus.IN_PROGRESS]?.let { if (deliveries.all { d -> d.isAhead() }) "pridelené $it" else "vezú sa $it" },
        by[DeliveryStatus.DONE]?.let { "doručené $it" },
    ).joinToString(" · ")
}

/** Opens the place in Google Maps (another map app or the browser when the phone has no Google Maps). */
fun navigateTo(context: Context, place: String) {
    if (MapUi.open(context, Uri.parse("geo:0,0?q=" + Uri.encode(place)))) return
    if (MapUi.open(context, Uri.parse("https://www.google.com/maps/search/?api=1&query=" + Uri.encode(place)))) return
    Toast.makeText(context, "V telefóne nie je aplikácia na navigáciu.", Toast.LENGTH_LONG).show()
}

/**
 * Asks before marking [delivery] delivered, then offers "Vrátiť" for a while in case it was the wrong one.
 * [view]: any view of the screen; [anchor]: what the message is shown above.
 */
fun confirmDelivered(view: View, delivery: Delivery, anchor: View? = null) {
    MaterialAlertDialogBuilder(view.context)
        .setTitle("Doručené?")
        .setMessage(listOf(delivery.title, delivery.place).filter { it.isNotBlank() }.joinToString("\n"))
        .setPositiveButton("Áno, doručené") { _, _ ->
            Repo.finishDelivery(delivery)
            if (!view.isAttachedToWindow) return@setPositiveButton
            Snackbar.make(view, "Doručené: ${delivery.title}", 10_000)
                .setAction("Vrátiť") { Repo.undoDelivered(delivery) }
                .apply { if (anchor?.visibility == View.VISIBLE) anchorView = anchor }
                .show()
        }
        .setNegativeButton("Zrušiť", null)
        .show()
}

/** Who has a delivery, as the owner sets it: free, someone on the way ([driverId]), or delivered. */
private data class Holder(val status: DeliveryStatus, val driverId: String?, val driverName: String?, val label: String)

/** The owner gives a delivery to [driverId] (a driver or [Delivery.BY_OWNER]) and finds it on the map for the route. */
fun assignDelivery(context: Context, delivery: Delivery, id: String, driverId: String, driverName: String) {
    Repo.assignDelivery(id, driverId, driverName)
    if (delivery.point == null) Repo.locateDelivery(context, id, delivery.place)
}

/**
 * The owner adds a delivery for [date] or edits [existing]. "Uložiť a ďalšia" keeps the dialog open for the next one,
 * so a whole morning's list goes in quickly. "Kto ju vezie": free, the owner himself, one of [drivers] (or delivered).
 * The day can be changed – to plan ahead, or to move a delivery to another day.
 */
fun showDeliveryDialog(
    context: Context, date: LocalDate, existing: Delivery?, drivers: List<Driver> = emptyList(), onAdded: (Delivery) -> Unit = {},
) {
    val title = textField(
        context, "Zásielka – obchody (napr. Sinsay, Cropp, Town)",
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, existing?.title.orEmpty(),
    )
    val place = textField(
        context, "Kam – miesto alebo adresa (napr. OC Max Trnava)",
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, existing?.place.orEmpty(),
    )
    val note = textField(context, "Poznámka (nepovinné)", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES, existing?.note.orEmpty())
    val phone = textField(context, "Telefón príjemcu (nepovinné)", InputType.TYPE_CLASS_PHONE, existing?.phone.orEmpty())
    val free = Holder(DeliveryStatus.OPEN, null, null, "Nikto – voľná, vodiči si ju vezmú")
    val holders = listOf(free, Holder(DeliveryStatus.IN_PROGRESS, Delivery.BY_OWNER, Delivery.OWNER_NAME, "Ja – veziem sám")) +
        drivers.filter { it.active }.map { Holder(DeliveryStatus.IN_PROGRESS, it.id, it.name, it.name) } +
        listOfNotNull(if (existing != null) Holder(DeliveryStatus.DONE, existing.driverId, existing.driverName, "Doručená") else null)
    var holder = when (existing?.status) {
        null, DeliveryStatus.OPEN -> free
        DeliveryStatus.DONE -> holders.last()
        DeliveryStatus.IN_PROGRESS -> holders.firstOrNull { it.status == DeliveryStatus.IN_PROGRESS && it.driverId == existing.driverId }
            ?: Holder(DeliveryStatus.IN_PROGRESS, existing.driverId, existing.driverName, existing.driverName.orEmpty())
    }
    val holderButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setIconResource(R.drawable.ic_truck)
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        fun show() { text = "Vezie: ${holder.label}" }
        show()
        setOnClickListener {
            MaterialAlertDialogBuilder(context)
                .setTitle("Kto ju vezie?")
                .setSingleChoiceItems(holders.map { it.label }.toTypedArray(), holders.indexOf(holder)) { d, which ->
                    holder = holders[which]
                    show()
                    d.dismiss()
                }
                .show()
        }
    }
    var day = date
    val dayButton = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
        setIconResource(R.drawable.ic_event)
        gravity = android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL
        fun show() { text = "Deň: ${day.format(Fmt.DAY)}" }
        show()
        setOnClickListener {
            DatePickerDialog(context, { _, y, m, d -> day = LocalDate.of(y, m + 1, d); show() }, day.year, day.monthValue - 1, day.dayOfMonth).show()
        }
    }
    val form = dialogForm(context, title, place, note, phone, dayButton, holderButton)
    val builder = MaterialAlertDialogBuilder(context)
        .setTitle(if (existing == null) "Nová zásielka" else "Upraviť zásielku")
        .setIcon(R.drawable.ic_package)
        .setView(form)
        .setPositiveButton("Uložiť", null)
        .setNegativeButton("Zrušiť", null)
    if (existing == null) {
        builder.setNeutralButton("Uložiť a ďalšia", null)
    } else {
        builder.setNeutralButton("Odstrániť") { _, _ ->
            MaterialAlertDialogBuilder(context)
                .setMessage("Odstrániť zásielku ${existing.title}?")
                .setPositiveButton("Odstrániť") { _, _ -> Repo.deleteDelivery(existing) }
                .setNegativeButton("Zrušiť", null)
                .show()
        }
    }
    val dialog = builder.show()

    fun save(): Boolean {
        val t = title.value.trim()
        if (t.isEmpty()) {
            title.error = "Zadajte, čo sa vezie"
            return false
        }
        title.error = null
        val saved = (existing ?: Delivery(date = day, title = t)).copy(
            date = day, title = t.take(200), place = place.value.trim().take(200), note = note.value.trim().take(500),
            phone = phone.value.trim().take(30),
        )
        val id = Repo.saveDelivery(saved)
        val changed = existing == null || holder.status != existing.status || holder.driverId != existing.driverId
        if (changed) when (holder.status) {
            DeliveryStatus.IN_PROGRESS -> assignDelivery(context, saved, id, holder.driverId!!, holder.driverName.orEmpty())
            else -> if (existing != null) Repo.setDeliveryStatus(existing, holder.status)
        }
        if (existing != null && day != existing.date) {
            Toast.makeText(context, "Presunuté na ${day.format(Fmt.DAY)}", Toast.LENGTH_SHORT).show()
        }
        if (existing == null) onAdded(saved.copy(id = id, status = holder.status, driverId = holder.driverId))
        return true
    }
    dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener { if (save()) dialog.dismiss() }
    if (existing == null) {
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL).setOnClickListener {
            if (!save()) return@setOnClickListener
            Toast.makeText(context, "Pridané: ${title.value.trim()}", Toast.LENGTH_SHORT).show()
            // The place often stays the same (several shops in one mall), so only the shops are cleared.
            title.editText?.setText("")
            note.editText?.setText("")
            phone.editText?.setText("")
            title.requestFocus()
        }
    }
}

/**
 * The owner's tab: deliveries of a day; the accountant sees them read-only. The owner sees his own ones first
 * ("Moje") and switches to all, the free ones or one driver's with the chips above the list.
 */
class DeliveriesFragment : Fragment(R.layout.fragment_deliveries) {

    private var date: LocalDate = LocalDate.now()
    private val listeners = Listeners()
    private lateinit var empty: TextView
    private lateinit var day: TextView
    private lateinit var counts: TextView
    private lateinit var route: View
    private lateinit var filters: ChipGroup
    private var drivers = emptyList<Driver>()
    /** All the day's deliveries; the list shows those matching [filter]. */
    private var dayItems = emptyList<Delivery>()
    /** [MINE], [ALL], [FREE] or a driver's id. */
    private var filter = MINE

    /** The owner photographs a delivery sheet and gives the shipments to himself, a driver, or nobody (free). */
    private val scanner = SheetScanner(
        this, host = { requireActivity() as androidx.appcompat.app.AppCompatActivity },
        workDay = { date }, existing = { dayItems }, drivers = { drivers },
        onSaved = { driverId, day -> reveal(driverId, day) },
    )

    private val adapter = RowAdapter<Delivery> { row, delivery ->
        bindDeliveryRow(row, delivery)
        val onMyWay = Session.canEdit(requireContext()) && delivery.status == DeliveryStatus.IN_PROGRESS &&
            delivery.driverId in Session.ownerDeliveryIds(requireContext())
        when {
            onMyWay -> row.itemView.setOnClickListener { showMine(delivery) }
            Session.canEdit(requireContext()) -> row.itemView.setOnClickListener {
                showDeliveryDialog(requireContext(), delivery.date, delivery, assignable())
            }
            Session.role(requireContext()) == Session.MANAGER -> row.itemView.setOnClickListener { showAssignDialog(delivery) }
            delivery.place.isNotBlank() -> row.itemView.setOnClickListener { navigateTo(requireContext(), delivery.place) }
        }
        // A free one: the owner takes it himself with one tap (another driver: in the form).
        if (delivery.status == DeliveryStatus.OPEN && Session.canEdit(requireContext())) {
            row.action.visibility = View.VISIBLE
            row.action.text = "Beriem"
            row.action.setOnClickListener {
                assignDelivery(requireContext(), delivery, delivery.id, Delivery.BY_OWNER, Delivery.OWNER_NAME)
                Toast.makeText(requireContext(), "Vezieš: ${delivery.title} – nájdeš ju v Moje", Toast.LENGTH_SHORT).show()
            }
        }
        // The owner on his own run: deliver and call right from the list.
        if (onMyWay) {
            row.action.visibility = View.VISIBLE
            row.action.text = "Doručené"
            row.action.setOnClickListener {
                confirmDelivered(requireView(), delivery, anchor = requireView().findViewById(R.id.fab))
            }
            if (delivery.phone.isNotBlank()) {
                row.action2.visibility = View.VISIBLE
                row.action2.text = "Zavolať"
                row.action2.setOnClickListener { dial(requireContext(), delivery.phone) }
            }
        }
    }

    /**
     * The warehouse manager gives a delivery that isn't delivered yet to an active driver, or back to free.
     * He doesn't add or edit deliveries (the rules allow only this).
     */
    private fun showAssignDialog(delivery: Delivery) {
        val context = requireContext()
        if (delivery.status == DeliveryStatus.DONE) {
            Toast.makeText(context, delivery.statusText, Toast.LENGTH_SHORT).show()
            return
        }
        val active = drivers.filter { it.active }
        val labels = (listOf("Nikto – voľná") + active.map { it.name }).toTypedArray()
        var chosen = when {
            delivery.status == DeliveryStatus.OPEN -> 0
            else -> active.indexOfFirst { it.id == delivery.driverId }.let { if (it < 0) -1 else it + 1 }
        }
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(listOf(delivery.title, delivery.place).filter { it.isNotBlank() }.joinToString(" · "))
            .setIcon(R.drawable.ic_package)
            .setSingleChoiceItems(labels, chosen) { _, which -> chosen = which }
            .setPositiveButton("Prideliť") { _, _ ->
                when {
                    chosen == 0 && delivery.status != DeliveryStatus.OPEN -> Repo.setDeliveryStatus(delivery, DeliveryStatus.OPEN)
                    chosen > 0 -> active[chosen - 1].let { d ->
                        if (d.id != delivery.driverId) assignDelivery(context, delivery, delivery.id, d.id, d.name)
                    }
                }
            }
            .setNegativeButton("Zrušiť", null)
        if (delivery.place.isNotBlank()) builder.setNeutralButton("Navigovať") { _, _ -> navigateTo(context, delivery.place) }
        builder.show()
    }

    /** Drivers the owner can give a delivery to – not his own driver record, that one is "Ja". */
    private fun assignable() = drivers.filter { it.id != Session.ownDriverId(requireContext()) }

    /** The owner's own delivery on the way: where to go first, editing second. */
    private fun showMine(delivery: Delivery) {
        val context = requireContext()
        val builder = MaterialAlertDialogBuilder(context)
            .setTitle(delivery.title)
            .setIcon(R.drawable.ic_package)
            .setMessage(
                listOfNotNull(
                    delivery.place.ifBlank { null }?.let { "📍 $it" },
                    delivery.phone.ifBlank { null }?.let { "📞 $it" },
                    delivery.note.ifBlank { null },
                    delivery.statusText,
                ).joinToString("\n\n")
            )
            .setNeutralButton("Upraviť") { _, _ -> showDeliveryDialog(context, delivery.date, delivery, assignable()) }
        if (delivery.place.isNotBlank() || delivery.point != null) builder.setPositiveButton("Navigovať") { _, _ ->
            val point = delivery.point
            navigateTo(context, if (point != null) "${point.lat},${point.lng}" else delivery.place)
        }
        if (delivery.phone.isNotBlank()) builder.setNegativeButton("Zavolať") { _, _ -> dial(context, delivery.phone) }
        else builder.setNegativeButton("Zavrieť", null)
        builder.show()
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        savedInstanceState?.getString(KEY_DATE)?.let { date = LocalDate.parse(it) }
        // The accountant drives nothing – all of them.
        filter = savedInstanceState?.getString(KEY_FILTER) ?: if (Session.canEdit(requireContext())) MINE else ALL
        view.findViewById<RecyclerView>(R.id.list).setup(adapter)
        empty = view.findViewById(R.id.empty)
        day = view.findViewById(R.id.day)
        counts = view.findViewById(R.id.counts)
        filters = view.findViewById(R.id.filters)
        view.findViewById<View>(R.id.prev).setOnClickListener { showDay(date.minusDays(1)) }
        view.findViewById<View>(R.id.next).setOnClickListener { showDay(date.plusDays(1)) }
        day.setOnClickListener {
            DatePickerDialog(requireContext(), { _, y, m, d -> showDay(LocalDate.of(y, m + 1, d)) }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        val fab = view.findViewById<FloatingActionButton>(R.id.fab)
        fab.visibility = if (Session.canEdit(requireContext())) View.VISIBLE else View.GONE
        fab.setOnClickListener { showDeliveryDialog(requireContext(), date, null, assignable()) { reveal(it.driverId, it.date) } }
        val copy = view.findViewById<View>(R.id.copy)
        copy.visibility = if (Session.canEdit(requireContext())) View.VISIBLE else View.GONE
        copy.setOnClickListener { pickCopySource() }
        val scan = view.findViewById<View>(R.id.scan)
        scan.visibility = if (Session.canEdit(requireContext())) View.VISIBLE else View.GONE
        scan.setOnClickListener { scanner.start() }
        route = view.findViewById(R.id.route)
        route.setOnClickListener { RouteMapActivity.open(requireContext(), Delivery.BY_OWNER, maxOf(date, LocalDate.now())) }
    }

    /** Which day to copy from – the day before the shown one is offered first. */
    private fun pickCopySource() {
        val target = date
        val source = target.minusDays(1)
        DatePickerDialog(requireContext(), { _, y, m, d -> chooseToCopy(LocalDate.of(y, m + 1, d), target) },
            source.year, source.monthValue - 1, source.dayOfMonth).apply {
            setTitle("Skopírovať zásielky z dňa…")
        }.show()
    }

    /**
     * Lists [source]'s deliveries to copy to [target] (all ticked, except ones already there with the same shops and place),
     * and copies the chosen ones as new free deliveries.
     */
    private fun chooseToCopy(source: LocalDate, target: LocalDate) {
        if (source == target) {
            Toast.makeText(requireContext(), "Vyberte iný deň, než na ktorý kopírujete.", Toast.LENGTH_SHORT).show()
            return
        }
        Repo.getDeliveries(source) { list ->
            val context = context ?: return@getDeliveries
            if (list == null) return@getDeliveries
            if (list.isEmpty()) {
                MaterialAlertDialogBuilder(context)
                    .setMessage("${source.format(Fmt.DAY)} nie sú žiadne zásielky.")
                    .setPositiveButton("Vybrať iný deň") { _, _ -> pickCopySource() }
                    .setNegativeButton("Zrušiť", null)
                    .show()
                return@getDeliveries
            }
            val present = dayItems.map { it.title.trim().lowercase() to it.place.trim().lowercase() }.toSet()
            val already = list.map { (it.title.trim().lowercase() to it.place.trim().lowercase()) in present }
            val checked = already.map { !it }.toBooleanArray()
            val labels = list.mapIndexed { i, d ->
                listOfNotNull(d.title, d.place.ifBlank { null }?.let { "→ $it" }, if (already[i]) "(už je)" else null).joinToString(" ")
            }.toTypedArray()
            val dialog = MaterialAlertDialogBuilder(context)
                .setTitle("Z ${source.format(Fmt.DAY)} na ${target.format(Fmt.DAY)}")
                .setMultiChoiceItems(labels, checked) { _, which, on -> checked[which] = on }
                .setPositiveButton("Skopírovať", null)
                .setNegativeButton("Zrušiť", null)
                .show()
            dialog.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener {
                val chosen = list.filterIndexed { i, _ -> checked[i] }
                if (chosen.isEmpty()) return@setOnClickListener
                Repo.copyDeliveries(chosen, target)
                reveal(null, target)
                Toast.makeText(context, "Skopírované: ${Fmt.count(chosen.size, "zásielka", "zásielky", "zásielok")}", Toast.LENGTH_SHORT).show()
                dialog.dismiss()
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_DATE, date.toString())
        outState.putString(KEY_FILTER, filter)
    }

    override fun onStart() {
        super.onStart()
        showDay(date)
        if (Session.canEditDrivers(requireContext())) listeners += Repo.listenDrivers { drivers = it; render() }
    }

    private fun matches(d: Delivery, key: String) = when (key) {
        ALL -> true
        FREE -> d.status == DeliveryStatus.OPEN
        MINE -> d.driverId in Session.ownerDeliveryIds(requireContext())
        else -> d.driverId == key
    }

    /** After adding deliveries for [driverId] (null = free) on [day]: switches to a view that shows them, if this one doesn't. */
    private fun reveal(driverId: String?, day: LocalDate) {
        if (!isAdded) return
        if (day != date) {
            // In the background only the date: [onStart] listens to it.
            if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) showDay(day) else date = day
        }
        val key = when (driverId) {
            null -> FREE
            in Session.ownerDeliveryIds(requireContext()) -> MINE
            else -> driverId
        }
        if (filter != ALL && filter != key) {
            filter = key
            render()
        }
    }

    /** "Moje", "Všetky", "Voľné", then the active drivers and anyone else who has deliveries that day – with counts. */
    private fun renderFilters() {
        val context = requireContext()
        val names = linkedMapOf<String, String>()
        // The owner's own driver record is part of "Moje", not a chip of its own.
        val own = Session.ownerDeliveryIds(context)
        if (filter in own) filter = MINE
        drivers.filter { it.active && it.id !in own }.forEach { names[it.id] = it.name }
        dayItems.forEach { d ->
            val id = d.driverId ?: return@forEach
            if (id !in own && id !in names) names[id] = drivers.firstOrNull { it.id == id }?.name ?: d.driverName.orEmpty()
        }
        if (filter !in names && filter !in listOf(MINE, ALL, FREE)) {
            names[filter] = drivers.firstOrNull { it.id == filter }?.name ?: "Vodič"
        }
        val keys = listOfNotNull(if (Session.canEdit(context)) MINE to "Moje" else null, ALL to "Všetky", FREE to "Voľné") +
            names.entries.sortedBy { it.value.lowercase() }.map { it.key to it.value }
        filters.removeAllViews()
        keys.forEach { (key, label) ->
            filters.addView(Chip(context).apply {
                setChipDrawable(ChipDrawable.createFromAttributes(context, null, 0, com.google.android.material.R.style.Widget_MaterialComponents_Chip_Choice))
                val n = dayItems.count { matches(it, key) }
                text = if (n > 0) "$label $n" else label
                isChecked = key == filter
                setOnClickListener {
                    filter = key
                    render()
                }
            })
        }
    }

    override fun onResume() {
        super.onResume()
        requireActivity().title = "Zásielky"
    }

    override fun onStop() {
        super.onStop()
        listeners.clear()
    }

    private fun showDay(newDate: LocalDate) {
        date = newDate
        val today = LocalDate.now()
        day.text = when (date) {
            today -> "Dnes, ${date.format(Fmt.DAY)}"
            today.plusDays(1) -> "Zajtra, ${date.format(Fmt.DAY)}"
            today.minusDays(1) -> "Včera, ${date.format(Fmt.DAY)}"
            else -> date.format(Fmt.DAY)
        }
        dayItems = emptyList()
        render()
        listeners["day"] = Repo.listenDeliveries(date) {
            dayItems = it
            render()
        }
    }

    private fun render() {
        if (!isAdded || view == null) return
        renderFilters()
        adapter.items = dayItems.filter { matches(it, filter) }
        counts.text = deliveryCounts(adapter.items)
        counts.visibility = if (adapter.items.isEmpty()) View.GONE else View.VISIBLE
        empty.text = when {
            dayItems.isNotEmpty() -> when (filter) {
                MINE -> "Na tento deň nevezete žiadne zásielky.\nOstatné nájdete pod „Všetky“." +
                    if (Session.ownDriverId(requireContext()) == null) "\n\nJazdíte aj ako vodič? V menu zvoľte „Som aj vodič…“." else ""
                FREE -> "Žiadne voľné zásielky – všetky už niekto vezie."
                else -> "V tomto výbere nie sú žiadne zásielky.\nOstatné nájdete pod „Všetky“."
            }
            Session.canEdit(requireContext()) ->
                "Na tento deň nie sú žiadne zásielky.\nPridajte ich tlačidlom + alebo odfoťte nákladný list – vodiči si ich potom rozoberú."
            else -> "Na tento deň nie sú žiadne zásielky."
        }
        empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
        route.visibility = if (Session.canEdit(requireContext()) &&
            dayItems.any { matches(it, MINE) && it.status == DeliveryStatus.IN_PROGRESS && it.point != null }
        ) View.VISIBLE else View.GONE
    }

    private companion object {
        const val KEY_DATE = "date"
        const val KEY_FILTER = "filter"
        const val MINE = "@mine"
        const val ALL = "@all"
        const val FREE = "@free"
    }
}

/**
 * The driver's deliveries: the work day's list shared by all drivers plus deliveries left over from earlier days, and
 * at the end the driver's own ones planned for the coming days.
 * Take a free one ("Beriem"), mark it delivered ("Doručené" – it then leaves the driver's list,
 * the owner still sees it; a wrong tap is taken back from the menu), or give it back.
 */
class DeliveriesActivity : androidx.appcompat.app.AppCompatActivity() {

    private lateinit var driverId: String
    private lateinit var workDay: LocalDate
    private var driver: Driver? = null
    private var dayList = emptyList<Delivery>()
    private var unfinished = emptyList<Delivery>()
    /** Own ones delivered in the last [Repo.UNDO_HOURS] – can be taken back. */
    private var delivered = emptyList<Delivery>()
    private val listeners = Listeners()
    private lateinit var empty: TextView
    private lateinit var fab: FloatingActionButton
    private val scanner = SheetScanner(this, host = { this }, workDay = { workDay }, existing = { dayList + unfinished }, driver = { driver })

    private val adapter = RowAdapter<Delivery> { row, delivery ->
        val mine = delivery.driverId == driverId
        bindDeliveryRow(row, delivery, extra = dayText(delivery))
        if (mine && delivery.status == DeliveryStatus.IN_PROGRESS && !delivery.isAhead(workDay)) {
            row.title.setTextColor(ContextCompat.getColor(this, R.color.on_shift))
        } else {
            row.title.setTextColor(com.google.android.material.color.MaterialColors.getColor(row.title, android.R.attr.textColorPrimary))
        }
        when {
            delivery.status == DeliveryStatus.OPEN && driver?.active == true -> {
                row.action.visibility = View.VISIBLE
                row.action.text = "Beriem"
                row.action.setOnClickListener { take(delivery) }
            }
            mine && delivery.status == DeliveryStatus.IN_PROGRESS && !delivery.isAhead(workDay) -> {
                row.action.visibility = View.VISIBLE
                row.action.text = "Doručené"
                row.action.setOnClickListener { markDone(delivery) }
            }
        }
        row.itemView.setOnClickListener { showDetail(delivery) }
        row.itemView.setOnLongClickListener {
            if (mine && delivery.scanned && delivery.status == DeliveryStatus.IN_PROGRESS) confirmDelete(delivery)
            mine && delivery.scanned
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        driverId = Session.driverId(this) ?: return finish()
        workDay = intent.getStringExtra(EXTRA_DAY)?.let(LocalDate::parse) ?: LocalDate.now()
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        title = "Zásielky – ${workDay.format(Fmt.DAY)}"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        findViewById<RecyclerView>(R.id.list).setup(adapter)
        // The driver photographs the courier's delivery sheet; the shipments become own deliveries with a planned route.
        fab = findViewById(R.id.fab)
        fab.setImageResource(R.drawable.ic_photo_camera)
        fab.contentDescription = "Odfotiť nákladný list"
        fab.visibility = View.GONE
        fab.setOnClickListener { scanner.start() }
        empty = findViewById(R.id.empty)
    }

    override fun onStart() {
        super.onStart()
        Session.showErrors(this)
        listeners += Repo.listenDriver(driverId) { d ->
            if (d == null) return@listenDriver finish()
            driver = d
            render()
        }
        listeners += Repo.listenDeliveries(workDay) { dayList = it; render() }
        listeners += Repo.listenUnfinishedDeliveries { unfinished = it; render() }
        listeners += Repo.listenDelivered(driverId) { delivered = it; invalidateOptionsMenu() }
    }

    override fun onStop() {
        super.onStop()
        listeners.clear()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun render() {
        // Only own deliveries and the free ones to take – other drivers' ones are none of this driver's business.
        val all = (dayList + unfinished.filter { it.date < workDay }).distinctBy { it.id }
            .filter { it.status == DeliveryStatus.OPEN || it.driverId == driverId }
        val ahead = unfinished.filter { it.isAhead(workDay) && it.driverId == driverId }
            .sortedWith(compareBy<Delivery> { it.date }.thenBy { it.order })
        // Delivered ones drop out of the driver's list (the owner still sees them in the day's list).
        // Mine on the way first (in the planned route order), then free ones.
        fun mineOnTheWay(d: Delivery) = d.status == DeliveryStatus.IN_PROGRESS && d.driverId == driverId
        adapter.items = all.filter { it.status != DeliveryStatus.DONE }.sortedWith(
            compareBy<Delivery> { if (mineOnTheWay(it)) 0 else it.status.ordinal + 1 }
                .thenBy { if (mineOnTheWay(it)) LocalDate.MIN else it.date }.thenBy { it.order }
        ) + ahead
        supportActionBar?.subtitle = listOfNotNull(
            deliveryCounts(all).ifEmpty { null }, if (ahead.isEmpty()) null else "naplánované ${ahead.size}",
        ).joinToString(" · ").ifEmpty { null }
        empty.text = if (all.isEmpty()) {
            "Na dnes zatiaľ nie sú žiadne zásielky.\nMajiteľ ich zadá pred smenou, alebo odfoťte nákladný list tlačidlom s fotoaparátom."
        } else {
            "Všetko je doručené 👍"
        }
        empty.visibility = if (adapter.items.isEmpty()) View.VISIBLE else View.GONE
        fab.visibility = if (driver?.active == true) View.VISIBLE else View.GONE
        invalidateOptionsMenu()
    }

    /** "z …" for one left over from an earlier day, "📅 na …" for a planned one, null for the work day's. */
    private fun dayText(delivery: Delivery): String? = when {
        delivery.date == workDay -> null
        delivery.isAhead(workDay) -> "📅 na ${delivery.date.format(Fmt.DAY)}"
        else -> "z ${delivery.date.format(Fmt.DAY)}"
    }

    /** The days with a route to show: the work day (with what is left from before) and the days planned ahead. */
    private fun routeDays(): List<LocalDate> = adapter.items
        .filter { it.driverId == driverId && it.status == DeliveryStatus.IN_PROGRESS && it.point != null }
        .map { maxOf(it.date, workDay) }.distinct().sorted()

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        if (routeDays().isNotEmpty()) {
            menu.add(Menu.NONE, MENU_ROUTE, Menu.NONE, "Trasa na mape").setIcon(R.drawable.ic_map)
                .setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS)
        }
        if (delivered.isNotEmpty() && driver?.active == true) {
            menu.add(Menu.NONE, MENU_DELIVERED, Menu.NONE, "Vrátiť doručenú (${delivered.size})")
        }
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        if (item.itemId == MENU_DELIVERED) {
            showDelivered()
            return true
        }
        if (item.itemId == MENU_ROUTE) {
            val days = routeDays()
            if (days.size == 1) RouteMapActivity.open(this, driverId, days[0])
            else if (days.isNotEmpty()) MaterialAlertDialogBuilder(this)
                .setTitle("Trasa na ktorý deň?")
                .setItems(days.map { it.format(Fmt.DAY) }.toTypedArray()) { _, which -> RouteMapActivity.open(this, driverId, days[which]) }
                .show()
            return true
        }
        return super.onOptionsItemSelected(item)
    }

    private fun confirmDelete(delivery: Delivery) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Odstrániť zásielku?")
            .setMessage(listOf(delivery.title, delivery.place).filter { it.isNotBlank() }.joinToString("\n") +
                "\n\nPridali ste ju z nákladného listu – odstráni sa zo zoznamu.")
            .setPositiveButton("Odstrániť") { _, _ -> Repo.deleteDelivery(delivery) }
            .setNegativeButton("Zrušiť", null)
            .show()
    }

    private fun take(delivery: Delivery) {
        val d = driver ?: return
        Repo.takeDelivery(delivery, d) { error ->
            if (error != null) MaterialAlertDialogBuilder(this).setMessage(error).setPositiveButton("OK", null).show()
        }
    }

    private fun markDone(delivery: Delivery) = confirmDelivered(findViewById(R.id.list), delivery, anchor = fab)

    /** The driver's deliveries delivered lately; a tap takes one back among those on the way. */
    private fun showDelivered() {
        val list = delivered
        val labels = list.map { listOf(it.title, it.place, it.statusText).filter(String::isNotBlank).joinToString("\n") }
        MaterialAlertDialogBuilder(this)
            .setTitle("Doručené – ťuknutím vrátite")
            .setItems(labels.toTypedArray()) { _, which ->
                val d = list[which]
                MaterialAlertDialogBuilder(this)
                    .setTitle("Vrátiť medzi nedoručené?")
                    .setMessage(listOf(d.title, d.place).filter { it.isNotBlank() }.joinToString("\n"))
                    .setPositiveButton("Vrátiť") { _, _ -> Repo.undoDelivered(d) }
                    .setNegativeButton("Zrušiť", null)
                    .show()
            }
            .setNegativeButton("Zavrieť", null)
            .show()
    }

    private fun showDetail(delivery: Delivery) {
        val mine = delivery.driverId == driverId
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(delivery.title)
            .setIcon(R.drawable.ic_package)
            .setMessage(
                listOfNotNull(
                    delivery.place.ifBlank { null }?.let { "📍 $it" },
                    delivery.phone.ifBlank { null }?.let { "📞 $it" },
                    delivery.note.ifBlank { null },
                    if (delivery.date != workDay) "Zásielka ${if (delivery.isAhead(workDay)) "na" else "z"} ${delivery.date.format(Fmt.DATE)}" else null,
                    delivery.statusText,
                ).joinToString("\n\n")
            )
        if (delivery.place.isNotBlank()) builder.setPositiveButton("Navigovať") { _, _ ->
            val point = delivery.point
            if (point != null) navigateTo(this, "${point.lat},${point.lng}") else navigateTo(this, delivery.place)
        }
        when {
            delivery.status == DeliveryStatus.OPEN && driver?.active == true ->
                builder.setNeutralButton("Beriem") { _, _ -> take(delivery) }
            mine && delivery.status == DeliveryStatus.IN_PROGRESS ->
                builder.setNeutralButton("Vrátiť – neveziem") { _, _ -> Repo.releaseDelivery(delivery) }
        }
        // Calling the recipient matters more than a close button – the dialog also closes with Back or a tap outside.
        if (delivery.phone.isNotBlank()) builder.setNegativeButton("Zavolať") { _, _ -> dial(this, delivery.phone) }
        else builder.setNegativeButton("Zavrieť", null)
        builder.show()
    }

    companion object {
        private const val EXTRA_DAY = "day"
        private const val MENU_ROUTE = 1
        private const val MENU_DELIVERED = 2

        /** [workDay]: the day of the running shift (a night shift goes past midnight), otherwise today. */
        fun open(context: Context, workDay: LocalDate) {
            context.startActivity(Intent(context, DeliveriesActivity::class.java).putExtra(EXTRA_DAY, workDay.toString()))
        }
    }
}
