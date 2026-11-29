import { readFileSync } from "node:fs";
import { afterAll, beforeAll, beforeEach, describe, test } from "vitest";
import {
  assertFails,
  assertSucceeds,
  initializeTestEnvironment,
  type RulesTestEnvironment,
} from "@firebase/rules-unit-testing";
import {
  Timestamp,
  deleteDoc,
  doc,
  getDoc,
  increment,
  serverTimestamp,
  setDoc,
  updateDoc,
  writeBatch,
  type Firestore,
} from "firebase/firestore";

/** Stand-in for an encrypted value: "e1:" + base64 of `bytes` bytes (the rules check the form, not the content). */
function cipher(bytes = 40, fill = 1): string {
  return "e1:" + Buffer.alloc(bytes, fill).toString("base64");
}

const ALICE = "alice";
const BOB = "bob";

let env: RulesTestEnvironment;

beforeAll(async () => {
  env = await initializeTestEnvironment({
    projectId: "demo-shiodoki",
    firestore: { rules: readFileSync("firestore.rules", "utf8") },
  });
});

afterAll(async () => {
  await env.cleanup();
});

beforeEach(async () => {
  await env.clearFirestore();
});

function dbAs(uid: string | null): Firestore {
  const ctx = uid ? env.authenticatedContext(uid) : env.unauthenticatedContext();
  return ctx.firestore() as unknown as Firestore;
}

function newTask(overrides: Record<string, unknown> = {}) {
  return {
    name: cipher(),
    memo: "",
    priority: "NOW",
    completed: false,
    completedAt: null,
    deleted: false,
    totalMinutes: 0,
    sessionCount: 0,
    createdAt: Timestamp.fromDate(new Date("2026-10-01T00:00:00Z")),
    updatedAt: serverTimestamp(),
    updatedBy: "desktop",
    ...overrides,
  };
}

async function seedTask(uid: string, taskId: string) {
  await assertSucceeds(setDoc(doc(dbAs(uid), `users/${uid}/tasks/${taskId}`), newTask()));
}

describe("tasks", () => {
  test("owner can create and read a valid task", async () => {
    const db = dbAs(ALICE);
    await assertSucceeds(setDoc(doc(db, `users/${ALICE}/tasks/t1`), newTask()));
    await assertSucceeds(getDoc(doc(db, `users/${ALICE}/tasks/t1`)));
  });

  test("other users and anonymous callers are denied", async () => {
    await seedTask(ALICE, "t1");
    await assertFails(getDoc(doc(dbAs(BOB), `users/${ALICE}/tasks/t1`)));
    await assertFails(getDoc(doc(dbAs(null), `users/${ALICE}/tasks/t1`)));
    await assertFails(setDoc(doc(dbAs(BOB), `users/${ALICE}/tasks/t2`), newTask()));
  });

  test.each(["NOW", "ROUTINE", "SOONER", "ANYTIME", "SOMEDAY", "BREAK", "INBOX"])(
    "accepts priority %s",
    async (priority) => {
      await assertSucceeds(setDoc(doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`), newTask({ priority })));
    },
  );

  test.each(["なし", "", "HIGH", "now", "inbox"])("rejects priority %j", async (priority) => {
    await assertFails(setDoc(doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`), newTask({ priority })));
  });

  test("names and memos must be encrypted; an empty memo may stay empty", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    await assertSucceeds(setDoc(ref, newTask({ memo: cipher(100) })));
    await assertFails(setDoc(ref, newTask({ name: "Write requirements" })));
    await assertFails(setDoc(ref, newTask({ memo: "plain note" })));
    await assertFails(setDoc(ref, newTask({ name: "e1:not base64!" })));
    await assertFails(updateDoc(ref, { name: "Renamed", updatedAt: serverTimestamp() }));
  });

  test("size limits fit the encrypted form of 200 / 5000 characters", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    // 200 characters x 3 bytes + 28 = 628 bytes -> 840 base64 characters; 5000 -> 15028 bytes -> 20040 characters.
    await assertSucceeds(setDoc(ref, newTask({ name: cipher(628), memo: cipher(15028) })));
    await assertFails(setDoc(ref, newTask({ name: cipher(750) })));
    await assertFails(setDoc(ref, newTask({ memo: cipher(15750) })));
  });

  test("rejects empty names, unknown fields and client-side updatedAt", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    await assertFails(setDoc(ref, newTask({ name: "" })));
    await assertFails(setDoc(ref, newTask({ name: "e1:" })));
    await assertFails(setDoc(ref, newTask({ extra: 1 })));
    await assertFails(setDoc(ref, newTask({ updatedAt: Timestamp.now() })));
    await assertFails(setDoc(ref, newTask({ totalMinutes: -1 })));
  });

  test("owner can update fields and increment totals", async () => {
    await seedTask(ALICE, "t1");
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    await assertSucceeds(updateDoc(ref, { priority: "SOONER", updatedAt: serverTimestamp(), updatedBy: "android" }));
    await assertSucceeds(
      updateDoc(ref, {
        totalMinutes: increment(30),
        sessionCount: increment(1),
        updatedAt: serverTimestamp(),
        updatedBy: "desktop",
      }),
    );
  });

  test("sortOrder is optional and must be a number", async () => {
    const db = dbAs(ALICE);
    await assertSucceeds(setDoc(doc(db, `users/${ALICE}/tasks/t1`), newTask({ sortOrder: 1_790_000_000_000 })));
    await assertFails(setDoc(doc(db, `users/${ALICE}/tasks/t2`), newTask({ sortOrder: "1" })));
    await assertFails(setDoc(doc(db, `users/${ALICE}/tasks/t3`), newTask({ sortOrder: null })));
    const ref = doc(db, `users/${ALICE}/tasks/t1`);
    // A drop writes the position (a midpoint, so not an integer) together with the new priority.
    await assertSucceeds(
      updateDoc(ref, {
        priority: "SOONER",
        sortOrder: 1_790_000_000_500.5,
        updatedAt: serverTimestamp(),
        updatedBy: "android",
      }),
    );
    await assertFails(updateDoc(ref, { sortOrder: true, updatedAt: serverTimestamp(), updatedBy: "android" }));
  });

  test("updates must refresh updatedAt and keep createdAt", async () => {
    await seedTask(ALICE, "t1");
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    await assertFails(updateDoc(ref, { priority: "SOONER" }));
    await assertFails(updateDoc(ref, { createdAt: Timestamp.now(), updatedAt: serverTimestamp() }));
  });

  test("hard delete is denied (soft delete only)", async () => {
    await seedTask(ALICE, "t1");
    const ref = doc(dbAs(ALICE), `users/${ALICE}/tasks/t1`);
    await assertFails(deleteDoc(ref));
    await assertSucceeds(updateDoc(ref, { deleted: true, updatedAt: serverTimestamp() }));
  });
});

describe("sessions", () => {
  const session = {
    taskId: "t1",
    taskName: cipher(),
    startedAt: Timestamp.fromDate(new Date("2026-10-01T09:00:00Z")),
    endedAt: Timestamp.fromDate(new Date("2026-10-01T09:30:00Z")),
    elapsedMinutes: 30,
    endReason: "interval",
    device: "ubuntu-desktop",
  };

  test("session end is written together with the task increment", async () => {
    await seedTask(ALICE, "t1");
    const db = dbAs(ALICE);
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${ALICE}/sessions/s1`), session);
    batch.update(doc(db, `users/${ALICE}/tasks/t1`), {
      totalMinutes: increment(30),
      sessionCount: increment(1),
      updatedAt: serverTimestamp(),
      updatedBy: "desktop",
    });
    await assertSucceeds(batch.commit());
  });

  test("android session ended by screen off is written with the task increment", async () => {
    await seedTask(ALICE, "t1");
    const db = dbAs(ALICE);
    const batch = writeBatch(db);
    batch.set(doc(db, `users/${ALICE}/sessions/s1`), {
      ...session,
      elapsedMinutes: 7,
      endReason: "screen_off",
      device: "Pixel 8",
    });
    batch.update(doc(db, `users/${ALICE}/tasks/t1`), {
      totalMinutes: increment(7),
      sessionCount: increment(1),
      updatedAt: serverTimestamp(),
      updatedBy: "android",
    });
    await assertSucceeds(batch.commit());
  });

  test("desktop overtime session past the stop time is accepted", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/sessions/s1`);
    await assertSucceeds(setDoc(ref, { ...session, endReason: "screen_off", overtime: true }));
  });

  test("sessions are append-only", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/sessions/s1`);
    await assertSucceeds(setDoc(ref, session));
    await assertFails(updateDoc(ref, { elapsedMinutes: 99 }));
    await assertFails(deleteDoc(ref));
  });

  test("rejects invalid sessions", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/sessions/s1`);
    await assertFails(setDoc(ref, { ...session, taskName: "Write requirements" }));
    await assertFails(setDoc(ref, { ...session, endReason: "unknown" }));
    await assertFails(setDoc(ref, { ...session, overtime: "yes" }));
    await assertFails(setDoc(ref, { ...session, endedAt: session.startedAt, startedAt: session.endedAt }));
    await assertFails(setDoc(doc(dbAs(BOB), `users/${ALICE}/sessions/s2`), session));
  });
});

describe("state", () => {
  test("desktop status can be written by the owner", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/state/desktop`);
    await assertSucceeds(
      setDoc(ref, {
        status: "running",
        currentTaskId: "t1",
        currentTaskName: cipher(),
        startedAt: Timestamp.now(),
        nextPromptAt: Timestamp.now(),
        heartbeatAt: serverTimestamp(),
        device: "ubuntu-desktop",
      }),
    );
    await assertSucceeds(setDoc(ref, { status: "stopped", heartbeatAt: serverTimestamp(), device: "ubuntu-desktop" }));
    await assertSucceeds(getDoc(ref));
    await assertFails(getDoc(doc(dbAs(BOB), `users/${ALICE}/state/desktop`)));
  });

  test("rejects unknown desktop status, a plain task name and leave time fields", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/state/desktop`);
    await assertFails(
      setDoc(ref, {
        status: "running",
        currentTaskId: "t1",
        currentTaskName: "Write requirements",
        heartbeatAt: serverTimestamp(),
        device: "pc",
      }),
    );
    await assertFails(setDoc(ref, { status: "busy", heartbeatAt: serverTimestamp(), device: "pc" }));
    await assertFails(
      setDoc(ref, {
        status: "idle",
        heartbeatAt: serverTimestamp(),
        device: "pc",
        leaveTime: Timestamp.now(),
      }),
    );
  });

  test("preferences store last-selected and next task", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/state/preferences`);
    await assertSucceeds(setDoc(ref, { lastSelectedTaskId: "t1", nextTaskId: null, updatedAt: serverTimestamp() }));
    await assertFails(setDoc(ref, { lastSelectedTaskId: 1, updatedAt: serverTimestamp() }));
  });

  // A wrapped 32-byte key: "e1:" + base64(12 + 32 + 16 bytes).
  const wrapped = "e1:" + Buffer.alloc(60, 7).toString("base64");
  const keys = {
    v: 1,
    passphrase: { kdf: "PBKDF2-SHA256", iterations: 600000, salt: "c2FsdHNhbHRzYWx0c2FsdA==", wrappedKey: wrapped },
    recovery: { kdf: "HKDF-SHA256", salt: "cmVjb3ZlcnlyZWNvdmVyeQ==", wrappedKey: wrapped },
    updatedAt: serverTimestamp(),
  };

  test("the owner can create, read and re-wrap the keys, but never delete them", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/state/keys`);
    await assertSucceeds(setDoc(ref, keys));
    await assertSucceeds(getDoc(ref));
    await assertSucceeds(
      updateDoc(ref, { passphrase: { ...keys.passphrase, salt: "bmV3c2FsdA==" }, updatedAt: serverTimestamp() }),
    );
    await assertFails(deleteDoc(ref));
    await assertFails(getDoc(doc(dbAs(BOB), `users/${ALICE}/state/keys`)));
    await assertFails(setDoc(doc(dbAs(BOB), `users/${ALICE}/state/keys`), keys));
  });

  test("rejects keys that are not wrapped, a weak KDF or unknown fields", async () => {
    const ref = doc(dbAs(ALICE), `users/${ALICE}/state/keys`);
    await assertFails(setDoc(ref, { ...keys, recovery: { ...keys.recovery, wrappedKey: "plain key" } }));
    await assertFails(setDoc(ref, { ...keys, passphrase: { ...keys.passphrase, iterations: 1000 } }));
    await assertFails(setDoc(ref, { ...keys, passphrase: { ...keys.passphrase, kdf: "MD5" } }));
    await assertFails(setDoc(ref, { ...keys, v: 2 }));
    await assertFails(setDoc(ref, { ...keys, dek: wrapped }));
    await assertFails(setDoc(ref, { ...keys, updatedAt: Timestamp.now() }));
  });

  test("other state documents are denied", async () => {
    await assertFails(setDoc(doc(dbAs(ALICE), `users/${ALICE}/state/other`), { a: 1 }));
  });
});
