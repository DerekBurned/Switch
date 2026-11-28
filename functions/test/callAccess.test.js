const {test} = require("node:test");
const assert = require("node:assert/strict");
const {isCallChannelName, isCallParticipant} = require("../lib/callAccess");

const channel = "call-123e4567-e89b-12d3-a456-426614174000";
const entry = {callerId: "alice", calleeId: "bob"};

test("the caller and the callee are participants", () => {
  assert.equal(isCallParticipant(entry, "alice"), true);
  assert.equal(isCallParticipant(entry, "bob"), true);
});

test("anyone else is refused", () => {
  assert.equal(isCallParticipant(entry, "mallory"), false);
});

test("a channel with no call entry is refused", () => {
  assert.equal(isCallParticipant(null, "alice"), false);
  assert.equal(isCallParticipant(undefined, "alice"), false);
  assert.equal(isCallParticipant("alice", "alice"), false);
});

test("an entry with missing or non-string ids is refused", () => {
  assert.equal(isCallParticipant({}, "alice"), false);
  assert.equal(isCallParticipant({callerId: ["alice"], calleeId: 7}, "alice"), false);
});

test("an empty uid never matches", () => {
  assert.equal(isCallParticipant({callerId: "", calleeId: ""}, ""), false);
});

test("only call-<uuid> channel names are accepted", () => {
  assert.equal(isCallChannelName(channel), true);
  assert.equal(isCallChannelName("call-123"), false);
  assert.equal(isCallChannelName(`${channel}/../x`), false);
  assert.equal(isCallChannelName("room-123e4567-e89b-12d3-a456-426614174000"), false);
  assert.equal(isCallChannelName(42), false);
  assert.equal(isCallChannelName(undefined), false);
});
