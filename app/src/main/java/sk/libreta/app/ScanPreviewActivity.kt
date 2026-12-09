package sk.libreta.app

import android.app.Activity
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.Marker
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.util.Locale

/**
 * The planned route of a scanned sheet on the map, before anything is saved: numbered pins in the driving order (orange =
 * only the town was found). A wrong pin is held and dragged to the right place, or its address corrected; the order is
 * worked out again each time. "Uložiť" returns [Activity.RESULT_OK] and [SheetScanner] saves [plan] as it is now.
 */
class ScanPreviewActivity : AppCompatActivity() {

    private lateinit var plan: ScanPlan
    private lateinit var root: FrameLayout
    private lateinit var info: TextView
    private lateinit var bar: LinearLayout
    private lateinit var save: MaterialButton
    private lateinit var list: MaterialButton
    private var map: GoogleMap? = null
    private var fitted = false
    private var busy = false
    /** The road line for [lineKey]'s points; null = straight lines. */
    private var line: List<LatLng>? = null
    private var lineKey = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // The plan lives only in memory: after Android has closed the app in the background it is gone – scan again.
        plan = current ?: return finish()
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        title = "Skontrolujte trasu"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        root = findViewById(R.id.root)
        MapUi.attach(this, root) { m ->
            map = m
            m.setOnMarkerClickListener { marker ->
                (marker.tag as? Int)?.let(::showStop)
                true
            }
            m.setOnMarkerDragListener(object : GoogleMap.OnMarkerDragListener {
                override fun onMarkerDragStart(marker: Marker) {}
                override fun onMarkerDrag(marker: Marker) {}
                override fun onMarkerDragEnd(marker: Marker) {
                    val i = marker.tag as? Int ?: return
                    if (busy) return draw()
                    plan.move(i, LatLng(marker.position.latitude, marker.position.longitude))
                    recompute(null)
                }
            })
            updatePadding()
            push()
        }
        info = MapUi.infoBox(this, Gravity.TOP).apply { textSize = 14f; gravity = Gravity.START }
        root.addView(info)
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            val gap = MapUi.dp(context, 8)
            list = MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Zoznam"
                setBackgroundColor(0xFFFFFFFF.toInt())
                setOnClickListener { showList() }
            }
            addView(list, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = gap })
            save = MaterialButton(context).apply {
                text = plan.saveLabel
                setOnClickListener {
                    if (busy) return@setOnClickListener
                    setResult(Activity.RESULT_OK)
                    finish()
                }
            }
            addView(save, LinearLayout.LayoutParams(0, -2, 1f))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                val m = MapUi.dp(context, 12)
                setMargins(m, m, m, m)
            }
        }
        root.addView(bar)
        info.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePadding() }
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePadding() }
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun updatePadding() {
        val m = map ?: return
        val margin = MapUi.dp(this, 12)
        m.setPadding(0, info.height + margin, 0, bar.height + margin)
    }

    /** The texts and buttons for the plan as it is now, the pins, and the road line. */
    private fun push() {
        val onMap = plan.order.count { plan.spots[it] != null }
        val missing = plan.missing.size
        val approximate = plan.approximate.size
        info.text = buildString {
            append(plan.startText).append(" · ").append(Fmt.count(onMap, "zastávka", "zastávky", "zastávok"))
            if (onMap > 0) append(" · jazda cca ").append(duration(plan.driveSeconds))
            if (busy) append("\nPrepočítavam trasu…")
            if (approximate > 0) append("\n⚠ Oranžové (${approximate}) sú len podľa obce – podržte špendlík a potiahnite ho na správne miesto.")
            if (missing > 0) append("\n⚠ Nenájdené na mape: $missing – opravte adresu v Zozname, inak budú na konci.")
            if (!plan.roadTimes) append("\n⚠ Poradie je len odhad podľa vzdušnej čiary – služba ciest neodpovedala.")
            if (approximate == 0 && missing == 0 && !busy) append("\nZlý špendlík? Podržte ho a potiahnite na správne miesto.")
        }
        save.isEnabled = !busy
        list.isEnabled = !busy
        fetchRoadLine()
        draw()
        val map = map ?: return
        if (!fitted && onMap > 0) {
            fitted = true
            root.post { MapUi.fit(map, root, plan.routePoints().map(MapUi::point)) }
        }
    }

    private fun draw() {
        val map = map ?: return
        map.clear()
        val road = line
        val points = plan.routePoints()
        if (road != null) {
            map.addPolyline(PolylineOptions().addAll(road.map(MapUi::point)).color(MapUi.BLUE and 0x00FFFFFF or 0xC0000000.toInt()).width(MapUi.dp(this, 5).toFloat()))
        } else if (points.size > 1) {
            map.addPolyline(
                PolylineOptions().addAll(points.map(MapUi::point)).color(MapUi.BLUE and 0x00FFFFFF or 0x99000000.toInt())
                    .width(MapUi.dp(this, 4).toFloat()).pattern(listOf(Dash(24f), Gap(20f)))
            )
        }
        plan.start?.let { start ->
            map.addMarker(
                MarkerOptions().position(MapUi.point(start)).icon(MapUi.pin(this, plan.startLabel, MapUi.GREEN))
                    .anchor(0.5f, MapUi.pinAnchorY(this)).zIndex(2000f)
            )
        }
        var n = 0
        for (i in plan.order) {
            val spot = plan.spots[i] ?: continue
            n++
            map.addMarker(
                MarkerOptions().position(MapUi.point(spot.point))
                    .icon(MapUi.stop(this, n, if (spot.approximate) MapUi.ORANGE else MapUi.BLUE))
                    .anchor(0.5f, 0.5f).zIndex((1000 - n).toFloat()).draggable(!busy)
                    .title("$n. ${plan.stops[i].title}")
            )?.tag = i
        }
    }

    /** The road line from the router; straight lines meanwhile and when it can't be reached. */
    private fun fetchRoadLine() {
        val points = plan.routePoints()
        val key = points.joinToString(";") { "%.5f,%.5f".format(Locale.US, it.lat, it.lng) }
        if (key == lineKey) return
        lineKey = key
        line = null
        Thread {
            val road = RouteMatrix.roadLine(points)
            runOnUiThread {
                if (isDestroyed || key != lineKey) return@runOnUiThread
                line = road
                draw()
            }
        }.start()
    }

    /** Works the order out again (after [before], e.g. finding a corrected address), off the main thread. */
    private fun recompute(before: (() -> Unit)?) {
        busy = true
        push()
        Thread {
            before?.invoke()
            plan.reorder()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                busy = false
                push()
            }
        }.start()
    }

    private fun number(i: Int): Int? = plan.order.filter { plan.spots[it] != null }.indexOf(i).takeIf { it >= 0 }?.plus(1)

    private fun showStop(i: Int) {
        if (busy) return
        val s = plan.stops[i]
        val spot = plan.spots[i]
        val status = when {
            spot == null -> "⚠ Adresa sa na mape nenašla."
            spot.approximate -> "⚠ Našla sa len obec – podržte špendlík a potiahnite ho na správne miesto, alebo opravte adresu."
            spot.manual -> "Miesto ste určili ručne – zapamätá sa na budúce."
            spot.remembered -> "Miesto zapamätané z minulých trás."
            else -> null
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(listOfNotNull(number(i)?.let { "$it." }, s.title.ifBlank { "Zásielka" }).joinToString(" "))
            .setMessage(listOfNotNull(s.address.ifBlank { "– bez adresy –" }, s.phone.ifBlank { null }, status).joinToString("\n\n"))
            .setPositiveButton("Opraviť adresu") { _, _ -> editAddress(i) }
            .setNegativeButton("Zavrieť", null)
            .show()
    }

    /** All shipments in the planned order, with warnings; a tap corrects the address. */
    private fun showList() {
        if (busy) return
        var n = 0
        val lines = plan.order.map { i ->
            val s = plan.stops[i]
            val spot = plan.spots[i]
            val mark = when {
                spot == null -> "  ⚠ nenájdená"
                spot.approximate -> "  ⚠ len obec"
                else -> ""
            }
            val head = if (spot == null) "–" else "${++n}."
            "$head ${s.title.ifBlank { "Zásielka" }}$mark\n    ${s.address}"
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Poradie zastávok")
            .setItems(lines.toTypedArray()) { _, which -> editAddress(plan.order[which]) }
            .setNegativeButton("Zavrieť", null)
            .show()
    }

    private fun editAddress(i: Int) {
        val s = plan.stops[i]
        val street = textField(this, "Ulica a číslo", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, s.street)
        val zip = textField(this, "PSČ", InputType.TYPE_CLASS_NUMBER, s.zip.filter { it.isDigit() })
        val city = textField(this, "Obec", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS, s.city)
        MaterialAlertDialogBuilder(this)
            .setTitle("Opraviť adresu")
            .setView(dialogForm(this, street, zip, city))
            .setPositiveButton("Nájsť na mape") { _, _ ->
                val digits = zip.value.filter { it.isDigit() }
                plan.stops[i] = s.copy(
                    street = street.value.trim(),
                    zip = if (digits.length == 5) "${digits.take(3)} ${digits.drop(3)}" else digits,
                    city = city.value.trim(),
                )
                recompute { plan.locate(applicationContext, i) }
            }
            .setNegativeButton("Zrušiť", null)
            .show()
    }

    companion object {
        /** The plan being checked – handed over in memory (it is large and lives only until it is saved). */
        @Volatile var current: ScanPlan? = null

        /** "45 min", "2 h 10 min". */
        fun duration(seconds: Double): String {
            val minutes = (seconds / 60).toInt().coerceAtLeast(1)
            return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
        }
    }
}
