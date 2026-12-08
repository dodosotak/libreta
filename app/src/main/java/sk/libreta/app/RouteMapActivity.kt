package sk.libreta.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalTime
import java.util.Locale

/**
 * The driver's own deliveries on the way, numbered on a map in the planned order (OpenStreetMap via Leaflet, like the
 * drivers' map). "Navigovať celú trasu" hands the stops to Google Maps; "Prepočítať" plans the order again from where
 * the driver is now. Each pin: navigate, call the recipient, mark delivered.
 */
class RouteMapActivity : AppCompatActivity() {

    private lateinit var driverId: String
    private lateinit var web: WebView
    private var ready = false
    private var route = emptyList<Delivery>()
    private var withoutPoint = emptyList<Delivery>()
    private var me: LatLng? = null
    /** The stops the road line was drawn for – it is fetched again only when they change. */
    private var lineKey = ""
    private val listeners = Listeners()

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A driver sees own deliveries; the owner (office app) the ones he drives himself.
        driverId = intent.getStringExtra(EXTRA_DRIVER)?.takeIf { it == Session.driverId(this) || Session.canEdit(this) }
            ?: Session.driverId(this) ?: return finish()
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        title = "Trasa"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        val root = findViewById<FrameLayout>(R.id.root)
        root.removeAllViews()
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = open(request.url)

            override fun onPageFinished(view: WebView, url: String?) {
                ready = true
                push()
            }
        }
        val html = assets.open("map/route.html").bufferedReader().readText()
            .replace("/*LEAFLET_CSS*/", assets.open("map/leaflet.css").bufferedReader().readText())
            .replace("/*LEAFLET_JS*/", assets.open("map/leaflet.js").bufferedReader().readText())
        web.loadDataWithBaseURL("https://libreta-sklad.web.app/", html, "text/html", "utf-8", null)
    }

    override fun onStart() {
        super.onStart()
        Session.showErrors(this)
        listeners += Repo.listenUnfinishedDeliveries { all ->
            val mine = all.filter { it.driverId == driverId && it.status == DeliveryStatus.IN_PROGRESS }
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

    override fun onDestroy() {
        web.destroy()
        super.onDestroy()
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun push() {
        if (!ready) return
        val stops = JSONArray()
        route.forEachIndexed { i, d ->
            stops.put(
                JSONObject().put("id", d.id).put("n", i + 1).put("lat", d.lat).put("lng", d.lng)
                    .put("title", d.title).put("place", d.place).put("phone", d.phone)
            )
        }
        val info = when {
            route.isEmpty() && withoutPoint.isEmpty() -> "Nemáte žiadne zásielky na ceste. Odfoťte nákladný list v Zásielkach."
            route.isEmpty() -> "Vaše zásielky nemajú polohu na mape – navigujte k nim zo zoznamu."
            withoutPoint.isNotEmpty() -> "Mimo mapy: ${Fmt.count(withoutPoint.size, "zásielka", "zásielky", "zásielok")} – nájdete ich v zozname."
            else -> ""
        }
        web.evaluateJavascript("setRoute($stops, ${JSONObject.quote(info)})", null)
        web.evaluateJavascript("setMe(${me?.let { JSONObject().put("lat", it.lat).put("lng", it.lng) } ?: "null"})", null)
        drawRoadLine()
    }

    private fun drawRoadLine() {
        val points = listOfNotNull(me) + route.mapNotNull { it.point }
        val key = points.joinToString(";") { "%.4f,%.4f".format(Locale.US, it.lat, it.lng) }
        if (key == lineKey) return
        lineKey = key
        Thread {
            val line = RouteMatrix.roadLine(points)
            runOnUiThread {
                if (isDestroyed || key != lineKey) return@runOnUiThread
                val json = line?.let { l -> JSONArray(l.map { JSONArray().put(it.lat).put(it.lng) }) }
                web.evaluateJavascript("setLine(${json ?: "null"})", null)
            }
        }.start()
    }

    private fun open(uri: Uri): Boolean {
        val delivery = uri.getQueryParameter("id")?.let { id -> route.firstOrNull { it.id == id } }
        when {
            uri.scheme == "libreta" && uri.host == "go" -> delivery?.let { navigateToPoint(it) }
            uri.scheme == "libreta" && uri.host == "call" -> delivery?.phone?.ifBlank { null }?.let { dial(this, it) }
            uri.scheme == "libreta" && uri.host == "done" -> delivery?.let(::markDone)
            uri.scheme == "libreta" && uri.host == "navigate" -> navigateAll()
            uri.scheme == "libreta" && uri.host == "replan" -> replan()
            uri.scheme == "https" -> runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
        }
        return true
    }

    private fun navigateToPoint(d: Delivery) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${d.lat},${d.lng}")))
        } catch (_: ActivityNotFoundException) {
            navigateTo(this, d.place.ifBlank { "${d.lat},${d.lng}" })
        }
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
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(this, "V telefóne nie je aplikácia na navigáciu.", Toast.LENGTH_LONG).show()
        }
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
                val seconds = RouteMatrix.seconds(points)
                val now = LocalTime.now().let { it.hour * 60 + it.minute }
                val order = RoutePlanner.order(
                    stops.map { d -> deliveryWindow(d.title).let { RoutePlanner.Stop(d.point!!, it?.first, it?.second) } },
                    hasStart = start != null, seconds = seconds, startMinute = now,
                )
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    Repo.setRouteOrder(order.map { stops[it] } + rest)
                    Toast.makeText(this, "Trasa prepočítaná.", Toast.LENGTH_SHORT).show()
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

        /** [driverId]: whose deliveries – the driver of this phone, or [Delivery.BY_OWNER] in the office. */
        fun open(context: Context, driverId: String) =
            context.startActivity(Intent(context, RouteMapActivity::class.java).putExtra(EXTRA_DRIVER, driverId))
    }
}

/** The delivery window written in a scanned delivery's title ("Revúca · 8:00–12:00") in minutes since midnight. */
fun deliveryWindow(title: String): Pair<Int, Int>? {
    val m = Regex("""(\d{1,2}):(\d{2})\s*[–-]\s*(\d{1,2}):(\d{2})""").find(title) ?: return null
    val (h1, m1, h2, m2) = m.destructured
    return h1.toInt() * 60 + m1.toInt() to h2.toInt() * 60 + m2.toInt()
}
