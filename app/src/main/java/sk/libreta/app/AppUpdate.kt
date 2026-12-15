package sk.libreta.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.pm.PackageInfoCompat
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.time.LocalDate

/**
 * Tells the user about a newer version, at most once a day. The newest one is in meta/app:
 * version ("1.32"), officeCode / driverCode (the versionCode the office / the drivers should have) and optionally url.
 */
object AppUpdate {
    private const val PREFS = "update"
    private const val KEY_SHOWN = "shown"

    fun check(activity: Activity) {
        val prefs = activity.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val today = LocalDate.now().toString()
        if (prefs.getString(KEY_SHOWN, null) == today) return
        val installed = PackageInfoCompat.getLongVersionCode(activity.packageManager.getPackageInfo(activity.packageName, 0))
        val office = Session.role(activity) in Session.OFFICE
        Repo.checkUpdate(installed, office) { version, url ->
            if (activity.isFinishing || activity.isDestroyed) return@checkUpdate
            prefs.edit().putString(KEY_SHOWN, today).apply()
            val builder = MaterialAlertDialogBuilder(activity)
                .setTitle("Nová verzia $version")
                .setMessage(
                    if (office) "Nainštalujte si ju, aby ste videli správne sumy a všetky funkcie."
                    else "Vypýtaj si ju od majiteľa a nainštaluj."
                )
                .setNegativeButton("Neskôr", null)
            if (url != null) {
                builder.setPositiveButton("Otvoriť") { _, _ ->
                    runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
                }
            }
            builder.show()
        }
    }
}
