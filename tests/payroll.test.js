// The web app's payroll logic (web/payroll.js) on the same cases as SharedPayrollTest.kt in the Android app.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { holidays, monthProblems, pastRatesAfter, ratesAt, summarize, wallMinutes } from "../web/payroll.js";

const cases = JSON.parse(readFileSync(new URL("payroll-cases.json", import.meta.url)));
const shiftOf = ([start, end, night = null]) => {
  const s = new Date(start), e = new Date(end);
  return { driverId: "d", start: s, end: e, night, worked: wallMinutes(s, e) };
};

for (const c of cases) {
  test(c.name, () => {
    const s = summarize({ id: "d", name: "Anna", weeklyHours: 40, ...c.driver }, c.shifts.map(shiftOf), [], new Date(`${c.month}-01T00:00`));
    assert.equal(s.amount, c.amount);
    assert.equal(s.dayShifts, c.dayShifts);
    assert.equal(s.nightShiftMinutes, c.nightMinutes);
    assert.equal(s.minutes, c.minutes);
    assert.equal(s.rateProblem, c.problem ?? null);
  });
}

test("new rates from a day, a correction, a superseded future change", () => {
  const d = { type: "PART_TIME", rate: 6 };
  const raised = { ...d, rate: 7, pastRates: pastRatesAfter(d, { type: "PART_TIME", rate: 7 }, "2027-01-01") };
  assert.equal(ratesAt(raised, "2026-12-31").rate, 6);
  assert.equal(ratesAt(raised, "2027-01-01").rate, 7);
  assert.equal(pastRatesAfter(d, { type: "PART_TIME", rate: 7 }, null).length, 0);
  const earlier = { ...raised, rate: 8, pastRates: pastRatesAfter(raised, { type: "PART_TIME", rate: 8 }, "2026-12-01") };
  assert.deepEqual(["2026-11-30", "2026-12-01", "2027-01-01"].map((k) => ratesAt(earlier, k).rate), [6, 8, 8]);
});

test("holidays 2026", () => {
  const h = holidays(2026);
  for (const day of ["2026-04-03", "2026-04-06", "2026-12-24"]) assert.ok(h.has(day), day);
  for (const day of ["2026-11-17", "2026-05-08", "2026-09-15"]) assert.ok(!h.has(day), day);
});

test("problems of the month", () => {
  const long = shiftOf(["2026-12-03T07:05", "2026-12-04T02:05"]);
  const s = summarize({ id: "d", name: "Anna", type: "PART_TIME", rate: 5, weeklyHours: 40 }, [long], [], new Date("2026-12-01T00:00"));
  assert.deepEqual(monthProblems([s], [long, { ...long, end: null, worked: 0 }], []),
    ["⚠ Neukončené smeny (nezapočítavajú sa): Anna", "⚠ Smeny dlhšie ako 14 h: Anna"]);
});
