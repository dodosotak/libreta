// Firestore rules around pay and access. Run with: npm run test:all
import test, { after, before, beforeEach } from "node:test";
import { readFileSync } from "node:fs";
import { assertFails, assertSucceeds, initializeTestEnvironment } from "@firebase/rules-unit-testing";
import { deleteDoc, doc, getDoc, setDoc, updateDoc, writeBatch } from "firebase/firestore";

let env;
const as = (uid) => env.authenticatedContext(uid).firestore();
const past = [{ before: "2026-12-01", type: "PART_TIME", rate: 5, dayRate: null, dayHourly: false, nightRate: null }];

before(async () => {
  env = await initializeTestEnvironment({
    projectId: "demo-rules", firestore: { host: "127.0.0.1", port: 8080, rules: readFileSync(new URL("../firestore.rules", import.meta.url), "utf8") },
  });
});
after(() => env.cleanup());
beforeEach(async () => {
  await env.clearFirestore();
  await env.withSecurityRulesDisabled(async (c) => {
    const db = c.firestore();
    for (const [path, data] of Object.entries({
      "owners/owner": {}, "managers/manager": {}, "accountants/accountant": {}, "closures/2026-11": {}, "meta/app": { officeCode: 33 },
      "joinCodes/OLDCODE2": { driverId: "d1" },
      "drivers/d1": { name: "Anna", type: "PART_TIME", rate: 6, active: true, uid: "phone", joinCode: "OLDCODE2" },
      "drivers/d1/shifts/a": { start: "2026-11-03T06:00", end: "2026-11-03T14:00" },
    })) await setDoc(doc(db, path), data);
  });
});

test("rates and their history: owner and manager write, nobody else", async () => {
  for (const uid of ["owner", "manager"]) await assertSucceeds(updateDoc(doc(as(uid), "drivers/d1"), { rate: 7, dayHourly: true, pastRates: past }));
  for (const uid of ["accountant", "phone", "stranger"]) await assertFails(updateDoc(doc(as(uid), "drivers/d1"), { rate: 99, pastRates: past }));
  await assertFails(updateDoc(doc(as("phone"), "drivers/d1"), { pastRates: past }));
});

test("unlinking changes the join code, the old one stops working", async () => {
  const db = as("owner");
  const batch = writeBatch(db);
  batch.update(doc(db, "drivers/d1"), { uid: null, joinCode: "NEWCODE2" });
  batch.set(doc(db, "joinCodes/NEWCODE2"), { driverId: "d1" });
  batch.delete(doc(db, "joinCodes/OLDCODE2"));
  await assertSucceeds(batch.commit());
  await assertFails(updateDoc(doc(as("phone"), "drivers/d1"), { uid: "phone", linkCode: "OLDCODE2" }));
  await assertSucceeds(updateDoc(doc(as("newphone"), "drivers/d1"), { uid: "newphone", linkCode: "NEWCODE2" }));
});

test("the newest version: everybody signed in reads, only the owner writes", async () => {
  for (const uid of ["phone", "manager"]) {
    await assertSucceeds(getDoc(doc(as(uid), "meta/app")));
    await assertFails(setDoc(doc(as(uid), "meta/app"), { officeCode: 99 }));
  }
  await assertFails(getDoc(doc(env.unauthenticatedContext().firestore(), "meta/app")));
  await assertSucceeds(setDoc(doc(as("owner"), "meta/app"), { officeCode: 34 }));
});

test("a closed month can't be changed", async () => {
  for (const uid of ["owner", "phone"]) await assertFails(deleteDoc(doc(as(uid), "drivers/d1/shifts/a")));
});
