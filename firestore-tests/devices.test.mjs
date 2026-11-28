import {after, before, beforeEach, describe, test} from "node:test";
import {assertFails, assertSucceeds} from "@firebase/rules-unit-testing";
import firebase from "firebase/compat/app";
import {createEnv, seed} from "./env.mjs";

const device = {
  name: "Google Pixel 8",
  platform: "android",
  appVersion: "0.2.2.0",
  createdAt: 1,
  lastSeenAt: 2,
  fcmToken: "token-a",
};

const pub = "A".repeat(43) + "=";
const otherPub = "B".repeat(43) + "=";
const cert = "C".repeat(43) + "=";
const proof = "D".repeat(43) + "=";
const revoked = {status: "revoked", revokeProof: proof, revokeEpoch: 2};

const wrap = {
  epoch: 2,
  v: 1,
  eph: pub,
  nonce: "bm9uY2Vub25jZW5v",
  ct: "Y2lwaGVydGV4dA==",
  createdAt: 4,
};

describe("users/{uid}/devices", () => {
  let env;

  before(async () => {
    env = await createEnv();
  });

  after(async () => {
    await env.cleanup();
  });

  beforeEach(async () => {
    await env.clearFirestore();
  });

  const as = (uid) => env.authenticatedContext(uid).firestore();

  test("the owner can register a device", async () => {
    await assertSucceeds(as("alice").doc("users/alice/devices/d1").set(device));
  });

  test("another user cannot read a device row", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(as("bob").doc("users/alice/devices/d1").get());
  });

  test("another user cannot list the devices", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(as("bob").collection("users/alice/devices").get());
  });

  test("another user cannot create a device row", async () => {
    await assertFails(as("bob").doc("users/alice/devices/d1").set(device));
  });

  test("another user cannot redirect an existing device's token", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(as("bob").doc("users/alice/devices/d1").update({fcmToken: "token-bob"}));
  });

  test("another user cannot delete a device row", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(as("bob").doc("users/alice/devices/d1").delete());
  });

  test("a signed-out caller cannot write a device row", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(
      env.unauthenticatedContext().firestore().doc("users/alice/devices/d1").update({fcmToken: "token-x"}),
    );
  });

  test("a signed-out caller cannot read a device row", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertFails(env.unauthenticatedContext().firestore().doc("users/alice/devices/d1").get());
  });

  test("the owner can sign a device out by clearing its token", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertSucceeds(
      as("alice").doc("users/alice/devices/d1").update({
        fcmToken: firebase.firestore.FieldValue.delete(),
        signedOutAt: 3,
      }),
    );
  });

  test("a field outside the allowlist is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, role: "admin"}));
  });

  test("the owner can set the device key, status and certificate", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertSucceeds(
      as("alice").doc("users/alice/devices/d1").update({devicePub: pub, status: "active", cert, certEpoch: 2}),
    );
  });

  test("a device key cannot be changed or removed once set", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "pending"});
    await assertFails(as("alice").doc("users/alice/devices/d1").update({devicePub: otherPub}));
    await assertFails(
      as("alice").doc("users/alice/devices/d1").update({devicePub: firebase.firestore.FieldValue.delete()}),
    );
  });

  test("an unknown status is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, status: "trusted"}));
  });

  test("a certificate needs its epoch and an epoch needs its certificate", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "active"});
    await assertFails(as("alice").doc("users/alice/devices/d1").update({cert}));
    await assertFails(as("alice").doc("users/alice/devices/d1").update({certEpoch: 2}));
  });

  test("a device row can only be created pending, never active or certified", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, devicePub: pub, status: "active"}));
    await assertFails(
      as("alice").doc("users/alice/devices/d1").set({...device, devicePub: pub, status: "pending", cert, certEpoch: 2}),
    );
    await assertSucceeds(as("alice").doc("users/alice/devices/d1").set({...device, devicePub: pub, status: "pending"}));
  });

  test("a certificate is only allowed on an active row with a device key", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "pending"});
    await assertFails(as("alice").doc("users/alice/devices/d1").update({cert, certEpoch: 2}));
    await seed(env, "users/alice/devices/d2", device);
    await assertFails(as("alice").doc("users/alice/devices/d2").update({status: "active", cert, certEpoch: 2}));
  });

  test("a revoked device cannot be made active again or get a new token", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, ...revoked});
    await assertFails(as("alice").doc("users/alice/devices/d1").update({status: "active"}));
    await assertFails(as("alice").doc("users/alice/devices/d1").update({fcmToken: "token-b"}));
    await assertFails(as("alice").doc("users/alice/devices/d1").update({lastSeenAt: 5}));
  });

  test("a revoked device's token can still be cleared", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, ...revoked});
    await assertSucceeds(
      as("alice").doc("users/alice/devices/d1").update({
        fcmToken: firebase.firestore.FieldValue.delete(),
        signedOutAt: 3,
      }),
    );
  });

  test("a revoked device row cannot be deleted", async () => {
    await seed(env, "users/alice/devices/d1", {...device, status: "revoked"});
    await assertFails(as("alice").doc("users/alice/devices/d1").delete());
  });

  test("revoking records a proof and drops the certificate and the push token", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "active", cert, certEpoch: 2});
    const del = firebase.firestore.FieldValue.delete();
    await assertSucceeds(
      as("alice").doc("users/alice/devices/d1").update({
        ...revoked,
        revokedAt: 9,
        cert: del,
        certEpoch: del,
        fcmToken: del,
      }),
    );
  });

  test("a revoke without its proof or epoch, or that keeps the token or certificate, is rejected", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "active", cert, certEpoch: 2});
    const ref = as("alice").doc("users/alice/devices/d1");
    const del = firebase.firestore.FieldValue.delete();
    await assertFails(ref.update({status: "revoked", revokeEpoch: 2, cert: del, certEpoch: del, fcmToken: del}));
    await assertFails(ref.update({status: "revoked", revokeProof: proof, cert: del, certEpoch: del, fcmToken: del}));
    await assertFails(ref.update({...revoked, cert: del, certEpoch: del}));
    await assertFails(ref.update({...revoked, fcmToken: del}));
  });

  test("a revoke proof is only allowed on a revoked row", async () => {
    await seed(env, "users/alice/devices/d1", {...device, devicePub: pub, status: "active", cert, certEpoch: 2});
    await assertFails(as("alice").doc("users/alice/devices/d1").update({revokeProof: proof, revokeEpoch: 2}));
  });

  test("a rotation wrap names the epoch just before its own and no other", async () => {
    await assertSucceeds(as("alice").doc("users/alice/devices/d1/wraps/3").set({...wrap, epoch: 3, authEpoch: 2}));
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/4").set({...wrap, epoch: 4, authEpoch: 4}));
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/5").set({...wrap, epoch: 5, authEpoch: 3}));
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/6").set({...wrap, epoch: 6, authEpoch: "5"}));
  });

  test("an empty token is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, fcmToken: ""}));
  });

  test("an oversized device name is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, name: "x".repeat(101)}));
  });

  test("a non-numeric timestamp is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1").set({...device, lastSeenAt: "now"}));
  });

  test("an overlong device id is rejected", async () => {
    await assertFails(as("alice").doc(`users/alice/devices/${"d".repeat(65)}`).set(device));
  });

  test("the owner can delete a device row", async () => {
    await seed(env, "users/alice/devices/d1", device);
    await assertSucceeds(as("alice").doc("users/alice/devices/d1").delete());
  });

  test("the owner can write, read and delete a keyring wrap", async () => {
    await assertSucceeds(as("alice").doc("users/alice/devices/d1/wraps/2").set(wrap));
    await assertSucceeds(as("alice").doc("users/alice/devices/d1/wraps/2").get());
    await assertSucceeds(as("alice").doc("users/alice/devices/d1/wraps/2").delete());
  });

  test("another user cannot read or write a keyring wrap", async () => {
    await seed(env, "users/alice/devices/d1/wraps/2", wrap);
    await assertFails(as("bob").doc("users/alice/devices/d1/wraps/2").get());
    await assertFails(as("bob").collection("users/alice/devices/d1/wraps").get());
    await assertFails(as("bob").doc("users/alice/devices/d1/wraps/3").set({...wrap, epoch: 3}));
    await assertFails(as("bob").doc("users/alice/devices/d1/wraps/2").delete());
  });

  test("a wrap must be filed under its own epoch", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/3").set(wrap));
  });

  test("a wrap with a field outside the allowlist or a missing part is rejected", async () => {
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/2").set({...wrap, ring: "plain"}));
    const {ct, ...withoutCiphertext} = wrap;
    await assertFails(as("alice").doc("users/alice/devices/d1/wraps/2").set(withoutCiphertext));
  });
});
