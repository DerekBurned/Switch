package com.example.messenger.data.crypto

import com.google.crypto.tink.subtle.Hkdf
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.tasks.asDeferred
import kotlinx.coroutines.tasks.await
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.inject.Inject
import javax.inject.Singleton

class WrongRecoveryCodeException : GeneralSecurityException("recovery code does not open this vault")

class NoRecoveryVaultException(uid: String) : IllegalStateException("no recovery vault for $uid")

class SealedWrap(val salt: ByteArray, val nonce: ByteArray, val ciphertext: ByteArray)

enum class RewrapResult {
    Rewrapped,
    Missing,
    Replaced,
}

object RecoveryCipher {

    const val VERSION = 2
    private const val SALT_SIZE = 16
    private const val KEY_SIZE = 32
    private const val INFO_PREFIX = "msgr-recovery-v1"

    fun seal(uid: String, code: RecoveryCode, ring: IdentityKeyring): SealedWrap {
        val salt = ByteArray(SALT_SIZE).also { SecureRandom().nextBytes(it) }
        val plain = IdentityKeyringCodec.encode(ring)
        val blob = ConversationCrypto.encrypt(wrapKey(uid, code, salt), plain, aad(uid, VERSION))
        return SealedWrap(salt, blob.nonce, blob.ciphertext)
    }

    fun open(uid: String, code: RecoveryCode, wrap: SealedWrap, version: Int = VERSION): IdentityKeyring {
        val plain = try {
            ConversationCrypto.decrypt(wrapKey(uid, code, wrap.salt), wrap.nonce, wrap.ciphertext, aad(uid, version))
        } catch (e: GeneralSecurityException) {
            throw WrongRecoveryCodeException()
        }
        return IdentityKeyringCodec.decode(plain) ?: throw WrongRecoveryCodeException()
    }

    private fun wrapKey(uid: String, code: RecoveryCode, salt: ByteArray): ByteArray =
        Hkdf.computeHkdf("HMACSHA256", code.bytes, salt, "$INFO_PREFIX|$uid".toByteArray(), KEY_SIZE)

    private fun aad(uid: String, version: Int): ByteArray = "$uid|v$version".toByteArray()
}

@Singleton
class RecoveryVault @Inject constructor(
    private val firestore: FirebaseFirestore,
) {

    suspend fun existsOnServer(uid: String): Boolean = document(uid).get(Source.SERVER).await().exists()

    suspend fun ensureReachable(uid: String) {
        document(uid).get(Source.SERVER).await()
    }

    suspend fun existsCached(uid: String): Boolean? =
        runCatching { document(uid).get().await().exists() }.getOrNull()

    suspend fun store(uid: String, code: RecoveryCode, ring: IdentityKeyring) {
        document(uid).set(fields(uid, code, ring)).await()
    }

    fun rewrapAsync(uid: String, code: RecoveryCode, ring: IdentityKeyring): Deferred<RewrapResult> {
        val ref = document(uid)
        val fields = fields(uid, code, ring)
        return firestore.runTransaction { transaction ->
            val snapshot = transaction.get(ref)
            when {
                !snapshot.exists() -> RewrapResult.Missing
                openWith(uid, code, snapshot) == null -> RewrapResult.Replaced
                else -> {
                    transaction.set(ref, fields)
                    RewrapResult.Rewrapped
                }
            }
        }.asDeferred()
    }

    suspend fun open(uid: String, code: RecoveryCode): IdentityKeyring {
        val snapshot = document(uid).get(Source.SERVER).await()
        if (!snapshot.exists()) throw NoRecoveryVaultException(uid)
        return openWith(uid, code, snapshot) ?: throw WrongRecoveryCodeException()
    }

    suspend fun delete(uid: String) {
        document(uid).delete().await()
    }

    private fun openWith(uid: String, code: RecoveryCode, snapshot: DocumentSnapshot): IdentityKeyring? {
        val version = snapshot.getLong("version")?.toInt() ?: return null
        val wraps = (snapshot.get("wraps") as? List<*>).orEmpty()
            .mapNotNull { it as? Map<*, *> }
            .filter { it["kind"] == KIND_CODE && it["kdf"] == KDF_HKDF }
            .mapNotNull { it.toSealedWrap() }
        for (wrap in wraps) {
            try {
                return RecoveryCipher.open(uid, code, wrap, version)
            } catch (_: WrongRecoveryCodeException) {
            }
        }
        return null
    }

    private fun fields(uid: String, code: RecoveryCode, ring: IdentityKeyring): Map<String, Any> {
        val wrap = RecoveryCipher.seal(uid, code, ring)
        return mapOf(
            "version" to RecoveryCipher.VERSION,
            "epoch" to ring.newest.epoch,
            "wraps" to listOf(
                mapOf(
                    "kind" to KIND_CODE,
                    "kdf" to KDF_HKDF,
                    "salt" to b64(wrap.salt),
                    "nonce" to b64(wrap.nonce),
                    "ct" to b64(wrap.ciphertext),
                ),
            ),
            "updatedAt" to System.currentTimeMillis(),
        )
    }

    private fun Map<*, *>.toSealedWrap(): SealedWrap? = runCatching {
        SealedWrap(
            salt = unb64(this["salt"] as String),
            nonce = unb64(this["nonce"] as String),
            ciphertext = unb64(this["ct"] as String),
        )
    }.getOrNull()

    private fun document(uid: String) =
        firestore.collection("users").document(uid).collection("recovery").document("identity")

    private companion object {
        const val KIND_CODE = "code"
        const val KDF_HKDF = "hkdf-sha256"
    }
}
