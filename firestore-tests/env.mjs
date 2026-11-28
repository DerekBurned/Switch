import {readFileSync} from "node:fs";
import {fileURLToPath} from "node:url";
import {initializeTestEnvironment} from "@firebase/rules-unit-testing";

const rulesPath = fileURLToPath(new URL("../firestore.rules", import.meta.url));

export async function createEnv() {
  const [host, port] = (process.env.FIRESTORE_EMULATOR_HOST ?? "127.0.0.1:8080").split(":");
  return initializeTestEnvironment({
    projectId: "demo-messenger",
    firestore: {rules: readFileSync(rulesPath, "utf8"), host, port: Number(port)},
  });
}

export async function seed(env, path, data) {
  await env.withSecurityRulesDisabled(async (context) => {
    await context.firestore().doc(path).set(data);
  });
}
