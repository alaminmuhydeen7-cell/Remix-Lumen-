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

function validConversation(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    title: "Quantum computing basics",
    lastMessagePreview: "Qubits use superposition to process probabilities.",
    searchMode: "SEARCH",
    messageCount: 2,
    pinned: false,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validMessage(uid, conversationId, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    conversationId,
    role: "ASSISTANT",
    content: "Quantum bits (qubits) can represent both 0 and 1 simultaneously.",
    mode: "SEARCH",
    followUps: ["How does entanglement work?", "What are real-world uses?"],
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

test("Unauthenticated users cannot read or write conversations or messages", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("conversations").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1")
      .set(validConversation(ALICE_UID))
  );
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1")
      .collection("messages").doc("msg_1")
      .set(validMessage(ALICE_UID, "conv_1"))
  );
});

test("Owner can list empty collections, create, rename, pin, and delete conversations", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const convRef = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1");

  // Empty list query matches repository observeConversations()
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations")
      .orderBy("updatedAt", "desc").get()
  );

  await assertSucceeds(convRef.set(validConversation(ALICE_UID)));

  // Partial update: rename & pin while keeping createdAt unchanged
  await assertSucceeds(
    convRef.update({
      title: "Quantum Physics Primer",
      pinned: true,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject ghost field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_ghost")
      .set(validConversation(ALICE_UID, { isAdmin: true }))
  );

  // Reject @DocumentId `id` field inside document body
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_id")
      .set(validConversation(ALICE_UID, { id: "conv_id" }))
  );

  // Reject immutable createdAt modification
  await assertFails(
    convRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Reject future timestamp
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_future")
      .set(validConversation(ALICE_UID, { createdAt: new Date(Date.now() + 60000) }))
  );

  // Reject oversized title
  await assertFails(
    convRef.update({
      title: "a".repeat(121),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  await assertSucceeds(convRef.delete());
});

test("Owner can create, update, list, and delete messages with followUps and attachmentLabel", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const convRef = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_1");
  await assertSucceeds(convRef.set(validConversation(ALICE_UID)));

  const msgRef = convRef.collection("messages").doc("msg_1");
  await assertSucceeds(
    msgRef.set(validMessage(ALICE_UID, "conv_1", { role: "USER", attachmentLabel: "Attached photo", followUps: [] }))
  );

  // List matches repository observeMessages()
  await assertSucceeds(
    convRef.collection("messages").orderBy("createdAt", "asc").get()
  );

  // Update assistant content & followUps
  await assertSucceeds(
    msgRef.update({
      content: "Updated synthesized answer.",
      followUps: ["Next question"],
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject role mutation
  await assertFails(
    msgRef.update({
      role: "ASSISTANT",
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Reject too many followUps
  await assertFails(
    msgRef.update({
      followUps: ["1", "2", "3", "4", "5", "6"],
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Reject mismatched conversationId
  await assertFails(
    convRef.collection("messages").doc("msg_bad")
      .set(validMessage(ALICE_UID, "other_conv"))
  );

  await assertSucceeds(msgRef.delete());
});

test("Cross-user access is strictly denied for conversations and messages", async () => {
  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const bobConv = ctx.firestore().collection("users").doc(BOB_UID).collection("conversations").doc("bob_c1");
    await bobConv.set(validConversation(BOB_UID));
    await bobConv.collection("messages").doc("bob_m1").set(validMessage(BOB_UID, "bob_c1"));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobConvRef = aliceDb.collection("users").doc(BOB_UID).collection("conversations").doc("bob_c1");
  await assertFails(bobConvRef.get());
  await assertFails(aliceDb.collection("users").doc(BOB_UID).collection("conversations").get());
  await assertFails(bobConvRef.update({ title: "Hijacked", updatedAt: new Date(Date.now() - 500) }));
  await assertFails(bobConvRef.delete());
  await assertFails(bobConvRef.collection("messages").get());
  await assertFails(bobConvRef.collection("messages").doc("bob_m1").delete());

  // Spoofing another userId inside own path also fails
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("spoof")
      .set(validConversation(BOB_UID))
  );
});

function validMemory(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    content: "Prefers concise Kotlin and Jetpack Compose examples.",
    category: "PREFERENCE",
    source: "AUTO",
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

function validPreferences(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    preferredLanguage: "Spanish",
    codingStack: "Kotlin, Jetpack Compose, TypeScript",
    responseStyle: "Concise and practical",
    memoryEnabled: true,
    autoSaveMemories: true,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

test("TRANSLATE and BUILD modes are accepted on conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const transConv = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_trans");
  await assertSucceeds(transConv.set(validConversation(ALICE_UID, { searchMode: "TRANSLATE" })));
  await assertSucceeds(
    transConv.collection("messages").doc("msg_t1")
      .set(validMessage(ALICE_UID, "conv_trans", { mode: "TRANSLATE" }))
  );

  const buildConv = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_build");
  await assertSucceeds(buildConv.set(validConversation(ALICE_UID, { searchMode: "BUILD" })));
  await assertSucceeds(
    buildConv.collection("messages").doc("msg_b1")
      .set(validMessage(ALICE_UID, "conv_build", { mode: "BUILD" }))
  );

  // Unknown mode rejected
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_bad")
      .set(validConversation(ALICE_UID, { searchMode: "INVALID" }))
  );
});

test("Owner can manage memories while unauthenticated, cross-user, and invalid writes fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const memCol = aliceDb.collection("users").doc(ALICE_UID).collection("memories");
  const memRef = memCol.doc("mem_1");

  // Unauthenticated denied
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("memories").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1")
      .set(validMemory(ALICE_UID))
  );

  // Empty list allowed for owner
  await assertSucceeds(memCol.orderBy("updatedAt", "desc").get());

  // Valid create and update
  await assertSucceeds(memRef.set(validMemory(ALICE_UID)));
  await assertSucceeds(
    memRef.update({
      content: "Prefers Kotlin Compose and clean Material 3 UI.",
      category: "STYLE",
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject oversized content, invalid category, ghost field, and immutable createdAt change
  await assertFails(memCol.doc("mem_big").set(validMemory(ALICE_UID, { content: "x".repeat(301) })));
  await assertFails(memCol.doc("mem_cat").set(validMemory(ALICE_UID, { category: "SECRET" })));
  await assertFails(memCol.doc("mem_ghost").set(validMemory(ALICE_UID, { extra: true })));
  await assertFails(
    memRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Cross-user denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("memories").doc("mem_1").delete());

  await assertSucceeds(memRef.delete());
});

test("Owner can manage profile preferences while invalid doc IDs and cross-user access fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const prefRef = aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("profile");

  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("preferences").doc("profile").get());
  await assertSucceeds(prefRef.set(validPreferences(ALICE_UID)));
  await assertSucceeds(
    prefRef.update({
      preferredLanguage: "French",
      memoryEnabled: false,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Only 'profile' doc ID is allowed
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("preferences").doc("other")
      .set(validPreferences(ALICE_UID))
  );

  // Oversized codingStack & ghost field rejected
  await assertFails(
    prefRef.update({
      codingStack: "a".repeat(161),
      updatedAt: new Date(Date.now() - 400),
    })
  );
  await assertFails(
    prefRef.update({
      admin: true,
      updatedAt: new Date(Date.now() - 400),
    })
  );

  // Cross-user denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("profile").get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("preferences").doc("profile")
      .update({ preferredLanguage: "German", updatedAt: new Date(Date.now() - 400) })
  );

  await assertSucceeds(prefRef.delete());
});

function validPlannerItem(uid, overrides = {}) {
  const now = new Date(Date.now() - 2000);
  return {
    userId: uid,
    kind: "SCHEDULE",
    title: "Morning design review",
    notes: "Review mobile layout wireframes and sprint goals",
    dateLabel: "2026-12-20",
    timeLabel: "09:30 AM",
    priority: "HIGH",
    completed: false,
    progress: 0,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

test("PLAN and CREATE modes are accepted on conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const planConv = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_plan");
  await assertSucceeds(planConv.set(validConversation(ALICE_UID, { searchMode: "PLAN" })));
  await assertSucceeds(
    planConv.collection("messages").doc("msg_p1")
      .set(validMessage(ALICE_UID, "conv_plan", { mode: "PLAN" }))
  );

  const createConv = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_create");
  await assertSucceeds(createConv.set(validConversation(ALICE_UID, { searchMode: "CREATE" })));
  await assertSucceeds(
    createConv.collection("messages").doc("msg_c1")
      .set(validMessage(ALICE_UID, "conv_create", { mode: "CREATE" }))
  );
});

test("IDEAS mode is accepted on conversations and messages", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const ideasConv = aliceDb.collection("users").doc(ALICE_UID).collection("conversations").doc("conv_ideas");
  await assertSucceeds(ideasConv.set(validConversation(ALICE_UID, { searchMode: "IDEAS" })));
  await assertSucceeds(
    ideasConv.collection("messages").doc("msg_i1")
      .set(validMessage(ALICE_UID, "conv_ideas", { mode: "IDEAS" }))
  );
});

test("Owner can manage plannerItems while unauthenticated, cross-user, and invalid writes fail", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const unauthDb = testEnv.unauthenticatedContext().firestore();

  const col = aliceDb.collection("users").doc(ALICE_UID).collection("plannerItems");
  const itemRef = col.doc("item_1");

  // Unauthenticated denied
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).collection("plannerItems").get());
  await assertFails(
    unauthDb.collection("users").doc(ALICE_UID).collection("plannerItems").doc("item_1")
      .set(validPlannerItem(ALICE_UID))
  );

  // Empty list allowed for owner
  await assertSucceeds(col.orderBy("updatedAt", "desc").get());

  // Valid create and update
  await assertSucceeds(itemRef.set(validPlannerItem(ALICE_UID)));
  await assertSucceeds(
    itemRef.update({
      completed: true,
      progress: 100,
      updatedAt: new Date(Date.now() - 500),
    })
  );

  // Reject invalid kind, progress out of bounds, ghost field, and immutable createdAt change
  await assertFails(col.doc("bad_kind").set(validPlannerItem(ALICE_UID, { kind: "OTHER" })));
  await assertFails(col.doc("bad_prog").set(validPlannerItem(ALICE_UID, { progress: 120 })));
  await assertFails(col.doc("bad_ghost").set(validPlannerItem(ALICE_UID, { extra: true })));
  await assertFails(
    itemRef.update({
      createdAt: new Date(Date.now() - 100),
      updatedAt: new Date(Date.now() - 100),
    })
  );

  // Cross-user denied
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("plannerItems").doc("item_1").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("plannerItems").doc("item_1").delete());

  await assertSucceeds(itemRef.delete());
});


