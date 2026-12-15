// Libreta for drivers in the browser (iPhone, or any phone without the Android app).
// Same Firestore data and rules as the Android app: drivers/{id}, drivers/{id}/shifts/{yyyy-MM-ddTHH:mm}, …
import { initializeApp } from "https://www.gstatic.com/firebasejs/11.0.2/firebase-app.js";
import {
  getAuth, signInAnonymously, onAuthStateChanged, signOut, connectAuthEmulator,
  signInWithEmailAndPassword, sendPasswordResetEmail,
} from "https://www.gstatic.com/firebasejs/11.0.2/firebase-auth.js";
import {
  initializeFirestore, persistentLocalCache, persistentMultipleTabManager, connectFirestoreEmulator,
  doc, getDoc, getDocFromServer, getDocs, setDoc, updateDoc, addDoc, deleteDoc, collection, query, where, orderBy, onSnapshot, serverTimestamp,
  runTransaction, writeBatch,
} from "https://www.gstatic.com/firebasejs/11.0.2/firebase-firestore.js";
import { PdfWriter, STYLES } from "./pdf.js";

const LOCAL = location.hostname === "localhost" || location.hostname === "127.0.0.1";

// Logo for the time of year – same rules as SeasonLogo.kt in the Android app.
function seasonLogo(date = new Date()) {
  const y = date.getFullYear(), m = date.getMonth() + 1, d = date.getDate();
  const advent = new Date(y, 10, 27);
  advent.setDate(27 + (7 - advent.getDay()) % 7); // first Sunday on or after 27 November
  const day = new Date(y, m - 1, d);
  if (day >= advent || m === 1 && d <= 6) return "vianoce";
  const md = m * 100 + d;
  if (md < 321) return "zima";
  if (md < 621) return "jar";
  if (md < 923) return "leto";
  if (md < 1221) return "jesen";
  return "zima";
}
for (const img of document.querySelectorAll(".season-logo")) img.src = `icons/season/${seasonLogo()}.webp`;

const app = initializeApp({
  apiKey: "AIzaSyBX0YmxiWuFI3CB-kJcg7dDx0Lpl_4bwyw",
  authDomain: "libreta-sklad.firebaseapp.com",
  projectId: LOCAL ? "demo-libreta" : "libreta-sklad",
  storageBucket: "libreta-sklad.firebasestorage.app",
  messagingSenderId: "37346689865",
  appId: "1:37346689865:web:94cbb0f563ab7f1dbe1098",
});
const auth = getAuth(app);
// Offline cache: shifts started without signal show at once and sync later.
const db = initializeFirestore(app, { localCache: persistentLocalCache({ tabManager: persistentMultipleTabManager() }) });
if (LOCAL) {
  connectAuthEmulator(auth, "http://127.0.0.1:9099", { disableWarnings: true });
  connectFirestoreEmulator(db, "127.0.0.1", 8080);
}

const OVERDUE_MINUTES = 12 * 60;
const DRIVER_KEY = "libreta.driverId";
const $ = (id) => document.getElementById(id);

// ---------- time helpers (local "yyyy-MM-ddTHH:mm" strings, like the Android app) ----------

const pad = (n) => String(n).padStart(2, "0");
const dateKey = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
const timeKey = (d) => `${dateKey(d)}T${pad(d.getHours())}:${pad(d.getMinutes())}`;
const parseTime = (s) => (s ? new Date(`${s}:00`) : null);
const parseDate = (s) => new Date(`${s}T00:00:00`);
const hhmm = (d) => `${pad(d.getHours())}:${pad(d.getMinutes())}`;
const hm = (minutes) => `${Math.floor(minutes / 60)}:${pad(minutes % 60)}`;
const minutesBetween = (a, b) => Math.max(0, Math.round((b - a) / 60000));
const DAYS = ["ne", "po", "ut", "st", "št", "pi", "so"];
const MONTHS = ["január", "február", "marec", "apríl", "máj", "jún", "júl", "august", "september", "október", "november", "december"];
const day = (d) => `${DAYS[d.getDay()]} ${d.getDate()}.${d.getMonth() + 1}.`;
const count = (n, one, few, many) => `${n} ${n === 1 ? one : n >= 2 && n <= 4 ? few : many}`;

const ABSENCES = {
  VACATION: "Dovolenka", SICK: "PN", CARE: "OČR", COMP_OFF: "Náhradné voľno", UNPAID: "Neplatené voľno",
  DOCTOR: "Lekár", DOCTOR_FAMILY: "Lekár – sprevádzanie",
};
/** Doctor's visits: may be a few hours of one day; 7 days a year each (as Doctor in Models.kt). */
const BY_HOURS = new Set(["DOCTOR", "DOCTOR_FAMILY"]);
const DOCTOR_DAYS = 7;
const LONGER_VACATION = 25;
const STATUSES = { PENDING: "čaká na schválenie", REJECTED: "zamietnutá" };
// Absences entered by the owner have no status – they count like approved ones.
const approved = (a) => (a.status || "APPROVED") === "APPROVED";

/** Slovak days off – the same list as Payroll.kt in the Android app. */
function holidays(year) {
  const fixed = ["01-01", "01-06", "05-01", "05-08", "07-05", "08-29", "09-01", "09-15", "11-01", "11-17", "12-24", "12-25", "12-26"]
    .filter((md) => !(year >= 2025 && md === "09-01") && !(year >= 2026 && md === "11-17")
      && !(year === 2026 && (md === "05-08" || md === "09-15")));
  const easter = easterSunday(year);
  const shift = (days) => dateKey(new Date(easter.getFullYear(), easter.getMonth(), easter.getDate() + days));
  return new Set([...fixed.map((md) => `${year}-${md}`), shift(-2), shift(1)]);
}

function easterSunday(y) {
  const a = y % 19, b = Math.floor(y / 100), c = y % 100, d = Math.floor(b / 4), e = b % 4;
  const f = Math.floor((b + 8) / 25), g = Math.floor((b - f + 1) / 3), h = (19 * a + b - d - g + 15) % 30;
  const i = Math.floor(c / 4), k = c % 4, l = (32 + 2 * e + 2 * i - h - k) % 7, m = Math.floor((a + 11 * h + 22 * l) / 451);
  const month = Math.floor((h + l - 7 * m + 114) / 31), dayOfMonth = ((h + l - 7 * m + 114) % 31) + 1;
  return new Date(y, month - 1, dayOfMonth);
}

/** Working days (Mon–Fri, not a day off) from first to last (Date, inclusive). */
function workingDays(first, last) {
  let n = 0;
  for (const d = new Date(first); d <= last; d.setDate(d.getDate() + 1)) {
    const weekday = d.getDay();
    if (weekday !== 0 && weekday !== 6 && !holidays(d.getFullYear()).has(dateKey(d))) n++;
  }
  return n;
}

function workingDaysIn(absence, year, month) {
  return workingDaysBetween(absence, new Date(year, month, 1), new Date(year, month + 1, 0));
}

function workingDaysBetween(absence, first, last) {
  return workingDays(new Date(Math.max(parseDate(absence.from), first)), new Date(Math.min(parseDate(absence.to), last)));
}

/**
 * Vacation days left this year – the same as Vacation.kt: the owner's balance from the payslip (or 0 on 31 December),
 * plus the yearly entitlement for every new year, minus approved vacations after that date. null for workers on an agreement.
 */
function vacationLeft(year) {
  if (!driver || driver.type === "PART_TIME") return null;
  const start = vacationStart(year);
  const base = driver.vacationAsOf ? driver.vacationBalance ?? 0 : 0;
  const first = new Date(start.getFullYear(), start.getMonth(), start.getDate() + 1);
  const used = vacationAbsences.filter((a) => a.type === "VACATION" && approved(a))
    .reduce((sum, a) => sum + workingDaysBetween(a, first, new Date(year, 11, 31)), 0);
  let added = 0;
  for (let y = start.getFullYear() + 1; y <= year; y++) added += vacationEntitlement(y);
  return base + added - used;
}

/** 25 days from the year the employee turns 33 or when caring for a child, otherwise the base (as Driver.vacationEntitlement). */
function vacationEntitlement(year, d = driver) {
  const base = d?.vacationPerYear ?? 20;
  const longer = d?.caresForChild || (d?.birthYear != null && year - d.birthYear >= 33);
  return longer ? Math.max(base, LONGER_VACATION) : base;
}

/** Minutes of the contract's working day (úväzok / 5). */
const dailyMinutes = () => Math.round((driver?.weeklyHours ?? 40) * 60 / 5);

/** Minutes away: the hours of a doctor's visit, otherwise working days × the contract's day (from–to as Date). */
function absenceMinutes(a, first, last) {
  if (a.hours != null) return parseDate(a.from) >= first && parseDate(a.from) <= last ? Math.round(a.hours * 60) : 0;
  return workingDaysBetween(a, first, last) * dailyMinutes();
}

/** Doctor's minutes left this year for [type] (approved visits only). */
function doctorLeft(type, year, except = null) {
  const used = vacationAbsences.filter((a) => a.type === type && approved(a) && a.id !== except)
    .reduce((sum, a) => sum + absenceMinutes(a, new Date(year, 0, 1), new Date(year, 11, 31)), 0);
  return DOCTOR_DAYS * dailyMinutes() - used;
}

/** 630 -> "10,5" */
const hoursText = (minutes) => decimal(minutes / 60);

function vacationStart(year) {
  return driver?.vacationAsOf ? parseDate(driver.vacationAsOf) : new Date(year - 1, 11, 31);
}

/** Absences ending after this day are needed: the vacation balance and this year's doctor's visits. */
function absencesFrom(year) {
  const start = vacationStart(year);
  const yearStart = new Date(year - 1, 11, 31);
  return start < yearStart ? start : yearStart;
}

/** 4.5 -> "4,5" */
const decimal = (n) => String(Math.round(n * 100) / 100).replace(".", ",");

const shiftOf = (snap) => {
  const s = snap.data();
  const start = parseTime(s.start);
  const end = parseTime(s.end);
  const total = end ? minutesBetween(start, end) : 0;
  return {
    id: snap.id, start, end, note: s.note || "", vehicle: s.vehicle || "",
    kmStart: s.kmStart ?? null, kmEnd: s.kmEnd ?? null, addedLater: !!s.enteredAt,
    edited: s.origStart != null, raw: s,
    worked: end ? Math.max(0, total) : 0, night: typeof s.night === "boolean" ? s.night : null,
  };
};

// ---------- state ----------

let driverId = localStorage.getItem(DRIVER_KEY);
let driver = null;
let open = null;
let vehicles = [];
/** Worked minutes of today's finished shifts. */
let todaysMinutes = 0;
let viewMonth = new Date(new Date().getFullYear(), new Date().getMonth(), 1);
let monthShifts = [];
let monthAbsences = [];
let vacationAbsences = [];
let vacationFrom = null;
let unsubscribers = [];
let monthUnsubscribers = [];
let vacationUnsubscribe = null;
/** The work day's deliveries (all drivers share them) and the ones not delivered yet of any day. */
let dayDeliveries = [];
let unfinishedDeliveries = [];
/** Own deliveries delivered in the last UNDO_HOURS – a wrong tap can be taken back (the rules allow the same). */
let deliveredLately = [];
const UNDO_HOURS = 24;
let deliveriesDay = null;
let deliveriesDayUnsubscribe = null;
/** Drivers' last sent positions (locations/{driverId}); listened once this phone's link is recorded. */
let locations = [];
let locationsUnsubscribe = null;
/** Phone list for calling (contacts/{driverId}, contacts/owner) – only names and numbers. */
let contacts = [];
let contactsUnsubscribe = null;
let locating = false;
/** Bumped by stopListening, so a link write still on its way doesn't start a listener for a stopped screen. */
let locationsRun = 0;

const shiftsRef = () => collection(db, "drivers", driverId, "shifts");

// ---------- join ----------

function showJoin(message) {
  stopListening();
  stopOffice();
  $("office").hidden = true;
  $("main").hidden = true;
  $("join").hidden = false;
  const iOS = /iPhone|iPad|iPod/.test(navigator.userAgent) && !navigator.standalone;
  $("ios-hint").hidden = !iOS;
  setJoinStatus(message);
}

function setJoinStatus(text) {
  $("join-status").textContent = text || "";
  $("join-status").hidden = !text;
}

$("join-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const code = $("code").value.toUpperCase().replace(/[^A-Z0-9]/g, "");
  if (code.length !== 8) return setJoinStatus("Kód má 8 znakov – dostaneš ho od majiteľa.");
  const button = event.submitter;
  button.disabled = true;
  setJoinStatus("");
  try {
    if (!auth.currentUser) await signInAnonymously(auth);
    const codeDoc = await getDoc(doc(db, "joinCodes", code));
    if (!codeDoc.exists()) throw new Error("Neplatný kód");
    const id = codeDoc.data().driverId;
    // The code proves the driver: it takes the record over from an old phone (e.g. after Safari lost the sign-in).
    await updateDoc(doc(db, "drivers", id), { uid: auth.currentUser.uid, linkCode: code });
    driverId = id;
    localStorage.setItem(DRIVER_KEY, id);
    showMain();
  } catch (e) {
    setJoinStatus(e.message === "Neplatný kód" ? e.message
      : "Nepodarilo sa pripojiť. Si pripojený na internet?");
  } finally {
    button.disabled = false;
  }
});

// ---------- main screen ----------

function stopListening() {
  [...unsubscribers, ...monthUnsubscribers, vacationUnsubscribe, deliveriesDayUnsubscribe, locationsUnsubscribe, contactsUnsubscribe]
    .filter(Boolean).forEach((u) => u());
  locationsUnsubscribe = null;
  contactsUnsubscribe = null;
  locations = [];
  contacts = [];
  locationsRun++;
  unsubscribers = [];
  monthUnsubscribers = [];
  vacationUnsubscribe = null;
  vacationFrom = null;
  deliveriesDayUnsubscribe = null;
  deliveriesDay = null;
  deliveredLately = [];
}

/** Absences after the date the vacation balance counts from; listens again when the owner changes that date. */
function listenVacation() {
  const from = dateKey(absencesFrom(new Date().getFullYear()));
  if (from === vacationFrom) return;
  vacationUnsubscribe?.();
  vacationFrom = from;
  vacationUnsubscribe = onSnapshot(query(collection(db, "drivers", driverId, "absences"), where("to", ">", from)), (snap) => {
    vacationAbsences = snap.docs.map((d) => ({ id: d.id, ...d.data() }));
    render();
  });
}

function showMain() {
  stopOffice();
  $("office").hidden = true;
  $("join").hidden = true;
  $("main").hidden = false;
  stopListening();
  unsubscribers.push(onSnapshot(doc(db, "drivers", driverId), (snap) => {
    if (!snap.exists()) return unlinked();
    driver = snap.data();
    $("driver-name").textContent = driver.name || "Libreta";
    listenLocations();
    listenVacation();
    render();
    if (!driver.phone && !sessionStorage.getItem("askedPhone")) {
      sessionStorage.setItem("askedPhone", "1");
      showProfile();
    }
  }, accessDenied));
  unsubscribers.push(onSnapshot(query(shiftsRef(), where("end", "==", null)), (snap) => {
    const shifts = snap.docs.map(shiftOf).sort((a, b) => b.start - a.start);
    open = shifts[0] || null;
    render();
  }));
  unsubscribers.push(onSnapshot(query(shiftsRef(), where("start", ">=", `${dateKey(new Date())}T00:00`)), (snap) => {
    todaysMinutes = snap.docs.map(shiftOf).filter((s) => s.end && dateKey(s.start) === dateKey(new Date()))
      .reduce((sum, s) => sum + s.worked, 0);
    render();
  }));
  unsubscribers.push(listenToDeliveries(query(collection(db, "deliveries"), where("status", "in", ["OPEN", "IN_PROGRESS"])), (list) => {
    unfinishedDeliveries = list;
    renderDeliveries();
  }));
  unsubscribers.push(listenToDeliveries(query(collection(db, "deliveries"), where("doneAt", ">", new Date(Date.now() - UNDO_HOURS * 3600000)), orderBy("doneAt", "desc")), (list) => {
    deliveredLately = list.filter((d) => d.status === "DONE" && d.driverId === driverId);
    renderDeliveries();
  }));
  unsubscribers.push(onSnapshot(collection(db, "vehicles"), (snap) => {
    vehicles = snap.docs.map((d) => d.data()).filter((v) => v.active !== false).sort((a, b) => a.plate.localeCompare(b.plate));
  }));
  showMonth(viewMonth);
}

/**
 * The driver record was refused. Right after signing in this can be a passing glitch, so ask the server first:
 * still linked -> listen again (at most 3 times), really unlinked -> back to the code screen.
 */
let restarts = 0;
function accessDenied(error) {
  stopListening();
  setTimeout(async () => {
    try {
      const snap = await getDocFromServer(doc(db, "drivers", driverId));
      if (snap.exists() && snap.data().uid === auth.currentUser?.uid && restarts++ < 3) return showMain();
      if (snap.exists() && snap.data().uid === auth.currentUser?.uid) return showError(error);
    } catch (e) {
      if (e.code !== "permission-denied") return showError(e);
    }
    unlinked();
  }, 1500);
}

function unlinked() {
  localStorage.removeItem(DRIVER_KEY);
  driverId = null;
  signOut(auth).finally(() => showJoin("Tento telefón bol odpojený. Zadaj znova kód od majiteľa."));
}

function render() {
  if (!driver) return;
  listenDeliveries();
  renderDeliveries();
  renderLocations();
  const button = $("shift-button");
  const now = new Date();
  const left = vacationLeft(now.getFullYear());
  const waiting = vacationAbsences.filter((a) => a.status === "PENDING" && a.type === "VACATION").reduce((sum, a) => sum + workingDays(parseDate(a.from), parseDate(a.to)), 0);
  $("vacation-button").hidden = left == null || driver.active === false;
  $("add-shift-button").hidden = driver.active === false;
  $("vacation-left").textContent = left == null ? ""
    : `Dovolenka: zostáva ${decimal(left)} d${waiting ? ` · čaká ${waiting} d` : ""}`
      + ` · lekár ${hoursText(doctorLeft("DOCTOR", now.getFullYear()))} h`;
  $("overdue").hidden = !(open && minutesBetween(open.start, now) >= OVERDUE_MINUTES);
  if (open) {
    $("status").textContent = `Na smene ${hm(minutesBetween(open.start, now))} h`
      + (open.night === true ? " · nočná" : open.night === false ? " · denná" : "");
    const today = dateKey(open.start) === dateKey(now);
    $("since").textContent = `od ${today ? "" : `${open.start.getDate()}.${open.start.getMonth() + 1}. `}${hhmm(open.start)}`
      + (open.vehicle ? ` · ${open.vehicle}` : "");
    button.textContent = "■  Ukončiť smenu";
    button.className = "shift-button stop";
    button.disabled = false;
  } else if (driver.active === false) {
    $("status").textContent = "Účet je neaktívny";
    $("since").textContent = "Ozvi sa majiteľovi.";
    button.textContent = "▶  Začať smenu";
    button.className = "shift-button start";
    button.disabled = true;
  } else {
    $("status").textContent = "Nie si na smene";
    $("since").textContent = todaysMinutes ? `Dnes odpracované ${hm(todaysMinutes)} h` : "";
    button.textContent = "▶  Začať smenu";
    button.className = "shift-button start";
    button.disabled = false;
  }
}

setInterval(render, 30000);

$("shift-button").addEventListener("click", () => (open ? endShift() : startShift()));

/** Day or night shift – nothing pre-selected, the driver has to choose (like the Android app). */
const shiftTypeChoice = (night = null) =>
  `<span class="choices-title">Aká je to smena?</span><div class="choices">`
  + [["day", "☀ Denná", false], ["night", "🌙 Nočná", true]]
    .map(([value, label, isNight]) => `<label class="choice"><input type="radio" name="type" value="${value}" ${night === isNight ? "checked" : ""}>${label}</label>`)
    .join("")
  + `</div>`;

const chosenNight = (data) => (data.get("type") === "night" ? true : data.get("type") === "day" ? false : null);

async function startShift() {
  const choices = [...vehicles.map((v) => v.plate + (v.name ? ` · ${v.name}` : "")), "Bez vozidla"];
  const result = await dialog({
    title: "Začať smenu",
    body: shiftTypeChoice()
      + (vehicles.length
        ? `<span class="choices-title">Ktorým vozidlom ideš?</span><div class="choices">${choices.map((c, i) => `<label class="choice"><input type="radio" name="vehicle" value="${i}" ${i === 0 ? "checked" : ""}>${escape(c)}</label>`).join("")}</div>
        <label class="field"><span>Stav tachometra (km) – nepovinné</span><input name="km" inputmode="numeric" pattern="[0-9]*"></label>`
        : ""),
    ok: "Začať smenu",
    validate: (data) => (chosenNight(data) == null ? "Vyber, či je to denná alebo nočná smena." : null),
  });
  if (!result) return;
  const vehicle = vehicles[Number(result.get("vehicle"))]?.plate || "";
  const kmStart = toInt(result.get("km"));
  const now = new Date();
  // Stored under its start, so a driver may have several shifts a day (older versions used the date).
  setDoc(doc(shiftsRef(), timeKey(now)), {
    start: timeKey(now), end: null, breakMin: 0, note: "", vehicle, kmStart, night: chosenNight(result), startLoggedAt: serverTimestamp(),
  }).catch(showError);
}

async function endShift() {
  const shift = open;
  const now = new Date();
  const overdue = minutesBetween(shift.start, now) >= OVERDUE_MINUTES;
  const canEdit = driver.active !== false;
  const result = await dialog({
    title: "Ukončiť smenu",
    message: `${hhmm(shift.start)} – ${hhmm(now)} · ${hm(minutesBetween(shift.start, now))} h`,
    body: (canEdit ? `<label class="check"><input type="checkbox" name="earlier" ${overdue ? "checked" : ""}>Skončil som skôr – zadám skutočný čas</label>` : "")
      + (shift.vehicle ? `<label class="field"><span>Km na konci${shift.kmStart != null ? ` (začiatok ${shift.kmStart})` : ""}</span><input name="km" inputmode="numeric" pattern="[0-9]*"></label>` : ""),
    ok: "Ukončiť",
    validate: (data) => {
      const km = toInt(data.get("km"));
      if (km != null && shift.kmStart != null && km < shift.kmStart) return `Km na konci sú menej ako na začiatku (${shift.kmStart}).`;
      return null;
    },
  });
  if (!result) return;
  const km = toInt(result.get("km"));
  if (result.get("earlier")) return editTimes(shift, km);
  const update = { end: timeKey(new Date()), endLoggedAt: serverTimestamp() };
  if (km != null) update.kmEnd = km;
  updateDoc(doc(shiftsRef(), shift.id), update).catch(showError);
}

// ---------- correcting the times ----------

/**
 * The driver corrects the times of an own shift, typically one they forgot to end – like showEditTimesDialog and
 * Repo.editShiftTimes in the Android app: the original times stay in origStart/origEnd for the owner.
 * End before start = next day. [kmEnd]: already entered when ending a running shift.
 * Ticking "Vymazať" deletes the shift instead (after a confirmation).
 */
async function editTimes(shift, kmEnd = null) {
  const build = (data) => {
    const date = String(data.get("date") || "");
    const start = parseTime(`${date}T${data.get("start")}`);
    if (!date || !start || isNaN(start)) return null;
    if (!data.get("end")) return { start, end: null };
    const end = parseTime(`${date}T${data.get("end")}`);
    if (isNaN(end)) return null;
    if (end < start) end.setDate(end.getDate() + 1);
    return { start, end };
  };
  const asksKm = !shift.end && !!shift.vehicle;
  const result = await dialog({
    title: "Upraviť smenu",
    message: "Majiteľ uvidí, že si čas zmenil, aj pôvodný čas. Koniec skôr ako začiatok znamená nasledujúci deň."
      + (shift.end ? "" : " Ak smena ešte prebieha, nechaj „Do“ prázdne."),
    body: `<label class="field"><span>Deň začiatku</span><input name="date" type="date" required max="${dateKey(new Date())}" value="${dateKey(shift.start)}"></label>
      <div class="field-row">
        <label class="field"><span>Od</span><input name="start" type="time" required value="${hhmm(shift.start)}"></label>
        <label class="field"><span>Do</span><input name="end" type="time" ${shift.end ? "required" : ""} value="${shift.end ? hhmm(shift.end) : ""}"></label>
      </div>`
      + (asksKm ? `<label class="field"><span>Km na konci${shift.kmStart != null ? ` (začiatok ${shift.kmStart})` : ""}</span><input name="km" inputmode="numeric" pattern="[0-9]*" value="${kmEnd ?? ""}"></label>` : "")
      + `<div class="choices"><label class="choice"><input type="checkbox" name="delete" value="1">🗑 Vymazať celú smenu</label></div>`,
    ok: "Uložiť",
    validate: (data) => {
      if (data.get("delete")) return null;
      const s = build(data);
      if (!s || (shift.end && !s.end)) return "Vyplň deň a časy.";
      if (s.start > new Date() || (s.end && s.end > new Date())) return "Čas smeny nemôže byť v budúcnosti.";
      if (s.end && minutesBetween(s.start, s.end) <= 0) return "Skontroluj časy – odpracovaný čas musí byť väčší ako 0.";
      const km = toInt(data.get("km"));
      if (s.end && km != null && shift.kmStart != null && km < shift.kmStart) return `Km na konci sú menej ako na začiatku (${shift.kmStart}).`;
      return null;
    },
  });
  if (!result) return;
  if (result.get("delete")) return deleteShift(shift);
  const s = build(result);
  if (timeKey(s.start) === shift.raw.start && (s.end ? timeKey(s.end) : null) === (shift.raw.end ?? null)) return;
  if (!(await noOverlap(s, shift.id))) return;
  const update = {
    start: timeKey(s.start), end: s.end ? timeKey(s.end) : null,
    origStart: shift.edited ? shift.raw.origStart : shift.raw.start,
    origEnd: (shift.edited ? shift.raw.origEnd : shift.raw.end) ?? null,
    editedAt: serverTimestamp(),
  };
  const km = toInt(result.get("km"));
  if (asksKm && s.end && km != null) update.kmEnd = km;
  updateDoc(doc(shiftsRef(), shift.id), update)
    .catch(() => showError(new Error("Zmenu sa nepodarilo uložiť – mesiac je možno už uzavretý. Ozvi sa majiteľovi.")));
}

/** Like Repo.deleteOwnShift in the Android app; the rules refuse it in a closed month. */
async function deleteShift(shift) {
  const ok = await dialog({
    title: "Vymazať smenu?",
    message: `${day(shift.start)} ${hhmm(shift.start)} – ${shift.end ? hhmm(shift.end) : "prebieha"}. Smena sa nezaráta do odpracovaných hodín a nedá sa vrátiť späť.`,
    ok: "Vymazať",
  });
  if (!ok) return;
  deleteDoc(doc(shiftsRef(), shift.id))
    .catch(() => showError(new Error("Smenu sa nepodarilo vymazať – mesiac je možno už uzavretý. Ozvi sa majiteľovi.")));
}

/** False (and says why) when the times overlap another shift than [exceptId] or it can't be checked. */
async function noOverlap(s, exceptId = null) {
  const end = s.end || new Date();
  try {
    // A shift started up to a day earlier may still run into this one (e.g. a night shift).
    const from = new Date(s.start);
    from.setDate(from.getDate() - 1);
    const snap = await getDocs(query(shiftsRef(), where("start", ">=", timeKey(from)), where("start", "<", timeKey(end))));
    const clash = snap.docs.map(shiftOf).find((o) => o.id !== exceptId && o.start < end && (o.end || new Date()) > s.start);
    if (!clash) return true;
    dialog({
      title: "Smena sa prekrýva",
      message: `Prekrýva sa so smenou ${day(clash.start)} ${hhmm(clash.start)} – ${clash.end ? hhmm(clash.end) : "…"}. Ak má zlý čas, oprav najprv tú.`,
    });
  } catch {
    showError(new Error("Nepodarilo sa overiť tvoje smeny. Si pripojený na internet?"));
  }
  return false;
}

// ---------- forgotten past shift ----------

$("add-shift-button").addEventListener("click", addPastShift);

/**
 * A past shift the driver forgot to start – like Repo.addPastShift in the Android app: stored under its start,
 * refused if it overlaps another shift, marked with enteredAt so the owner sees it was added afterwards.
 * End before start = next day.
 */
async function addPastShift() {
  const yesterday = new Date();
  yesterday.setDate(yesterday.getDate() - 1);
  const build = (data) => {
    const date = String(data.get("date") || "");
    const start = parseTime(`${date}T${data.get("start")}`);
    const end = parseTime(`${date}T${data.get("end")}`);
    if (!date || !start || !end || isNaN(start) || isNaN(end)) return null;
    if (end <= start) end.setDate(end.getDate() + 1);
    return { start, end };
  };
  const plates = vehicles.map((v) => v.plate);
  const result = await dialog({
    title: "Doplniť smenu",
    message: "Smena, ktorú si zabudol začať v aplikácii. Majiteľ uvidí, že je doplnená dodatočne.",
    body: `<label class="field"><span>Deň</span><input name="date" type="date" required max="${dateKey(new Date())}" value="${dateKey(yesterday)}"></label>
      <div class="field-row">
        <label class="field"><span>Od</span><input name="start" type="time" required value="06:00"></label>
        <label class="field"><span>Do</span><input name="end" type="time" required value="14:00"></label>
      </div>` + shiftTypeChoice()
      + (plates.length ? `<label class="field"><span>Vozidlo</span><select name="vehicle"><option value="">Bez vozidla</option>${plates.map((p) => `<option>${escape(p)}</option>`).join("")}</select></label>
      <div class="field-row">
        <label class="field"><span>Km začiatok</span><input name="kmStart" inputmode="numeric" pattern="[0-9]*"></label>
        <label class="field"><span>Km koniec</span><input name="kmEnd" inputmode="numeric" pattern="[0-9]*"></label>
      </div>` : "")
      + `<label class="field"><span>Poznámka (napr. trasa)</span><input name="note" maxlength="200"></label>`,
    ok: "Uložiť",
    validate: (data) => {
      const s = build(data);
      if (!s) return "Vyplň deň a časy.";
      if (chosenNight(data) == null) return "Vyber, či to bola denná alebo nočná smena.";
      if (dateKey(s.start) > dateKey(new Date())) return "Smenu v budúcnosti nemôžeš doplniť.";
      if (s.end > new Date()) return "Smena ešte neskončila – dnešnú začni tlačidlom Začať smenu.";
      if (minutesBetween(s.start, s.end) <= 0) return "Skontroluj časy – odpracovaný čas musí byť väčší ako 0.";
      const kmStart = toInt(data.get("kmStart")), kmEnd = toInt(data.get("kmEnd"));
      if (kmStart != null && kmEnd != null && kmEnd < kmStart) return "Km na konci sú menej ako na začiatku.";
      return null;
    },
  });
  if (!result) return;
  const s = build(result);
  if (!(await noOverlap(s))) return;
  setDoc(doc(shiftsRef(), timeKey(s.start)), {
    start: timeKey(s.start), end: timeKey(s.end), breakMin: 0, note: String(result.get("note") || "").trim().slice(0, 200),
    vehicle: String(result.get("vehicle") || ""), kmStart: toInt(result.get("kmStart")), kmEnd: toInt(result.get("kmEnd")),
    night: chosenNight(result), enteredAt: serverTimestamp(),
  }).catch(() => showError(new Error("Smenu sa nepodarilo uložiť – mesiac je možno už uzavretý. Ozvi sa majiteľovi.")));
}

// ---------- deliveries ----------

const deliveryOf = (snap) => ({ id: snap.id, ...snap.data() });

/** Deliveries belong to the day of the running shift – a night shift goes on past midnight. */
const workDay = () => dateKey(open ? open.start : new Date());

/**
 * Listens to deliveries. The rules show them only to a linked phone, and a new one records its link (listenLocations) at
 * the same moment – so a refusal is retried for a while. Returns the unsubscribe function.
 */
function listenToDeliveries(q, onList) {
  let unsubscribe = null, timer = null, retries = 0;
  const listen = () => {
    unsubscribe = onSnapshot(q, (snap) => onList(snap.docs.map(deliveryOf)), (e) => {
      console.warn("deliveries", e);
      if (e.code === "permission-denied" && retries++ < 5) timer = setTimeout(listen, 2000);
    });
  };
  listen();
  return () => { clearTimeout(timer); unsubscribe(); };
}

/** Listens to the work day's list; again when the day changes (a shift started, midnight passed). */
function listenDeliveries() {
  const key = workDay();
  if (key === deliveriesDay) return;
  deliveriesDayUnsubscribe?.();
  deliveriesDay = key;
  dayDeliveries = [];
  deliveriesDayUnsubscribe = listenToDeliveries(query(collection(db, "deliveries"), where("date", "==", key)), (list) => {
    dayDeliveries = list;
    renderDeliveries();
  });
}

const tsTime = (ts) => (ts?.toDate ? hhmm(ts.toDate()) : "");

function deliveryStatus(d) {
  if (d.status === "IN_PROGRESS" && d.date > dateKey(new Date())) return `📅 naplánovaná – ${d.driverName || ""}`;
  if (d.status === "IN_PROGRESS") {
    // Given to the driver before its day: that time says nothing about the run.
    const sameDay = d.takenAt?.toDate && dateKey(d.takenAt.toDate()) >= d.date;
    return `🚚 vezie ${d.driverName || ""}${sameDay ? ` od ${tsTime(d.takenAt)}` : ""}`;
  }
  if (d.status === "DONE") return `✅ doručil ${d.driverName || ""} ${tsTime(d.doneAt)}`.trim();
  return "voľná";
}

const RANK = { OPEN: 1, IN_PROGRESS: 2, DONE: 3 };

/** The work day's list plus deliveries left over from earlier days; mine on the way first, delivered last. */
function visibleDeliveries() {
  const key = workDay();
  const all = new Map(dayDeliveries.map((d) => [d.id, d]));
  unfinishedDeliveries.filter((d) => d.date < key).forEach((d) => all.set(d.id, d));
  const rank = (d) => (d.status === "IN_PROGRESS" && d.driverId === driverId ? 0 : RANK[d.status] || 1);
  return [...all.values()].sort((a, b) => rank(a) - rank(b) || a.date.localeCompare(b.date) || (a.order || 0) - (b.order || 0));
}

/** The driver's own deliveries planned for the days after the work day. */
const plannedDeliveries = () => unfinishedDeliveries
  .filter((d) => d.date > workDay() && d.driverId === driverId)
  .sort((a, b) => a.date.localeCompare(b.date) || (a.order || 0) - (b.order || 0));

function renderDeliveries() {
  if (!driver) return;
  // Only own deliveries and the free ones to take – not other drivers' ones (like the Android app).
  const all = visibleDeliveries().filter((d) => d.status === "OPEN" || d.driverId === driverId);
  // Delivered ones drop out of the driver's list (the owner still sees them); the count above keeps them.
  const planned = plannedDeliveries();
  const list = [...all.filter((d) => d.status !== "DONE"), ...planned];
  const key = workDay();
  $("deliveries-day").textContent = key === dateKey(new Date()) ? "" : `· ${day(parseDate(key))}`;
  const n = (s) => all.filter((d) => d.status === s).length;
  $("deliveries-counts").textContent = [
    n("OPEN") && `voľné ${n("OPEN")}`, n("IN_PROGRESS") && `vezú sa ${n("IN_PROGRESS")}`, n("DONE") && `doručené ${n("DONE")}`,
    planned.length && `naplánované ${planned.length}`,
  ].filter(Boolean).join(" · ");
  const active = driver.active !== false;
  $("delivery-list").innerHTML = list.map((d) => {
    const ahead = d.date > key;
    const mine = d.driverId === driverId && d.status === "IN_PROGRESS" && !ahead;
    const sub = [d.date !== key ? `${ahead ? "📅 na" : "z"} ${day(parseDate(d.date))}` : null, d.place, d.note, d.phone ? `📞 ${d.phone}` : null, deliveryStatus(d)].filter(Boolean).join(" · ");
    const button = d.status === "OPEN" && active ? `<button class="small-button" data-take="${escape(d.id)}">Beriem</button>`
      : mine ? `<button class="small-button done-button" data-done="${escape(d.id)}">Doručené</button>` : "";
    const cls = ["delivery", d.status === "DONE" ? "done" : "", mine ? "mine" : ""].filter(Boolean).join(" ");
    return `<li class="${cls}" data-delivery="${escape(d.id)}"><div class="text-col"><div class="title">${escape(d.title || "")}</div>`
      + `<div class="sub">${escape(sub)}</div></div>${button}</li>`;
  }).join("");
  $("delivery-list").hidden = !list.length;
  $("deliveries-empty").textContent = all.length ? "Všetko je doručené 👍" : "Zatiaľ žiadne zásielky – majiteľ ich zadá pred smenou.";
  $("deliveries-empty").hidden = list.length > 0;
  $("delivered-button").hidden = !deliveredLately.length || !active;
  $("delivered-button").textContent = `Omylom doručená? Vrátiť späť (${deliveredLately.length})`;
}

$("delivered-button").addEventListener("click", undoDelivered);

/** Like showDelivered in the Android app: the chosen delivery is on the way again. */
async function undoDelivered() {
  const result = await dialog({
    title: "Vrátiť medzi nedoručené",
    message: "Vyber zásielku, ktorú si omylom označil ako doručenú.",
    body: `<div class="choices">${deliveredLately.map((d) => `<label class="choice"><input type="radio" name="id" value="${escape(d.id)}">`
      + `${escape([d.title, d.place, deliveryStatus(d)].filter(Boolean).join(" · "))}</label>`).join("")}</div>`,
    ok: "Vrátiť",
    validate: (data) => (data.get("id") ? null : "Vyber zásielku."),
  });
  if (!result) return;
  updateDoc(doc(db, "deliveries", String(result.get("id"))), { status: "IN_PROGRESS", doneAt: null })
    .catch(() => showError(new Error("Zásielku sa nepodarilo vrátiť. Ozvi sa majiteľovi.")));
}

$("delivery-list").addEventListener("click", (e) => {
  const find = (id) => [...visibleDeliveries(), ...plannedDeliveries()].find((d) => d.id === id);
  const take = e.target.closest("[data-take]");
  const done = e.target.closest("[data-done]");
  const row = e.target.closest("[data-delivery]");
  if (take) takeDelivery(find(take.dataset.take));
  else if (done) finishDelivery(find(done.dataset.done));
  else if (row) deliveryDetail(find(row.dataset.delivery));
});

/** A transaction, so two drivers tapping at once can't both get it. */
async function takeDelivery(d) {
  if (!d || !driver) return;
  const ref = doc(db, "deliveries", d.id);
  try {
    const problem = await runTransaction(db, async (t) => {
      const snap = await t.get(ref);
      if (!snap.exists()) return "Zásielku medzitým majiteľ odstránil.";
      const current = snap.data();
      if (current.status !== "OPEN") return current.driverId === driverId ? null : `Túto zásielku už vzal ${current.driverName || "iný vodič"}.`;
      t.update(ref, { status: "IN_PROGRESS", driverId, driverName: driver.name, takenAt: serverTimestamp() });
      return null;
    });
    if (problem) dialog({ title: "Zásielka je obsadená", message: problem });
  } catch (e) {
    console.warn(e);
    // Another driver got it a moment earlier: the server refuses the write (no retry) – say who has it.
    const current = await getDocFromServer(ref).then((s) => s.data()).catch(() => null);
    if (current && current.status !== "OPEN" && current.driverId !== driverId) {
      dialog({ title: "Zásielka je obsadená", message: `Túto zásielku už vzal ${current.driverName || "iný vodič"}.` });
    } else {
      dialog({ title: "Nepodarilo sa", message: "Zásielku sa nepodarilo vziať. Si pripojený na internet?" });
    }
  }
}

async function finishDelivery(d) {
  if (!d) return;
  const ok = await dialog({ title: "Doručené?", message: [d.title, d.place].filter(Boolean).join("\n"), ok: "Áno, doručené" });
  if (ok) updateDoc(doc(db, "deliveries", d.id), { status: "DONE", doneAt: serverTimestamp() }).catch(showError);
}

/** Opens the place in Apple Maps on an iPhone, Google Maps elsewhere. */
function navigate(place) {
  const q = encodeURIComponent(place);
  const iOS = /iPhone|iPad|iPod/.test(navigator.userAgent);
  window.open(iOS ? `https://maps.apple.com/?q=${q}` : `https://www.google.com/maps/search/?api=1&query=${q}`, "_blank");
}

async function deliveryDetail(d) {
  if (!d) return;
  const mine = d.driverId === driverId && d.status === "IN_PROGRESS";
  const canTake = d.status === "OPEN" && driver?.active !== false;
  const choices = [
    d.place ? ["navigate", `📍 Navigovať – ${d.place}`] : null,
    d.phone ? ["call", `📞 Zavolať – ${d.phone}`] : null,
    canTake ? ["take", "Beriem"] : null,
    mine ? ["done", "Doručené"] : null,
    mine ? ["release", "Vrátiť – neveziem"] : null,
  ].filter(Boolean);
  const result = await dialog({
    title: d.title || "Zásielka",
    message: [d.note, d.date !== workDay() ? `Zásielka ${d.date > workDay() ? "na" : "z"} ${day(parseDate(d.date))}` : null, deliveryStatus(d)].filter(Boolean).join("\n"),
    body: choices.length ? `<div class="choices">${choices.map(([v, label], i) => `<label class="choice"><input type="radio" name="action" value="${v}" ${i === 0 ? "checked" : ""}>${escape(label)}</label>`).join("")}</div>` : "",
    ok: choices.length ? "Potvrdiť" : "Zavrieť",
  });
  const action = result?.get("action");
  if (action === "navigate") navigate(d.lat != null && d.lng != null ? `${d.lat},${d.lng}` : d.place);
  else if (action === "call") window.location.href = `tel:${d.phone.replace(/[^+\d]/g, "")}`;
  else if (action === "take") takeDelivery(d);
  else if (action === "done") finishDelivery(d);
  else if (action === "release") {
    updateDoc(doc(db, "deliveries", d.id), { status: "OPEN", driverId: null, driverName: null, takenAt: null }).catch(showError);
  }
}

// ---------- drivers' locations ----------

const SHOWN_HOURS = 8;

/** Records which driver this phone is (links/{uid}) – the rules show the locations only then – and listens to them. */
async function listenLocations() {
  const uid = auth.currentUser?.uid;
  if (!uid || locationsUnsubscribe) return;
  locationsUnsubscribe = () => {}; // claimed, so a second call doesn't start another listener
  const run = locationsRun;
  try {
    await setDoc(doc(db, "links", uid), { driverId });
  } catch (e) {
    console.warn(e);
    if (run !== locationsRun) return;
    locationsUnsubscribe = null;
    $("locations-empty").textContent = "Polohy sa nepodarilo načítať. Si pripojený na internet?";
    $("locations-empty").hidden = false;
    return;
  }
  if (run !== locationsRun || !driverId) return;
  locationsUnsubscribe = onSnapshot(collection(db, "locations"), (snap) => {
    locations = snap.docs.map((d) => {
      const at = d.data({ serverTimestamps: "estimate" }).at;
      return { id: d.id, ...d.data(), at: at?.toDate ? at.toDate() : null };
    });
    renderLocations();
  }, (e) => console.warn("locations", e));
  contactsUnsubscribe = onSnapshot(collection(db, "contacts"), (snap) => {
    contacts = snap.docs.map((d) => ({ id: d.id, ...d.data() }));
    // Fills in the own number for drivers who saved it before the phone list existed.
    const phone = (driver?.phone || "").trim();
    if (driver && driver.active !== false && phone && !contacts.some((c) => c.id === driverId && c.phone === phone && c.name === driver.name)) {
      setDoc(doc(db, "contacts", driverId), { name: driver.name, phone }).catch((e) => console.warn("contact", e));
    }
    renderLocations();
  }, (e) => console.warn("contacts", e));
}

/** "pred 5 min (14:05) · ±20 m" */
function locationAge(l, now = new Date()) {
  if (!l.at) return "odosiela sa…";
  const minutes = minutesBetween(l.at, now);
  const ago = minutes < 1 ? "práve teraz" : minutes < 60 ? `pred ${minutes} min` : `pred ${hm(minutes)} h`;
  const time = dateKey(l.at) === dateKey(now) ? hhmm(l.at) : `${day(l.at)} ${hhmm(l.at)}`;
  return `${ago} (${time}) · ±${Math.round(l.accuracy || 0)} m`;
}

function renderLocations() {
  if (!driver) return;
  const now = new Date();
  const fresh = locations.filter((l) => !l.at || now - l.at < SHOWN_HOURS * 3600000);
  const mine = fresh.find((l) => l.id === driverId);
  // The boss first, then who sent a position (newest first), then the rest by name.
  const ids = new Set([...fresh.map((l) => l.id), ...contacts.map((c) => c.id)]);
  ids.delete(driverId);
  const others = [...ids].map((id) => {
    const l = fresh.find((x) => x.id === id) || null;
    const c = contacts.find((x) => x.id === id);
    return { id, name: c?.name || l?.name || "", phone: (c?.phone || "").trim(), location: l, owner: id === "owner" };
  }).sort((a, b) => (b.owner - a.owner) || (!a.location - !b.location)
    || ((b.location?.at || now) - (a.location?.at || now)) || a.name.localeCompare(b.name, "sk"));
  $("location-list").innerHTML = others.map((p) => {
    const sub = [p.location ? locationAge(p.location, now) : p.owner ? null : "poloha neposlaná", p.phone || null].filter(Boolean);
    return `<li class="location" data-location="${escape(p.id)}"><div class="text-col">`
      + `<div class="title">${p.owner ? "👔 " : ""}${escape(p.name || (p.owner ? "Šéf" : ""))}</div>`
      + `<div class="sub">${sub.map(escape).join("<br>")}</div></div>`
      + (p.location ? `<button class="small-button" data-map="${escape(p.id)}">Mapa</button>` : "")
      + (p.phone ? `<a class="small-button call-button" href="tel:${escape(p.phone.replace(/[^0-9+]/g, ""))}">Zavolať</a>` : "")
      + `</li>`;
  }).join("");
  $("location-list").hidden = !others.length;
  $("locations-empty").textContent = `Ostatní vodiči za posledných ${SHOWN_HOURS} hodín neposlali polohu ani nemajú zadané číslo.`;
  $("locations-empty").hidden = others.length > 0;
  $("own-location").textContent = locating ? "Zisťujem polohu… (vonku to ide rýchlejšie)"
    : mine ? `Tvoja poloha: ${locationAge(mine, now)} – vidia ju ostatní vodiči a šéf.`
      : `Polohu pošleš len keď ťukneš – appka ťa nesleduje. Vidia ju ostatní vodiči a šéf ${SHOWN_HOURS} hodín.`;
  const button = $("send-location");
  button.textContent = locating ? "Zisťujem polohu…" : mine ? "📍  Poslať polohu znova" : "📍  Poslať moju polohu";
  button.disabled = locating || driver.active === false;
  $("delete-location").hidden = !mine || locating;
  renderMap();
}

/** Opens the position in Apple Maps on an iPhone, Google Maps elsewhere. */
function showOnMap(l) {
  const point = `${l.lat},${l.lng}`;
  const iOS = /iPhone|iPad|iPod/.test(navigator.userAgent);
  window.open(iOS ? `https://maps.apple.com/?ll=${point}&q=${encodeURIComponent(l.name || "Vodič")}`
    : `https://www.google.com/maps/search/?api=1&query=${point}`, "_blank");
}

$("location-list").addEventListener("click", (e) => {
  if (e.target.closest("a[href^='tel:']")) return; // the link dials on its own
  const row = e.target.closest("[data-location]");
  const l = row && locations.find((x) => x.id === row.dataset.location);
  if (l) return showOnMap(l);
  const phone = row && contacts.find((x) => x.id === row.dataset.location)?.phone;
  if (phone) location.href = `tel:${phone.replace(/[^0-9+]/g, "")}`;
});

$("send-location").addEventListener("click", () => {
  if (!driver || locating) return;
  if (!navigator.geolocation) return dialog({ title: "Poloha", message: "Tento prehliadač nevie zistiť polohu." });
  locating = true;
  renderLocations();
  navigator.geolocation.getCurrentPosition((pos) => {
    locating = false;
    const { latitude: lat, longitude: lng, accuracy } = pos.coords;
    setDoc(doc(db, "locations", driverId), { name: driver.name, lat, lng, accuracy: accuracy ?? 0, at: serverTimestamp() })
      .catch(showError);
    renderLocations();
  }, (error) => {
    locating = false;
    renderLocations();
    dialog({
      title: "Polohu sa nepodarilo zistiť",
      message: error.code === error.PERMISSION_DENIED
        ? "Povoľ polohu: Nastavenia → Súkromie a bezpečnosť → Polohové služby → Safari (alebo Libreta) → Pri používaní aplikácie."
        : "Skús to znova, najlepšie vonku.",
    });
  }, { enableHighAccuracy: true, timeout: 30000, maximumAge: 60000 });
});

// ---------- map of all drivers (Leaflet + OpenStreetMap, no API key) ----------

let map = null;
let mapLayer = null;
let mapFitted = false;

$("show-map").addEventListener("click", () => {
  $("map-screen").hidden = false;
  if (!map) {
    // Slovakia until the positions are drawn.
    map = L.map("map").setView([48.67, 19.7], 7);
    L.tileLayer("https://tile.openstreetmap.org/{z}/{x}/{y}.png", { maxZoom: 19, attribution: "© OpenStreetMap" }).addTo(map);
    mapLayer = L.layerGroup().addTo(map);
  }
  mapFitted = false;
  // The map was created or shown while hidden – let it measure its size again.
  setTimeout(() => { map.invalidateSize(); renderMap(); }, 0);
});
$("map-close").addEventListener("click", () => { $("map-screen").hidden = true; });

/** Pins of everyone who sent a position in the last hours; the driver is "Ty". Redrawn with the list. */
function renderMap() {
  if (!map || $("map-screen").hidden) return;
  const now = new Date();
  const fresh = locations.filter((l) => l.lat != null && (!l.at || now - l.at < SHOWN_HOURS * 3600000));
  mapLayer.clearLayers();
  $("map-empty").hidden = fresh.length > 0;
  for (const l of fresh) {
    const me = l.id === driverId;
    const contact = contacts.find((c) => c.id === l.id);
    const name = me ? "Ty" : contact?.name || l.name || "";
    const old = l.at && now - l.at > 30 * 60000;
    const icon = L.divIcon({
      className: "", iconSize: null,
      html: `<div class="pin${me ? " me" : ""}${old ? " old" : ""}"><div class="dot"></div><div class="label">${escape(name)}</div></div>`,
    });
    const phone = (contact?.phone || "").replace(/[^0-9+]/g, "");
    const popup = `<div class="map-popup"><b>${escape(name)}</b><div class="sub">${escape(locationAge(l, now))}</div>`
      + (me ? "" : `<button data-map-nav="${escape(l.id)}">Navigovať</button>`)
      + (phone && !me ? `<a class="call" href="tel:${escape(phone)}">Zavolať</a>` : "")
      + `</div>`;
    L.marker([l.lat, l.lng], { icon }).bindPopup(popup).addTo(mapLayer);
    if (l.accuracy > 30 && l.accuracy < 3000) {
      L.circle([l.lat, l.lng], { radius: l.accuracy, color: me ? "#2e7d32" : "#0b5cab", weight: 1, fillOpacity: 0.08 }).addTo(mapLayer);
    }
  }
  // Zoom to everyone when opened; later updates keep the driver's own zoom.
  if (!mapFitted && fresh.length) {
    mapFitted = true;
    if (fresh.length === 1) map.setView([fresh[0].lat, fresh[0].lng], 14);
    else map.fitBounds(fresh.map((l) => [l.lat, l.lng]), { padding: [48, 48], maxZoom: 15 });
  }
}

$("map").addEventListener("click", (e) => {
  const nav = e.target.closest("[data-map-nav]");
  const l = nav && locations.find((x) => x.id === nav.dataset.mapNav);
  if (l) showOnMap(l);
});

$("delete-location").addEventListener("click", () => {
  deleteDoc(doc(db, "locations", driverId)).catch(showError);
});

// ---------- month overview ----------

function showMonth(month) {
  viewMonth = month;
  monthUnsubscribers.forEach((u) => u());
  monthShifts = [];
  monthAbsences = [];
  const from = dateKey(month);
  const next = new Date(month.getFullYear(), month.getMonth() + 1, 1);
  monthUnsubscribers = [
    onSnapshot(query(shiftsRef(), where("start", ">=", `${from}T00:00`), where("start", "<", `${dateKey(next)}T00:00`), orderBy("start")), (snap) => {
      monthShifts = snap.docs.map(shiftOf);
      renderMonth();
    }),
    onSnapshot(query(collection(db, "drivers", driverId, "absences"), where("to", ">=", from)), (snap) => {
      const last = dateKey(new Date(month.getFullYear(), month.getMonth() + 1, 0));
      monthAbsences = snap.docs.map((d) => ({ id: d.id, ...d.data() })).filter((a) => a.from <= last);
      renderMonth();
    }),
  ];
  renderMonth();
}

function renderMonth() {
  const y = viewMonth.getFullYear();
  const m = viewMonth.getMonth();
  $("month-title").textContent = `${MONTHS[m][0].toUpperCase()}${MONTHS[m].slice(1)} ${y}`;
  const finished = monthShifts.filter((s) => s.end);
  const minutes = finished.reduce((sum, s) => sum + s.worked, 0);
  const days = new Set(finished.map((s) => dateKey(s.start))).size;
  const km = finished.reduce((sum, s) => sum + (s.kmStart != null && s.kmEnd != null && s.kmEnd >= s.kmStart ? s.kmEnd - s.kmStart : 0), 0);
  const absenceDays = {};
  const absenceHours = {};
  for (const a of monthAbsences.filter(approved)) {
    if (BY_HOURS.has(a.type)) absenceHours[a.type] = (absenceHours[a.type] || 0) + absenceMinutes(a, new Date(y, m, 1), new Date(y, m + 1, 0));
    else absenceDays[a.type] = (absenceDays[a.type] || 0) + workingDaysIn(a, y, m);
  }

  $("total-hours").textContent = `${hm(minutes)} h`;
  $("totals").textContent = [
    `${count(days, "deň", "dni", "dní")} · ${count(finished.length, "smena", "smeny", "smien")}${days ? ` · priemer ${hm(Math.round(minutes / days))} h/deň` : ""}`,
    [
      ...Object.entries(absenceDays).filter(([, n]) => n > 0).map(([t, n]) => `${ABSENCES[t] || t} ${count(n, "deň", "dni", "dní")}`),
      ...Object.entries(absenceHours).filter(([, n]) => n > 0).map(([t, n]) => `${ABSENCES[t] || t} ${hoursText(n)} h`),
    ].join(" · "),
    km ? `Najazdené: ${km} km` : "",
  ].filter(Boolean).join("\n");
  const unfinished = monthShifts.length - finished.length;
  $("month-warning").textContent = unfinished ? "Neukončená smena sa do súčtu nezapočítava." : "";
  $("month-warning").hidden = !unfinished;

  const entries = [
    ...monthShifts.map((s) => ({ date: s.start, html: shiftRow(s) })),
    ...monthAbsences.map((a) => ({ date: parseDate(a.from), html: absenceRow(a, y, m) })),
  ].sort((a, b) => b.date - a.date);
  $("entries").innerHTML = entries.map((e) => e.html).join("");
  $("entries").querySelectorAll("[data-request]").forEach((li) => {
    li.addEventListener("click", () => ownRequest(monthAbsences.find((a) => a.id === li.dataset.request)));
  });
  $("entries").querySelectorAll("[data-shift]").forEach((li) => {
    li.addEventListener("click", () => editTimes(monthShifts.find((s) => s.id === li.dataset.shift)));
  });
  $("entries").hidden = !entries.length;
  $("empty").hidden = entries.length > 0;
}

function shiftRow(s) {
  const sub = [
    s.end ? null : "prebieha",
    s.night === true ? "🌙 nočná" : s.night === false ? "☀ denná" : null,
    s.vehicle ? s.vehicle + (s.kmStart != null && s.kmEnd != null ? ` · ${s.kmEnd - s.kmStart} km` : "") : null,
    s.note || null,
    s.addedLater ? "✎ doplnená dodatočne" : null,
    s.edited ? "✎ čas opravený" : null,
  ].filter(Boolean).join(" · ");
  return `<li${driver?.active === false ? "" : ` data-shift="${escape(s.id)}"`}><div class="text-col"><div class="title">${day(s.start)}  ${hhmm(s.start)} – ${s.end ? hhmm(s.end) : "…"}</div>`
    + `${sub ? `<div class="sub">${escape(sub)}</div>` : ""}</div><div class="value">${s.end ? `${hm(s.worked)} h` : ""}</div></li>`;
}

function absenceRow(a, y, m) {
  const from = parseDate(a.from);
  const to = parseDate(a.to);
  const range = a.from === a.to ? day(from) : `${day(from)} – ${day(to)}`;
  const title = (BY_HOURS.has(a.type) ? "🩺 " : "") + (ABSENCES[a.type] || a.type) + (approved(a) ? "" : ` · ${STATUSES[a.status] || a.status}`);
  return `<li${approved(a) ? "" : ` class="request" data-request="${escape(a.id)}"`}><div class="text-col"><div class="title">${escape(title)}</div>`
    + `<div class="sub">${escape([range, a.note].filter(Boolean).join(" · "))}</div></div>`
    + `<div class="value">${a.hours != null ? `${decimal(a.hours)} h` : count(workingDaysIn(a, y, m), "deň", "dni", "dní")}</div></li>`;
}

// ---------- vacation requests ----------

$("vacation-button").addEventListener("click", requestVacation);

/** "2,5" -> 2.5; a part of one day (more than 0, at most 24 h), otherwise null. */
function parseHours(text) {
  const h = parseFloat(String(text || "").trim().replace(",", "."));
  return h > 0 && h <= 24 ? h : null;
}

/** A vacation or a doctor's visit (own / accompanying a family member, whole days or hours of one day) for the owner to approve. */
async function requestVacation() {
  const tomorrow = new Date();
  tomorrow.setDate(tomorrow.getDate() + 1);
  const year = new Date().getFullYear();
  const left = vacationLeft(year);
  const days = (data) => {
    const from = String(data.get("from") || ""), to = String(data.get("to") || "");
    return from && to && from <= to ? workingDays(parseDate(from), parseDate(to)) : null;
  };
  const pending = dialog({
    title: "Žiadosť o voľno",
    message: "Dovolenku alebo lekára pošleš majiteľovi na schválenie.",
    body: `<label class="field"><span>O čo žiadaš</span><select name="type">
        <option value="VACATION">Dovolenka</option><option value="DOCTOR">Lekár</option>
        <option value="DOCTOR_FAMILY">Lekár – sprevádzanie rodinného príslušníka</option></select></label>
      <label class="field"><span id="from-label">Od</span><input name="from" type="date" required value="${dateKey(tomorrow)}"></label>
      <label class="field" id="to-field"><span>Do</span><input name="to" type="date" required value="${dateKey(tomorrow)}"></label>
      <label class="field" id="hours-field" hidden><span>Hodiny (napr. 2,5) – prázdne = celý deň</span><input name="hours" inputmode="decimal"></label>
      <label class="field"><span>Poznámka (nepovinné)</span><input name="note" maxlength="200"></label>
      <p id="request-info" class="since"></p>`,
    ok: "Poslať žiadosť",
    validate: (data) => {
      const doctor = BY_HOURS.has(String(data.get("type")));
      const text = String(data.get("hours") || "").trim();
      if (doctor && text && parseHours(text) == null) return "Zadaj hodiny, napr. 2,5.";
      if (doctor && parseHours(text) != null) return null;
      const n = days(data);
      if (n == null) return "Koniec je pred začiatkom.";
      if (n === 0) return "V zvolenom období nie je žiadny pracovný deň.";
      return null;
    },
  });
  // Shows the hours for a doctor's visit and what the request leaves of the yearly allowance.
  const form = $("dialog-form");
  const update = () => {
    const data = new FormData(form);
    const type = String(data.get("type"));
    const doctor = BY_HOURS.has(type);
    const hours = doctor ? parseHours(data.get("hours")) : null;
    $("hours-field").hidden = !doctor;
    $("to-field").hidden = hours != null;
    $("from-label").textContent = hours != null ? "Dňa" : "Od";
    const n = days(data) ?? 0;
    if (doctor) {
      const minutes = hours != null ? Math.round(hours * 60) : n * dailyMinutes();
      const rest = doctorLeft(type, year);
      $("request-info").textContent = `Zostáva ${hoursText(rest)} h z ${hoursText(DOCTOR_DAYS * dailyMinutes())} h`
        + (minutes ? ` → po schválení ${hoursText(rest - minutes)} h` : "")
        + (rest - minutes < 0 ? " · ⚠ nad ročný nárok" : "");
    } else {
      $("request-info").textContent = left != null ? `Zostatok dovolenky: ${decimal(left)} d → po schválení ${decimal(left - n)} d` : "";
    }
  };
  form.addEventListener("input", update);
  update();
  const result = await pending;
  form.removeEventListener("input", update);
  if (!result) return;
  const type = String(result.get("type"));
  const hours = BY_HOURS.has(type) ? parseHours(result.get("hours")) : null;
  const from = String(result.get("from"));
  const data = {
    type, from, to: hours != null ? from : String(result.get("to")),
    note: String(result.get("note") || "").trim().slice(0, 200), status: "PENDING", requestedAt: serverTimestamp(),
  };
  if (hours != null) data.hours = hours;
  addDoc(collection(db, "drivers", driverId, "absences"), data).catch(showError);
}

/** A waiting request can be withdrawn, a rejected one cleared away. */
async function ownRequest(a) {
  if (!a) return;
  const waiting = a.status === "PENDING";
  const n = workingDays(parseDate(a.from), parseDate(a.to));
  const amount = a.hours != null ? `${decimal(a.hours)} h` : count(n, "pracovný deň", "pracovné dni", "pracovných dní");
  const range = a.from === a.to ? day(parseDate(a.from)) : `${day(parseDate(a.from))} – ${day(parseDate(a.to))}`;
  const ok = await dialog({
    title: waiting ? "Zrušiť žiadosť?" : "Žiadosť bola zamietnutá",
    message: `${ABSENCES[a.type] || a.type} ${range} · ${amount}`,
    ok: waiting ? "Zrušiť žiadosť" : "Odstrániť zo zoznamu",
  });
  if (ok) deleteDoc(doc(db, "drivers", driverId, "absences", a.id)).catch(showError);
}

$("prev").addEventListener("click", () => showMonth(new Date(viewMonth.getFullYear(), viewMonth.getMonth() - 1, 1)));
$("next").addEventListener("click", () => showMonth(new Date(viewMonth.getFullYear(), viewMonth.getMonth() + 1, 1)));

// ---------- menu: profile, sign out ----------

$("menu-button").addEventListener("click", (e) => {
  e.stopPropagation();
  $("menu").hidden = !$("menu").hidden;
});
document.addEventListener("click", () => { $("menu").hidden = true; });

$("profile-button").addEventListener("click", showProfile);

async function showProfile() {
  if (!driver) return;
  const result = await dialog({
    title: "Môj profil",
    message: `${driver.name}\n${driver.type === "PART_TIME" ? "Brigádnik" : "Zamestnanec"}`,
    body: `<label class="field"><span>Telefónne číslo (uvidí ho majiteľ)</span><input name="phone" type="tel" value="${escape(driver.phone || "")}"></label>`,
    ok: "Uložiť",
  });
  if (!result) return;
  const phone = String(result.get("phone")).trim().slice(0, 30);
  updateDoc(doc(db, "drivers", driverId), { phone }).catch(showError);
  // The phone list the other drivers call from (a blank number takes the driver out of it).
  if (driver.active !== false) {
    (phone ? setDoc(doc(db, "contacts", driverId), { name: driver.name, phone }) : deleteDoc(doc(db, "contacts", driverId)))
      .catch((e) => console.warn("contact", e));
  }
}

$("logout-button").addEventListener("click", async () => {
  const ok = await dialog({
    title: "Odhlásiť sa?",
    message: "Znova sa prihlásiš rovnakým kódom od majiteľa.",
    ok: "Odhlásiť",
  });
  if (!ok) return;
  // Release the driver's record first, so the same code links a phone again without the owner.
  stopListening();
  const timeout = new Promise((_, reject) => setTimeout(() => reject(new Error("timeout")), 15000));
  try {
    await Promise.race([updateDoc(doc(db, "drivers", driverId), { uid: null }), timeout]);
  } catch {
    showMain();
    return dialog({ title: "Odhlásenie zlyhalo", message: "Si pripojený na internet?" });
  }
  localStorage.removeItem(DRIVER_KEY);
  driverId = null;
  driver = null;
  await signOut(auth);
  showJoin();
});

// ---------- dialog, errors, helpers ----------

/** Shows the shared <dialog>; resolves with the form data on OK, null on cancel. */
function dialog({ title, message = "", body = "", ok = "OK", validate }) {
  const d = $("dialog");
  $("dialog-title").textContent = title;
  $("dialog-message").textContent = message;
  $("dialog-message").hidden = !message;
  $("dialog-body").innerHTML = body;
  $("dialog-ok").textContent = ok;
  $("dialog-error").hidden = true;
  let warned = false;
  return new Promise((resolve) => {
    const onOk = (e) => {
      // Closed by hand below – the form's own submit would come later and close a dialog that follows this one.
      e.preventDefault();
      const data = new FormData($("dialog-form"));
      const error = validate?.(data, warned);
      if (error) {
        warned = true;
        $("dialog-error").textContent = error;
        $("dialog-error").hidden = false;
        return;
      }
      cleanup();
      d.addEventListener("close", () => resolve(data), { once: true });
      d.close();
    };
    const onClose = () => { cleanup(); resolve(null); };
    const cleanup = () => {
      $("dialog-ok").removeEventListener("click", onOk);
      d.removeEventListener("close", onClose);
    };
    $("dialog-ok").addEventListener("click", onOk);
    d.addEventListener("close", onClose);
    d.showModal();
  });
}

function showError(e) {
  console.warn(e);
  dialog({ title: "Nepodarilo sa uložiť", message: e?.message || String(e) });
}

function toInt(value) {
  const n = parseInt(String(value ?? "").trim(), 10);
  return Number.isFinite(n) ? n : null;
}

function escape(text) {
  return String(text).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" }[c]));
}

const updateOnline = () => { $("offline").hidden = navigator.onLine; };
addEventListener("online", updateOnline);
addEventListener("offline", updateOnline);
updateOnline();

// ---------- office: the accountant's read-only monthly overview (MonthFragment / Report.kt in the Android app) ----------

const WORKER_TYPES = { EMPLOYEE: ["Zamestnanec", "Zamestnanci"], PART_TIME: ["Brigádnik", "Brigádnici"] };
const ABSENCE_TYPES = Object.keys(ABSENCES);
const NO_SURCHARGES = { night: 0, saturday: 0, sunday: 0, holiday: 0, overtime: 0 };
const collator = new Intl.Collator("sk");

let officeDrivers = [];
let officeShifts = {};
let officeAbsences = {};
/** Absences since each employee's vacation balance date – for the balance at the end of the month. */
let officeVacation = {};
let officeClosed = false;
let officeMonth = new Date(new Date().getFullYear(), new Date().getMonth(), 1);
let officeFilter = "";
/** The driver whose shifts are shown, null = the overview. */
let officeDetail = null;
let officeUnsubscribers = [];
/** Per-driver month listeners by key ("s:id", "a:id", "v:id:from", "closed"). */
let officeListeners = new Map();
let officeRun = 0;
/** Owner or warehouse manager: may add and edit drivers. */
let officeCanEditDrivers = false;
/** "month" (overview) or "drivers". */
let officeTab = "month";

$("office-toggle").addEventListener("click", () => {
  $("office-form").hidden = false;
  $("office-toggle").hidden = true;
  $("office-email").focus();
});

function setOfficeStatus(text) {
  $("office-status").textContent = text || "";
  $("office-status").hidden = !text;
}

$("office-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const button = event.submitter;
  button.disabled = true;
  setOfficeStatus("");
  try {
    await signInWithEmailAndPassword(auth, $("office-email").value.trim(), $("office-password").value);
    $("office-password").value = "";
  } catch (e) {
    console.warn(e);
    setOfficeStatus({
      "auth/invalid-credential": "Nesprávny e-mail alebo heslo.",
      "auth/wrong-password": "Nesprávny e-mail alebo heslo.",
      "auth/user-not-found": "Nesprávny e-mail alebo heslo.",
      "auth/invalid-email": "Neplatný e-mail.",
      "auth/user-disabled": "Tento účet je zablokovaný.",
      "auth/too-many-requests": "Príliš veľa pokusov. Skús to o chvíľu znova.",
      "auth/network-request-failed": "Nepodarilo sa pripojiť. Si pripojená na internet?",
    }[e.code] || `Prihlásenie zlyhalo (${e.code || e.message}).`);
  } finally {
    button.disabled = false;
  }
});

$("office-reset").addEventListener("click", async () => {
  const email = $("office-email").value.trim();
  if (!email) return setOfficeStatus("Najprv napíš svoj e-mail.");
  try {
    await sendPasswordResetEmail(auth, email);
    dialog({ title: "Zmena hesla", message: `Na ${email} sme poslali odkaz na nastavenie nového hesla (pozri aj spam).` });
  } catch (e) {
    setOfficeStatus(e.code === "auth/invalid-email" ? "Neplatný e-mail." : "Odkaz sa nepodarilo poslať. Skontroluj e-mail.");
  }
});

/** Signed in with email: only owners and accountants get in (as Repo.checkRole). */
async function showOffice(user) {
  stopListening();
  stopOffice();
  const run = officeRun;
  const [owner, manager, accountant] = await Promise.all(["owners", "managers", "accountants"]
    .map((c) => getDocFromServer(doc(db, c, user.uid)).catch(() => null)));
  if (run !== officeRun) return;
  // All answered and no role exists: not an office account. (Offline: go on read-only, the rules still decide.)
  if (owner && manager && accountant && !owner.exists() && !manager.exists() && !accountant.exists()) {
    await signOut(auth);
    showJoin();
    $("office-form").hidden = false;
    $("office-toggle").hidden = true;
    return setOfficeStatus("Tento účet nemá prístup do Libreta. Ozvi sa majiteľovi.");
  }
  $("join").hidden = true;
  $("main").hidden = true;
  $("office").hidden = false;
  officeDetail = null;
  // The owner and the warehouse manager add and edit drivers (Vodiči tab); the accountant only reads.
  officeCanEditDrivers = !!(owner?.exists() || manager?.exists());
  $("office-tabs").hidden = !officeCanEditDrivers;
  showOfficeTab("month");
  officeUnsubscribers.push(onSnapshot(collection(db, "drivers"), (snap) => {
    officeDrivers = snap.docs.map(officeDriverOf);
    syncOfficeListeners();
    renderOffice();
    renderOfficeDrivers();
  }, officeDenied));
  showOfficeMonth(officeMonth);
}

function stopOffice() {
  officeRun++;
  officeUnsubscribers.forEach((u) => u());
  officeUnsubscribers = [];
  officeListeners.forEach((u) => u());
  officeListeners = new Map();
  officeDeliveriesUnsubscribe?.();
  officeDeliveriesUnsubscribe = null;
  officeDrivers = [];
  officeShifts = {};
  officeAbsences = {};
  officeVacation = {};
  officeDetail = null;
}

/** The access was taken away (or the role is gone) – back to the sign-in. */
function officeDenied(e) {
  console.warn(e);
  if (e.code !== "permission-denied") return;
  signOut(auth).finally(() => {
    showJoin();
    $("office-form").hidden = false;
    $("office-toggle").hidden = true;
    setOfficeStatus("Prístup bol zrušený. Ozvi sa majiteľovi.");
  });
}

const officeDriverOf = (snap) => {
  const d = snap.data();
  return {
    id: snap.id, name: d.name || "", type: d.type === "PART_TIME" ? "PART_TIME" : "EMPLOYEE",
    hourlyRate: d.rate ?? 0, dayRate: d.dayRate ?? null, dayHourly: d.dayHourly === true, nightRate: d.nightRate ?? null, active: d.active !== false,
    weeklyHours: d.weeklyHours ?? 40, vacationPerYear: d.vacationPerYear ?? 20, vacationBalance: d.vacationBalance ?? null,
    vacationAsOf: d.vacationAsOf || null, birthYear: d.birthYear ?? null, caresForChild: !!d.caresForChild,
    phone: d.phone || "", linked: !!d.uid, joinCode: d.joinCode || "",
  };
};

/** Minutes by the wall clock, like LocalDateTime in the Android app (a DST change doesn't count). */
const wallMinutes = (a, b) => Math.round(
  (Date.UTC(b.getFullYear(), b.getMonth(), b.getDate(), b.getHours(), b.getMinutes())
    - Date.UTC(a.getFullYear(), a.getMonth(), a.getDate(), a.getHours(), a.getMinutes())) / 60000);

const tsDate = (ts) => (ts?.toDate ? ts.toDate() : null);
const differs = (time, logged) => time != null && logged != null && Math.abs(logged - time) > 15 * 60000;

/** "upravil vodič 11.12.2026, pôvodne …" for a shift whose times the driver corrected (Shift.editedText), else null. */
function editedText(s) {
  if (!s.editedAt) return null;
  const text = (key) => { const t = parseTime(key); return `${t.getDate()}.${t.getMonth() + 1}. ${hhmm(t)}`; };
  return `upravil vodič ${dmy(tsDate(s.editedAt))}, pôvodne ${text(s.origStart || s.start)} – ${s.origEnd ? text(s.origEnd) : "neukončená"}`;
}

function officeShiftOf(snap, driverId) {
  const s = snap.data();
  const start = parseTime(s.start);
  const end = parseTime(s.end);
  return {
    id: snap.id, driverId, start, end, note: s.note || "", vehicle: s.vehicle || "",
    kmStart: s.kmStart ?? null, kmEnd: s.kmEnd ?? null, night: typeof s.night === "boolean" ? s.night : null,
    worked: end ? Math.max(0, wallMinutes(start, end)) : 0,
    enteredAt: tsDate(s.enteredAt),
    editedText: editedText(s),
    loggedLate: differs(start, tsDate(s.startLoggedAt)) || differs(end, tsDate(s.endLoggedAt)),
  };
}

const shiftKm = (s) => (s.kmStart != null && s.kmEnd != null && s.kmEnd >= s.kmStart ? s.kmEnd - s.kmStart : null);
const contractMinutes = (d) => Math.round(d.weeklyHours * 60 / 5);
/** Started 17:00–4:59 = night shift, for shifts from before the driver chose (Payroll.guessNight). */
const isNightShift = (s) => s.night ?? (s.start.getHours() >= 17 || s.start.getHours() < 5);

/** Night 22–6, Saturday, Sunday and holiday minutes of a finished shift (Payroll.clockSurcharges). */
function clockSurcharges(s) {
  const r = { ...NO_SURCHARGES };
  if (!s.end) return r;
  let t = new Date(s.start);
  while (t < s.end) {
    const y = t.getFullYear(), m = t.getMonth(), d = t.getDate();
    const next = new Date(Math.min(...[s.end, new Date(y, m, d + 1), new Date(y, m, d, 6), new Date(y, m, d, 22)].filter((c) => c > t)));
    const minutes = wallMinutes(t, next);
    if (t.getHours() >= 22 || t.getHours() < 6) r.night += minutes;
    if (t.getDay() === 6) r.saturday += minutes;
    if (t.getDay() === 0) r.sunday += minutes;
    if (holidays(y).has(dateKey(t))) r.holiday += minutes;
    t = next;
  }
  return r;
}

const addSurcharges = (a, b) => Object.fromEntries(Object.keys(NO_SURCHARGES).map((k) => [k, a[k] + b[k]]));

/** Minutes away in the month: hours as entered, otherwise working days × the contract's day. */
function absenceMinutesIn(a, d, first, last) {
  if (a.hours != null) return parseDate(a.from) >= first && parseDate(a.from) <= last ? Math.round(a.hours * 60) : 0;
  return workingDaysBetween(a, first, last) * contractMinutes(d);
}

/** One driver's month as Report.summarize: only finished shifts and approved absences count. */
function summarize(d, shifts, absences, month) {
  const first = new Date(month.getFullYear(), month.getMonth(), 1);
  const last = new Date(month.getFullYear(), month.getMonth() + 1, 0);
  const finished = shifts.filter((s) => s.end);
  const ok = absences.filter(approved);
  const absenceDays = {};
  const absenceMins = {};
  for (const a of ok) {
    if (a.hours == null) absenceDays[a.type] = (absenceDays[a.type] || 0) + workingDaysBetween(a, first, last);
    absenceMins[a.type] = (absenceMins[a.type] || 0) + absenceMinutesIn(a, d, first, last);
  }
  const surcharges = finished.reduce((acc, s) => addSurcharges(acc, clockSurcharges(s)), { ...NO_SURCHARGES });
  surcharges.overtime = finished.reduce((sum, s) => sum + Math.max(0, s.worked - 480), 0);
  const nightShiftMinutes = finished.reduce((sum, s) => sum + (isNightShift(s) ? s.worked : 0), 0);
  const dayShifts = new Set(finished.filter((s) => !isNightShift(s)).map((s) => dateKey(s.start))).size;
  const minutes = finished.reduce((sum, s) => sum + s.worked, 0);
  const euros = d.type === "PART_TIME" ? minutes * d.hourlyRate / 60
    : (d.dayHourly ? (minutes - nightShiftMinutes) / 60 : dayShifts) * (d.dayRate ?? 0) + nightShiftMinutes * (d.nightRate ?? 0) / 60;
  const fundDays = d.type === "EMPLOYEE" ? workingDays(first, last) : 0;
  return {
    driver: d, days: new Set(finished.map((s) => dateKey(s.start))).size, minutes, surcharges, nightShiftMinutes, dayShifts,
    absenceDays, absenceMins, km: finished.reduce((sum, s) => sum + (shiftKm(s) ?? 0), 0),
    amount: Math.round(euros * 100) / 100, fundDays, fundMinutes: fundDays * contractMinutes(d),
  };
}

/** Vacation days left at the end of the month (Vacation.left); null for workers without vacation. */
function vacationLeftAt(d, absences, year, until) {
  if (d.type !== "EMPLOYEE") return null;
  const start = d.vacationAsOf ? parseDate(d.vacationAsOf) : new Date(year - 1, 11, 31);
  if (start > until || start.getFullYear() > year) return null;
  const base = d.vacationAsOf ? d.vacationBalance ?? 0 : 0;
  let added = 0;
  for (let y = start.getFullYear() + 1; y <= year; y++) added += vacationEntitlement(y, d);
  const first = new Date(start.getFullYear(), start.getMonth(), start.getDate() + 1);
  const used = absences.filter((a) => a.type === "VACATION" && approved(a)).reduce((sum, a) => sum + workingDaysBetween(a, first, until), 0);
  return base + added - used;
}

const vacationKey = (d) => d.vacationAsOf || dateKey(new Date(officeMonth.getFullYear() - 1, 11, 31));

/** One shift and one absence listener per driver, the vacation balance of employees, plus the month's lock. */
function syncOfficeListeners() {
  const month = officeMonth;
  const from = dateKey(month);
  const next = dateKey(new Date(month.getFullYear(), month.getMonth() + 1, 1));
  const last = dateKey(new Date(month.getFullYear(), month.getMonth() + 1, 0));
  const wanted = new Map([[`closed`, () => onSnapshot(doc(db, "closures", `${month.getFullYear()}-${pad(month.getMonth() + 1)}`), (snap) => {
    officeClosed = snap.exists();
    renderOffice();
  }, (e) => console.warn(e))]]);
  for (const d of officeDrivers) {
    const id = d.id;
    wanted.set(`s:${id}`, () => onSnapshot(
      query(collection(db, "drivers", id, "shifts"), where("start", ">=", `${from}T00:00`), where("start", "<", `${next}T00:00`), orderBy("start")),
      (snap) => { officeShifts[id] = snap.docs.map((s) => officeShiftOf(s, id)); renderOffice(); }, officeDenied));
    wanted.set(`a:${id}`, () => onSnapshot(query(collection(db, "drivers", id, "absences"), where("to", ">=", from)), (snap) => {
      officeAbsences[id] = snap.docs.map((a) => ({ id: a.id, driverId: id, ...a.data() })).filter((a) => a.type && a.from <= last);
      renderOffice();
    }, officeDenied));
    if (d.type === "EMPLOYEE") {
      const after = vacationKey(d);
      wanted.set(`v:${id}:${after}`, () => onSnapshot(query(collection(db, "drivers", id, "absences"), where("to", ">", after)), (snap) => {
        officeVacation[id] = snap.docs.map((a) => ({ id: a.id, ...a.data() }));
        renderOffice();
      }, officeDenied));
    }
  }
  for (const [key, unsubscribe] of officeListeners) {
    if (!wanted.has(key)) {
      unsubscribe();
      officeListeners.delete(key);
    }
  }
  for (const [key, listen] of wanted) if (!officeListeners.has(key)) officeListeners.set(key, listen());
}

function showOfficeMonth(month) {
  officeMonth = month;
  officeListeners.forEach((u) => u());
  officeListeners = new Map();
  officeShifts = {};
  officeAbsences = {};
  officeVacation = {};
  officeClosed = false;
  syncOfficeListeners();
  renderOffice();
}

/** The month's summaries as in MonthFragment: inactive drivers only if they worked or were absent; employees first. */
function officeSummaries() {
  return officeDrivers
    .filter((d) => d.active || (officeShifts[d.id] || []).some((s) => s.end) || (officeAbsences[d.id] || []).some(approved))
    .filter((d) => !officeFilter || d.type === officeFilter)
    .map((d) => summarize(d, officeShifts[d.id] || [], officeAbsences[d.id] || [], officeMonth))
    .sort((a, b) => (a.driver.type === b.driver.type ? 0 : a.driver.type === "EMPLOYEE" ? -1 : 1) || collator.compare(a.driver.name, b.driver.name));
}

const money = (n) => n.toFixed(2).replace(".", ",");
const hours2 = (minutes) => (minutes / 60).toFixed(2).replace(".", ",");
const dmy = (d) => `${d.getDate()}.${d.getMonth() + 1}.${d.getFullYear()}`;
const monthName = (m) => `${MONTHS[m.getMonth()]} ${m.getFullYear()}`;
const totalLine = (items) => `${hm(items.reduce((s, i) => s + i.minutes, 0))} h · ${money(items.reduce((s, i) => s + i.amount, 0))} €`;

function surchargeLine(s) {
  return [["Noc", s.night], ["So", s.saturday], ["Ne", s.sunday], ["Sviatok", s.holiday], ["Nadčas", s.overtime]]
    .filter(([, m]) => m > 0).map(([label, m]) => `${label} ${hm(m)}`).join(" · ");
}

/** "8 dní", with the hours if the employee's day shifts are paid by the hour (DriverSummary.dayShiftsText). */
const dayShiftsText = (s) => count(s.dayShifts, "deň", "dni", "dní")
  + (s.driver.dayHourly ? ` (${hm(s.minutes - s.nightShiftMinutes)} h)` : "");

function rateText(d) {
  if (d.type === "PART_TIME") return `${money(d.hourlyRate)} €/h`;
  if (d.dayRate == null && d.nightRate == null) return "sadzba nezadaná";
  return `deň ${d.dayRate != null ? money(d.dayRate) : "–"} ${d.dayHourly ? "€/h" : "€"} · noc ${d.nightRate != null ? money(d.nightRate) : "–"} €/h`;
}

function renderOffice() {
  if ($("office").hidden || officeTab !== "month") return;
  if (officeDetail) return renderOfficeDetail();
  $("office-back").hidden = true;
  $("office-title").textContent = "Mesačný prehľad";
  $("office-filter").hidden = false;
  const title = monthName(officeMonth);
  $("office-month").textContent = title[0].toUpperCase() + title.slice(1) + (officeClosed ? " 🔒" : "");
  const summaries = officeSummaries();
  const ids = new Set(summaries.map((s) => s.driver.id));
  const shifts = [...ids].flatMap((id) => officeShifts[id] || []);
  const absences = [...ids].flatMap((id) => officeAbsences[id] || []);
  $("office-total").textContent = totalLine(summaries);
  $("office-totals").textContent = [
    officeFilter ? WORKER_TYPES[officeFilter][1]
      : Object.entries(WORKER_TYPES).map(([type, [, plural]]) => `${plural}: ${totalLine(summaries.filter((s) => s.driver.type === type))}`).join("\n"),
    surchargeLine(summaries.reduce((acc, s) => addSurcharges(acc, s.surcharges), { ...NO_SURCHARGES })),
    officeClosed ? "Mesiac je uzavretý." : "",
  ].filter(Boolean).join("\n");
  const pending = absences.filter((a) => a.status === "PENDING").length;
  const running = shifts.filter((s) => !s.end).length;
  const late = shifts.filter((s) => s.loggedLate).length;
  const edited = shifts.filter((s) => s.editedText).length;
  const warnings = [
    pending ? `⚠ Žiadosti o dovolenku čakajú na schválenie majiteľom (${pending})` : "",
    running ? `⚠ Neukončené smeny (${running}) sa nezapočítavajú` : "",
    late ? `⚠ Smeny zapísané s iným časom ako na serveri: ${late}` : "",
    edited ? `✎ Smeny, ktorým vodič opravil čas: ${edited}` : "",
  ].filter(Boolean);
  $("office-warnings").textContent = warnings.join("\n");
  $("office-warnings").hidden = !warnings.length;
  $("office-list").innerHTML = summaries.map((s) => {
    const absenceText = Object.entries(s.absenceDays).filter(([, n]) => n > 0).map(([t, n]) => `${ABSENCES[t]} ${n} d`).join(" · ");
    const sub = [
      `${WORKER_TYPES[s.driver.type][0]} · ${count(s.days, "deň", "dni", "dní")} · ${rateText(s.driver)}`,
      surchargeLine(s.surcharges), absenceText,
    ].filter(Boolean).join("\n");
    return `<li class="driver-row" data-driver="${escape(s.driver.id)}"><div class="text-col"><div class="title">${escape(s.driver.name)}</div>`
      + `<div class="sub">${escape(sub)}</div></div><div class="value">${hm(s.minutes)} h\n${money(s.amount)} €</div></li>`;
  }).join("");
  $("office-list").hidden = !summaries.length;
  $("office-empty").textContent = officeDrivers.length ? "V tomto mesiaci nikto nepracoval." : "Načítava sa…";
  $("office-empty").hidden = summaries.length > 0;
}

/** One driver's month: shifts and absences, newest first (read-only). */
function renderOfficeDetail() {
  const d = officeDrivers.find((x) => x.id === officeDetail);
  if (!d) {
    officeDetail = null;
    return renderOffice();
  }
  $("office-back").hidden = false;
  $("office-title").textContent = d.name;
  $("office-filter").hidden = true;
  const title = monthName(officeMonth);
  $("office-month").textContent = title[0].toUpperCase() + title.slice(1) + (officeClosed ? " 🔒" : "");
  const shifts = officeShifts[d.id] || [];
  const absences = officeAbsences[d.id] || [];
  const s = summarize(d, shifts, absences, officeMonth);
  const y = officeMonth.getFullYear(), m = officeMonth.getMonth();
  const left = vacationLeftAt(d, officeVacation[d.id] || [], y, new Date(y, m + 1, 0));
  $("office-total").textContent = `${hm(s.minutes)} h · ${money(s.amount)} €`;
  $("office-totals").textContent = [
    `${WORKER_TYPES[d.type][0]} · ${count(s.days, "deň", "dni", "dní")} · ${rateText(d)}`,
    d.type === "EMPLOYEE" ? `Fond: ${s.fundDays} d · ${hoursText(s.fundMinutes)} h · denné smeny ${s.dayShifts} d${d.dayHourly ? ` (${hm(s.minutes - s.nightShiftMinutes)} h)` : ""} · nočné ${hm(s.nightShiftMinutes)} h` : "",
    surchargeLine(s.surcharges),
    ABSENCE_TYPES.filter((t) => s.absenceMins[t]).map((t) => (BY_HOURS.has(t) ? `${ABSENCES[t]} ${hoursText(s.absenceMins[t])} h`
      : `${ABSENCES[t]} ${s.absenceDays[t] || 0} d`)).join(" · "),
    left != null ? `Zostatok dovolenky na konci mesiaca: ${decimal(left)} d` : "",
    s.km ? `Najazdené: ${s.km} km` : "",
  ].filter(Boolean).join("\n");
  $("office-warnings").hidden = true;
  const rows = [
    ...shifts.map((x) => {
      const endText = !x.end ? "…" : dateKey(x.end) !== dateKey(x.start) ? `${x.end.getDate()}.${x.end.getMonth() + 1}. ${hhmm(x.end)}` : hhmm(x.end);
      const sub = [
        !x.end ? "prebieha" : null, isNightShift(x) ? "nočná" : "denná", x.vehicle || null,
        shiftKm(x) != null ? `${shiftKm(x)} km` : null, x.note || null,
      ].filter(Boolean).join(" · ");
      const flags = [x.loggedLate ? "⚠ čas v telefóne nesedí so serverom" : null,
        x.enteredAt ? `doplnil vodič dodatočne ${dmy(x.enteredAt)}` : null,
        x.editedText].filter(Boolean).join("\n");
      return { date: x.start, html: `<li><div class="text-col"><div class="title">${day(x.start)}   ${hhmm(x.start)} – ${endText}</div>`
        + `<div class="sub">${escape(sub)}</div>${flags ? `<div class="sub flag">${escape(flags)}</div>` : ""}</div>`
        + `<div class="value">${x.end ? `${hm(x.worked)} h` : ""}</div></li>` };
    }),
    ...absences.map((a) => {
      const from = parseDate(a.from), to = parseDate(a.to);
      const amount = a.hours != null ? `${decimal(a.hours)} h` : count(workingDaysIn(a, y, m), "deň", "dni", "dní");
      const sub = [a.from === a.to ? day(from) : `${day(from)} – ${day(to)}`, STATUSES[a.status] || null, a.note || null].filter(Boolean).join(" · ");
      return { date: from, html: `<li class="${approved(a) ? "" : "request"}"><div class="text-col"><div class="title">${escape(ABSENCES[a.type] || a.type)}</div>`
        + `<div class="sub">${escape(sub)}</div></div><div class="value">${escape(amount)}</div></li>` };
    }),
  ].sort((a, b) => b.date - a.date);
  $("office-list").innerHTML = rows.map((r) => r.html).join("");
  $("office-list").hidden = !rows.length;
  $("office-empty").textContent = "V tomto mesiaci nič.";
  $("office-empty").hidden = rows.length > 0;
}

$("office-list").addEventListener("click", (e) => {
  const row = e.target.closest("[data-driver]");
  if (!row) return;
  officeDetail = row.dataset.driver;
  renderOffice();
  scrollTo(0, 0);
});
$("office-back").addEventListener("click", () => {
  officeDetail = null;
  renderOffice();
});
$("office-prev").addEventListener("click", () => showOfficeMonth(new Date(officeMonth.getFullYear(), officeMonth.getMonth() - 1, 1)));
$("office-next").addEventListener("click", () => showOfficeMonth(new Date(officeMonth.getFullYear(), officeMonth.getMonth() + 1, 1)));
$("office-filter").addEventListener("click", (e) => {
  const button = e.target.closest("[data-filter]");
  if (!button) return;
  officeFilter = button.dataset.filter;
  $("office-filter").querySelectorAll("button").forEach((b) => b.classList.toggle("selected", b === button));
  renderOffice();
});
$("office-menu-button").addEventListener("click", (e) => {
  e.stopPropagation();
  $("office-menu").hidden = !$("office-menu").hidden;
});
document.addEventListener("click", () => { $("office-menu").hidden = true; });

$("office-logout").addEventListener("click", async () => {
  const ok = await dialog({ title: "Odhlásiť sa?", ok: "Odhlásiť" });
  if (!ok) return;
  stopOffice();
  await signOut(auth);
});

// ---------- office: drivers – the owner and the warehouse manager add them and set their rates (showDriverDialog) ----------

function showOfficeTab(tab) {
  officeTab = ["drivers", "deliveries"].includes(tab) && officeCanEditDrivers ? tab : "month";
  $("office-tabs").querySelectorAll("button").forEach((b) => b.classList.toggle("selected", b.dataset.tab === officeTab));
  $("office-drivers").hidden = officeTab !== "drivers";
  $("office-deliveries").hidden = officeTab !== "deliveries";
  $("office-month-section").hidden = officeTab !== "month";
  if (officeTab !== "deliveries") {
    officeDeliveriesUnsubscribe?.();
    officeDeliveriesUnsubscribe = null;
  }
  if (officeTab === "month") return renderOffice();
  officeDetail = null;
  $("office-back").hidden = true;
  $("office-title").textContent = officeTab === "drivers" ? "Zamestnanci" : "Zásielky";
  if (officeTab === "drivers") renderOfficeDrivers();
  else showOfficeDay(officeDay);
}

// ---------- office: deliveries – the warehouse manager (and the owner) give them to drivers ----------

let officeDay = new Date();
let officeDeliveries = [];
let officeDeliveriesUnsubscribe = null;

function showOfficeDay(dayDate) {
  officeDay = dayDate;
  officeDeliveriesUnsubscribe?.();
  officeDeliveries = [];
  const key = dateKey(dayDate);
  officeDeliveriesUnsubscribe = onSnapshot(query(collection(db, "deliveries"), where("date", "==", key)), (snap) => {
    officeDeliveries = snap.docs.map(deliveryOf);
    renderOfficeDeliveries();
  }, (e) => console.warn(e));
  renderOfficeDeliveries();
}

function renderOfficeDeliveries() {
  if (officeTab !== "deliveries") return;
  const key = dateKey(officeDay);
  const today = dateKey(new Date());
  $("office-day").textContent = key === today ? `Dnes · ${day(officeDay)}` : day(officeDay);
  const list = [...officeDeliveries].sort((a, b) => (RANK[a.status] || 1) - (RANK[b.status] || 1) || (a.order || 0) - (b.order || 0));
  const n = (s) => list.filter((d) => d.status === s).length;
  $("office-delivery-counts").textContent = [
    n("OPEN") && `voľné ${n("OPEN")}`, n("IN_PROGRESS") && `${key > today ? "pridelené" : "vezú sa"} ${n("IN_PROGRESS")}`, n("DONE") && `doručené ${n("DONE")}`,
  ].filter(Boolean).join(" · ");
  $("office-delivery-list").innerHTML = list.map((d) => {
    const sub = [d.place, d.note, d.phone ? `📞 ${d.phone}` : null].filter(Boolean).join(" · ");
    const button = d.status === "DONE" ? "" : `<button class="small-button" data-assign="${escape(d.id)}">${d.status === "OPEN" ? "Prideliť" : "Zmeniť"}</button>`;
    return `<li class="delivery ${d.status === "DONE" ? "done" : ""}" data-assign="${escape(d.id)}"><div class="text-col">`
      + `<div class="title">${escape(d.title || "")}</div>${sub ? `<div class="sub">${escape(sub)}</div>` : ""}`
      + `<div class="sub status-line">${escape(deliveryStatus(d))}</div></div>${button}</li>`;
  }).join("");
  $("office-delivery-list").hidden = !list.length;
  $("office-deliveries-empty").hidden = list.length > 0;
}

$("office-day-prev").addEventListener("click", () => showOfficeDay(new Date(officeDay.getFullYear(), officeDay.getMonth(), officeDay.getDate() - 1)));
$("office-day-next").addEventListener("click", () => showOfficeDay(new Date(officeDay.getFullYear(), officeDay.getMonth(), officeDay.getDate() + 1)));
$("office-delivery-list").addEventListener("click", (e) => {
  const row = e.target.closest("[data-assign]");
  if (row) assignOfficeDelivery(officeDeliveries.find((d) => d.id === row.dataset.assign));
});

/** To an active driver (on the way) or back to free; a delivered one stays as it is. */
async function assignOfficeDelivery(d) {
  if (!d || d.status === "DONE") return;
  const active = officeDrivers.filter((x) => x.active).sort((a, b) => collator.compare(a.name, b.name));
  const current = d.status === "OPEN" ? "" : d.driverId;
  const options = [["", "Nikto – voľná"], ...active.map((x) => [x.id, x.name])];
  const result = await dialog({
    title: d.title || "Zásielka",
    message: [d.place, deliveryStatus(d)].filter(Boolean).join("\n"),
    body: `<span class="choices-title">Kto ju vezie?</span><div class="choices">`
      + options.map(([id, label]) => `<label class="choice"><input type="radio" name="driver" value="${escape(id)}" ${id === current ? "checked" : ""}>${escape(label)}</label>`).join("")
      + `</div>`,
    ok: "Prideliť",
    validate: (data) => (data.get("driver") == null ? "Vyber vodiča alebo „Nikto“." : null),
  });
  if (!result) return;
  const chosen = String(result.get("driver"));
  if (chosen === current) return;
  const ref = doc(db, "deliveries", d.id);
  const driver = active.find((x) => x.id === chosen);
  const update = driver
    ? { status: "IN_PROGRESS", driverId: driver.id, driverName: driver.name, takenAt: serverTimestamp(), doneAt: null }
    : { status: "OPEN", driverId: null, driverName: null, takenAt: null, doneAt: null };
  updateDoc(ref, update).catch((e) => showError(e.code === "permission-denied"
    ? new Error("Zásielku sa nepodarilo prideliť – možno ju medzitým doručili.") : e));
}

$("office-tabs").addEventListener("click", (e) => {
  const button = e.target.closest("[data-tab]");
  if (button) showOfficeTab(button.dataset.tab);
});

function renderOfficeDrivers() {
  if (officeTab !== "drivers") return;
  const sorted = [...officeDrivers].sort((a, b) => (a.active === b.active ? 0 : a.active ? -1 : 1) || collator.compare(a.name, b.name));
  $("office-driver-list").innerHTML = sorted.map((d) => {
    const sub = [WORKER_TYPES[d.type][0], rateText(d), d.phone ? `☎ ${d.phone}` : "", d.linked ? "📱 prepojený" : `kód ${d.joinCode}`,
      d.active ? "" : "neaktívny"].filter(Boolean).join(" · ");
    return `<li class="driver-row" data-edit="${escape(d.id)}" style="${d.active ? "" : "opacity:.5"}"><div class="text-col">`
      + `<div class="title">${escape(d.name)}</div><div class="sub">${escape(sub)}</div></div>`
      + `<button class="small-button" data-code="${escape(d.id)}">Kód</button></li>`;
  }).join("");
  $("office-driver-list").hidden = !sorted.length;
  $("office-drivers-empty").hidden = sorted.length > 0;
}

$("office-driver-list").addEventListener("click", (e) => {
  const code = e.target.closest("[data-code]");
  const row = e.target.closest("[data-edit]");
  if (code) showJoinCode(officeDrivers.find((d) => d.id === code.dataset.code));
  else if (row) editDriver(officeDrivers.find((d) => d.id === row.dataset.edit));
});
$("office-add-driver").addEventListener("click", () => editDriver(null));

const CODE_CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";
function newJoinCode() {
  const bytes = crypto.getRandomValues(new Uint8Array(8));
  return [...bytes].map((b) => CODE_CHARS[b % CODE_CHARS.length]).join("");
}

/** "8,5" -> 8.5; empty -> null; not a number -> NaN. */
const parseNumber = (value) => {
  const text = String(value ?? "").trim().replace(",", ".");
  return text === "" ? null : Number(text);
};
const DAY_FIXED = "Denná smena – fix (€)", DAY_HOURLY = "Denná smena (€/h)";
const moneyValue = (n) => (n == null ? "" : money(n));

async function editDriver(d) {
  const employee = (d?.type ?? "EMPLOYEE") === "EMPLOYEE";
  const now = new Date();
  const defaultAsOf = dateKey(new Date(now.getFullYear(), now.getMonth(), 0));
  const field = (name, label, value, attrs = "") =>
    `<label class="field"><span>${label}</span><input name="${name}" value="${escape(value ?? "")}" ${attrs}></label>`;
  const decimalInput = 'inputmode="decimal" autocomplete="off"';
  const opened = dialog({
    title: d ? "Upraviť zamestnanca" : "Nový zamestnanec",
    body: field("name", "Meno a priezvisko", d?.name, 'maxlength="80" autocomplete="off"')
      + field("phone", "Telefón", d?.phone, 'type="tel" maxlength="30"')
      + `<span class="choices-title">Typ</span><div class="choices">`
      + `<label class="choice"><input type="radio" name="type" value="EMPLOYEE" ${employee ? "checked" : ""}>Zamestnanec</label>`
      + `<label class="choice"><input type="radio" name="type" value="PART_TIME" ${employee ? "" : "checked"}>Brigádnik</label></div>`
      + `<div data-for="PART_TIME">${field("rate", "Hodinová sadzba (€/h)", d ? moneyValue(d.hourlyRate) : "", decimalInput)}`
      + `<p class="field-hint">Všetky hodiny brigádnika sa platia hodinovou sadzbou.</p></div>`
      + `<div data-for="EMPLOYEE"><div class="field-row">${field("dayRate", d?.dayHourly ? DAY_HOURLY : DAY_FIXED, moneyValue(d?.dayRate), decimalInput)}`
      + `${field("nightRate", "Nočná smena (€/h)", moneyValue(d?.nightRate), decimalInput)}</div>`
      + `<label class="check"><input type="checkbox" name="dayHourly" ${d?.dayHourly ? "checked" : ""}>Denná smena platená za hodinu</label>`
      + `<p class="field-hint">Vodič pri začatí smeny vyberie, či je denná alebo nočná. Denná – pevná suma za deň bez ohľadu na počet hodín, alebo (ak je zaškrtnuté) každá hodina dennou sadzbou. Nočná – každá hodina nočnou sadzbou.</p>`
      + `<div class="field-row">${field("weeklyHours", "Úväzok (h/týždeň)", decimal(d?.weeklyHours ?? 40), decimalInput)}`
      + `${field("vacationPerYear", "Základná dovolenka (dni)", d?.vacationPerYear ?? 20, 'inputmode="numeric"')}</div>`
      + field("birthYear", "Rok narodenia", d?.birthYear ?? "", 'inputmode="numeric" maxlength="4"')
      + `<label class="check"><input type="checkbox" name="caresForChild" ${d?.caresForChild ? "checked" : ""}>Trvalo sa stará o dieťa (25 dní dovolenky)</label>`
      + `<div class="field-row">${field("vacationBalance", "Zostatok dovolenky (dni)", d?.vacationBalance != null ? decimal(d.vacationBalance) : "", decimalInput)}`
      + `${field("vacationAsOf", "k dátumu", d?.vacationAsOf || defaultAsOf, 'type="date"')}</div>`
      + `<p class="field-hint">Zostatok z poslednej výplatnej pásky – nepovinné.</p></div>`
      + (d ? `<label class="check"><input type="checkbox" name="active" ${d.active ? "checked" : ""}>Aktívny (neaktívny sa nemôže prihlásiť ani začať smenu)</label>` : ""),
    ok: "Uložiť",
    validate: (data) => {
      if (!String(data.get("name") || "").trim()) return "Zadaj meno.";
      for (const [name, label] of [["rate", "Hodinová sadzba"], ["dayRate", "Denná sadzba"], ["nightRate", "Nočná sadzba"], ["vacationBalance", "Zostatok dovolenky"]]) {
        const n = parseNumber(data.get(name));
        if (n != null && (Number.isNaN(n) || n < 0)) return `${label}: zadaj číslo.`;
      }
      return null;
    },
  });
  // Rate fields of the chosen type only (both are kept, as in the Android app).
  const body = $("dialog-body");
  const showType = () => {
    const type = body.querySelector("input[name=type]:checked")?.value;
    body.querySelectorAll("[data-for]").forEach((el) => { el.hidden = el.dataset.for !== type; });
  };
  body.querySelectorAll("input[name=type]").forEach((r) => r.addEventListener("change", showType));
  showType();
  const dayHourly = body.querySelector("input[name=dayHourly]");
  dayHourly.addEventListener("change", () => {
    body.querySelector("input[name=dayRate]").previousElementSibling.textContent = dayHourly.checked ? DAY_HOURLY : DAY_FIXED;
  });
  const result = await opened;
  if (!result) return;

  const weekly = parseNumber(result.get("weeklyHours"));
  const perYear = parseInt(String(result.get("vacationPerYear") || ""), 10);
  const birth = parseInt(String(result.get("birthYear") || ""), 10);
  const balance = parseNumber(result.get("vacationBalance"));
  const data = {
    name: String(result.get("name")).trim().slice(0, 80),
    type: result.get("type") === "PART_TIME" ? "PART_TIME" : "EMPLOYEE",
    rate: parseNumber(result.get("rate")) ?? 0,
    dayRate: parseNumber(result.get("dayRate")),
    dayHourly: result.get("dayHourly") === "on",
    nightRate: parseNumber(result.get("nightRate")),
    active: d ? result.get("active") === "on" : true,
    phone: String(result.get("phone") || "").trim().slice(0, 30),
    weeklyHours: weekly > 0 && weekly <= 60 ? weekly : 40,
    vacationPerYear: Number.isFinite(perYear) && perYear >= 0 ? perYear : 20,
    birthYear: birth >= 1900 && birth <= now.getFullYear() ? birth : null,
    caresForChild: result.get("caresForChild") === "on",
    vacationBalance: balance,
    vacationAsOf: balance != null ? String(result.get("vacationAsOf") || defaultAsOf) : null,
  };
  try {
    if (d) {
      await updateDoc(doc(db, "drivers", d.id), data);
    } else {
      const ref = doc(collection(db, "drivers"));
      const code = newJoinCode();
      const batch = writeBatch(db);
      batch.set(ref, { ...data, uid: null, joinCode: code });
      batch.set(doc(db, "joinCodes", code), { driverId: ref.id });
      await batch.commit();
      showJoinCode({ ...data, id: ref.id, joinCode: code, linked: false });
    }
  } catch (e) {
    showError(e.code === "permission-denied" ? new Error("Na zmenu zamestnancov nemáš oprávnenie.") : e);
  }
}

/** The code the driver types into Libreta; sent from the share sheet (or copied on a computer). */
async function showJoinCode(d) {
  if (!d) return;
  const text = `Ahoj ${d.name.split(" ")[0]}, nainštaluj si aplikáciu Libreta (na iPhone otvor https://libreta-sklad.web.app), `
    + `zvoľ „Som vodič“ a zadaj kód: ${d.joinCode}`;
  const ok = await dialog({
    title: d.name,
    body: `<div class="code-box">${escape(d.joinCode.match(/.{1,4}/g)?.join(" ") || "")}</div>`,
    message: d.linked ? "✓ Telefón zamestnanca je prepojený." : "Zamestnanec si otvorí Libretu, zvolí „Som vodič“ a zadá tento kód.",
    ok: "Poslať kód",
  });
  if (!ok) return;
  if (navigator.share) {
    navigator.share({ text }).catch(() => {});
  } else {
    await navigator.clipboard?.writeText(text).catch(() => {});
    dialog({ title: "Skopírované", message: "Text s kódom je v schránke – vlož ho do správy zamestnancovi." });
  }
}

// ---------- office: CSV export (the same columns as Report.csv in the Android app) ----------

function officeCsv() {
  const month = officeMonth;
  const summaries = officeSummaries();
  const y = month.getFullYear(), m = month.getMonth();
  const first = new Date(y, m, 1), last = new Date(y, m + 1, 0);
  const lines = [];
  const cell = (c) => {
    const text = String(c ?? "");
    return /[;"\r\n]/.test(text) ? `"${text.replace(/"/g, '""')}"` : text;
  };
  const row = (...cells) => lines.push(cells.map(cell).join(";"));
  const sum = (items, f) => items.reduce((s, i) => s + f(i), 0);
  const summaryCells = (items) => {
    const s = items.reduce((acc, i) => addSurcharges(acc, i.surcharges), { ...NO_SURCHARGES });
    return [
      sum(items, (i) => i.days), hm(sum(items, (i) => i.minutes)), hours2(sum(items, (i) => i.minutes)),
      hours2(s.night), hours2(s.saturday), hours2(s.sunday), hours2(s.holiday), hours2(s.overtime),
      hours2(sum(items, (i) => i.nightShiftMinutes)), sum(items, (i) => i.dayShifts),
      ...ABSENCE_TYPES.map((t) => (BY_HOURS.has(t) ? hours2(sum(items, (i) => i.absenceMins[t] || 0)) : sum(items, (i) => i.absenceDays[t] || 0))),
      sum(items, (i) => i.km),
    ];
  };
  const rateCells = (d) => (d.type === "PART_TIME" ? [money(d.hourlyRate), "", ""]
    : [d.dayHourly ? moneyValue(d.dayRate) : "", d.dayHourly ? "" : moneyValue(d.dayRate), d.nightRate != null ? money(d.nightRate) : ""]);

  row("Výkaz odpracovaných hodín", monthName(month));
  row("");
  row("SÚHRN");
  row("Meno", "Typ", "Odpracované dni", "Hodiny (h:mm)", "Hodiny",
    "Noc (h)", "Sobota (h)", "Nedeľa (h)", "Sviatok (h)", "Nadčas nad 8 h/smenu (h)", "Nočné smeny (h)", "Denné smeny (dni)",
    ...ABSENCE_TYPES.map((t) => (BY_HOURS.has(t) ? `${ABSENCES[t]} (h)` : `${ABSENCES[t]} (dni)`)),
    "Km", "Sadzba €/h (brigádnik / denná smena)", "Denná suma €", "Nočná €/h", "Suma €",
    "Úväzok (h/týždeň)", "Fond (dni)", "Fond (h)", "Dovolenka (h)", "Zostatok dovolenky (dni)");
  for (const s of summaries) {
    const employee = s.driver.type === "EMPLOYEE";
    const left = vacationLeftAt(s.driver, officeVacation[s.driver.id] || [], y, last);
    row(s.driver.name, WORKER_TYPES[s.driver.type][0], ...summaryCells([s]), ...rateCells(s.driver), money(s.amount),
      employee ? decimal(s.driver.weeklyHours) : "", employee ? s.fundDays : "", employee ? hours2(s.fundMinutes) : "",
      employee ? hours2(s.absenceMins.VACATION || 0) : "", left != null ? decimal(left) : "");
  }
  row("");
  for (const [type, [, plural]] of Object.entries(WORKER_TYPES)) {
    const ofType = summaries.filter((s) => s.driver.type === type);
    if (ofType.length) row(`Spolu ${plural.toLowerCase()}`, "", ...summaryCells(ofType), "", "", "", money(sum(ofType, (i) => i.amount)));
  }
  row("SPOLU", "", ...summaryCells(summaries), "", "", "", money(sum(summaries, (i) => i.amount)));

  const order = new Map(summaries.map((s, i) => [s.driver.id, i]));
  const byId = new Map(summaries.map((s) => [s.driver.id, s.driver]));
  row("");
  row("DETAIL SMIEN");
  row("Meno", "Typ", "Dátum", "Začiatok", "Koniec", "Hodiny (h:mm)", "Hodiny",
    "Noc (h)", "Sobota (h)", "Nedeľa (h)", "Sviatok (h)", "Nočná smena (h)", "Vozidlo", "Km začiatok", "Km koniec", "Km", "Upozornenie", "Poznámka");
  const shifts = summaries.flatMap((s) => officeShifts[s.driver.id] || [])
    .sort((a, b) => order.get(a.driverId) - order.get(b.driverId) || a.start - b.start);
  for (const x of shifts) {
    const d = byId.get(x.driverId);
    const endText = !x.end ? "neukončená" : dateKey(x.end) !== dateKey(x.start) ? `${dmy(x.end)} ${hhmm(x.end)}` : hhmm(x.end);
    const c = clockSurcharges(x);
    const warnings = [x.loggedLate ? "čas v telefóne nesedí so serverom" : null, x.enteredAt ? `doplnil vodič dodatočne ${dmy(x.enteredAt)}` : null, x.editedText]
      .filter(Boolean).join(", ");
    row(d.name, WORKER_TYPES[d.type][0], dmy(x.start), hhmm(x.start), endText, hm(x.worked), hours2(x.worked),
      hours2(c.night), hours2(c.saturday), hours2(c.sunday), hours2(c.holiday), hours2(isNightShift(x) ? x.worked : 0),
      x.vehicle, x.kmStart ?? "", x.kmEnd ?? "", shiftKm(x) ?? "", warnings, x.note);
  }
  const absences = summaries.flatMap((s) => (officeAbsences[s.driver.id] || []).filter(approved))
    .sort((a, b) => order.get(a.driverId) - order.get(b.driverId) || a.from.localeCompare(b.from));
  if (absences.length) {
    row("");
    row("NEPRÍTOMNOSTI");
    row("Meno", "Typ", "Druh", "Od", "Do", "Pracovné dni v mesiaci", "Hodiny", "Poznámka");
    for (const a of absences) {
      const d = byId.get(a.driverId);
      row(d.name, WORKER_TYPES[d.type][0], ABSENCES[a.type] || a.type, dmy(parseDate(a.from)), dmy(parseDate(a.to)),
        a.hours == null ? workingDaysIn(a, y, m) : "", hours2(absenceMinutesIn(a, d, first, last)), a.note || "");
    }
  }
  return lines.join("\r\n") + "\r\n";
}

/** Phones: the share sheet (Mail, Files, …); a computer gets a plain download. */
async function shareFile(blob, name, title) {
  const file = new File([blob], name, { type: blob.type });
  if (/iPhone|iPad|iPod|Android/.test(navigator.userAgent) && navigator.canShare?.({ files: [file] })) {
    try {
      return await navigator.share({ files: [file], title });
    } catch (e) {
      if (e.name === "AbortError") return;
    }
  }
  const a = document.createElement("a");
  a.href = URL.createObjectURL(blob);
  a.download = name;
  document.body.append(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(a.href), 10000);
}

/** "vykaz_2026-12_zamestnanci" – as MonthFragment.fileName. */
function officeFileName(prefix) {
  const key = `${officeMonth.getFullYear()}-${pad(officeMonth.getMonth() + 1)}`;
  return `${prefix}_${key}${officeFilter === "EMPLOYEE" ? "_zamestnanci" : officeFilter === "PART_TIME" ? "_brigadnici" : ""}`;
}

/** BOM so Excel shows the diacritics. */
$("office-export").addEventListener("click", () => {
  $("office-menu").hidden = true;
  const blob = new Blob(["\uFEFF" + officeCsv()], { type: "text/csv;charset=utf-8" });
  shareFile(blob, `${officeFileName("vykaz")}.csv`, `Výkaz hodín – ${monthName(officeMonth)}`);
});

$("office-basis").addEventListener("click", () => {
  $("office-menu").hidden = true;
  if (!officeSummaries().length) return dialog({ title: "Podklady k mzdám", message: "V tomto mesiaci nie je čo vytlačiť." });
  shareFile(officeBasisPdf(), `${officeFileName("podklady_mzdy")}.pdf`, `Podklady k mzdám – ${monthName(officeMonth)}`);
});

$("office-sheets").addEventListener("click", () => {
  $("office-menu").hidden = true;
  const pdf = officeSheetsPdf();
  if (!pdf) return dialog({ title: "Výkazy na podpis", message: "V tomto mesiaci nie je čo vytlačiť." });
  shareFile(pdf, `${officeFileName("vykaz")}.pdf`, `Výkazy – ${monthName(officeMonth)}`);
});

// ---------- office: výkazy na podpis – one sheet per driver (PdfReport.create / drawSheet in the Android app) ----------

const SHEET_COLUMNS = [
  ["Dátum", 0], ["Začiatok", 70], ["Koniec", 120], ["Odprac.", 190],
  ["Noc", 260], ["So/Ne/Sv", 300], ["Vozidlo", 360], ["Km", 430], ["Poznámka", 465],
];

/** Drivers with shifts or approved absences in the month, each from a new page; null when there is none. */
function officeSheetsPdf() {
  const month = officeMonth;
  const y = month.getFullYear(), m = month.getMonth();
  const title = monthName(month);
  const sheets = officeSummaries()
    .map((s) => ({ s, shifts: officeShifts[s.driver.id] || [], absences: (officeAbsences[s.driver.id] || []).filter(approved) }))
    .filter((x) => x.shifts.length || x.absences.length);
  if (!sheets.length) return null;
  const w = new PdfWriter({ width: 595, height: 842, title: `Výkazy – ${title}` });
  for (const { s, shifts, absences } of sheets) {
    const d = s.driver;
    w.startPage();
    w.text("Evidencia pracovného času", STYLES.title);
    w.text(`${title[0].toUpperCase()}${title.slice(1)} · ${d.name} · ${WORKER_TYPES[d.type][0]}`, STYLES.bold);
    w.gap(6);
    w.tableHeader(SHEET_COLUMNS);
    for (const x of [...shifts].sort((a, b) => a.start - b.start)) {
      const c = clockSurcharges(x);
      w.row([
        day(x.start),
        hhmm(x.start),
        !x.end ? "…" : dateKey(x.end) !== dateKey(x.start) ? `${hhmm(x.end)} +1` : hhmm(x.end),
        x.end ? hm(x.worked) : "",
        c.night ? hm(c.night) : "",
        [c.saturday ? "So" : "", c.sunday ? "Ne" : "", c.holiday ? "Sv" : ""].filter(Boolean).join(" "),
        x.vehicle,
        shiftKm(x) ?? "",
        [x.note, x.enteredAt ? "doplnená" : "", x.editedText ? "opravený čas" : ""].filter(Boolean).join(", "),
      ]);
    }
    w.endTable();
    if (!shifts.length) w.text("Žiadne smeny.", STYLES.normal);

    if (absences.length) {
      w.gap(10);
      w.text("Neprítomnosti", STYLES.bold);
      for (const a of [...absences].sort((p, q) => p.from.localeCompare(q.from))) {
        w.text(`${ABSENCES[a.type] || a.type}: ${dmy(parseDate(a.from))} – ${dmy(parseDate(a.to))} `
          + `(${count(workingDaysIn(a, y, m), "pracovný deň", "pracovné dni", "pracovných dní")})${a.note ? ` · ${a.note}` : ""}`, STYLES.normal);
      }
    }

    w.gap(10);
    w.text(`Spolu: ${hm(s.minutes)} h · ${count(s.days, "deň", "dni", "dní")}`, STYLES.bold);
    const surcharges = surchargeLine(s.surcharges);
    if (surcharges) w.text(surcharges, STYLES.normal);
    if (d.type === "EMPLOYEE") {
      w.text(`Denné smeny: ${dayShiftsText(s)} · nočné smeny: ${hm(s.nightShiftMinutes)} h`, STYLES.normal);
    }
    if (s.km) w.text(`Najazdené: ${s.km} km`, STYLES.normal);

    w.ensureSpace(80);
    w.gap(50);
    w.signatures();
    w.text(`Vytvorené v aplikácii Libreta ${dmy(new Date())}`, STYLES.small);
  }
  return w.toBlob();
}

// ---------- office: Podklady k mzdám PDF (PdfReport.createBasis in the Android app) ----------

const BASIS_COLUMNS = [
  ["Meno", 0], ["Úväzok", 100], ["Fond d / h", 140], ["Odprac. d / h", 205], ["Dovol. d / h", 272],
  ["PN", 330], ["OČR", 355], ["N. voľno", 383], ["Nepl.", 422], ["Lekár h", 450], ["Sprev. h", 487],
  ["Noc h", 525], ["So h", 557], ["Ne h", 586], ["Sviatok h", 615], ["Nadčas h", 655], ["Nočná h", 697],
  ["Zost. dov.", 737],
];

const PART_TIME_COLUMNS = [
  ["Meno", 0], ["Dni", 160], ["Hodiny", 200], ["Noc h", 250], ["So h", 295], ["Ne h", 340],
  ["Sviatok h", 385], ["Sadzba €/h", 495], ["Suma €", 635],
];

function officeBasisPdf() {
  const month = officeMonth;
  const y = month.getFullYear(), m = month.getMonth();
  const first = new Date(y, m, 1), last = new Date(y, m + 1, 0);
  const summaries = officeSummaries();
  const ids = new Set(summaries.map((s) => s.driver.id));
  const names = new Map(summaries.map((s) => [s.driver.id, s.driver.name]));
  const shifts = [...ids].flatMap((id) => officeShifts[id] || []);
  const absences = [...ids].flatMap((id) => officeAbsences[id] || []);
  const employees = summaries.filter((s) => s.driver.type === "EMPLOYEE");
  const partTime = summaries.filter((s) => s.driver.type === "PART_TIME");
  const h = (minutes) => (minutes ? hours2(minutes) : "");
  const days = (s, t) => (s.absenceDays[t] ? String(s.absenceDays[t]) : "");
  const workDays = (n) => count(n, "pracovný deň", "pracovné dni", "pracovných dní");

  const w = new PdfWriter({ width: 842, height: 595, title: `Podklady k mzdám – ${monthName(month)}` });
  w.text(`Podklady k mzdám – ${monthName(month)}`, STYLES.title);
  w.text(`Fond pracovného času: ${workDays(workingDays(first, last))} (bez sobôt, nedieľ a sviatkov)`, STYLES.normal);

  if (employees.length) {
    w.gap(8);
    w.text(WORKER_TYPES.EMPLOYEE[1], STYLES.bold);
    w.tableHeader(BASIS_COLUMNS);
    for (const s of employees) {
      const sur = s.surcharges;
      const left = vacationLeftAt(s.driver, officeVacation[s.driver.id] || [], y, last);
      w.row([
        s.driver.name,
        `${decimal(s.driver.weeklyHours)} h/t`,
        `${s.fundDays} / ${hours2(s.fundMinutes)}`,
        `${s.days} / ${hours2(s.minutes)}`,
        s.absenceDays.VACATION ? `${s.absenceDays.VACATION} / ${hours2(s.absenceMins.VACATION || 0)}` : "",
        days(s, "SICK"), days(s, "CARE"), days(s, "COMP_OFF"), days(s, "UNPAID"),
        h(s.absenceMins.DOCTOR || 0), h(s.absenceMins.DOCTOR_FAMILY || 0),
        h(sur.night), h(sur.saturday), h(sur.sunday), h(sur.holiday), h(sur.overtime), h(s.nightShiftMinutes),
        left != null ? decimal(left) : "–",
      ]);
    }
    w.endTable();
  }

  if (partTime.length) {
    w.gap(12);
    w.text(`${WORKER_TYPES.PART_TIME[1]} (dohody)`, STYLES.bold);
    w.tableHeader(PART_TIME_COLUMNS);
    for (const s of partTime) {
      const sur = s.surcharges;
      w.row([s.driver.name, String(s.days), hours2(s.minutes), h(sur.night), h(sur.saturday), h(sur.sunday), h(sur.holiday),
        money(s.driver.hourlyRate), money(s.amount)]);
    }
    w.endTable();
    w.text(`Spolu ${hours2(partTime.reduce((t, s) => t + s.minutes, 0))} h · ${money(partTime.reduce((t, s) => t + s.amount, 0))} €`, STYLES.bold);
  }

  const ok = absences.filter(approved)
    .sort((a, b) => collator.compare(names.get(a.driverId), names.get(b.driverId)) || a.from.localeCompare(b.from));
  if (ok.length) {
    w.gap(12);
    w.text("Neprítomnosti", STYLES.bold);
    for (const a of ok) {
      const amount = a.hours != null ? `${decimal(a.hours)} h` : `${workDays(workingDaysIn(a, y, m))} v mesiaci`;
      w.text(`${names.get(a.driverId)} – ${ABSENCES[a.type] || a.type}: ${dmy(parseDate(a.from))} – ${dmy(parseDate(a.to))} (${amount})`
        + (a.note ? ` · ${a.note}` : ""), STYLES.normal);
    }
  }

  const pending = absences.filter((a) => a.status === "PENDING").length;
  const running = shifts.filter((s) => !s.end).length;
  const later = shifts.filter((s) => s.enteredAt && s.end).length;
  const edited = shifts.filter((s) => s.editedText && s.end).length;
  const warnings = [
    pending ? `Žiadosti o voľno čakajú na schválenie (${pending}) – nie sú započítané.` : "",
    running ? `Neukončené smeny (${running}) nie sú započítané.` : "",
    later ? `Smeny doplnené vodičom dodatočne: ${later} – skontrolujte ich v aplikácii.` : "",
    edited ? `Smeny, ktorým vodič opravil čas: ${edited} – skontrolujte ich v aplikácii.` : "",
  ].filter(Boolean);
  if (warnings.length) {
    w.gap(12);
    w.text("Upozornenia", STYLES.bold);
    warnings.forEach((text) => w.text(`• ${text}`, STYLES.normal));
  }

  w.gap(12);
  w.text("Hodiny sú v desatinnom tvare. Fond = pracovné dni × úväzok / 5, dovolenka v hodinách = dni × úväzok / 5, "
    + "nadčas = práca nad 8 h v jednej smene, nočná = smeny, ktoré vodič označil ako nočné (vlastná sadzba firmy). "
    + `Lekár / sprevádzanie rodinného príslušníka v hodinách (nárok ${DOCTOR_DAYS} dní ročne na každé).`, STYLES.small);
  w.text(`Zostatok dovolenky k ${dmy(last)} vrátane čerpania v tomto mesiaci. Vytvorené v aplikácii Libreta ${dmy(new Date())}`, STYLES.small);
  return w.toBlob();
}

// ---------- start ----------

onAuthStateChanged(auth, (user) => {
  // An email account is the office (accountant or owner); an anonymous one is a driver's phone.
  if (user && !user.isAnonymous) showOffice(user);
  else if (user && driverId) showMain();
  else showJoin();
});

if ("serviceWorker" in navigator && !LOCAL) navigator.serviceWorker.register("sw.js");
