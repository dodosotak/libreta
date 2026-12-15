// Payroll logic of the web app, without the browser or Firebase, so `npm test` (tests/) can run it.
// The same rules as Payroll.kt, Report.kt and Models.kt in the Android app; both are checked against tests/payroll-cases.json.

export const pad = (n) => String(n).padStart(2, "0");
export const dateKey = (d) => `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
export const parseDate = (s) => new Date(`${s}T00:00:00`);
export const hm = (minutes) => `${Math.floor(minutes / 60)}:${pad(minutes % 60)}`;
export const count = (n, one, few, many) => `${n} ${n === 1 ? one : n >= 2 && n <= 4 ? few : many}`;
export const money = (n) => n.toFixed(2).replace(".", ",");
// Absences entered by the owner have no status – they count like approved ones.
export const approved = (a) => (a.status || "APPROVED") === "APPROVED";

/** Slovak days off – the same list as Payroll.kt in the Android app. */
export function holidays(year) {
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
export function workingDays(first, last) {
  let n = 0;
  for (const d = new Date(first); d <= last; d.setDate(d.getDate() + 1)) {
    const weekday = d.getDay();
    if (weekday !== 0 && weekday !== 6 && !holidays(d.getFullYear()).has(dateKey(d))) n++;
  }
  return n;
}

export function workingDaysBetween(absence, first, last) {
  return workingDays(new Date(Math.max(parseDate(absence.from), first)), new Date(Math.min(parseDate(absence.to), last)));
}

export const NO_SURCHARGES = { night: 0, saturday: 0, sunday: 0, holiday: 0, overtime: 0 };

/** Minutes by the wall clock, like LocalDateTime in the Android app (a DST change doesn't count). */
export const wallMinutes = (a, b) => Math.round(
  (Date.UTC(b.getFullYear(), b.getMonth(), b.getDate(), b.getHours(), b.getMinutes())
    - Date.UTC(a.getFullYear(), a.getMonth(), a.getDate(), a.getHours(), a.getMinutes())) / 60000);

export const shiftKm = (s) => (s.kmStart != null && s.kmEnd != null && s.kmEnd >= s.kmStart ? s.kmEnd - s.kmStart : null);

const contractMinutes = (d) => Math.round(d.weeklyHours * 60 / 5);
/** Started 17:00–4:59 = night shift, for shifts from before the driver chose (Payroll.guessNight). */
export const isNightShift = (s) => s.night ?? (s.start.getHours() >= 17 || s.start.getHours() < 5);

/** Night 22–6, Saturday, Sunday and holiday minutes of a finished shift (Payroll.clockSurcharges). */
export function clockSurcharges(s) {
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

export const addSurcharges = (a, b) => Object.fromEntries(Object.keys(NO_SURCHARGES).map((k) => [k, a[k] + b[k]]));

/** Minutes away in the month: hours as entered, otherwise working days × the contract's day. */
export function absenceMinutesIn(a, d, first, last) {
  if (a.hours != null) return parseDate(a.from) >= first && parseDate(a.from) <= last ? Math.round(a.hours * 60) : 0;
  return workingDaysBetween(a, first, last) * contractMinutes(d);
}

// ---------- rates (Rates, PastRates and Driver.changeRates in Models.kt) ----------

const MIN_DAILY = 20, MAX_HOURLY = 50;
const ratesOf = (d) => ({
  type: d.type === "PART_TIME" ? "PART_TIME" : "EMPLOYEE",
  rate: d.rate ?? 0, dayRate: d.dayRate ?? null, dayHourly: d.dayHourly === true, nightRate: d.nightRate ?? null,
});
export const sameRates = (a, b) => JSON.stringify(ratesOf(a)) === JSON.stringify(ratesOf(b));
/** Earlier rates, oldest first: { before: "2026-12-01", type, rate, … } were valid for shifts started before that day. */
export const pastRatesOf = (d) => [...(d.pastRates || [])].sort((a, b) => a.before.localeCompare(b.before));

/** The rates valid for a shift started on [key] ("2026-12-15"). */
export const ratesAt = (d, key) => ratesOf(pastRatesOf(d).find((p) => key < p.before) || d);

/** This driver with the type and rates valid on [key]. */
export const driverAsOf = (d, key) => ({ ...d, ...ratesAt(d, key) });

/** The past rates after [rates] become valid from [from]; null = a correction of the newest ones, also backwards. */
export function pastRatesAfter(d, rates, from) {
  const past = pastRatesOf(d);
  if (from == null) return past;
  const kept = past.filter((p) => p.before < from);
  const dayBefore = parseDate(from);
  dayBefore.setDate(dayBefore.getDate() - 1);
  const old = ratesAt(d, dateKey(dayBefore));
  return sameRates(old, rates) ? kept : [...kept, { before: from, ...old }];
}

/** The different rates valid during the month, in order. */
function ratesIn(d, month) {
  const first = dateKey(new Date(month.getFullYear(), month.getMonth(), 1));
  const days = [first, ...pastRatesOf(d).map((p) => p.before).filter((b) => b.slice(0, 7) === first.slice(0, 7))];
  const rates = days.map((k) => ratesAt(d, k));
  return rates.filter((r, i) => rates.findIndex((x) => sameRates(x, r)) === i);
}

export function rateText(d) {
  if (d.type === "PART_TIME") return `${money(d.rate ?? 0)} €/h`;
  if (d.dayRate == null && d.nightRate == null) return "sadzba nezadaná";
  return `deň ${d.dayRate != null ? money(d.dayRate) : "–"} ${d.dayHourly ? "€/h" : "€"} · noc ${d.nightRate != null ? money(d.nightRate) : "–"} €/h`;
}

/** A rate that looks like a typing mistake; null if fine. */
export function suspiciousRate(r) {
  if (r.type === "PART_TIME") return r.rate > MAX_HOURLY ? `${money(r.rate)} € za hodinu je nezvyčajne veľa` : null;
  if (!r.dayHourly && r.dayRate > 0 && r.dayRate < MIN_DAILY) return `${money(r.dayRate)} € za celý deň je nezvyčajne málo – nemá to byť za hodinu?`;
  if (r.dayHourly && r.dayRate > MAX_HOURLY) return `${money(r.dayRate)} € za hodinu je nezvyčajne veľa – nemá to byť za deň?`;
  if (r.nightRate > MAX_HOURLY) return `${money(r.nightRate)} € za hodinu v noci je nezvyčajne veľa`;
  return null;
}

/** What is missing to pay the given shifts – they would count as 0 €; null if nothing. */
export function missingRate(r, dayShifts, nightShifts) {
  if (r.type === "PART_TIME") return (dayShifts || nightShifts) && !(r.rate > 0) ? "chýba hodinová sadzba" : null;
  if (dayShifts && !(r.dayRate > 0)) return "chýba denná sadzba";
  return nightShifts && !(r.nightRate > 0) ? "chýba nočná sadzba" : null;
}

// ---------- the month ----------

const LONG_MINUTES = 14 * 60;
export const isLong = (s) => s.worked > LONG_MINUTES;
const nightMinutesOf = (shifts) => shifts.reduce((sum, s) => sum + (isNightShift(s) ? s.worked : 0), 0);
const dayShiftDays = (shifts) => new Set(shifts.filter((s) => !isNightShift(s)).map((s) => dateKey(s.start))).size;

/** Finished shifts in groups paid by the same rates – those valid on the day the shift started. */
function byRates(d, finished) {
  const groups = new Map();
  for (const s of [...finished].sort((a, b) => a.start - b.start)) {
    const rates = ratesAt(d, dateKey(s.start));
    const key = JSON.stringify(rates);
    if (!groups.has(key)) groups.set(key, { rates, shifts: [] });
    groups.get(key).shifts.push(s);
  }
  return [...groups.values()];
}

/** Pay for finished shifts in euros (Report.pay). */
function pay(d, finished) {
  const euros = byRates(d, finished).reduce((sum, { rates, shifts }) => {
    const minutes = shifts.reduce((m, s) => m + s.worked, 0);
    if (rates.type === "PART_TIME") return sum + minutes * rates.rate / 60;
    const night = nightMinutesOf(shifts);
    return sum + (rates.dayHourly ? (minutes - night) / 60 : dayShiftDays(shifts)) * (rates.dayRate ?? 0) + night * (rates.nightRate ?? 0) / 60;
  }, 0);
  return Math.round(euros * 100) / 100;
}

function rateProblem(d, finished) {
  for (const { rates, shifts } of byRates(d, finished)) {
    const problem = missingRate(rates, shifts.some((s) => !isNightShift(s)), shifts.some(isNightShift)) || suspiciousRate(rates);
    if (problem) return problem;
  }
  return null;
}

/**
 * One driver's month as Report.summarize: only finished shifts and approved absences count. The summary's driver has
 * the type and rates valid at the end of the month; the pay goes by each shift's day.
 */
export function summarize(full, shifts, absences, month) {
  const first = new Date(month.getFullYear(), month.getMonth(), 1);
  const last = new Date(month.getFullYear(), month.getMonth() + 1, 0);
  const d = driverAsOf(full, dateKey(last));
  const finished = shifts.filter((s) => s.end);
  const absenceDays = {};
  const absenceMins = {};
  for (const a of absences.filter(approved)) {
    if (a.hours == null) absenceDays[a.type] = (absenceDays[a.type] || 0) + workingDaysBetween(a, first, last);
    absenceMins[a.type] = (absenceMins[a.type] || 0) + absenceMinutesIn(a, d, first, last);
  }
  const surcharges = finished.reduce((acc, s) => addSurcharges(acc, clockSurcharges(s)), { ...NO_SURCHARGES });
  surcharges.overtime = finished.reduce((sum, s) => sum + Math.max(0, s.worked - 480), 0);
  const fundDays = d.type === "EMPLOYEE" ? workingDays(first, last) : 0;
  return {
    driver: d, days: new Set(finished.map((s) => dateKey(s.start))).size, minutes: finished.reduce((sum, s) => sum + s.worked, 0),
    surcharges, nightShiftMinutes: nightMinutesOf(finished), dayShifts: dayShiftDays(finished),
    absenceDays, absenceMins, km: finished.reduce((sum, s) => sum + (shiftKm(s) ?? 0), 0),
    amount: pay(full, finished), rates: ratesIn(full, month), rateProblem: rateProblem(full, finished),
    fundDays, fundMinutes: fundDays * contractMinutes(d),
  };
}

/** "deň 80,00 € · noc 10,00 €/h", after a change in the month "… → …". */
export const ratesText = (s) => s.rates.map(rateText).join(" → ");

/** What to check before paying the month, one line each (Report.problems). */
export function monthProblems(summaries, shifts, absences) {
  const line = (text, list) => {
    const people = summaries.map((s) => [s.driver.name, list.filter((x) => x.driverId === s.driver.id).length]).filter(([, n]) => n)
      .map(([name, n]) => name + (n > 1 ? ` ${n}×` : ""));
    return people.length ? `${text}: ${people.join(", ")}` : null;
  };
  const pending = absences.filter((a) => a.status === "PENDING").length;
  return [
    pending ? `⚠ Žiadosti o voľno čakajú na schválenie: ${pending}` : null,
    line("⚠ Neukončené smeny (nezapočítavajú sa)", shifts.filter((s) => !s.end)),
    ...summaries.map((s) => (s.rateProblem ? `⚠ ${s.driver.name}: ${s.rateProblem}` : null)),
    line(`⚠ Smeny dlhšie ako ${LONG_MINUTES / 60} h`, shifts.filter(isLong)),
    line("⚠ Smeny zapísané s iným časom ako na serveri", shifts.filter((s) => s.loggedLate)),
    line("✎ Smeny, ktorým vodič opravil čas", shifts.filter((s) => s.editedText)),
  ].filter(Boolean);
}

/** "8 dní", with the hours if the employee's day shifts are paid by the hour (DriverSummary.dayShiftsText). */
export const dayShiftsText = (s) => count(s.dayShifts, "deň", "dni", "dní")
  + (s.rates.some((r) => r.dayHourly) ? ` (${hm(s.minutes - s.nightShiftMinutes)} h)` : "");
