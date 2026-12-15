// The real web app in Chrome against the emulators: the month overview and a raise that leaves older months alone.
import test from "node:test";
import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { chromium } from "playwright-core";
import { initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { doc, getDoc, setDoc } from "firebase/firestore";

const pad = (n) => String(n).padStart(2, "0");
const now = new Date();
const month = (shift) => { const d = new Date(now.getFullYear(), now.getMonth() + shift, 1); return `${d.getFullYear()}-${pad(d.getMonth() + 1)}`; };

test("office: overview, warnings, raise from this month", { timeout: 120000 }, async () => {
  const env = await initializeTestEnvironment({
    projectId: "demo-libreta", firestore: { host: "127.0.0.1", port: 8080, rules: readFileSync(new URL("../firestore.rules", import.meta.url), "utf8") },
  });
  const res = await fetch("http://127.0.0.1:9099/identitytoolkit.googleapis.com/v1/accounts:signUp?key=x", {
    method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify({ email: "boss@example.com", password: "secret1", returnSecureToken: true }),
  });
  const uid = (await res.json()).localId;
  const admin = (f) => env.withSecurityRulesDisabled((c) => f(c.firestore()));
  await admin(async (db) => {
    await setDoc(doc(db, `owners/${uid}`), { email: "boss@example.com" });
    await setDoc(doc(db, "drivers/d1"), { name: "Anna", type: "EMPLOYEE", rate: 0, dayRate: 6.5, nightRate: 7.5, active: true, joinCode: "ABCDEFGH" });
    for (const m of [month(-1), month(0)]) await setDoc(doc(db, `drivers/d1/shifts/${m}`), { start: `${m}-01T06:00`, end: `${m}-01T22:00`, night: false });
  });

  const browser = await chromium.launch({ channel: "chrome", headless: true });
  try {
    const page = await browser.newPage();
    const errors = [];
    page.on("pageerror", (e) => errors.push(String(e)));
    await page.goto("http://127.0.0.1:5000/");
    await page.click("#office-toggle");
    await page.fill("#office-email", "boss@example.com");
    await page.fill("#office-password", "secret1");
    await page.click("#office-form button[type=submit]");
    const list = page.locator("#office-list");
    await list.getByText("6,50 €", { exact: false }).first().waitFor();
    const warnings = await page.textContent("#office-warnings");
    assert.match(warnings, /Anna: 6,50 € za celý deň je nezvyčajne málo/);
    assert.match(warnings, /dlhšie ako 14 h: Anna/);

    await page.click('#office-tabs [data-tab="drivers"]');
    await page.click('[data-edit="d1"] .title');
    await page.check("input[name=dayHourly]");
    await page.click("#dialog-ok");
    await page.locator("input[name=from]").waitFor();
    assert.equal(await page.inputValue("input[name=from]"), `${month(0)}-01`);
    await page.click("#dialog-ok");
    await page.locator("#office-driver-list").getByText("6,50 €/h", { exact: false }).waitFor();

    // The screen shows the change at once, the server has it a moment later.
    let saved;
    for (let i = 0; i < 50 && !saved?.pastRates; i++) {
      await page.waitForTimeout(100);
      await admin(async (db) => { saved = (await getDoc(doc(db, "drivers/d1"))).data(); });
    }
    assert.deepEqual(saved.pastRates, [{ before: `${month(0)}-01`, type: "EMPLOYEE", rate: 0, dayRate: 6.5, dayHourly: false, nightRate: 7.5 }]);

    await page.click('#office-tabs [data-tab="month"]');
    await list.getByText("104,00 €", { exact: false }).waitFor(); // 16 h × 6,50 €
    for (const [button, name] of [["office-export", /\.csv$/], ["office-basis", /\.pdf$/], ["office-sheets", /\.pdf$/]]) {
      await page.click("#office-menu-button");
      const [download] = await Promise.all([page.waitForEvent("download"), page.click(`#${button}`)]);
      assert.match(download.suggestedFilename(), name);
      if (button === "office-export") assert.match(readFileSync(await download.path(), "utf8"), /;6,50;;7,50;104,00;/);
    }
    await page.click("#office-prev");
    await page.waitForFunction(() => /16:00 h\n6,50 €/.test(document.getElementById("office-list").textContent)); // the older month stays
    await page.click("#office-list .driver-row");
    await page.locator("#office-totals").getByText("deň 6,50 € · noc", { exact: false }).waitFor();
    assert.deepEqual(errors, []);
  } finally {
    await browser.close();
    await env.cleanup();
  }
});
