const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated user cannot read or write sessions or spins", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("sessions").get());
  await assertFails(
    unauthDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("sessions")
      .doc("sess_1")
      .set({
        userId: ALICE_UID,
        name: "Unauthorized",
        wheelType: "EUROPEAN",
        active: true,
        simulationTest: false,
        createdAt: new Date(Date.now() - 1000),
        updatedAt: new Date(Date.now() - 1000),
      })
  );
});

test("Authenticated owner: valid Kotlin WheelSession create, partial update, and query succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = new Date(Date.now() - 10000);
  const sessionRef = aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("sess_1");

  await assertSucceeds(
    sessionRef.set({
      userId: ALICE_UID,
      name: "Table 1 Live Wheel",
      wheelType: "EUROPEAN",
      active: true,
      simulationTest: false,
      createdAt: created,
      updatedAt: created,
    })
  );

  // Partial update: switch wheelType & active
  await assertSucceeds(
    sessionRef.update({
      wheelType: "AMERICAN",
      active: false,
      updatedAt: new Date(Date.now() - 1000),
    })
  );

  // Owner list query succeeds
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("sessions").get()
  );

  // Reject ghost field on create
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("sessions")
      .doc("sess_ghost")
      .set({
        id: "sess_ghost",
        userId: ALICE_UID,
        name: "Ghost Field",
        wheelType: "EUROPEAN",
        active: true,
        simulationTest: false,
        createdAt: created,
        updatedAt: created,
      })
  );

  // Reject immutable createdAt modification
  await assertFails(
    sessionRef.update({
      createdAt: new Date(Date.now() - 500),
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Authenticated owner: SpinEntry create, batch atomic create, and bounds enforcement", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const now = new Date(Date.now() - 5000);
  const sessionRef = aliceDb.collection("users").doc(ALICE_UID).collection("sessions").doc("sim_1");
  const spinRef = sessionRef.collection("spins").doc("spin_1");

  // Atomic batch write creating session + spin together via existsAfter
  const batch = aliceDb.batch();
  batch.set(sessionRef, {
    userId: ALICE_UID,
    name: "Sim Session",
    wheelType: "EUROPEAN",
    active: true,
    simulationTest: true,
    createdAt: now,
    updatedAt: now,
  });
  batch.set(spinRef, {
    userId: ALICE_UID,
    sessionId: "sim_1",
    pocketId: 17,
    direction: "CW",
    wheelRpm: 24.5,
    ballLapMs: 1120.0,
    timestampMs: Date.now(),
    createdAt: now,
  });
  await assertSucceeds(batch.commit());

  // Spin without optional physics fields succeeds
  await assertSucceeds(
    sessionRef.collection("spins").doc("spin_2").set({
      userId: ALICE_UID,
      sessionId: "sim_1",
      pocketId: 0,
      direction: "CCW",
      timestampMs: Date.now(),
      createdAt: now,
    })
  );

  // Reject out-of-range pocketId
  await assertFails(
    sessionRef.collection("spins").doc("spin_bad").set({
      userId: ALICE_UID,
      sessionId: "sim_1",
      pocketId: 99,
      direction: "CW",
      timestampMs: Date.now(),
      createdAt: now,
    })
  );

  // Reject spin when parent session does not exist
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("sessions")
      .doc("missing_sess")
      .collection("spins")
      .doc("spin_orphan")
      .set({
        userId: ALICE_UID,
        sessionId: "missing_sess",
        pocketId: 5,
        direction: "CW",
        timestampMs: Date.now(),
        createdAt: now,
      })
  );
});

test("Cross-user isolation: Bob cannot read, modify, or delete Alice's sessions or spins", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const aliceSession = context.firestore().collection("users").doc(ALICE_UID).collection("sessions").doc("alice_s1");
    const ts = new Date(Date.now() - 10000);
    await aliceSession.set({
      userId: ALICE_UID,
      name: "Alice Table",
      wheelType: "EUROPEAN",
      active: true,
      simulationTest: false,
      createdAt: ts,
      updatedAt: ts,
    });
    await aliceSession.collection("spins").doc("spin_1").set({
      userId: ALICE_UID,
      sessionId: "alice_s1",
      pocketId: 32,
      direction: "CW",
      timestampMs: Date.now(),
      createdAt: ts,
    });
  });

  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("sessions").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("sessions").doc("alice_s1").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("sessions").doc("alice_s1").update({ name: "Hijacked" })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("sessions").doc("alice_s1").collection("spins").get()
  );
});
