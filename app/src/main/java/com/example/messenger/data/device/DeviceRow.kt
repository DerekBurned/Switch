package com.example.messenger.data.device

import com.google.firebase.firestore.CollectionReference
import com.google.firebase.firestore.FirebaseFirestore

object DeviceRow {
    const val NAME = "name"
    const val PLATFORM = "platform"
    const val APP_VERSION = "appVersion"
    const val CREATED_AT = "createdAt"
    const val LAST_SEEN_AT = "lastSeenAt"
    const val DEVICE_PUB = "devicePub"
    const val STATUS = "status"
    const val CERT = "cert"
    const val CERT_EPOCH = "certEpoch"
    const val REVOKE_PROOF = "revokeProof"
    const val REVOKE_EPOCH = "revokeEpoch"
    const val REVOKED_AT = "revokedAt"
    const val FCM_TOKEN = "fcmToken"
    const val PENDING = "pending"
    const val ACTIVE = "active"
    const val REVOKED = "revoked"
    const val WRAPS = "wraps"

    fun collection(firestore: FirebaseFirestore, uid: String): CollectionReference =
        firestore.collection("users").document(uid).collection("devices")
}
