export const CALL_CHANNELS_PATH = "callChannels";

const CALL_CHANNEL_PATTERN = /^call-[0-9a-fA-F-]{36}$/;

export function isCallChannelName(value: unknown): value is string {
  return typeof value === "string" && CALL_CHANNEL_PATTERN.test(value);
}

export function isCallParticipant(entry: unknown, uid: string): boolean {
  if (!uid || typeof entry !== "object" || entry === null) return false;
  const {callerId, calleeId} = entry as {callerId?: unknown; calleeId?: unknown};
  return callerId === uid || calleeId === uid;
}
