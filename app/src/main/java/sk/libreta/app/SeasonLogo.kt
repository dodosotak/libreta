package sk.libreta.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.InsetDrawable
import androidx.annotation.DrawableRes
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.MonthDay
import java.time.temporal.TemporalAdjusters

/** Picks the logo for the time of year: on the start screen and in every toolbar. */
object SeasonLogo {

    private var cached: Pair<Int, Bitmap>? = null

    /** The logo shrunk to toolbar height, with a gap before the title. */
    fun toolbar(context: Context): Drawable {
        val res = forDate()
        val metrics = context.resources.displayMetrics
        val bitmap = cached?.takeIf { it.first == res }?.second ?: run {
            val height = (32 * metrics.density).toInt()
            val full = BitmapFactory.decodeResource(context.resources, res)
            val small = Bitmap.createScaledBitmap(full, full.width * height / full.height, height, true)
            if (small !== full) full.recycle()
            small.density = metrics.densityDpi
            small.also { cached = res to it }
        }
        val gap = (12 * metrics.density).toInt()
        return InsetDrawable(BitmapDrawable(context.resources, bitmap), 0, 0, gap, 0)
    }

    @DrawableRes
    fun forDate(date: LocalDate = LocalDate.now()): Int {
        // Christmas: from the first Sunday of Advent through Three Kings' Day (6 January).
        val advent = LocalDate.of(date.year, 11, 27).with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        if (!date.isBefore(advent) || !date.isAfter(LocalDate.of(date.year, 1, 6))) return R.drawable.logo_vianoce

        val day = MonthDay.from(date)
        return when {
            day < MonthDay.of(3, 21) -> R.drawable.logo_zima
            day < MonthDay.of(6, 21) -> R.drawable.logo_jar
            day < MonthDay.of(9, 23) -> R.drawable.logo_leto
            day < MonthDay.of(12, 21) -> R.drawable.logo_jesen
            else -> R.drawable.logo_zima
        }
    }
}
