package sk.libreta.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.gms.maps.model.PolylineOptions
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.LocalDate
import java.time.LocalTime
import java.util.Locale

/**
 * The driver's own deliveries on the way, numbered on a Google map in the planned order, with the driver's live
 * position (the blue dot). "Navigovať celú trasu" hands the stops to Google Maps; "Prepočítať" plans the order again
 * from where the driver is now. A tap on a stop: navigate, call the recipient, mark delivered.
 * Each day has its own route: today's (with what is left from earlier days) doesn't mix with a run planned ahead.
 */
class RouteMapActivity : AppCompatActivity() {

    private lateinit var driverId: String
    /** Whose deliveries are on the route: the driver, or in the office the owner's own ones (also his driver record). */
    private lateinit var driverIds: Set<String>
    private lateinit var day: LocalDate
    private val ahead get() = day.isAfter(LocalDate.now())
    private lateinit var root: FrameLayout
    private lateinit var info: TextView
    private lateinit var bar: View
    private var map: GoogleMap? = null
    private var fitted = false
    private var route = emptyList<Delivery>()
    private var withoutPoint = emptyList<Delivery>()
    private var me: LatLng? = null
    /** The road line for [lineKey]'s stops; null = straight lines. Fetched again only when the stops change. */
    private var line: List<LatLng>? = null
    private var lineKey = ""
    private val listeners = Listeners()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A driver sees own deliveries; the owner (office app) the ones he drives himself.
        driverId = intent.getStringExtra(EXTRA_DRIVER)?.takeIf { it == Session.driverId(this) || Session.canEdit(this) }
            ?: Session.driverId(this) ?: return finish()
        driverIds = if (driverId == Delivery.BY_OWNER && Session.canEdit(this)) Session.ownerDeliveryIds(this) else setOf(driverId)
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        day = intent.getStringExtra(EXTRA_DAY)?.let(LocalDate::parse) ?: LocalDate.now()
        title = if (ahead) "Trasa – ${day.format(Fmt.DAY)}" else "Trasa"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        root = findViewById(R.id.root)
        MapUi.attach(this, root) { m ->
            map = m
            m.setOnMarkerClickListener { marker ->
                (marker.tag as? String)?.let { id -> route.firstOrNull { it.id == id } }?.let(::showStop)
                true
            }
            updatePadding()
            push()
        }
        info = MapUi.infoBox(this, Gravity.TOP).apply { visibility = View.GONE }
        root.addView(info)
        bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            visibility = View.GONE
            val gap = MapUi.dp(context, 8)
            addView(MaterialButton(context, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
                text = "Prepočítať"
                setBackgroundColor(0xFFFFFFFF.toInt())
                setOnClickListener { replan() }
            }, LinearLayout.LayoutParams(-2, -2).apply { marginEnd = gap })
            addView(MaterialButton(context).apply {
                text = "Navigovať celú trasu"
                setOnClickListener { navigateAll() }
            }, LinearLayout.LayoutParams(0, -2, 1f))
            layoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply {
                val m = MapUi.dp(context, 12)
                setMargins(m, m, m, m)
            }
        }
        root.addView(bar)
        // Keeps the Google logo and the map's buttons clear of the boxes above it.
        info.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePadding() }
        bar.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> updatePadding() }
    }

    private fun updatePadding() {
        val m = map ?: return
        val margin = MapUi.dp(this, 12)
        m.setPadding(
            0, if (info.visibility == View.VISIBLE) info.height + margin else 0,
            0, if (bar.visibility == View.VISIBLE) bar.height + margin else 0,
        )
    }

    override fun onStart() {
        super.onStart()
        Session.showErrors(this)
        listeners += Repo.listenUnfinishedDeliveries { all ->
            val mine = all.filter { it.driverId in driverIds && it.status == DeliveryStatus.IN_PROGRESS }
                .filter { if (ahead) it.date == day else !it.date.isAfter(day) }
                .sortedWith(compareBy<Delivery> { it.order }.thenBy { it.date })
            route = mine.filter { it.point != null }
            withoutPoint = mine.filter { it.point == null }
            push()
        }
        if (Gps.hasPermission(this) && Gps.isEnabled(this)) Gps.current(this) { location ->
            if (location == null || isDestroyed) return@current
            me = LatLng(location.latitude, location.longitude)
            push()
        }
    }

    override fun onStop() {
        super.onStop()
        listeners.clear()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun push() {
        val map = map ?: return
        info.text = when {
            route.isEmpty() && withoutPoint.isEmpty() -> "Nemáte žiadne zásielky na ceste. Odfoťte nákladný list v Zásielkach."
            route.isEmpty() -> "Vaše zásielky nemajú polohu na mape – navigujte k nim zo zoznamu."
            withoutPoint.isNotEmpty() -> "Mimo mapy: ${Fmt.count(withoutPoint.size, "zásielka", "zásielky", "zásielok")} – nájdete ich v zozname."
            else -> ""
        }
        info.visibility = if (info.text.isEmpty()) View.GONE else View.VISIBLE
        bar.visibility = if (route.isEmpty()) View.GONE else View.VISIBLE
        fetchRoadLine()
        draw(map)
        if (!fitted && route.isNotEmpty()) {
            fitted = true
            val points = (route.mapNotNull { it.point } + listOfNotNull(me)).map(MapUi::point)
            root.post { MapUi.fit(map, root, points) }
        }
    }

    private fun draw(map: GoogleMap) {
        map.clear()
        val road = line
        if (road != null) {
            map.addPolyline(PolylineOptions().addAll(road.map(MapUi::point)).color(MapUi.BLUE and 0x00FFFFFF or 0xC0000000.toInt()).width(MapUi.dp(this, 5).toFloat()))
        } else {
            val points = listOfNotNull(me) + route.mapNotNull { it.point }
            if (points.size > 1) map.addPolyline(
                PolylineOptions().addAll(points.map(MapUi::point)).color(MapUi.BLUE and 0x00FFFFFF or 0x99000000.toInt())
                    .width(MapUi.dp(this, 4).toFloat()).pattern(listOf(Dash(24f), Gap(20f)))
            )
        }
        route.forEachIndexed { i, d ->
            map.addMarker(
                MarkerOptions().position(MapUi.point(d.point!!)).icon(MapUi.stop(this, i + 1, if (i == 0) MapUi.RED else MapUi.BLUE))
                    .anchor(0.5f, 0.5f).zIndex((1000 - i).toFloat()).title("${i + 1}. ${d.title}")
            )?.tag = d.id
        }
        // Without the live blue dot (no permission) the position the route starts from.
        val start = me
        if (start != null && !map.isMyLocationEnabled) {
            map.addCircle(
                CircleOptions().center(MapUi.point(start)).radius(12.0).fillColor(MapUi.GREEN)
                    .strokeColor(0xFFFFFFFF.toInt()).strokeWidth(MapUi.dp(this, 3).toFloat())
            )
        }
    }

    /** The road line from the router; straight lines meanwhile and when it can't be reached. */
    private fun fetchRoadLine() {
        val points = listOfNotNull(me) + route.mapNotNull { it.point }
        val key = points.joinToString(";") { "%.4f,%.4f".format(Locale.US, it.lat, it.lng) }
        if (key == lineKey) return
        lineKey = key
        line = null
        Thread {
            val road = RouteMatrix.roadLine(points)
            runOnUiThread {
                if (isDestroyed || key != lineKey) return@runOnUiThread
                line = road
                map?.let(::draw)
            }
        }.start()
    }

    private fun showStop(d: Delivery) {
        val n = route.indexOf(d) + 1
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle("$n. ${d.title}")
            .setIcon(R.drawable.ic_package)
            .setMessage(listOfNotNull(d.place.ifBlank { null }?.let { "📍 $it" }, d.phone.ifBlank { null }?.let { "📞 $it" }, d.note.ifBlank { null })
                .joinToString("\n\n"))
            .setPositiveButton("Navigovať") { _, _ -> navigateToPoint(d) }
            .setNeutralButton("Doručené") { _, _ -> markDone(d) }
        if (d.phone.isNotBlank()) builder.setNegativeButton("Zavolať") { _, _ -> dial(this, d.phone) }
        else builder.setNegativeButton("Zavrieť", null)
        builder.show()
    }

    private fun navigateToPoint(d: Delivery) {
        if (!MapUi.open(this, Uri.parse("google.navigation:q=${d.lat},${d.lng}"))) navigateTo(this, d.place.ifBlank { "${d.lat},${d.lng}" })
    }

    /** Google Maps with the stops as waypoints, from where the phone is (Maps takes at most 9 stops between). */
    private fun navigateAll() {
        if (route.isEmpty()) return
        val stops = route.take(MAX_STOPS).map { "${it.lat},${it.lng}" }
        val url = "https://www.google.com/maps/dir/?api=1&travelmode=driving&destination=" + Uri.encode(stops.last()) +
            if (stops.size > 1) "&waypoints=" + Uri.encode(stops.dropLast(1).joinToString("|")) else ""
        if (route.size > MAX_STOPS) {
            Toast.makeText(this, "Navigácia vedie cez prvých $MAX_STOPS zastávok – ďalšie po ich doručení.", Toast.LENGTH_LONG).show()
        }
        if (!MapUi.open(this, Uri.parse(url))) Toast.makeText(this, "V telefóne nie je aplikácia na navigáciu.", Toast.LENGTH_LONG).show()
    }

    private fun markDone(d: Delivery) {
        MaterialAlertDialogBuilder(this)
            .setTitle("Doručené?")
            .setMessage(listOf(d.title, d.place).filter { it.isNotBlank() }.joinToString("\n"))
            .setPositiveButton("Áno, doručené") { _, _ -> Repo.finishDelivery(d) }
            .setNegativeButton("Zrušiť", null)
            .show()
    }

    /** Plans the remaining stops again from the current position (e.g. after a detour or new deliveries). */
    private fun replan() {
        if (route.size < 2) return Toast.makeText(this, "Na prepočítanie treba aspoň dve zastávky.", Toast.LENGTH_SHORT).show()
        val stops = route
        val rest = withoutPoint
        Toast.makeText(this, "Počítam trasu…", Toast.LENGTH_SHORT).show()
        val run = { start: LatLng? ->
            Thread {
                val points = listOfNotNull(start) + stops.map { it.point!! }
                val times = RouteMatrix.times(points)
                val now = if (ahead) SheetScanner.DAY_START else LocalTime.now().let { it.hour * 60 + it.minute }
                val order = RoutePlanner.order(
                    stops.map { d -> deliveryWindow(d.title).let { RoutePlanner.Stop(d.point!!, it?.first, it?.second) } },
                    hasStart = start != null, seconds = times.seconds, startMinute = now,
                )
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    Repo.setRouteOrder(order.map { stops[it] } + rest)
                    Toast.makeText(
                        this,
                        if (times.road) "Trasa prepočítaná." else "Trasa prepočítaná len odhadom – služba ciest neodpovedala, skúste neskôr znova.",
                        if (times.road) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
                    ).show()
                }
            }.start()
        }
        if (Gps.hasPermission(this) && Gps.isEnabled(this)) Gps.current(this) { l ->
            val start = l?.let { LatLng(it.latitude, it.longitude) }
            if (start != null) me = start
            run(start)
        } else run(me)
    }

    companion object {
        /** Destination + 9 waypoints – what Google Maps on a phone accepts. */
        private const val MAX_STOPS = 10

        private const val EXTRA_DRIVER = "driver"
        private const val EXTRA_DAY = "day"

        /** [driverId]: whose deliveries – the driver of this phone, or [Delivery.BY_OWNER] in the office; [day]: which day's run. */
        fun open(context: Context, driverId: String, day: LocalDate) = context.startActivity(
            Intent(context, RouteMapActivity::class.java).putExtra(EXTRA_DRIVER, driverId).putExtra(EXTRA_DAY, day.toString())
        )
    }
}

/** The delivery window written in a scanned delivery's title ("Revúca · 8:00–12:00") in minutes since midnight. */
fun deliveryWindow(title: String): Pair<Int, Int>? {
    val m = Regex("""(\d{1,2}):(\d{2})\s*[–-]\s*(\d{1,2}):(\d{2})""").find(title) ?: return null
    val (h1, m1, h2, m2) = m.destructured
    return h1.toInt() * 60 + m1.toInt() to h2.toInt() * 60 + m2.toInt()
}
