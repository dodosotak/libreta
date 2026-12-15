package sk.libreta.app

import android.content.Context
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseAuthWeakPasswordException
import com.google.firebase.firestore.DocumentReference
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import java.security.SecureRandom
import java.text.Collator
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Shared Firestore storage (project libreta-sklad). Layout:
 * drivers/{id}, drivers/{id}/shifts/{id}, drivers/{id}/absences/{id} (also the drivers' vacation requests), joinCodes/{code} -> driverId,
 * vehicles/{id}, deliveries/{id} (the day's deliveries all drivers share), locations/{driverId} (last sent position),
 * links/{uid} -> driverId (which driver a phone is), closures/{yyyy-MM} (locked months),
 * owners/{uid}, accountants/{uid}.
 * Firestore caches locally, so writes made offline appear immediately and sync later.
 * Times are local "yyyy-MM-ddTHH:mm" strings (dates "yyyy-MM-dd") so they sort and range-query as text.
 */
object Repo {
    private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    private const val CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"

    private val db get() = FirebaseFirestore.getInstance()
    private val auth get() = FirebaseAuth.getInstance()
    private val drivers get() = db.collection("drivers")
    private fun shiftsOf(driverId: String) = drivers.document(driverId).collection("shifts")
    private fun absencesOf(driverId: String) = drivers.document(driverId).collection("absences")

    /** Set by the visible screen to show sync/permission problems. */
    var onError: (Exception) -> Unit = {}

    /**
     * Set by the driver's screen: a listener was refused by the server. Right after signing in this can be a passing
     * glitch (the new sign-in not yet everywhere), so the screen checks the link with the server instead of failing.
     */
    var onListenDenied: (() -> Unit)? = null

    private fun report(e: Exception) {
        Log.w("Libreta", "Firestore", e)
        onError(e)
    }

    private fun listenFailed(e: FirebaseFirestoreException) {
        val denied = onListenDenied
        if (e.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && denied != null) {
            Log.w("Libreta", "Listener denied, checking the link", e)
            denied()
        } else {
            report(e)
        }
    }

    /** Asks the server whether this phone is still linked to [driverId]: true/false, null if the server can't be reached. */
    fun checkLinked(driverId: String, onResult: (Boolean?) -> Unit) {
        drivers.document(driverId).get(Source.SERVER)
            .addOnSuccessListener { onResult(it.exists() && it.getString("uid") == auth.currentUser?.uid) }
            .addOnFailureListener { e ->
                onResult(if ((e as? FirebaseFirestoreException)?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED) false else null)
            }
    }

    // ---- office accounts: owner and accountants ----

    /**
     * [Session.OWNER], [Session.MANAGER], [Session.ACCOUNTANT] or null for the signed-in email account.
     * [onFailed]: the server didn't answer, so the role isn't known – that is no reason to sign anybody out.
     */
    fun checkRole(onFailed: () -> Unit, onResult: (String?) -> Unit) {
        val uid = auth.currentUser?.uid ?: return onResult(null)
        val roles = listOf(Session.OWNER to "owners", Session.MANAGER to "managers", Session.ACCOUNTANT to "accountants")
        fun check(i: Int) {
            val (role, collection) = roles.getOrNull(i) ?: return onResult(null)
            db.document("$collection/$uid").get(Source.SERVER)
                .addOnSuccessListener { if (it.exists()) onResult(role) else check(i + 1) }
                .addOnFailureListener { Log.w("Libreta", "checkRole", it); onFailed() }
        }
        check(0)
    }

    /** The collection of the office accounts the owner hands out: "accountants" or "managers". */
    fun officeCollection(role: String) = if (role == Session.MANAGER) "managers" else "accountants"

    fun listenOfficeAccounts(role: String, onChange: (List<Pair<String, String>>) -> Unit): ListenerRegistration =
        db.collection(officeCollection(role)).addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener listenFailed(e)
            onChange(snap!!.documents.map { it.id to it.getString("email").orEmpty() }.sortedBy { it.second })
        }

    /**
     * Creates the email/password account of an accountant or a warehouse manager ([role]) without signing the owner
     * out (a second Firebase app instance does the sign-up) and grants the access. [onResult] gets an error text or null.
     */
    fun addOfficeAccount(context: Context, role: String, email: String, password: String, onResult: (String?) -> Unit) {
        val app = FirebaseApp.getApps(context).find { it.name == "accounts" }
            ?: FirebaseApp.initializeApp(context, FirebaseApp.getInstance().options, "accounts")
        val secondAuth = FirebaseAuth.getInstance(app)
        secondAuth.createUserWithEmailAndPassword(email, password)
            .addOnSuccessListener { result ->
                val uid = result.user!!.uid
                secondAuth.signOut()
                db.document("${officeCollection(role)}/$uid").set(mapOf("email" to email))
                    .addOnSuccessListener { onResult(null) }
                    .addOnFailureListener { onResult("Účet vznikol, ale nepodarilo sa mu dať prístup: ${it.message}") }
            }
            .addOnFailureListener { e ->
                onResult(
                    when (e) {
                        is FirebaseAuthUserCollisionException -> "Účet s týmto e-mailom už existuje."
                        is FirebaseAuthWeakPasswordException -> "Heslo je príliš slabé (aspoň 6 znakov)."
                        else -> "Nepodarilo sa: ${e.message}"
                    }
                )
            }
    }

    /** Takes the access away; the email account itself stays but can't read anything. */
    fun removeOfficeAccount(role: String, uid: String) {
        db.document("${officeCollection(role)}/$uid").delete().addOnFailureListener(::report)
    }

    // ---- locked months ----

    fun listenClosed(month: YearMonth, onChange: (Boolean) -> Unit): ListenerRegistration =
        db.document("closures/$month").addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener listenFailed(e)
            onChange(snap!!.exists())
        }

    /** A closed month can't be changed by anyone (rules), until the owner opens it again. */
    fun setClosed(month: YearMonth, closed: Boolean) {
        val ref = db.document("closures/$month")
        val task = if (closed) ref.set(mapOf("at" to FieldValue.serverTimestamp(), "by" to auth.currentUser?.uid)) else ref.delete()
        task.addOnFailureListener(::report)
    }

    /** The closed months from [from] on (all if null); null when the server can't be asked. */
    fun getClosedMonths(from: YearMonth?, onResult: (List<YearMonth>?) -> Unit) {
        db.collection("closures").get(Source.SERVER)
            .addOnSuccessListener { snap ->
                onResult(snap.documents.mapNotNull { runCatching { YearMonth.parse(it.id) }.getOrNull() }.filter { from == null || it >= from }.sorted())
            }
            .addOnFailureListener { Log.w("Libreta", "getClosedMonths", it); onResult(null) }
    }

    /** Calls [onNewer] when meta/app names a newer version than this app's [versionCode] ([AppUpdate]). */
    fun checkUpdate(versionCode: Long, office: Boolean, onNewer: (version: String, url: String?) -> Unit) {
        db.document("meta/app").get(Source.SERVER)
            .addOnSuccessListener { doc ->
                val latest = doc.getLong(if (office) "officeCode" else "driverCode") ?: return@addOnSuccessListener
                if (latest > versionCode) onNewer(doc.getString("version").orEmpty(), doc.getString("url")?.takeIf { it.startsWith("https://") })
            }
            .addOnFailureListener { Log.w("Libreta", "checkUpdate", it) } // offline – next time
    }

    // ---- vehicles ----

    fun listenVehicles(onChange: (List<Vehicle>) -> Unit): ListenerRegistration =
        db.collection("vehicles").addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener listenFailed(e)
            onChange(
                snap!!.documents.map(::toVehicle).sortedWith(compareBy<Vehicle> { !it.active }.thenBy { it.plate })
            )
        }

    private fun toVehicle(doc: DocumentSnapshot): Vehicle {
        val deadlines = (doc.get("deadlines") as? Map<*, *>).orEmpty().mapNotNull { (key, value) ->
            val deadline = VehicleDeadline.byKey(key.toString()) ?: return@mapNotNull null
            val date = runCatching { LocalDate.parse(value.toString()) }.getOrNull() ?: return@mapNotNull null
            deadline to date
        }.toMap()
        return Vehicle(doc.id, doc.getString("plate").orEmpty(), doc.getString("name").orEmpty(), doc.getBoolean("active") ?: true, deadlines)
    }

    fun saveVehicle(vehicle: Vehicle) {
        val data = mapOf(
            "plate" to vehicle.plate, "name" to vehicle.name, "active" to vehicle.active,
            "deadlines" to vehicle.deadlines.entries.associate { it.key.key to it.value.toString() },
        )
        val collection = db.collection("vehicles")
        val task = if (vehicle.id.isEmpty()) collection.add(data) else collection.document(vehicle.id).set(data)
        task.addOnFailureListener(::report)
    }

    fun deleteVehicle(vehicle: Vehicle) {
        db.collection("vehicles").document(vehicle.id).delete().addOnFailureListener(::report)
    }

    // ---- absences ----

    /** Absences of the driver that overlap [month], including vacation requests that wait or were rejected. */
    fun listenAbsences(driverId: String, month: YearMonth, onChange: (List<Absence>) -> Unit): ListenerRegistration =
        absencesOf(driverId)
            .whereGreaterThanOrEqualTo("to", month.atDay(1).toString())
            .addSnapshotListener { snap, e ->
                if (e != null) return@addSnapshotListener listenFailed(e)
                onChange(snap!!.documents.mapNotNull { toAbsence(driverId, it) }.filter { !it.from.isAfter(month.atEndOfMonth()) }.sortedBy { it.from })
            }

    /** Absences ending after [date] – what the vacation balance counted from [date] needs. */
    fun listenAbsencesAfter(driverId: String, date: LocalDate, onChange: (List<Absence>) -> Unit): ListenerRegistration =
        absencesOf(driverId)
            .whereGreaterThan("to", date.toString())
            .addSnapshotListener { snap, e ->
                if (e != null) return@addSnapshotListener listenFailed(e)
                onChange(snap!!.documents.mapNotNull { toAbsence(driverId, it) }.sortedBy { it.from })
            }

    /** The driver's vacation requests waiting for the owner. */
    fun listenPending(driverId: String, onChange: (List<Absence>) -> Unit): ListenerRegistration =
        absencesOf(driverId)
            .whereEqualTo("status", AbsenceStatus.PENDING.name)
            .addSnapshotListener { snap, e ->
                if (e != null) return@addSnapshotListener listenFailed(e)
                onChange(snap!!.documents.mapNotNull { toAbsence(driverId, it) }.sortedBy { it.from })
            }

    /** The owner's entry; keeps the status, so editing a waiting request doesn't approve it. */
    fun saveAbsence(absence: Absence) {
        val data = mapOf(
            "type" to absence.type.name,
            "from" to absence.from.toString(),
            "to" to absence.to.toString(),
            "note" to absence.note,
            "status" to absence.status.name,
            "hours" to absence.hours?.takeIf { absence.type.byHours },
        )
        val collection = absencesOf(absence.driverId)
        val task = if (absence.id.isEmpty()) collection.add(data) else collection.document(absence.id).set(data, SetOptions.merge())
        task.addOnFailureListener(::report)
    }

    /**
     * The driver asks for a vacation or a doctor's visit ([hours] for a part of one day) from the phone;
     * the owner approves or rejects it with [decideRequest].
     */
    fun requestAbsence(driverId: String, type: AbsenceType, from: LocalDate, to: LocalDate, note: String, hours: Double? = null) {
        val data = mutableMapOf<String, Any>(
            "type" to type.name,
            "from" to from.toString(),
            "to" to to.toString(),
            "note" to note,
            "status" to AbsenceStatus.PENDING.name,
            "requestedAt" to FieldValue.serverTimestamp(),
        )
        if (hours != null && type.byHours) data["hours"] = hours
        absencesOf(driverId).add(data).addOnFailureListener(::report)
    }

    fun decideRequest(absence: Absence, approve: Boolean) {
        val status = if (approve) AbsenceStatus.APPROVED else AbsenceStatus.REJECTED
        absencesOf(absence.driverId).document(absence.id)
            .update(mapOf("status" to status.name, "decidedAt" to FieldValue.serverTimestamp()))
            .addOnFailureListener(::report)
    }

    /** The owner deletes any absence; the driver only a request that waits or was rejected (rules). */
    fun deleteAbsence(absence: Absence) {
        absencesOf(absence.driverId).document(absence.id).delete().addOnFailureListener(::report)
    }

    /** Makes the signed-in email account the owner; fails if an owner already exists. */
    fun claimOwnership(onResult: (Boolean) -> Unit) {
        val user = auth.currentUser ?: return onResult(false)
        db.batch()
            .set(db.document("owners/${user.uid}"), mapOf("email" to user.email))
            .set(db.document("meta/setup"), mapOf("owner" to user.uid, "at" to FieldValue.serverTimestamp()))
            .commit()
            .addOnSuccessListener { onResult(true) }
            .addOnFailureListener { onResult(false) }
    }

    // ---- drivers ----

    fun listenDrivers(onChange: (List<Driver>) -> Unit): ListenerRegistration {
        val collator = Collator.getInstance(Fmt.SK)
        return drivers.addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener listenFailed(e)
            onChange(snap!!.documents.map(::toDriver).sortedWith(compareBy<Driver> { !it.active }.thenBy(collator) { it.name }))
        }
    }

    /** null when the record is gone or this phone has no access to it any more (unlinked by the owner). */
    fun listenDriver(driverId: String, onChange: (Driver?) -> Unit): ListenerRegistration =
        drivers.document(driverId).addSnapshotListener { snap, e ->
            when {
                e?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED && onListenDenied != null -> listenFailed(e)
                e?.code == FirebaseFirestoreException.Code.PERMISSION_DENIED -> onChange(null)
                e != null -> report(e)
                else -> onChange(if (snap!!.exists()) toDriver(snap) else null)
            }
        }

    fun saveDriver(driver: Driver) {
        val data = mapOf(
            "name" to driver.name,
            "type" to driver.type.name,
            "rate" to driver.hourlyRate,
            "dayRate" to driver.dayRate,
            "dayHourly" to driver.dayHourly,
            "pastRates" to driver.pastRates.map {
                mapOf(
                    "before" to it.before.toString(), "type" to it.rates.type.name, "rate" to it.rates.hourlyRate,
                    "dayRate" to it.rates.dayRate, "dayHourly" to it.rates.dayHourly, "nightRate" to it.rates.nightRate,
                )
            },
            "nightRate" to driver.nightRate,
            "active" to driver.active,
            "phone" to driver.phone,
            "weeklyHours" to driver.weeklyHours,
            "vacationPerYear" to driver.vacationPerYear,
            "birthYear" to driver.birthYear,
            "caresForChild" to driver.caresForChild,
            "vacationBalance" to driver.vacationBalance,
            "vacationAsOf" to driver.vacationAsOf?.toString(),
        )
        val task = if (driver.id.isEmpty()) {
            val ref = drivers.document()
            val code = newJoinCode()
            db.batch()
                .set(ref, data + mapOf("uid" to null, "joinCode" to code))
                .set(db.document("joinCodes/$code"), mapOf("driverId" to ref.id))
                .commit()
        } else {
            drivers.document(driver.id).update(data)
        }
        task.addOnFailureListener(::report)
    }

    /** Deletes only a driver without any shifts; [onResult] gets false otherwise. */
    fun deleteDriver(driver: Driver, onResult: (Boolean) -> Unit) {
        shiftsOf(driver.id).limit(1).get().addOnSuccessListener { shifts ->
            if (!shifts.isEmpty) return@addOnSuccessListener onResult(false)
            db.batch()
                .delete(drivers.document(driver.id))
                .delete(db.document("joinCodes/${driver.joinCode}"))
                .commit()
                .addOnFailureListener(::report)
            onResult(true)
        }.addOnFailureListener(::report)
    }

    /**
     * Takes the access away from the driver's phone. The old join code stops working (whoever has the phone may know it);
     * [onDone] gets the driver with the new one.
     */
    fun unlinkPhone(driver: Driver, onDone: (Driver) -> Unit) {
        val code = newJoinCode()
        val batch = db.batch()
            .update(drivers.document(driver.id), mapOf("uid" to null, "joinCode" to code))
            .set(db.document("joinCodes/$code"), mapOf("driverId" to driver.id))
        if (driver.joinCode.isNotEmpty()) batch.delete(db.document("joinCodes/${driver.joinCode}"))
        batch.commit()
            .addOnSuccessListener { onDone(driver.copy(uid = null, joinCode = code)) }
            .addOnFailureListener(::report)
    }

    // ---- driver's phone ----

    /** The driver's profile; the rules let a driver change only this field of their record. */
    fun savePhone(driver: Driver, phone: String) {
        drivers.document(driver.id).update("phone", phone).addOnFailureListener(::report)
        if (driver.active) saveContact(driver.id, driver.name, phone)
    }

    /** Unlinks this phone from the driver before signing out, so the join code works again without the owner. */
    fun releasePhone(driverId: String, onResult: (ok: Boolean) -> Unit) {
        drivers.document(driverId).update("uid", null)
            .addOnSuccessListener { onResult(true) }
            .addOnFailureListener { onResult(false) }
    }

    /** Signs the phone in anonymously and links it to the driver with [code]. Returns the driver id or an error text. */
    fun linkPhone(code: String, onResult: (driverId: String?, error: String?) -> Unit) {
        fun link() {
            val uid = auth.currentUser!!.uid
            db.document("joinCodes/$code").get().addOnSuccessListener { doc ->
                val driverId = doc.getString("driverId") ?: return@addOnSuccessListener onResult(null, "Neplatný kód")
                // The code proves the driver: the rules let it take the record over from an old phone,
                // which is then signed out (also after a reinstall, a new phone or a lost sign-in).
                drivers.document(driverId).update(mapOf("uid" to uid, "linkCode" to code))
                    .addOnSuccessListener { onResult(driverId, null) }
                    .addOnFailureListener { onResult(null, "Nepodarilo sa prepojiť telefón. Si pripojený na internet?") }
            }.addOnFailureListener { onResult(null, "Nepodarilo sa overiť kód. Si pripojený na internet?") }
        }
        val user = auth.currentUser
        if (user != null && user.isAnonymous) return link()
        auth.signInAnonymously()
            .addOnSuccessListener { link() }
            .addOnFailureListener { onResult(null, "Prihlásenie zlyhalo. Si pripojený na internet?") }
    }

    // ---- shifts ----

    fun listenOpenShift(driverId: String, onChange: (Shift?) -> Unit): ListenerRegistration =
        shiftsOf(driverId).whereEqualTo("end", null).addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener listenFailed(e)
            onChange(snap!!.documents.map { toShift(driverId, it) }.maxByOrNull { it.start })
        }

    /** Shifts that started in [month]; a shift over midnight belongs to the day it started. */
    fun listenShifts(driverId: String, month: YearMonth, onChange: (List<Shift>) -> Unit): ListenerRegistration =
        shiftsOf(driverId)
            .whereGreaterThanOrEqualTo("start", month.atDay(1).atStartOfDay().format(TIME))
            .whereLessThan("start", month.plusMonths(1).atDay(1).atStartOfDay().format(TIME))
            .orderBy("start", Query.Direction.ASCENDING)
            .addSnapshotListener { snap, e ->
                if (e != null) return@addSnapshotListener listenFailed(e)
                onChange(snap!!.documents.map { toShift(driverId, it) })
            }

    /**
     * [byDriver] stamps the server time too, so the owner can spot times entered with a wrong phone clock.
     * A driver's shift is stored under its start ("2026-10-19T06:00"), so a double tap can't create two shifts;
     * the start button is offered only while no shift is running, so a driver may have several shifts a day.
     * Older app versions stored it under the date ("2026-10-19") – both kinds are read the same.
     */
    fun startShift(driverId: String, byDriver: Boolean, vehicle: String = "", kmStart: Int? = null, night: Boolean? = null) {
        val start = now()
        val data = hashMapOf<String, Any?>(
            "start" to start.format(TIME), "end" to null, "breakMin" to 0, "note" to "", "vehicle" to vehicle, "kmStart" to kmStart,
        )
        if (night != null) data["night"] = night
        val task = if (byDriver) {
            data["startLoggedAt"] = FieldValue.serverTimestamp()
            shiftsOf(driverId).document(start.format(TIME)).set(data)
        } else {
            shiftsOf(driverId).add(data)
        }
        task.addOnFailureListener(::report)
    }

    fun endShift(shift: Shift, kmEnd: Int?, byDriver: Boolean) {
        val data = hashMapOf<String, Any?>("end" to now().format(TIME))
        if (kmEnd != null) data["kmEnd"] = kmEnd
        if (byDriver) data["endLoggedAt"] = FieldValue.serverTimestamp()
        shiftsOf(shift.driverId).document(shift.id).update(data).addOnFailureListener(::report)
    }

    /**
     * The driver adds a past shift they forgot to start. Like a live shift it is stored under its start; a shift that
     * overlaps one already recorded (also a running one) is refused. [onResult] gets an error text or null when saved.
     * The server time in "enteredAt" shows the owner it was added afterwards.
     */
    fun addPastShift(shift: Shift, onResult: (String?) -> Unit) {
        if (shift.end == null) return onResult("Chýba koniec smeny")
        checkOverlap(shift) { error ->
            if (error == null) savePastShift(shiftsOf(shift.driverId).document(shift.start.format(TIME)), shift)
            onResult(error)
        }
    }

    /**
     * The driver corrects the times of an own shift ([shift] = [original] with new times), e.g. one they forgot to end.
     * The original times are kept next to the new ones, so the owner sees what was changed. [onResult] as in [addPastShift].
     */
    fun editShiftTimes(shift: Shift, original: Shift, onResult: (String?) -> Unit) = checkOverlap(shift) { error ->
        if (error == null) {
            val edited = original.editedAt != null
            val data = hashMapOf<String, Any?>(
                "start" to shift.start.format(TIME),
                "end" to shift.end?.format(TIME),
                "origStart" to (if (edited) original.origStart else original.start)?.format(TIME),
                "origEnd" to (if (edited) original.origEnd else original.end)?.format(TIME),
                "editedAt" to FieldValue.serverTimestamp(),
            )
            if (shift.kmEnd != original.kmEnd) data["kmEnd"] = shift.kmEnd
            shiftsOf(shift.driverId).document(shift.id).update(data).addOnFailureListener {
                report(Exception("Zmenu sa nepodarilo uložiť – mesiac je možno už uzavretý. Ozvi sa majiteľovi.", it))
            }
        }
        onResult(error)
    }

    /** Does the driver's [shift] overlap another one? [onResult] gets an error text or null when it doesn't. */
    private fun checkOverlap(shift: Shift, onResult: (String?) -> Unit) {
        val end = shift.end ?: now()
        // A shift started up to a day earlier may still run into this one (e.g. a night shift).
        shiftsOf(shift.driverId).whereGreaterThanOrEqualTo("start", shift.start.minusDays(1).format(TIME))
            .whereLessThan("start", end.format(TIME))
            .get()
            .addOnSuccessListener { snap ->
                val clash = snap.documents.map { toShift(shift.driverId, it) }
                    .firstOrNull { it.id != shift.id && it.start < end && (it.end ?: now()) > shift.start }
                onResult(clash?.let { "Prekrýva sa so smenou ${describe(it)}. Ak má zlý čas, najprv treba opraviť tú." })
            }
            .addOnFailureListener { onResult("Nepodarilo sa overiť ostatné smeny. Skontroluj pripojenie na internet.") }
    }

    private fun describe(shift: Shift) =
        "${shift.start.format(Fmt.DAY)} ${shift.start.format(Fmt.TIME)} – ${shift.end?.format(Fmt.TIME) ?: "…"}"

    private fun savePastShift(ref: DocumentReference, shift: Shift) {
        val data = hashMapOf<String, Any?>(
            "start" to shift.start.format(TIME),
            "end" to shift.end?.format(TIME),
            "breakMin" to 0,
            "note" to shift.note,
            "vehicle" to shift.vehicle,
            "kmStart" to shift.kmStart,
            "kmEnd" to shift.kmEnd,
            "enteredAt" to FieldValue.serverTimestamp(),
        )
        if (shift.night != null) data["night"] = shift.night
        ref.set(data).addOnFailureListener {
            report(Exception("Smenu sa nepodarilo uložiť – mesiac je možno už uzavretý. Ozvi sa majiteľovi.", it))
        }
    }

    /**
     * Owner's manual entry/correction; new times must not overlap another shift of the driver (the hours would count
     * twice). [onResult] gets an error text or null when saved.
     */
    fun saveShift(shift: Shift, original: Shift?, onResult: (String?) -> Unit) {
        if (original != null && shift.start == original.start && shift.end == original.end) {
            writeShift(shift, original)
            return onResult(null)
        }
        checkOverlap(shift) { error ->
            if (error == null) writeShift(shift, original)
            onResult(error)
        }
    }

    /** A changed time drops its phone stamp – the owner vouches for it. */
    private fun writeShift(shift: Shift, original: Shift?) {
        val data = hashMapOf<String, Any?>(
            "start" to shift.start.format(TIME),
            "end" to shift.end?.format(TIME),
            "breakMin" to 0,
            "note" to shift.note,
            "vehicle" to shift.vehicle,
            "kmStart" to shift.kmStart,
            "kmEnd" to shift.kmEnd,
        )
        if (shift.night != null) data["night"] = shift.night
        val task = if (original == null) {
            shiftsOf(shift.driverId).add(data)
        } else {
            if (shift.start != original.start) data["startLoggedAt"] = FieldValue.delete()
            if (shift.end != original.end) data["endLoggedAt"] = FieldValue.delete()
            if (shift.start != original.start || shift.end != original.end) {
                for (key in listOf("editedAt", "origStart", "origEnd")) data[key] = FieldValue.delete()
            }
            shiftsOf(shift.driverId).document(shift.id).update(data)
        }
        task.addOnFailureListener(::report)
    }

    /** The driver deletes an own shift, e.g. one started by mistake; the rules refuse it in a closed month. */
    fun deleteOwnShift(shift: Shift) {
        shiftsOf(shift.driverId).document(shift.id).delete().addOnFailureListener {
            report(Exception("Smenu sa nepodarilo vymazať – mesiac je možno už uzavretý. Ozvi sa majiteľovi.", it))
        }
    }

    fun deleteShift(shift: Shift) {
        shiftsOf(shift.driverId).document(shift.id).delete().addOnFailureListener(::report)
    }

    // ---- deliveries ----

    private val deliveries get() = db.collection("deliveries")

    /** Deliveries hold the recipients' addresses and phone numbers: after this many days they are deleted (GDPR). */
    private const val KEEP_DELIVERIES_DAYS = 90L

    /**
     * Runs in the owner's app (nobody else may delete them): deletes deliveries older than [KEEP_DELIVERIES_DAYS] and
     * drivers' positions older than a day (they are shown only for [DriverLocation.SHOWN_HOURS] hours).
     */
    fun purgeOldPersonalData() {
        val oldest = LocalDate.now().minusDays(KEEP_DELIVERIES_DAYS).toString()
        val dayAgo = Timestamp(java.util.Date(System.currentTimeMillis() - 24 * 3_600_000L))
        deleteAll(deliveries.whereLessThan("date", oldest))
        deleteAll(locations.whereLessThan("at", dayAgo))
    }

    private fun deleteAll(query: Query) {
        query.limit(PURGE_BATCH).get(Source.SERVER).addOnSuccessListener { snap ->
            if (snap.isEmpty) return@addOnSuccessListener
            val batch = db.batch()
            snap.documents.forEach { batch.delete(it.reference) }
            batch.commit()
                .addOnSuccessListener { if (snap.size() >= PURGE_BATCH) deleteAll(query) }
                .addOnFailureListener { Log.w("Libreta", "purge", it) }
        }.addOnFailureListener { Log.w("Libreta", "purge", it) } // offline – next time
    }

    private const val PURGE_BATCH = 300L

    /**
     * Listens to deliveries. Only the office and phones linked to an active driver may read them, and a newly linked phone
     * records its link ([linkPhone]) at the same moment – so a refusal is retried for a while before giving up quietly.
     */
    private fun listenToDeliveries(query: Query, onChange: (List<Delivery>) -> Unit) = object : ListenerRegistration {
        private val handler = android.os.Handler(android.os.Looper.getMainLooper())
        private var registration: ListenerRegistration? = null
        private var retries = 0

        init { listen() }

        private fun listen() {
            registration = query.addSnapshotListener { snap, e ->
                when {
                    e == null -> onChange(snap!!.documents.mapNotNull(::toDelivery))
                    e.code != FirebaseFirestoreException.Code.PERMISSION_DENIED -> report(e)
                    retries++ < 5 -> handler.postDelayed(::listen, 2000)
                    else -> {
                        Log.w("Libreta", "Deliveries refused", e)
                        onChange(emptyList())
                    }
                }
            }
        }

        override fun remove() {
            handler.removeCallbacksAndMessages(null)
            registration?.remove()
        }
    }

    fun listenDeliveries(date: LocalDate, onChange: (List<Delivery>) -> Unit): ListenerRegistration =
        listenToDeliveries(deliveries.whereEqualTo("date", date.toString())) { list -> onChange(list.sortedBy { it.order }) }

    /** One read of a day's deliveries (for copying them to another day). */
    fun getDeliveries(date: LocalDate, onResult: (List<Delivery>?) -> Unit) {
        deliveries.whereEqualTo("date", date.toString()).get()
            .addOnSuccessListener { snap -> onResult(snap.documents.mapNotNull(::toDelivery).sortedBy { it.order }) }
            .addOnFailureListener { e -> report(e); onResult(null) }
    }

    /** The owner copies deliveries (e.g. yesterday's regular runs) to [date] as new free ones, in the same order. */
    fun copyDeliveries(source: List<Delivery>, date: LocalDate) {
        val batch = db.batch()
        val now = System.currentTimeMillis()
        source.forEachIndexed { i, d ->
            batch.set(
                deliveries.document(), mapOf(
                    "date" to date.toString(), "title" to d.title, "place" to d.place, "note" to d.note,
                    "phone" to d.phone, "lat" to d.lat, "lng" to d.lng,
                    "order" to now + i, "status" to DeliveryStatus.OPEN.name,
                    "driverId" to null, "driverName" to null, "takenAt" to null, "doneAt" to null,
                )
            )
        }
        batch.commit().addOnFailureListener(::report)
    }

    /** Deliveries not delivered yet, of any day – drivers also see ones left over from an earlier day. */
    fun listenUnfinishedDeliveries(onChange: (List<Delivery>) -> Unit): ListenerRegistration =
        listenToDeliveries(deliveries.whereIn("status", listOf(DeliveryStatus.OPEN.name, DeliveryStatus.IN_PROGRESS.name)), onChange)

    /**
     * The owner's entry; editing keeps who has it and its status ([setDeliveryStatus] / [assignDelivery] change those).
     * Returns the delivery's id (a new one for a new delivery).
     */
    fun saveDelivery(delivery: Delivery): String {
        val data = mapOf(
            "date" to delivery.date.toString(),
            "title" to delivery.title,
            "place" to delivery.place,
            "note" to delivery.note,
            "phone" to delivery.phone,
        )
        val ref = if (delivery.id.isEmpty()) deliveries.document() else deliveries.document(delivery.id)
        val task = if (delivery.id.isEmpty()) {
            ref.set(
                data + mapOf(
                    "order" to System.currentTimeMillis(), "status" to DeliveryStatus.OPEN.name,
                    "driverId" to null, "driverName" to null, "takenAt" to null, "doneAt" to null,
                )
            )
        } else {
            ref.update(data)
        }
        task.addOnFailureListener(::report)
        return ref.id
    }

    /** The owner gives a delivery (also a free one) to a driver or to himself ([Delivery.BY_OWNER]): it is on the way. */
    fun assignDelivery(id: String, driverId: String, driverName: String) {
        deliveries.document(id).update(
            mapOf(
                "status" to DeliveryStatus.IN_PROGRESS.name, "driverId" to driverId, "driverName" to driverName,
                "takenAt" to FieldValue.serverTimestamp(), "doneAt" to null,
            )
        ).addOnFailureListener(::report)
    }

    /**
     * Finds [place] on the map (in the background) and stores it with the delivery, so it shows on the route map.
     * Nothing happens when the place can't be found.
     */
    fun locateDelivery(context: Context, id: String, place: String) {
        if (place.isBlank()) return
        val app = context.applicationContext
        Thread {
            val found = RouteMatrix.geocode(app, place, "", "") ?: return@Thread
            deliveries.document(id).update(mapOf("lat" to found.point.lat, "lng" to found.point.lng)).addOnFailureListener(::report)
        }.start()
    }

    /** The owner's correction: back to free (nobody has it), or marked delivered. */
    fun setDeliveryStatus(delivery: Delivery, status: DeliveryStatus) {
        val data = when (status) {
            DeliveryStatus.OPEN -> mapOf("status" to status.name, "driverId" to null, "driverName" to null, "takenAt" to null, "doneAt" to null)
            DeliveryStatus.DONE -> mapOf("status" to status.name, "doneAt" to FieldValue.serverTimestamp())
            DeliveryStatus.IN_PROGRESS -> mapOf("status" to status.name, "doneAt" to null)
        }
        deliveries.document(delivery.id).update(data).addOnFailureListener(::report)
    }

    fun deleteDelivery(delivery: Delivery) {
        deliveries.document(delivery.id).delete().addOnFailureListener(::report)
    }

    /**
     * A photographed delivery sheet: the shipments become deliveries for [date] in the planned route order. With
     * [driverId] (a driver, or [Delivery.BY_OWNER]) they are already "on the way" with that driver and nobody else takes
     * them; without it they are free for the drivers to take. [onDone] gets null or an error text.
     */
    fun addScannedDeliveries(stops: List<Delivery>, driverId: String?, driverName: String?, date: LocalDate, onDone: (String?) -> Unit) {
        val batch = db.batch()
        val now = System.currentTimeMillis()
        stops.forEachIndexed { i, d ->
            batch.set(
                deliveries.document(), mapOf(
                    "date" to date.toString(), "title" to d.title.take(200), "place" to d.place.take(200),
                    "note" to d.note.take(500), "phone" to d.phone.take(30), "lat" to d.lat, "lng" to d.lng,
                    "ref" to d.ref.take(60), "scanned" to true,
                    "order" to now + i,
                    "status" to (if (driverId == null) DeliveryStatus.OPEN else DeliveryStatus.IN_PROGRESS).name,
                    "driverId" to driverId, "driverName" to driverName,
                    "takenAt" to (if (driverId == null) null else FieldValue.serverTimestamp()), "doneAt" to null,
                )
            )
        }
        batch.commit()
            .addOnSuccessListener { onDone(null) }
            .addOnFailureListener { e ->
                Log.w("Libreta", "addScannedDeliveries", e)
                onDone("Zásielky sa nepodarilo uložiť (${e.message}). Si pripojený na internet?")
            }
    }

    // ---- Remembered places: addresses already found (or placed by hand) on the map, so they land there next time ----

    private val places get() = db.collection("places")

    /** A remembered point: [manual] = placed by hand on the map (a found one never replaces it). */
    data class Place(val point: LatLng, val manual: Boolean)

    /** The remembered point of [key] ([RouteMatrix.placeKey]); blocking – call off the main thread. Null when unknown or offline. */
    fun rememberedPlace(key: String): Place? = try {
        val doc = com.google.android.gms.tasks.Tasks.await(places.document(key).get(), 5, java.util.concurrent.TimeUnit.SECONDS)
        val lat = doc.getDouble("lat")
        val lng = doc.getDouble("lng")
        if (lat == null || lng == null) null else Place(LatLng(lat, lng), doc.getBoolean("manual") == true)
    } catch (e: Exception) {
        Log.w("Libreta", "rememberedPlace", e)
        null
    }

    /** Remembers [point] for the address [key]; [address] is stored as text only to be readable in the console. */
    fun rememberPlace(key: String, address: String, point: LatLng, manual: Boolean) {
        places.document(key).set(
            mapOf(
                "address" to address.take(200), "lat" to point.lat, "lng" to point.lng, "manual" to manual,
                "at" to FieldValue.serverTimestamp(),
            )
        ).addOnFailureListener { Log.w("Libreta", "rememberPlace", it) }
    }

    /** The driver re-plans the route: [route] (own deliveries on the way) gets this order. */
    fun setRouteOrder(route: List<Delivery>) {
        val batch = db.batch()
        val now = System.currentTimeMillis()
        route.forEachIndexed { i, d -> batch.update(deliveries.document(d.id), "order", now + i) }
        batch.commit().addOnFailureListener(::report)
    }

    /**
     * The driver takes a free delivery. A transaction, so two drivers tapping at once can't both get it:
     * [onResult] gets null when it's theirs, otherwise a text for the driver (taken by someone else, offline…).
     */
    fun takeDelivery(delivery: Delivery, driver: Driver, onResult: (String?) -> Unit) {
        val ref = deliveries.document(delivery.id)
        db.runTransaction { t ->
            val current = toDelivery(t.get(ref)) ?: return@runTransaction "Zásielku medzitým majiteľ odstránil."
            if (current.status != DeliveryStatus.OPEN) {
                return@runTransaction if (current.driverId == driver.id) null
                else "Túto zásielku už vzal ${current.driverName ?: "iný vodič"}."
            }
            t.update(
                ref, mapOf(
                    "status" to DeliveryStatus.IN_PROGRESS.name, "driverId" to driver.id, "driverName" to driver.name,
                    "takenAt" to FieldValue.serverTimestamp(),
                )
            )
            null
        }
            .addOnSuccessListener { onResult(it) }
            .addOnFailureListener { e ->
                Log.w("Libreta", "takeDelivery", e)
                // Another driver got it a moment earlier: the server refuses the write (no retry) – say who has it.
                val offline = "Zásielku sa nepodarilo vziať. Si pripojený na internet?"
                ref.get(Source.SERVER)
                    .addOnSuccessListener { snap ->
                        val current = toDelivery(snap)
                        onResult(
                            if (current != null && current.status != DeliveryStatus.OPEN && current.driverId != driver.id) {
                                "Túto zásielku už vzal ${current.driverName ?: "iný vodič"}."
                            } else {
                                offline
                            }
                        )
                    }
                    .addOnFailureListener { onResult(offline) }
            }
    }

    /** How long the driver can take back an own "Doručené" (the rules allow the same). */
    const val UNDO_HOURS = 24L

    /** What [driverId] delivered in the last [UNDO_HOURS], newest first – a wrong tap can be taken back. */
    fun listenDelivered(driverId: String, onChange: (List<Delivery>) -> Unit): ListenerRegistration {
        val since = Timestamp(java.util.Date(System.currentTimeMillis() - UNDO_HOURS * 3_600_000))
        return listenToDeliveries(deliveries.whereGreaterThan("doneAt", since).orderBy("doneAt", Query.Direction.DESCENDING)) { list ->
            onChange(list.filter { it.status == DeliveryStatus.DONE && it.driverId == driverId })
        }
    }

    /** "Doručené" was tapped by mistake: the delivery is on the way again with the same driver. */
    fun undoDelivered(delivery: Delivery) {
        deliveries.document(delivery.id)
            .update(mapOf("status" to DeliveryStatus.IN_PROGRESS.name, "doneAt" to null))
            .addOnFailureListener { report(Exception("Zásielku sa nepodarilo vrátiť. Ozvi sa majiteľovi.", it)) }
    }

    /** The driver delivered it; everyone sees it done. */
    fun finishDelivery(delivery: Delivery) {
        deliveries.document(delivery.id)
            .update(mapOf("status" to DeliveryStatus.DONE.name, "doneAt" to FieldValue.serverTimestamp()))
            .addOnFailureListener(::report)
    }

    /** The driver gives a delivery back (took the wrong one), so another driver can take it. */
    fun releaseDelivery(delivery: Delivery) {
        deliveries.document(delivery.id)
            .update(mapOf("status" to DeliveryStatus.OPEN.name, "driverId" to null, "driverName" to null, "takenAt" to null))
            .addOnFailureListener(::report)
    }

    // ---- drivers' locations ----

    private val locations get() = db.collection("locations")

    /**
     * Records which driver this phone belongs to (links/{uid}), so the rules let it see the deliveries and the other drivers' locations.
     * [onDone] true once the server has it (also when it was there already), false when it failed.
     */
    fun linkPhone(driverId: String, onDone: (Boolean) -> Unit = {}) {
        val uid = auth.currentUser?.uid ?: return onDone(false)
        db.collection("links").document(uid).set(mapOf("driverId" to driverId))
            .addOnSuccessListener { onDone(true) }
            .addOnFailureListener { e -> Log.w("Libreta", "linkPhone", e); onDone(false) }
    }

    fun listenLocations(onChange: (List<DriverLocation>) -> Unit): ListenerRegistration =
        locations.addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener report(e)
            onChange(snap!!.documents.mapNotNull(::toLocation))
        }

    /** Sends the driver's current position; everyone with access sees it at once (the time is the server's). */
    fun shareLocation(driver: Driver, lat: Double, lng: Double, accuracy: Double) {
        locations.document(driver.id).set(
            mapOf("name" to driver.name, "lat" to lat, "lng" to lng, "accuracy" to accuracy, "at" to FieldValue.serverTimestamp())
        ).addOnFailureListener(::report)
    }

    fun deleteLocation(driverId: String) {
        locations.document(driverId).delete().addOnFailureListener(::report)
    }

    // ---- phone list (contacts/{driverId}, contacts/owner) ----

    private val contacts get() = db.collection("contacts")

    fun listenContacts(onChange: (List<Contact>) -> Unit): ListenerRegistration =
        contacts.addSnapshotListener { snap, e ->
            if (e != null) return@addSnapshotListener report(e)
            onChange(snap!!.documents.map { Contact(it.id, it.getString("name").orEmpty(), it.getString("phone").orEmpty()) })
        }

    /** The driver's own entry (the owner's app writes any); a blank number removes it from the list. */
    fun saveContact(id: String, name: String, phone: String) {
        val task = if (phone.isBlank() && id != Contact.OWNER) contacts.document(id).delete()
        else contacts.document(id).set(mapOf("name" to name, "phone" to phone.trim()))
        task.addOnFailureListener { e -> Log.w("Libreta", "saveContact", e) }
    }

    /**
     * The owner's app keeps the list in line with the driver records: active drivers with a number are in it, the others
     * not. Writes only what differs from [current].
     */
    fun syncContacts(drivers: List<Driver>, current: List<Contact>) {
        val wanted = drivers.filter { it.active && it.phone.isNotBlank() }.associate { it.id to Contact(it.id, it.name, it.phone.trim()) }
        val have = current.associateBy { it.id }
        wanted.values.filter { have[it.id] != it }.forEach { saveContact(it.id, it.name, it.phone) }
        have.keys.filter { it != Contact.OWNER && it !in wanted }.forEach { contacts.document(it).delete() }
    }

    // ---- mapping ----

    private fun toLocation(doc: DocumentSnapshot): DriverLocation? = runCatching {
        DriverLocation(
            driverId = doc.id,
            name = doc.getString("name").orEmpty(),
            lat = doc.getDouble("lat")!!,
            lng = doc.getDouble("lng")!!,
            accuracy = doc.getDouble("accuracy") ?: 0.0,
            // Estimated while the write is pending, so the own new position shows "práve teraz" at once.
            at = doc.getTimestamp("at", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toLocal(),
        )
    }.getOrNull()

    private fun toDelivery(doc: DocumentSnapshot): Delivery? = runCatching {
        Delivery(
            id = doc.id,
            date = LocalDate.parse(doc.getString("date")),
            title = doc.getString("title").orEmpty(),
            place = doc.getString("place").orEmpty(),
            note = doc.getString("note").orEmpty(),
            phone = doc.getString("phone").orEmpty(),
            lat = doc.getDouble("lat"),
            lng = doc.getDouble("lng"),
            ref = doc.getString("ref").orEmpty(),
            scanned = doc.getBoolean("scanned") ?: false,
            order = doc.getLong("order") ?: 0,
            status = DeliveryStatus.valueOf(doc.getString("status") ?: DeliveryStatus.OPEN.name),
            driverId = doc.getString("driverId"),
            driverName = doc.getString("driverName"),
            takenAt = doc.getTimestamp("takenAt")?.toLocal(),
            doneAt = doc.getTimestamp("doneAt")?.toLocal(),
        )
    }.getOrNull()

    private fun now() = LocalDateTime.now().truncatedTo(ChronoUnit.MINUTES)

    private fun newJoinCode(): String {
        val random = SecureRandom()
        return (1..8).map { CODE_CHARS[random.nextInt(CODE_CHARS.length)] }.joinToString("")
    }

    private fun toDriver(doc: DocumentSnapshot) = Driver(
        id = doc.id,
        name = doc.getString("name").orEmpty(),
        type = runCatching { WorkerType.valueOf(doc.getString("type")!!) }.getOrDefault(WorkerType.EMPLOYEE),
        hourlyRate = doc.getDouble("rate") ?: 0.0,
        dayRate = doc.getDouble("dayRate"),
        dayHourly = doc.getBoolean("dayHourly") ?: false,
        nightRate = doc.getDouble("nightRate"),
        active = doc.getBoolean("active") ?: true,
        uid = doc.getString("uid"),
        joinCode = doc.getString("joinCode").orEmpty(),
        phone = doc.getString("phone").orEmpty(),
        weeklyHours = doc.getDouble("weeklyHours") ?: 40.0,
        vacationPerYear = doc.getLong("vacationPerYear")?.toInt() ?: 20,
        vacationBalance = doc.getDouble("vacationBalance"),
        vacationAsOf = doc.getString("vacationAsOf")?.let { runCatching { LocalDate.parse(it) }.getOrNull() },
        birthYear = doc.getLong("birthYear")?.toInt(),
        caresForChild = doc.getBoolean("caresForChild") ?: false,
        pastRates = (doc.get("pastRates") as? List<*>).orEmpty().mapNotNull { (it as? Map<*, *>)?.let(::toPastRates) }.sortedBy { it.before },
    )

    private fun toPastRates(m: Map<*, *>): PastRates? = runCatching {
        fun number(key: String) = (m[key] as? Number)?.toDouble()
        PastRates(
            LocalDate.parse(m["before"] as String),
            Rates(WorkerType.valueOf(m["type"] as String), number("rate") ?: 0.0, number("dayRate"), number("nightRate"), m["dayHourly"] == true),
        )
    }.getOrNull()

    /** Absences written before vacation requests existed have no status – they were entered by the owner. */
    private fun toAbsence(driverId: String, doc: DocumentSnapshot): Absence? = runCatching {
        Absence(
            id = doc.id,
            driverId = driverId,
            type = AbsenceType.valueOf(doc.getString("type")!!),
            from = LocalDate.parse(doc.getString("from")),
            to = LocalDate.parse(doc.getString("to")),
            note = doc.getString("note").orEmpty(),
            status = doc.getString("status")?.let { AbsenceStatus.valueOf(it) } ?: AbsenceStatus.APPROVED,
            hours = doc.getDouble("hours"),
        )
    }.getOrNull()

    private fun toShift(driverId: String, doc: DocumentSnapshot) = Shift(
        id = doc.id,
        driverId = driverId,
        start = LocalDateTime.parse(doc.getString("start"), TIME),
        end = doc.getString("end")?.let { LocalDateTime.parse(it, TIME) },
        note = doc.getString("note").orEmpty(),
        startLoggedAt = doc.getTimestamp("startLoggedAt")?.toLocal(),
        endLoggedAt = doc.getTimestamp("endLoggedAt")?.toLocal(),
        vehicle = doc.getString("vehicle").orEmpty(),
        kmStart = doc.getLong("kmStart")?.toInt(),
        kmEnd = doc.getLong("kmEnd")?.toInt(),
        enteredAt = doc.getTimestamp("enteredAt")?.toLocal(),
        night = doc.getBoolean("night"),
        editedAt = doc.getTimestamp("editedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)?.toLocal(),
        origStart = doc.getString("origStart")?.let { LocalDateTime.parse(it, TIME) },
        origEnd = doc.getString("origEnd")?.let { LocalDateTime.parse(it, TIME) },
    )

    private fun Timestamp.toLocal(): LocalDateTime = toDate().toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime()
}
