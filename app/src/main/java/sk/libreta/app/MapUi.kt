package sk.libreta.app

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.GoogleMap
import com.google.android.gms.maps.GoogleMapOptions
import com.google.android.gms.maps.SupportMapFragment
import com.google.android.gms.maps.model.BitmapDescriptor
import com.google.android.gms.maps.model.BitmapDescriptorFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.LatLng as MapPoint

/** Shared pieces of the Google maps (drivers' map, route map) and of opening places in the Google Maps app. */
object MapUi {

    private const val GOOGLE_MAPS = "com.google.android.apps.maps"

    /** Slovakia, until the first points arrive. */
    private val SLOVAKIA = MapPoint(48.67, 19.7)

    const val BLUE = 0xFF0B5CAB.toInt()
    const val GREEN = 0xFF2E7D32.toInt()
    const val RED = 0xFFC62828.toInt()
    const val GREY = 0xFF8A8F98.toInt()
    const val ORANGE = 0xFFEF6C00.toInt()

    fun point(p: LatLng) = MapPoint(p.lat, p.lng)

    /**
     * Replaces [root]'s content with a Google map and gives it to [onReady] once it is there. The phone's own position
     * (the blue dot) is shown when the app may use the location.
     */
    @SuppressLint("MissingPermission")
    fun attach(activity: AppCompatActivity, root: FrameLayout, onReady: (GoogleMap) -> Unit) {
        root.removeAllViews()
        root.addView(FrameLayout(activity).apply { id = R.id.map }, ViewGroup.LayoutParams(-1, -1))
        val fm = activity.supportFragmentManager
        val fragment = fm.findFragmentById(R.id.map) as? SupportMapFragment
            ?: SupportMapFragment.newInstance(GoogleMapOptions().camera(CameraPosition.fromLatLngZoom(SLOVAKIA, 7f)))
                .also { fm.beginTransaction().replace(R.id.map, it).commitNow() }
        fragment.getMapAsync { map ->
            map.uiSettings.isZoomControlsEnabled = true
            map.uiSettings.isMapToolbarEnabled = false
            if (Gps.hasPermission(activity)) runCatching { map.isMyLocationEnabled = true }
            onReady(map)
        }
    }

    /** Zooms to [points] (one point: street level); [root] gives the map's size. */
    fun fit(map: GoogleMap, root: FrameLayout, points: List<MapPoint>) {
        if (points.isEmpty()) return
        if (points.size == 1 || root.width == 0 || root.height == 0) {
            map.moveCamera(CameraUpdateFactory.newLatLngZoom(points.first(), 14f))
            return
        }
        val bounds = LatLngBounds.builder().apply { points.forEach(::include) }.build()
        val padding = dp(root.context, 56).coerceAtMost(minOf(root.width, root.height) / 4)
        map.moveCamera(CameraUpdateFactory.newLatLngBounds(bounds, root.width, root.height, padding))
        if (map.cameraPosition.zoom > 15f) map.moveCamera(CameraUpdateFactory.zoomTo(15f))
    }

    /** A white rounded box with text over the map (info or "nobody sent a position"). */
    fun infoBox(context: Context, gravity: Int): TextView = TextView(context).apply {
        setTextColor(Color.BLACK)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        this.gravity = Gravity.CENTER
        setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
        background = GradientDrawable().apply {
            cornerRadius = dp(context, 12).toFloat()
            setColor(0xF2FFFFFF.toInt())
        }
        elevation = dp(context, 4).toFloat()
        layoutParams = FrameLayout.LayoutParams(-1, -2, gravity).apply {
            setMargins(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
        }
    }

    /** A coloured dot with a white ring and the [label] under it (drivers' map); anchor it at [pinAnchorY]. */
    fun pin(context: Context, label: String, color: Int): BitmapDescriptor {
        val d = context.resources.displayMetrics.density
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 12 * d
            typeface = Typeface.DEFAULT_BOLD
            this.color = 0xFF111111.toInt()
        }
        val dot = 18 * d
        val labelW = text.measureText(label) + 12 * d
        val labelH = 18 * d
        val w = maxOf(dot, labelW) + 4 * d
        val h = dot + 3 * d + labelH + 4 * d
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = w / 2
        val cy = dot / 2 + 1 * d
        fill.color = 0x55000000
        c.drawCircle(cx, cy + 1 * d, dot / 2 + 0.5f * d, fill)
        fill.color = Color.WHITE
        c.drawCircle(cx, cy, dot / 2, fill)
        fill.color = color
        c.drawCircle(cx, cy, dot / 2 - 3 * d, fill)
        val top = dot + 4 * d
        val box = RectF(cx - labelW / 2, top, cx + labelW / 2, top + labelH)
        fill.color = 0xEBFFFFFF.toInt()
        c.drawRoundRect(box, 8 * d, 8 * d, fill)
        c.drawText(label, box.left + 6 * d, box.centerY() - (text.ascent() + text.descent()) / 2, text)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    /** Where the dot's centre is in [pin]'s bitmap, as a fraction of its height – roughly. */
    fun pinAnchorY(context: Context): Float {
        val d = context.resources.displayMetrics.density
        val h = 18 * d + 3 * d + 18 * d + 4 * d
        return (9 * d + 1 * d) / h
    }

    /** A numbered round stop of the route. */
    fun stop(context: Context, n: Int, color: Int): BitmapDescriptor {
        val d = context.resources.displayMetrics.density
        val size = 30 * d
        val bmp = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        fill.color = 0x55000000
        c.drawCircle(size / 2, size / 2 + 0.5f * d, size / 2 - 0.5f * d, fill)
        fill.color = Color.WHITE
        c.drawCircle(size / 2, size / 2, size / 2 - 1 * d, fill)
        fill.color = color
        c.drawCircle(size / 2, size / 2, size / 2 - 4 * d, fill)
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13 * d
            typeface = Typeface.DEFAULT_BOLD
            this.color = Color.WHITE
            textAlign = Paint.Align.CENTER
        }
        c.drawText(n.toString(), size / 2, size / 2 - (text.ascent() + text.descent()) / 2, text)
        return BitmapDescriptorFactory.fromBitmap(bmp)
    }

    /** Opens [uri] in the Google Maps app; without it in whatever app handles it (another map, the browser). */
    fun open(context: Context, uri: Uri): Boolean {
        for (pkg in listOf(GOOGLE_MAPS, null)) {
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri).setPackage(pkg))
                return true
            } catch (_: ActivityNotFoundException) {
            }
        }
        return false
    }

    fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()
}
