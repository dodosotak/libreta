package sk.libreta.app

import android.Manifest
import android.app.DatePickerDialog
import android.net.Uri
import android.text.InputType
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultCaller
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

/**
 * The driver photographs the courier's delivery sheet: the text is read on the phone (ML Kit via Play services, the
 * photo is not uploaded),
 * the shipments are shown for a check (each can be corrected or left out, a second page added), the addresses are found
 * on the map, the best route from the driver's position is worked out ([RoutePlanner]) and the shipments become the
 * driver's own deliveries in that order, with the recipients' phone numbers. Then the route opens on the map.
 *
 * In the office the owner chooses who gets them: the owner going alone ([Delivery.BY_OWNER]), a driver (the route then
 * starts at the depot), or nobody – free deliveries the drivers take as usual. Before that he picks the day, so a sheet
 * can be planned ahead.
 *
 * Create it as a property of the activity or fragment ([caller]; it registers for the camera's result).
 */
class SheetScanner(
    caller: ActivityResultCaller,
    private val host: () -> AppCompatActivity,
    /** The day shown on the screen: a driver's scan goes there, in the office it is offered among the days to pick. */
    private val workDay: () -> LocalDate,
    /** Deliveries already in the list – shipments with the same number are offered unticked. */
    private val existing: () -> List<Delivery>,
    /** On a driver's phone: that driver, who gets the deliveries. Null in the office. */
    private val driver: (() -> Driver?)? = null,
    /** In the office: the drivers to choose from. */
    private val drivers: () -> List<Driver> = { emptyList() },
    /** After saving: who got the deliveries ([Delivery.driverId], null = free ones) and for which day. */
    private val onSaved: (String?, LocalDate) -> Unit = { _, _ -> },
) {
    private val activity: AppCompatActivity get() = host()

    /** Who gets the deliveries: [id] null = free ones; [fromHere] = the route starts at this phone's position. */
    private data class Target(val id: String?, val name: String?, val fromHere: Boolean, val label: String)

    /** Shipments read so far (a sheet may have more pages), in the sheet's order. */
    private val found = mutableListOf<ScannedStop>()
    private val chosen = mutableMapOf<String, Boolean>()
    /** The day the deliveries are being planned for. */
    private var day: LocalDate = LocalDate.now()

    /** The sheet has names and addresses on it, so the photo is deleted as soon as it has been read. */
    private val photoFile get() = File(activity.cacheDir, "scans/sheet.jpg")
    private val photo: Uri by lazy {
        FileProvider.getUriForFile(activity, "${activity.packageName}.files", photoFile.apply { parentFile?.mkdirs() })
    }

    private val takePicture = caller.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) read(photo) else if (found.isNotEmpty()) review()
    }
    private val pickImage = caller.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) read(uri) else if (found.isNotEmpty()) review()
    }
    /** The plan shown on the map ([ScanPreviewActivity]) and who gets it. */
    private var planned: ScanPlan? = null
    private var plannedFor: Target? = null
    private val preview = caller.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        afterPreview(it.resultCode == android.app.Activity.RESULT_OK)
    }
    private var afterPermission: (() -> Unit)? = null
    private val askLocation = caller.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterPermission?.invoke()
        afterPermission = null
    }

    fun start() {
        found.clear()
        chosen.clear()
        photoFile.delete()
        chooseSource(first = true)
    }

    private fun chooseSource(first: Boolean) {
        MaterialAlertDialogBuilder(activity)
            .setTitle(if (first) "Nákladný list" else "Ďalšia strana")
            .setIcon(R.drawable.ic_photo_camera)
            .setItems(arrayOf("Odfotiť papier", "Vybrať fotku z galérie")) { _, which ->
                try {
                    if (which == 0) takePicture.launch(photo) else pickImage.launch("image/*")
                } catch (_: android.content.ActivityNotFoundException) {
                    Toast.makeText(activity, "V telefóne nie je aplikácia na fotky.", Toast.LENGTH_LONG).show()
                }
            }
            .setNegativeButton("Zrušiť") { _, _ -> if (found.isNotEmpty()) review() }
            .show()
    }

    private fun read(uri: Uri) {
        val progress = Progress(activity, "Čítam papier…")
        val image = try {
            InputImage.fromFilePath(activity, uri)
        } catch (e: Exception) {
            progress.dismiss()
            fail("Fotku sa nepodarilo otvoriť.")
            return
        }
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        recognizer.process(image)
            .addOnSuccessListener { text ->
                progress.dismiss()
                val lines = text.textBlocks.flatMap { it.lines }.mapNotNull { line ->
                    val box = line.boundingBox ?: return@mapNotNull null
                    ShippingSheet.OcrLine(line.text, box.left, box.top, box.right, box.bottom, line.angle)
                }
                val stops = ShippingSheet.parse(ShippingSheet.rows(lines))
                if (stops.isEmpty()) {
                    fail(
                        "Na fotke som nenašiel žiadne zásielky.\n\nOdfoťte papier zblízka, rovno zhora a pri dobrom svetle – " +
                            "celý riadok „Príjemca“ musí byť čitateľný."
                    )
                    return@addOnSuccessListener
                }
                val known = existing().mapNotNull { it.ref.ifBlank { null } }.toSet()
                var added = 0
                for (s in stops) {
                    val key = key(s)
                    if (found.any { key(it) == key }) continue
                    found += s
                    chosen[key] = s.ref !in known
                    added++
                }
                if (added == 0) Toast.makeText(activity, "Táto strana už bola načítaná.", Toast.LENGTH_SHORT).show()
                review()
            }
            .addOnFailureListener {
                progress.dismiss()
                val downloading = (it as? com.google.mlkit.common.MlKitException)?.errorCode == com.google.mlkit.common.MlKitException.UNAVAILABLE
                fail(
                    if (downloading) "Čítanie textu sa ešte sťahuje do telefónu (Služby Google Play). Pripojte sa na internet a skúste to o chvíľu."
                    else "Text z fotky sa nepodarilo prečítať (${it.message})."
                )
            }
            .addOnCompleteListener {
                recognizer.close()
                photoFile.delete()
            }
    }

    private fun key(s: ScannedStop) = s.ref.ifBlank { s.address.lowercase() }

    private fun fail(message: String) {
        if (activity.isFinishing || activity.isDestroyed) return
        MaterialAlertDialogBuilder(activity)
            .setMessage(message)
            .setPositiveButton("Skúsiť znova") { _, _ -> chooseSource(first = found.isEmpty()) }
            .setNegativeButton(if (found.isEmpty()) "Zrušiť" else "Späť na zoznam") { _, _ -> if (found.isNotEmpty()) review() }
            .show()
    }

    /** The shipments read from the sheet: tick which to add, tap one to correct what the reading got wrong. */
    private fun review() {
        if (activity.isFinishing || activity.isDestroyed) return
        val known = existing().mapNotNull { it.ref.ifBlank { null } }.toSet()
        val list = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL }
        lateinit var dialog: AlertDialog
        found.forEachIndexed { i, s ->
            val row = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            row.addView(CheckBox(activity).apply {
                isChecked = chosen[key(s)] ?: true
                setOnCheckedChangeListener { _, on -> chosen[key(s)] = on }
            })
            row.addView(TextView(activity).apply {
                text = buildString {
                    append(s.title.ifBlank { "Bez adresy" })
                    append("\n").append(s.address.ifBlank { "– adresa sa neprečítala –" })
                    append("\n").append(s.phone.ifBlank { "bez telefónu" })
                    if (s.ref in known) append("\n⚠ už je v zásielkach")
                }
                textSize = 15f
                setPadding(dp(8), 0, 0, 0)
                setOnClickListener {
                    dialog.dismiss()
                    edit(i)
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row)
        }
        list.addView(TextView(activity).apply {
            text = "Ťuknutím na zásielku opravíte adresu alebo telefón.\n" +
                "Chýba nejaká? „Ďalšia strana“ a odfoťte ten istý papier ešte raz (zblízka, rovno) – pridajú sa len chýbajúce."
            textSize = 13f
            alpha = 0.7f
            setPadding(0, dp(8), 0, 0)
        })
        val scroll = ScrollView(activity).apply {
            setPadding(dp(20), dp(8), dp(24), 0)
            addView(list)
        }
        dialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Načítané: ${Fmt.count(found.size, "zásielka", "zásielky", "zásielok")}")
            .setView(scroll)
            .setPositiveButton("Naplánovať trasu", null)
            .setNeutralButton("Ďalšia strana") { _, _ -> chooseSource(first = false) }
            .setNegativeButton("Zrušiť", null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val picked = found.filter { chosen[key(it)] != false }
            if (picked.isEmpty()) {
                Toast.makeText(activity, "Označte aspoň jednu zásielku.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            dialog.dismiss()
            if (driver != null) {
                day = workDay()
                chooseTarget(picked)
            } else {
                chooseDay(picked)
            }
        }
    }

    /** In the office: for which day – today, tomorrow, the day shown in the list, or any other from the calendar. */
    private fun chooseDay(stops: List<ScannedStop>) {
        val today = LocalDate.now()
        val days = listOf(today, today.plusDays(1), workDay()).distinct()
        val labels = days.map {
            when (it) {
                today -> "Dnes – ${it.format(Fmt.DAY)}"
                today.plusDays(1) -> "Zajtra – ${it.format(Fmt.DAY)}"
                else -> it.format(Fmt.DAY)
            }
        } + "Iný deň…"
        MaterialAlertDialogBuilder(activity)
            .setTitle("Na ktorý deň?")
            .setIcon(R.drawable.ic_event)
            .setItems(labels.toTypedArray()) { _, which ->
                val picked = days.getOrNull(which)
                if (picked != null) return@setItems checkDay(stops, picked)
                val start = maxOf(workDay(), today.plusDays(1))
                DatePickerDialog(
                    activity, { _, y, m, d -> checkDay(stops, LocalDate.of(y, m + 1, d)) },
                    start.year, start.monthValue - 1, start.dayOfMonth,
                ).apply { setOnCancelListener { chooseDay(stops) } }.show()
            }
            .setNegativeButton("Späť") { _, _ -> review() }
            .show()
    }

    /** The list showed only the duplicates of the day on the screen; another day may already have some of these too. */
    private fun checkDay(stops: List<ScannedStop>, picked: LocalDate) {
        day = picked
        if (picked == workDay()) return chooseTarget(stops)
        Repo.getDeliveries(picked) { list ->
            if (activity.isFinishing || activity.isDestroyed) return@getDeliveries
            val known = list.orEmpty().mapNotNull { it.ref.ifBlank { null } }.toSet()
            val fresh = stops.filter { it.ref !in known }
            if (fresh.size == stops.size) return@getDeliveries chooseTarget(stops)
            val builder = MaterialAlertDialogBuilder(activity)
                .setTitle("Niektoré tam už sú")
                .setMessage("Na ${picked.format(Fmt.DAY)} je už zapísaných ${stops.size - fresh.size} z ${stops.size} vybraných zásielok.")
                .setNeutralButton("Pridať všetky") { _, _ -> chooseTarget(stops) }
                .setNegativeButton("Späť") { _, _ -> chooseDay(stops) }
            if (fresh.isNotEmpty()) builder.setPositiveButton("Len nové (${fresh.size})") { _, _ -> chooseTarget(fresh) }
            builder.show()
        }
    }

    /** A driver's own scan goes to the driver; in the office the owner picks: self, a driver, or free for everyone. */
    private fun chooseTarget(stops: List<ScannedStop>) {
        val d = driver
        if (d != null) {
            val me = d() ?: return
            val target = Target(me.id, me.name, fromHere = true, label = "Pridať do zásielok")
            return withLocationPermission { plan(stops, target) }
        }
        val active = drivers().filter { it.active }.sortedBy { it.name.lowercase() }
        val targets = listOf(Target(Delivery.BY_OWNER, Delivery.OWNER_NAME, fromHere = true, label = "Idem sám")) +
            active.map { Target(it.id, it.name, fromHere = false, label = "Dať vodičovi ${it.name}") } +
            Target(null, null, fromHere = false, label = "Pridať ako voľné")
        val labels = listOf("Ja – idem sám (trasa odtiaľto)") +
            active.map { "${it.name} (trasa od skladu)" } +
            "Nikomu – voľné, vodiči si ich rozoberú"
        MaterialAlertDialogBuilder(activity)
            .setTitle("${day.format(Fmt.DAY)} – komu dať ${Fmt.count(stops.size, "zásielku", "zásielky", "zásielok")}?")
            .setItems(labels.toTypedArray()) { _, which ->
                val target = targets[which]
                if (target.fromHere) withLocationPermission { plan(stops, target) } else plan(stops, target)
            }
            .setNegativeButton("Späť") { _, _ -> chooseDay(stops) }
            .show()
    }

    private fun edit(index: Int) {
        val s = found[index]
        val street = textField(activity, "Ulica a číslo", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, s.street)
        val zip = textField(activity, "PSČ", InputType.TYPE_CLASS_NUMBER, s.zip.filter { it.isDigit() })
        val city = textField(activity, "Obec", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, s.city)
        val phone = textField(activity, "Telefón príjemcu", InputType.TYPE_CLASS_PHONE, s.phone)
        MaterialAlertDialogBuilder(activity)
            .setTitle(s.ref.ifBlank { "Zásielka" })
            .setView(dialogForm(activity, street, zip, city, phone))
            .setPositiveButton("Uložiť") { _, _ ->
                val digits = zip.value.filter { it.isDigit() }
                val updated = s.copy(
                    street = street.value.trim(),
                    zip = if (digits.length == 5) "${digits.take(3)} ${digits.drop(3)}" else digits,
                    city = city.value.trim(),
                    phone = ShippingSheet.normalizePhone(phone.value),
                )
                val wasChosen = chosen.remove(key(s)) ?: true
                found[index] = updated
                chosen[key(updated)] = wasChosen
                review()
            }
            .setNegativeButton("Zrušiť") { _, _ -> review() }
            .setOnCancelListener { review() }
            .show()
    }

    /** The route starts where the phone is – ask once for the position; without it the route starts at the depot. */
    private fun withLocationPermission(then: () -> Unit) {
        if (Gps.hasPermission(activity)) return then()
        afterPermission = then
        askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun plan(stops: List<ScannedStop>, target: Target) {
        val act = activity
        val progress = Progress(act, if (target.fromHere) "Zisťujem, kde ste…" else "Hľadám sklad na mape…")
        fun ui(block: () -> Unit) = act.runOnUiThread { if (!act.isFinishing && !act.isDestroyed) block() }
        val run = { here: LatLng? ->
            Thread {
                val depot = if (here == null) RouteMatrix.geocode(act.applicationContext, DEPOT_STREET, DEPOT_ZIP, DEPOT_CITY)?.point else null
                // The run starts now only when it is today's; a sheet scanned ahead (another day, or the evening before)
                // starts in the morning – otherwise every window looks missed and the order chases them instead of the road.
                val clock = LocalTime.now().let { it.hour * 60 + it.minute }
                val now = if (day == LocalDate.now()) maxOf(clock, DAY_START) else DAY_START
                val plan = ScanPlan(
                    stops, start = here ?: depot,
                    startText = when {
                        here != null -> "Trasa odtiaľto"
                        depot != null -> "Trasa od skladu"
                        else -> "Začiatok nie je známy"
                    },
                    startLabel = if (here != null) "Štart" else "Sklad",
                    startMinute = now, saveLabel = target.label,
                )
                stops.indices.forEach { i ->
                    ui { progress.text("Hľadám adresy na mape (${i + 1}/${stops.size})…") }
                    plan.locate(act.applicationContext, i)
                }
                ui { progress.text("Počítam najlepšiu trasu…") }
                plan.reorder()
                ui {
                    progress.dismiss()
                    planned = plan
                    plannedFor = target
                    ScanPreviewActivity.current = plan
                    preview.launch(android.content.Intent(act, ScanPreviewActivity::class.java))
                }
            }.start()
        }
        if (target.fromHere && Gps.hasPermission(act) && Gps.isEnabled(act)) {
            Gps.current(act) { run(it?.let { l -> LatLng(l.latitude, l.longitude) }) }
        } else {
            run(null)
        }
    }

    /** Back from the map: saved, or back to the list (address corrections made on the map are kept). */
    private fun afterPreview(ok: Boolean) {
        val plan = planned ?: return
        val target = plannedFor ?: return
        planned = null
        plannedFor = null
        ScanPreviewActivity.current = null
        if (ok) return save(plan, target)
        plan.stops.forEachIndexed { k, s ->
            val old = plan.original[k]
            val at = found.indexOfFirst { key(it) == key(old) }
            if (at >= 0 && s != old) {
                chosen.remove(key(old))
                found[at] = s
                chosen[key(s)] = true
            }
        }
        review()
    }

    private fun save(plan: ScanPlan, target: Target) {
        val act = activity
        val day = day
        plan.remember()
        val deliveries = plan.order.map { i ->
            val s = plan.stops[i]
            val spot = plan.spots[i]
            Delivery(
                date = day, title = s.title.ifBlank { s.address }, place = s.address,
                note = s.note + if (spot?.approximate == true) " · poloha na mape len podľa obce" else "",
                phone = s.phone, lat = spot?.point?.lat, lng = spot?.point?.lng, ref = s.ref, scanned = true,
            )
        }
        val progress = Progress(act, "Ukladám…")
        Repo.addScannedDeliveries(deliveries, target.id, target.name, day) { error ->
            progress.dismiss()
            if (act.isFinishing || act.isDestroyed) return@addScannedDeliveries
            if (error != null) {
                MaterialAlertDialogBuilder(act).setMessage(error).setPositiveButton("OK", null).show()
                return@addScannedDeliveries
            }
            found.clear()
            chosen.clear()
            onSaved(target.id, day)
            val count = Fmt.count(deliveries.size, "zásielka", "zásielky", "zásielok")
            val on = if (day == LocalDate.now()) "" else " na ${day.format(Fmt.DAY)}"
            Toast.makeText(
                act,
                when {
                    target.id == null -> "Pridané ako voľné$on: $count"
                    target.fromHere -> "Pridané$on: $count"
                    else -> "${target.name} – pridelené$on: $count aj s trasou"
                },
                Toast.LENGTH_LONG,
            ).show()
            // The route opens for whoever drives it on this phone.
            if (target.fromHere && target.id != null) RouteMapActivity.open(act, target.id, day)
        }
    }

    companion object {
        /** When a run planned ahead starts: 7:00. */
        const val DAY_START = 7 * 60
        /** Where the IKEA runs are loaded (the sheet's sender) – the start of a route planned for another driver. */
        private const val DEPOT_STREET = "Vodomeračská 1"
        private const val DEPOT_ZIP = "040 11"
        private const val DEPOT_CITY = "Košice"
    }

    private fun dp(value: Int) = (value * activity.resources.displayMetrics.density).toInt()

    /** A small "please wait" dialog with a changing text. */
    private class Progress(activity: AppCompatActivity, text: String) {
        private val label = TextView(activity).apply {
            this.text = text
            textSize = 16f
        }
        private val dialog = MaterialAlertDialogBuilder(activity)
            .setView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                val pad = (24 * activity.resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad)
                addView(ProgressBar(activity).apply { isIndeterminate = true })
                addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = pad / 2
                })
            })
            .setCancelable(false)
            .show()

        fun text(text: String) {
            label.text = text
        }

        fun dismiss() {
            if (dialog.isShowing) runCatching { dialog.dismiss() }
        }
    }
}
