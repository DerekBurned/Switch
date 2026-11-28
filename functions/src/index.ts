 

import * as admin from "firebase-admin";
import {logger} from "firebase-functions";
import {setGlobalOptions} from "firebase-functions/v2";
import {onDocumentCreated, onDocumentWritten} from "firebase-functions/v2/firestore";
import {onValueCreated} from "firebase-functions/v2/database";
import {onCall, HttpsError} from "firebase-functions/v2/https";
import {defineSecret} from "firebase-functions/params";
import {RtcTokenBuilder, RtcRole} from "agora-token";
import {
  DEVICE_ROWS_READ,
  DeviceRow,
  DeviceState,
  MAX_TOKENS_PER_SEND,
  PushTarget,
  callPushData,
  dedupeTargets,
  deviceLinkedPushData,
  inBatches,
  otherDevices,
  ringTargets,
  staleTargets,
  stillHoldsToken,
  targetsFor,
  wasLinked,
} from "./push";
import {CALL_CHANNELS_PATH, isCallChannelName, isCallParticipant} from "./callAccess";

admin.initializeApp();

setGlobalOptions({region: "europe-west1"});

const db = admin.firestore();
const messaging = admin.messaging();

const CLIP_PREVIEWS: {[type: string]: string} = {
  VOICE_CLIP: "Voice message",
  VIDEO_CLIP: "Video message",
};

interface ConversationDoc {
  participantIds?: string[];
  participantNames?: string[];
}

interface MessageDoc {
  senderId?: string;
  text?: string;
  timestamp?: number;
  type?: string;
  enc?: number;
  ciphertext?: string;
  nonce?: string;
  senderEpoch?: number;
  recipientEpoch?: number;
  recipientId?: string;
}

interface UserDoc {
  username?: string;
  fcmToken?: string;
  avatarUrl?: string;
}

async function pushTargetsFor(uid: string, user: UserDoc | undefined): Promise<PushTarget[]> {
  const devices = await db.collection("users").doc(uid).collection("devices")
    .orderBy("lastSeenAt", "desc")
    .limit(DEVICE_ROWS_READ)
    .get();
  const rows: DeviceRow[] = devices.docs.map((doc) => ({id: doc.id, ...doc.data()}));
  return targetsFor(uid, rows, user?.fcmToken);
}

async function sendToTargets(
  targets: PushTarget[],
  data: {[key: string]: string},
): Promise<void> {
  await Promise.all(inBatches(targets, MAX_TOKENS_PER_SEND).map((batch) => sendBatch(batch, data)));
}

async function sendBatch(
  targets: PushTarget[],
  data: {[key: string]: string},
): Promise<void> {
  const response = await messaging.sendEachForMulticast({
    tokens: targets.map((t) => t.token),
    data,
    android: {priority: "high"},
  });
  if (response.failureCount === 0) return;
  response.responses.forEach((r, i) => {
    if (!r.success) {
      logger.warn("FCM send failed", {uid: targets[i].uid, deviceId: targets[i].deviceId, error: r.error?.message});
    }
  });
  const stale = staleTargets(targets, response.responses.map((r) => ({success: r.success, error: r.error})));
  await Promise.all(stale.map(dropStaleToken));
}

async function dropStaleToken(target: PushTarget): Promise<void> {
  const userRef = db.collection("users").doc(target.uid);
  const ref = target.deviceId === null ? userRef : userRef.collection("devices").doc(target.deviceId);
  try {
    await db.runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      if (stillHoldsToken(snap.get("fcmToken"), target.token)) {
        tx.update(ref, {fcmToken: admin.firestore.FieldValue.delete()});
      }
    });
  } catch (error) {
    logger.warn("Could not drop a stale FCM token", {uid: target.uid, deviceId: target.deviceId, error});
  }
}

export const onDeviceWritten = onDocumentWritten(
  "users/{uid}/devices/{deviceId}",
  async (event) => {
    const before = event.data?.before.data() as DeviceState | undefined;
    const after = event.data?.after.data() as DeviceState | undefined;
    if (!wasLinked(before, after)) return;
    const {uid, deviceId} = event.params;
    const userSnap = await db.collection("users").doc(uid).get();
    const targets = otherDevices(
      await pushTargetsFor(uid, userSnap.data() as UserDoc | undefined),
      deviceId,
      after?.fcmToken,
    );
    if (targets.length === 0) return;
    await sendToTargets(targets, deviceLinkedPushData(deviceId, after?.name));
  },
);

export const onMessageCreated = onDocumentCreated(
  "conversations/{conversationId}/messages/{messageId}",
  async (event) => {
    const snapshot = event.data;
    if (!snapshot) return;
    const message = snapshot.data() as MessageDoc;
    const conversationId = event.params.conversationId;
    const messageId = event.params.messageId;
    const senderId = message.senderId ?? "";
    if (!senderId) {
      logger.warn("Skipping message with no senderId", {conversationId, messageId});
      return;
    }

    const convRef = db.collection("conversations").doc(conversationId);
    const convSnap = await convRef.get();
    const conversation = (convSnap.data() ?? {}) as ConversationDoc;
    const recipients = (conversation.participantIds ?? []).filter((id) => id !== senderId);
    if (recipients.length === 0) return;

    const updates: {[key: string]: admin.firestore.FieldValue} = {};
    recipients.forEach((uid) => {
      updates[`unreadCounts.${uid}`] = admin.firestore.FieldValue.increment(1);
    });
    const allParticipants = conversation.participantIds ?? [];
    if (allParticipants.length > 0) {
      updates["visibleTo"] = admin.firestore.FieldValue.arrayUnion(...allParticipants);
    }
    await convRef.update(updates);

    const [senderSnap, ...recipientSnaps] = await Promise.all([
      db.collection("users").doc(senderId).get(),
      ...recipients.map((uid) => db.collection("users").doc(uid).get()),
    ]);
    const sender = (senderSnap.data() ?? {}) as UserDoc;
    const senderName = sender.username ?? "New message";
    const senderAvatar = sender.avatarUrl ?? "";

    const lookups = await Promise.allSettled(
      recipients.map((uid, i) => pushTargetsFor(uid, recipientSnaps[i].data() as UserDoc | undefined)),
    );
    lookups.forEach((lookup, i) => {
      if (lookup.status === "rejected") {
        logger.warn("Could not read push targets", {uid: recipients[i], error: lookup.reason});
      }
    });
    const targets = dedupeTargets(lookups.flatMap((lookup) => lookup.status === "fulfilled" ? lookup.value : []));
    if (targets.length === 0) {
      logger.info("No FCM tokens for recipients", {conversationId, recipients});
      return;
    }

    const encrypted = message.enc === 1;
    const preview = CLIP_PREVIEWS[message.type ?? ""] ??
      (encrypted ? "" : (message.text ?? "").slice(0, 200));
    const timestamp = (message.timestamp ?? Date.now()).toString();

    const data: {[key: string]: string} = {
      type: "message",
      conversationId,
      messageId,
      senderId,
      senderName,
      senderAvatar,
      preview,
      timestamp,
      msgType: message.type ?? "TEXT",
    };
    if (encrypted) {
      data.enc = "1";
      data.senderEpoch = String(message.senderEpoch ?? 0);
      data.recipientEpoch = String(message.recipientEpoch ?? 0);
      data.recipientId = message.recipientId ?? "";
      const ciphertext = message.ciphertext ?? "";
      if (ciphertext.length > 0 && ciphertext.length <= 2800) {
        data.ciphertext = ciphertext;
        data.nonce = message.nonce ?? "";
      }
    }

    await sendToTargets(targets, data);
  },
);

interface CallSignalDoc {
  callId?: string;
  callerId?: string;
  calleeId?: string;
  channelName?: string;
  status?: string;
  video?: boolean;
}

export const onCallSignalCreated = onValueCreated(
  "/calls/{calleeId}/{callId}",
  async (event) => {
    const signal = (event.data.val() ?? {}) as CallSignalDoc;
    if (signal.status !== "RINGING") return;
    const calleeId = event.params.calleeId;
    const callId = signal.callId ?? event.params.callId;
    const callerId = signal.callerId ?? "";
    const channelName = signal.channelName ?? "";
    if (!calleeId || !callId || !channelName) return;

    const [calleeSnap, callerSnap] = await Promise.all([
      db.collection("users").doc(calleeId).get(),
      callerId ? db.collection("users").doc(callerId).get() : Promise.resolve(null),
    ]);
    const callee = calleeSnap.data() as UserDoc | undefined;
    const targets = ringTargets(await pushTargetsFor(calleeId, callee), callee?.fcmToken);
    if (targets.length === 0) {
      logger.info("No FCM token for callee — cannot wake device", {calleeId});
      return;
    }
    const callerName = (callerSnap?.data() as UserDoc | undefined)?.username ?? callerId;

    await sendToTargets(targets, callPushData({callId, callerId, callerName, channelName, video: signal.video}));
  },
);

const agoraAppId = defineSecret("AGORA_APP_ID");
const agoraAppCertificate = defineSecret("AGORA_APP_CERTIFICATE");

const RTC_TOKEN_TTL_SECONDS = 3600;

const CRC32_TABLE = (() => {
  const table = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) {
      c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
    }
    table[n] = c >>> 0;
  }
  return table;
})();

function agoraUidFromUserId(userId: string): number {
  const bytes = Buffer.from(userId, "utf8");
  let crc = 0xffffffff;
  for (const byte of bytes) {
    crc = CRC32_TABLE[(crc ^ byte) & 0xff] ^ (crc >>> 8);
  }
  crc = (crc ^ 0xffffffff) >>> 0;
  return crc & 0x7fffffff;
}

export const getRtcToken = onCall(
  {secrets: [agoraAppId, agoraAppCertificate]},
  async (request) => {
    const userId = request.auth?.uid;
    if (!userId) {
      throw new HttpsError("unauthenticated", "Sign-in required.");
    }
    const channel = request.data?.channel;
    if (!isCallChannelName(channel)) {
      throw new HttpsError("invalid-argument", "Bad channel name.");
    }
    const entry = await admin.database().ref(`${CALL_CHANNELS_PATH}/${channel}`).get();
    if (!isCallParticipant(entry.val(), userId)) {
      logger.warn("getRtcToken refused", {channel, userId});
      throw new HttpsError("permission-denied", "Not a participant in this call.");
    }
    const appId = agoraAppId.value();
    const certificate = agoraAppCertificate.value();
    if (!appId || !certificate) {
      throw new HttpsError("failed-precondition", "RTC token service not configured.");
    }
    const uid = agoraUidFromUserId(userId);
    const token = RtcTokenBuilder.buildTokenWithUid(
      appId,
      certificate,
      channel,
      uid,
      RtcRole.PUBLISHER,
      RTC_TOKEN_TTL_SECONDS,
      RTC_TOKEN_TTL_SECONDS,
    );
    logger.info("getRtcToken issued", {channel, uid});
    return {token, uid, expiresInSeconds: RTC_TOKEN_TTL_SECONDS};
  },
);

const AVATAR_PREFIX = "avatars/";

async function bestEffort(label: string, uid: string, task: Promise<unknown>) {
  try {
    await task;
  } catch (error) {
    logger.warn("deleteAccount cleanup step failed", {label, uid, error});
  }
}

export const signOutEverywhere = onCall(async (request) => {
  const uid = request.auth?.uid;
  if (!uid) {
    throw new HttpsError("unauthenticated", "Sign-in required.");
  }
  try {
    await admin.auth().revokeRefreshTokens(uid);
  } catch (error) {
    logger.error("signOutEverywhere could not revoke the sessions", {uid, error});
    throw new HttpsError("internal", "Could not sign out the other devices. Try again.");
  }
  return {signedOutAt: Date.now()};
});

export const deleteAccount = onCall(async (request) => {
  const uid = request.auth?.uid;
  if (!uid) {
    throw new HttpsError("unauthenticated", "Sign-in required.");
  }

  const userRef = db.collection("users").doc(uid);
  try {
    await userRef.set(
      {
        deleted: true,
        deletedAt: Date.now(),
        username: null,
        usernameLower: null,
        avatarUrl: null,
        phoneNumber: null,
        isOnline: false,
        fcmToken: admin.firestore.FieldValue.delete(),
      },
      {merge: true},
    );
  } catch (error) {
    logger.error("deleteAccount could not tombstone the profile", {uid, error});
    throw new HttpsError("internal", "Could not delete the account. Try again.");
  }

  const rtdb = admin.database();
  await Promise.all([
    bestEffort("keys", uid, db.recursiveDelete(userRef.collection("keys"))),
    bestEffort("recovery", uid, db.recursiveDelete(userRef.collection("recovery"))),
    bestEffort("devices", uid, db.recursiveDelete(userRef.collection("devices"))),
    bestEffort(
      "contactAliases",
      uid,
      db.recursiveDelete(userRef.collection("contactAliases")),
    ),
    bestEffort(
      "avatars",
      uid,
      admin.storage().bucket().deleteFiles({prefix: `${AVATAR_PREFIX}${uid}/`}),
    ),
    bestEffort("presence", uid, rtdb.ref(`presence/${uid}`).remove()),
    bestEffort("calls", uid, rtdb.ref(`calls/${uid}`).remove()),
    bestEffort("callAcks", uid, rtdb.ref(`callAcks/${uid}`).remove()),
  ]);

  try {
    await admin.auth().deleteUser(uid);
  } catch (error) {
    const code = (error as {code?: string}).code;
    if (code !== "auth/user-not-found") {
      logger.error("deleteAccount could not delete the auth user", {uid, error});
      throw new HttpsError("internal", "Could not delete the account. Try again.");
    }
  }

  logger.info("deleteAccount completed", {uid});
  return {deleted: true};
});
