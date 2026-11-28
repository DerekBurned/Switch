import {after, before, beforeEach, describe, test} from "node:test";
import {assertFails, assertSucceeds} from "@firebase/rules-unit-testing";
import {createEnv, seed} from "./env.mjs";

const key = (epoch, extra = {}) => ({
  pub: "cHViLWtleS1ieXRlcw==",
  epoch,
  algo: "X25519",
  updatedAt: 1,
  ...extra,
});

describe("users/{uid}/keys", () => {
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

  test("a released client without a version can still publish", async () => {
    await assertSucceeds(as("alice").doc("users/alice/keys/2").set(key(2)));
  });

  test("a current client can publish a higher epoch", async () => {
    await assertSucceeds(as("alice").doc("users/alice/keys/2").set(key(2, {v: 2})));
  });

  test("the epoch field must match the document id", async () => {
    await assertFails(as("alice").doc("users/alice/keys/3").set(key(4, {v: 2})));
  });

  test("a published key cannot be replaced", async () => {
    await seed(env, "users/alice/keys/1", key(1, {v: 2}));
    await assertFails(as("alice").doc("users/alice/keys/1").set(key(1, {v: 2, pub: "b3RoZXI="})));
  });

  test("another user cannot publish a key for the owner", async () => {
    await assertFails(as("bob").doc("users/alice/keys/1").set(key(1, {v: 2})));
  });

  test("any signed-in user can read a published key", async () => {
    await seed(env, "users/alice/keys/1", key(1, {v: 2}));
    await assertSucceeds(as("bob").doc("users/alice/keys/1").get());
  });
});
