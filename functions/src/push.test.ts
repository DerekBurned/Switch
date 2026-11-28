import {test} from "node:test";
import assert from "node:assert/strict";
import {
  MAX_DEVICES_PER_USER,
  MAX_DEVICE_NAME,
  MAX_TOKENS_PER_SEND,
  callPushData,
  dedupeTargets,
  deviceLinkedPushData,
  inBatches,
  isStaleTokenError,
  otherDevices,
  ringTargets,
  staleTargets,
  stillHoldsToken,
  targetsFor,
  wasLinked,
} from "./push";

const CALL = {callId: "c1", callerId: "bob", callerName: "Bob", channelName: "ch1"};

test("every device with a token is a target, newest first", () => {
  const targets = targetsFor("alice", [
    {id: "old", fcmToken: "t-old", lastSeenAt: 1},
    {id: "new", fcmToken: "t-new", lastSeenAt: 5},
  ], undefined);

  assert.deepEqual(targets, [
    {uid: "alice", token: "t-new", deviceId: "new"},
    {uid: "alice", token: "t-old", deviceId: "old"},
  ]);
});

test("signed-out and revoked devices are skipped", () => {
  const targets = targetsFor("alice", [
    {id: "out", lastSeenAt: 3},
    {id: "empty", fcmToken: "", lastSeenAt: 3},
    {id: "revoked", fcmToken: "t-revoked", status: "revoked", lastSeenAt: 3},
    {id: "live", fcmToken: "t-live", lastSeenAt: 3},
  ], null);

  assert.deepEqual(targets.map((t) => t.deviceId), ["live"]);
});

test("the legacy token is used when an old app version still writes it", () => {
  const targets = targetsFor("alice", [], "t-legacy");

  assert.deepEqual(targets, [{uid: "alice", token: "t-legacy", deviceId: null}]);
});

test("a legacy token that matches a device row is sent once", () => {
  const targets = targetsFor("alice", [{id: "d1", fcmToken: "t-1", lastSeenAt: 1}], "t-1");

  assert.deepEqual(targets, [{uid: "alice", token: "t-1", deviceId: "d1"}]);
});

test("fan-out per user is capped to the most recently seen devices", () => {
  const rows = Array.from({length: MAX_DEVICES_PER_USER + 5}, (_, i) => ({
    id: `d${i}`,
    fcmToken: `t${i}`,
    lastSeenAt: i,
  }));

  const targets = targetsFor("alice", rows, undefined);

  assert.equal(targets.length, MAX_DEVICES_PER_USER);
  assert.equal(targets[0].deviceId, `d${MAX_DEVICES_PER_USER + 4}`);
});

test("the same token across users is sent once", () => {
  const targets = dedupeTargets([
    {uid: "alice", token: "t", deviceId: "a"},
    {uid: "bob", token: "t", deviceId: "b"},
  ]);

  assert.equal(targets.length, 1);
});

test("a call wakes only the device that registered last", () => {
  const rows = [
    {id: "old", fcmToken: "t-old", lastSeenAt: 1},
    {id: "new", fcmToken: "t-new", lastSeenAt: 5},
  ];

  assert.deepEqual(ringTargets(targetsFor("alice", rows, "t-old"), "t-old").map((t) => t.deviceId), ["old"]);
});

test("a call wakes an old app that registered after every new one", () => {
  const targets = targetsFor("alice", [{id: "new", fcmToken: "t-new", lastSeenAt: 5}], "t-legacy");

  assert.deepEqual(ringTargets(targets, "t-legacy").map((t) => t.token), ["t-legacy"]);
});

test("without the shared token a call wakes the most recently seen device", () => {
  const targets = targetsFor("alice", [
    {id: "old", fcmToken: "t-old", lastSeenAt: 1},
    {id: "new", fcmToken: "t-new", lastSeenAt: 5},
  ], undefined);

  assert.deepEqual(ringTargets(targets, undefined).map((t) => t.deviceId), ["new"]);
});

test("a video call is marked as video in its push", () => {
  assert.equal(callPushData({...CALL, video: true}).video, "true");
});

test("a call with no video flag rings as a voice call", () => {
  assert.equal(callPushData(CALL).video, "false");
  assert.equal(callPushData({...CALL, video: "true"}).video, "false");
});

test("a call push carries what the app needs to answer", () => {
  assert.deepEqual(callPushData(CALL), {
    type: "call",
    callId: "c1",
    callerId: "bob",
    callerName: "Bob",
    channelName: "ch1",
    video: "false",
  });
});

test("a stale token is only dropped while the device still holds it", () => {
  assert.equal(stillHoldsToken("t-1", "t-1"), true);
  assert.equal(stillHoldsToken("t-2", "t-1"), false);
  assert.equal(stillHoldsToken(undefined, "t-1"), false);
});

test("a large group's tokens are split into sends the API accepts", () => {
  const tokens = Array.from({length: 49 * (MAX_DEVICES_PER_USER + 1)}, (_, i) => `t${i}`);

  const batches = inBatches(tokens, MAX_TOKENS_PER_SEND);

  assert.deepEqual(batches.map((b) => b.length), [MAX_TOKENS_PER_SEND, tokens.length - MAX_TOKENS_PER_SEND]);
  assert.deepEqual(batches.flat(), tokens);
});

test("no batches are made when there is nothing to send", () => {
  assert.deepEqual(inBatches([], MAX_TOKENS_PER_SEND), []);
});

test("only unregistered or invalid tokens count as stale", () => {
  assert.equal(isStaleTokenError("messaging/registration-token-not-registered"), true);
  assert.equal(isStaleTokenError("messaging/invalid-registration-token"), true);
  assert.equal(isStaleTokenError("messaging/internal-error"), false);
  assert.equal(isStaleTokenError(undefined), false);
});

test("stale targets line up with the send outcomes", () => {
  const targets = [
    {uid: "alice", token: "ok", deviceId: "a"},
    {uid: "alice", token: "gone", deviceId: "b"},
    {uid: "alice", token: "flaky", deviceId: "c"},
  ];

  const stale = staleTargets(targets, [
    {success: true},
    {success: false, error: {code: "messaging/registration-token-not-registered"}},
    {success: false, error: {code: "messaging/server-unavailable"}},
  ]);

  assert.deepEqual(stale.map((t) => t.token), ["gone"]);
});

test("a device counts as linked when a pending row becomes active", () => {
  assert.equal(wasLinked({status: "pending"}, {status: "active"}), true);
});

test("an existing device certifying itself is not a new link", () => {
  assert.equal(wasLinked({}, {status: "active"}), false);
  assert.equal(wasLinked(undefined, {status: "active"}), false);
});

test("staying active, other statuses and deletion are not a new link", () => {
  assert.equal(wasLinked({status: "active"}, {status: "active"}), false);
  assert.equal(wasLinked(undefined, {status: "pending"}), false);
  assert.equal(wasLinked({status: "pending"}, {status: "revoked"}), false);
  assert.equal(wasLinked({status: "pending"}, undefined), false);
  assert.equal(wasLinked({status: "pending"}, {status: "ACTIVE"}), false);
});

test("the device linked push names the device and leaves a blank name to the app", () => {
  assert.deepEqual(deviceLinkedPushData("d1", " Pixel 9 "), {type: "device_linked", deviceId: "d1", deviceName: "Pixel 9"});
  assert.equal(deviceLinkedPushData("d1", undefined).deviceName, "");
  assert.equal(deviceLinkedPushData("d1", "   ").deviceName, "");
  assert.equal(deviceLinkedPushData("d1", 42).deviceName, "");
  assert.equal(deviceLinkedPushData("d1", "x".repeat(300)).deviceName.length, MAX_DEVICE_NAME);
});

test("the new device itself gets no device linked push, by row or by legacy token", () => {
  const targets = [
    {uid: "alice", token: "t-new", deviceId: "new"},
    {uid: "alice", token: "t-old", deviceId: "old"},
    {uid: "alice", token: "t-new", deviceId: null},
    {uid: "alice", token: "t-legacy", deviceId: null},
  ];

  assert.deepEqual(otherDevices(targets, "new", "t-new").map((t) => t.token), ["t-old", "t-legacy"]);
  assert.deepEqual(otherDevices(targets, "new", undefined).map((t) => t.token), ["t-old", "t-new", "t-legacy"]);
});
