package sk.libreta.app

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.model.CircleOptions
import com.google.android.gms.maps.model.MarkerOptions
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.Duration
import java.time.LocalDateTime

/**
 * All drivers' last positions on one Google map, with the phone's own live position (the blue dot).
 * A tap on a driver shows the name and age with "Navigovať" and "Zavolať". A driver's own sent position is drawn
 * as "Ty" only when the live dot isn't available; opened from the office ([open] with office) it shows only the drivers.
 */
class DriversMapActivity : AppCompatActivity() {

    /** null in the office (the owner). */
    private var driverId: String? = null
    private var locations = emptyList<DriverLocation>()
    private var contacts = emptyList<Contact>()
    private var map: GoogleMap? = null
    private var fitted = false
    private val listeners = Listeners()
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var root: FrameLayout
    private lateinit var empty: TextView
    private val tick = object : Runnable {
        override fun run() {
            push()
            handler.postDelayed(this, 30_000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        driverId = if (intent.getBooleanExtra(EXTRA_OFFICE, false)) null else Session.driverId(this) ?: return finish()
        setContentView(R.layout.activity_list)
        setupScreen(padBottom = true)
        title = "Mapa vodičov"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        // The list layout's content is replaced by the map.
        root = findViewById(R.id.root)
        MapUi.attach(this, root) { m ->
            map = m
            m.setOnMarkerClickListener { marker ->
                (marker.tag as? String)?.let(::showPerson)
                true
            }
            push()
        }
        empty = MapUi.infoBox(this, Gravity.TOP).apply {
            text = "Za posledných ${DriverLocation.SHOWN_HOURS} hodín nikto neposlal polohu."
            visibility = android.view.View.GONE
        }
        root.addView(empty)
    }

    override fun onStart() {
        super.onStart()
        Session.showErrors(this)
        val id = driverId
        if (id == null) listen()
        else Repo.linkPhone(id) { ok ->
            if (isFinishing || isDestroyed) return@linkPhone
            if (ok) listen() else Toast.makeText(this, "Polohy sa nepodarilo načítať. Si pripojený na internet?", Toast.LENGTH_LONG).show()
        }
        handler.post(tick)
    }

    private fun listen() {
        listeners["locations"] = Repo.listenLocations { locations = it; push() }
        listeners["contacts"] = Repo.listenContacts { contacts = it; push() }
    }

    override fun onStop() {
        super.onStop()
        listeners.clear()
        handler.removeCallbacks(tick)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }

    private fun fresh(now: LocalDateTime) = locations.filter { it.isFresh(now) }

    /** Draws the fresh positions (also every 30 s, so "pred 5 min" and the grey of old ones stay right). */
    private fun push() {
        val map = map ?: return
        val now = LocalDateTime.now()
        val names = contacts.associateBy { it.id }
        val liveDot = map.isMyLocationEnabled
        val shown = fresh(now).filter { !(liveDot && it.driverId == driverId) }
        map.clear()
        empty.visibility = if (fresh(now).isEmpty()) android.view.View.VISIBLE else android.view.View.GONE
        shown.forEach { l ->
            val me = l.driverId == driverId
            val old = l.at != null && Duration.between(l.at, now).toMinutes() > 30
            val color = when {
                me -> MapUi.GREEN
                old -> MapUi.GREY
                else -> MapUi.BLUE
            }
            val name = if (me) "Ty" else names[l.driverId]?.name ?: l.name
            map.addMarker(
                MarkerOptions().position(MapUi.point(LatLng(l.lat, l.lng)))
                    .icon(MapUi.pin(this, name, color))
                    .anchor(0.5f, MapUi.pinAnchorY(this))
                    .title(name)
            )?.tag = l.driverId
            if (l.accuracy > 30 && l.accuracy < 3000) {
                map.addCircle(
                    CircleOptions().center(MapUi.point(LatLng(l.lat, l.lng))).radius(l.accuracy.toDouble())
                        .strokeColor(color).strokeWidth(2f).fillColor(color and 0x00FFFFFF or 0x14000000)
                )
            }
        }
        // Zoom to everyone once; later updates keep the user's own zoom and position.
        if (!fitted && shown.isNotEmpty()) {
            fitted = true
            root.post { MapUi.fit(map, root, shown.map { MapUi.point(LatLng(it.lat, it.lng)) }) }
        }
    }

    private fun showPerson(id: String) {
        val now = LocalDateTime.now()
        val location = locations.firstOrNull { it.driverId == id } ?: return
        val contact = contacts.firstOrNull { it.id == id }
        val me = id == driverId
        val builder = MaterialAlertDialogBuilder(this)
            .setTitle(if (me) "Ty" else contact?.name ?: location.name)
            .setMessage(location.ageText(now))
        if (!me) builder.setPositiveButton("Navigovať") { _, _ -> showOnMap(this, location) }
        val phone = contact?.phone.orEmpty()
        if (!me && phone.isNotBlank()) builder.setNegativeButton("Zavolať") { _, _ -> dial(this, phone) }
        else builder.setNegativeButton("Zavrieť", null)
        builder.show()
    }

    companion object {
        private const val EXTRA_OFFICE = "office"

        fun open(context: Context, office: Boolean) =
            context.startActivity(Intent(context, DriversMapActivity::class.java).putExtra(EXTRA_OFFICE, office))
    }
}
