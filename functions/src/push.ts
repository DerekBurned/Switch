export interface DeviceRow {
  id: string;
  fcmToken?: unknown;
  status?: unknown;
  lastSeenAt?: unknown;
}

export interface PushTarget {
  uid: string;
  token: string;
  deviceId: string | null;
}

export interface SendOutcome {
  success: boolean;
  error?: {code?: string};
}

export interface CallSignal {
  callId: string;
  callerId: string;
  callerName: string;
  channelName: string;
  video?: unknown;
}

export interface DeviceState {
  status?: unknown;
  name?: unknown;
  fcmToken?: unknown;
}

export const MAX_DEVICES_PER_USER = 10;

export const MAX_DEVICE_NAME = 100;

export const DEVICE_ROWS_READ = 2 * MAX_DEVICES_PER_USER;

export const MAX_CALL_DEVICES = 1;

export const MAX_TOKENS_PER_SEND = 500;

const STALE_TOKEN_CODES = new Set([
  "messaging/registration-token-not-registered",
  "messaging/invalid-registration-token",
]);

function lastSeen(row: DeviceRow): number {
  return typeof row.lastSeenAt === "number" ? row.lastSeenAt : 0;
}

function isToken(value: unknown): value is string {
  return typeof value === "string" && value.length > 0;
}

export function targetsFor(uid: string, devices: DeviceRow[], legacyToken: unknown): PushTarget[] {
  const targets: PushTarget[] = devices
    .filter((row) => row.status !== "revoked" && isToken(row.fcmToken))
    .sort((a, b) => lastSeen(b) - lastSeen(a))
    .slice(0, MAX_DEVICES_PER_USER)
    .map((row) => ({uid, token: row.fcmToken as string, deviceId: row.id}));
  if (isToken(legacyToken)) {
    targets.push({uid, token: legacyToken, deviceId: null});
  }
  return dedupeTargets(targets);
}

export function dedupeTargets(targets: PushTarget[]): PushTarget[] {
  const seen = new Set<string>();
  return targets.filter((target) => {
    if (seen.has(target.token)) return false;
    seen.add(target.token);
    return true;
  });
}

export function ringTargets(targets: PushTarget[], legacyToken: unknown): PushTarget[] {
  const lastRegistered = targets.find((target) => target.token === legacyToken);
  return lastRegistered ? [lastRegistered] : targets.slice(0, MAX_CALL_DEVICES);
}

export function callPushData(signal: CallSignal): {[key: string]: string} {
  return {
    type: "call",
    callId: signal.callId,
    callerId: signal.callerId,
    callerName: signal.callerName,
    channelName: signal.channelName,
    video: String(signal.video === true),
  };
}

export function wasLinked(before: DeviceState | undefined, after: DeviceState | undefined): boolean {
  return before?.status === "pending" && after?.status === "active";
}

export function deviceLinkedPushData(deviceId: string, name: unknown): {[key: string]: string} {
  const deviceName = typeof name === "string" && name.trim().length > 0 ? name.trim().slice(0, MAX_DEVICE_NAME) : "";
  return {type: "device_linked", deviceId, deviceName};
}

export function otherDevices(targets: PushTarget[], deviceId: string, ownToken: unknown): PushTarget[] {
  return targets.filter((target) => target.deviceId !== deviceId && target.token !== ownToken);
}

export function stillHoldsToken(stored: unknown, failedToken: string): boolean {
  return stored === failedToken;
}

export function inBatches<T>(items: T[], size: number): T[][] {
  const batches: T[][] = [];
  for (let start = 0; start < items.length; start += size) {
    batches.push(items.slice(start, start + size));
  }
  return batches;
}

export function isStaleTokenError(code: string | undefined): boolean {
  return code !== undefined && STALE_TOKEN_CODES.has(code);
}

export function staleTargets(targets: PushTarget[], outcomes: SendOutcome[]): PushTarget[] {
  return targets.filter((_, index) => {
    const outcome = outcomes[index];
    return outcome !== undefined && !outcome.success && isStaleTokenError(outcome.error?.code);
  });
}
