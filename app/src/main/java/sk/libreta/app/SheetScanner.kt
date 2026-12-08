package sk.libreta.app

import android.Manifest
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
 * Create it as a property of the activity (it registers for the camera's result).
 */
class SheetScanner(
    private val activity: AppCompatActivity,
    private val driver: () -> Driver?,
    private val workDay: () -> LocalDate,
    /** Deliveries already in the list – shipments with the same number are offered unticked. */
    private val existing: () -> List<Delivery>,
) {
    /** Shipments read so far (a sheet may have more pages), in the sheet's order. */
    private val found = mutableListOf<ScannedStop>()
    private val chosen = mutableMapOf<String, Boolean>()

    private val photo: Uri by lazy {
        val file = File(activity.cacheDir, "scans/sheet.jpg").apply { parentFile?.mkdirs() }
        FileProvider.getUriForFile(activity, "${activity.packageName}.files", file)
    }

    private val takePicture = activity.registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        if (ok) read(photo) else if (found.isNotEmpty()) review()
    }
    private val pickImage = activity.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) read(uri) else if (found.isNotEmpty()) review()
    }
    private var afterPermission: (() -> Unit)? = null
    private val askLocation = activity.registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        afterPermission?.invoke()
        afterPermission = null
    }

    fun start() {
        found.clear()
        chosen.clear()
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
            .addOnCompleteListener { recognizer.close() }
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
            text = "Ťuknutím na zásielku opravíte adresu alebo telefón."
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
            withLocationPermission { plan(picked) }
        }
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

    /** The route starts where the driver is – ask once for the position; without it the route starts at a stop. */
    private fun withLocationPermission(then: () -> Unit) {
        if (Gps.hasPermission(activity)) return then()
        afterPermission = then
        askLocation.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    private fun plan(stops: List<ScannedStop>) {
        val progress = Progress(activity, "Zisťujem, kde ste…")
        val run = { start: LatLng? ->
            Thread {
                val points = stops.mapIndexed { i, s ->
                    ui { progress.text("Hľadám adresy na mape (${i + 1}/${stops.size})…") }
                    RouteMatrix.geocode(activity.applicationContext, s.street, s.zip, s.city)
                }
                ui { progress.text("Počítam najlepšiu trasu…") }
                val onMap = stops.indices.filter { points[it] != null }
                val all = listOfNotNull(start) + onMap.map { points[it]!!.point }
                val seconds = RouteMatrix.seconds(all)
                val now = LocalTime.now().let { it.hour * 60 + it.minute }
                val order = RoutePlanner.order(
                    onMap.map { RoutePlanner.Stop(points[it]!!.point, stops[it].windowFrom, stops[it].windowTo) },
                    hasStart = start != null, seconds = seconds, startMinute = now,
                ).map { onMap[it] }
                val missing = stops.indices.filter { points[it] == null }
                ui {
                    progress.dismiss()
                    confirm(stops, points, order + missing, missing, start != null)
                }
            }.start()
        }
        if (Gps.hasPermission(activity) && Gps.isEnabled(activity)) Gps.current(activity) { run(it?.let { l -> LatLng(l.latitude, l.longitude) }) }
        else run(null)
    }

    private fun confirm(stops: List<ScannedStop>, points: List<RouteMatrix.Found?>, order: List<Int>, missing: List<Int>, fromHere: Boolean) {
        val lines = order.mapIndexed { n, i ->
            val s = stops[i]
            val mark = when {
                points[i] == null -> "  ⚠ nenájdená na mape"
                points[i]!!.approximate -> "  ⚠ len obec"
                else -> ""
            }
            "${n + 1}. ${s.title}$mark"
        }
        val message = buildString {
            append(if (fromHere) "Trasa odtiaľto:\n\n" else "Trasa (poloha telefónu nie je známa, začína prvou zastávkou):\n\n")
            append(lines.joinToString("\n"))
            if (missing.isNotEmpty()) append("\n\nAdresy, ktoré sa nenašli, sú na konci – navigujte k nim podľa adresy.")
        }
        MaterialAlertDialogBuilder(activity)
            .setTitle("Najlepšia trasa")
            .setIcon(R.drawable.ic_map)
            .setMessage(message)
            .setPositiveButton("Pridať do zásielok") { _, _ -> save(stops, points, order) }
            .setNegativeButton("Späť") { _, _ -> review() }
            .setCancelable(false)
            .show()
    }

    private fun save(stops: List<ScannedStop>, points: List<RouteMatrix.Found?>, order: List<Int>) {
        val d = driver() ?: return
        val deliveries = order.map { i ->
            val s = stops[i]
            Delivery(
                date = workDay(), title = s.title.ifBlank { s.address }, place = s.address,
                note = s.note + if (points[i]?.approximate == true) " · poloha na mape len podľa obce" else "",
                phone = s.phone, lat = points[i]?.point?.lat, lng = points[i]?.point?.lng, ref = s.ref, scanned = true,
            )
        }
        val progress = Progress(activity, "Ukladám…")
        Repo.addScannedDeliveries(deliveries, d, workDay()) { error ->
            progress.dismiss()
            if (activity.isFinishing || activity.isDestroyed) return@addScannedDeliveries
            if (error != null) {
                MaterialAlertDialogBuilder(activity).setMessage(error).setPositiveButton("OK", null).show()
                return@addScannedDeliveries
            }
            found.clear()
            chosen.clear()
            Toast.makeText(activity, "Pridané: ${Fmt.count(deliveries.size, "zásielka", "zásielky", "zásielok")}", Toast.LENGTH_SHORT).show()
            RouteMapActivity.open(activity)
        }
    }

    private fun ui(block: () -> Unit) = activity.runOnUiThread {
        if (!activity.isFinishing && !activity.isDestroyed) block()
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
