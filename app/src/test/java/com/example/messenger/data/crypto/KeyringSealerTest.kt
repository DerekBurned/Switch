package com.example.messenger.data.crypto

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Hkdf
import com.google.crypto.tink.subtle.X25519
import org.junit.jupiter.api.Test
import java.security.MessageDigest

private const val UID = "uid1"
private const val DEVICE_ID = "123e4567-e89b-42d3-a456-426614174000"

class KeyringSealerTest {

    private fun key(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private fun deviceKey() = ConversationCrypto.generateKeyPair().let { (priv, pub) -> DeviceKey(priv, pub) }

    private val device = deviceKey()
    private val secret = LinkQr.newSecret()
    private val ring = IdentityKeyring(listOf(key(1), key(2)))

    private fun seal(retire: Boolean = false) =
        KeyringSealer.sealForLink(UID, DEVICE_ID, device.publicKey, secret, ring, retire)

    private fun open(sealed: SealedKeyring, uid: String = UID, deviceId: String = DEVICE_ID, key: DeviceKey = device, linkSecret: ByteArray = secret) =
        KeyringSealer.openLink(uid, deviceId, key, linkSecret, sealed)

    private fun SealedKeyring.with(
        epoch: Int = this.epoch,
        version: Int = this.version,
        ephemeralPub: ByteArray = this.ephemeralPub,
        nonce: ByteArray = this.nonce,
        ciphertext: ByteArray = this.ciphertext,
        authEpoch: Int? = this.authEpoch,
    ) = SealedKeyring(epoch, version, ephemeralPub, nonce, ciphertext, authEpoch)

    private val authKey = ring.newest
    private val rotated = IdentityKeyring(ring.keys + key(3))

    private fun rotate(retire: Boolean = false) =
        KeyringSealer.sealForRotation(UID, DEVICE_ID, device.publicKey, authKey, rotated, retire)

    private fun openRotated(sealed: SealedKeyring, key: IdentityKey = authKey, deviceKey: DeviceKey = device) =
        KeyringSealer.openRotation(UID, DEVICE_ID, deviceKey, key, sealed)

    private fun handSeal(payload: ByteArray, epoch: Int): SealedKeyring {
        val (ephemeralPrivate, ephemeralPub) = ConversationCrypto.generateKeyPair()
        val shared = X25519.computeSharedSecret(ephemeralPrivate, device.publicKey)
        val salt = MessageDigest.getInstance("SHA-256").digest("$UID|$DEVICE_ID".toByteArray())
        val wrapKey = Hkdf.computeHkdf("HMACSHA256", shared + secret, salt, "msgr-wrap-v1|link|$epoch".toByteArray(), 32)
        val aad = "$UID|$DEVICE_ID|$epoch|1|${b64(ephemeralPub)}|${b64(device.publicKey)}".toByteArray()
        val blob = ConversationCrypto.encrypt(wrapKey, payload, aad)
        return SealedKeyring(epoch, 1, ephemeralPub, blob.nonce, blob.ciphertext)
    }

    @Test
    fun `the linked device opens the whole keyring`() {
        val sealed = seal()

        val opened = open(sealed)!!

        assertThat(sealed.epoch).isEqualTo(2)
        assertThat(sealed.version).isEqualTo(KeyringSealer.VERSION)
        assertThat(opened.ring.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(opened.ring.newest.privateKey.toList()).isEqualTo(ring.newest.privateKey.toList())
        assertThat(opened.retireRecoveryCode).isFalse()
    }

    @Test
    fun `the retire flag travels with the keyring`() {
        assertThat(open(seal(retire = true))!!.retireRecoveryCode).isTrue()
    }

    @Test
    fun `a wrong link secret opens nothing`() {
        assertThat(open(seal(), linkSecret = LinkQr.newSecret())).isNull()
    }

    @Test
    fun `a link secret that is not 32 bytes neither seals nor opens`() {
        assertFailure { KeyringSealer.sealForLink(UID, DEVICE_ID, device.publicKey, ByteArray(0), ring) }
            .isInstanceOf(IllegalArgumentException::class)
        assertThat(open(seal(), linkSecret = secret.copyOf(16))).isNull()
    }

    @Test
    fun `another device's key opens nothing`() {
        assertThat(open(seal(), key = deviceKey())).isNull()
    }

    @Test
    fun `a wrap for another account or device opens nothing`() {
        assertThat(open(seal(), uid = "uid2")).isNull()
        assertThat(open(seal(), deviceId = "223e4567-e89b-42d3-a456-426614174000")).isNull()
    }

    @Test
    fun `a wrap moved to another epoch or format version opens nothing`() {
        assertThat(open(seal().with(epoch = 3))).isNull()
        assertThat(open(seal().with(version = 2))).isNull()
    }

    @Test
    fun `a tampered wrap opens nothing`() {
        val sealed = seal()
        val flipped = sealed.ciphertext.copyOf().also { it[0] = (it[0] + 1).toByte() }

        assertThat(open(sealed.with(ciphertext = flipped))).isNull()
        assertThat(open(sealed.with(nonce = ByteArray(sealed.nonce.size)))).isNull()
        assertThat(open(sealed.with(ephemeralPub = deviceKey().publicKey))).isNull()
    }

    @Test
    fun `a malformed ephemeral key opens nothing instead of throwing`() {
        assertThat(open(seal().with(ephemeralPub = ByteArray(32)))).isNull()
        assertThat(open(seal().with(ephemeralPub = ByteArray(5)))).isNull()
    }

    @Test
    fun `a wrap built with the documented key schedule opens`() {
        val opened = open(handSeal(byteArrayOf(1, 1) + IdentityKeyringCodec.encode(ring), epoch = 2))!!

        assertThat(opened.ring.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(opened.retireRecoveryCode).isTrue()
    }

    @Test
    fun `a payload of an unknown version or flag is refused`() {
        val encoded = IdentityKeyringCodec.encode(ring)

        assertThat(open(handSeal(byteArrayOf(2, 0) + encoded, epoch = 2))).isNull()
        assertThat(open(handSeal(byteArrayOf(1, 7) + encoded, epoch = 2))).isNull()
        assertThat(open(handSeal(byteArrayOf(1, 0), epoch = 2))).isNull()
        assertThat(open(handSeal(byteArrayOf(1, 0, 9, 9), epoch = 2))).isNull()
    }

    @Test
    fun `a keyring whose newest epoch is not the wrap's epoch is refused`() {
        assertThat(open(handSeal(byteArrayOf(1, 0) + IdentityKeyringCodec.encode(ring), epoch = 3))).isNull()
    }

    @Test
    fun `a remaining device opens a rotated keyring with the previous epoch key`() {
        val sealed = rotate(retire = true)

        val opened = openRotated(sealed)!!

        assertThat(sealed.epoch).isEqualTo(3)
        assertThat(sealed.authEpoch).isEqualTo(2)
        assertThat(opened.ring.keys.map { it.epoch }).containsExactly(1, 2, 3)
        assertThat(opened.retireRecoveryCode).isTrue()
    }

    @Test
    fun `a rotation made without the previous epoch key opens nothing`() {
        val forged = KeyringSealer.sealForRotation(UID, DEVICE_ID, device.publicKey, key(2), rotated)

        assertThat(openRotated(forged)).isNull()
        assertThat(openRotated(rotate(), key = key(2))).isNull()
    }

    @Test
    fun `a rotation is only checked against the epoch it names`() {
        assertThat(openRotated(rotate(), key = ring.keyFor(1)!!)).isNull()
        assertThat(openRotated(rotate().with(authEpoch = 1), key = ring.keyFor(1)!!)).isNull()
    }

    @Test
    fun `a rotation for another device opens nothing`() {
        assertThat(openRotated(rotate(), deviceKey = deviceKey())).isNull()
        assertThat(KeyringSealer.openRotation(UID, "223e4567-e89b-42d3-a456-426614174000", device, authKey, rotate())).isNull()
    }

    @Test
    fun `link and rotation wraps cannot stand in for each other`() {
        assertThat(open(rotate())).isNull()
        assertThat(openRotated(seal())).isNull()
        assertThat(openRotated(seal().with(authEpoch = 2))).isNull()
    }

    @Test
    fun `a rotation moves the keyring exactly one epoch forward`() {
        assertFailure { KeyringSealer.sealForRotation(UID, DEVICE_ID, device.publicKey, authKey, ring) }
            .isInstanceOf(IllegalArgumentException::class)
        assertFailure { KeyringSealer.sealForRotation(UID, DEVICE_ID, device.publicKey, authKey, IdentityKeyring(rotated.keys + key(4))) }
            .isInstanceOf(IllegalArgumentException::class)
        assertThat(openRotated(rotate().with(epoch = 2))).isNull()
    }

    @Test
    fun `a rotation that skips an epoch opens nothing, even with the right key`() {
        val (ephemeralPrivate, ephemeralPub) = ConversationCrypto.generateKeyPair()
        val shared = X25519.computeSharedSecret(ephemeralPrivate, device.publicKey)
        val authSecret = Hkdf.computeHkdf("HMACSHA256", authKey.privateKey, ByteArray(0), "msgr-wrap-auth|$UID|2".toByteArray(), 32)
        val salt = MessageDigest.getInstance("SHA-256").digest("$UID|$DEVICE_ID".toByteArray())
        val skipped = IdentityKeyring(ring.keys + key(4))
        val wrapKey = Hkdf.computeHkdf("HMACSHA256", shared + authSecret, salt, "msgr-wrap-v1|rotate|4".toByteArray(), 32)
        val aad = "$UID|$DEVICE_ID|4|1|${b64(ephemeralPub)}|${b64(device.publicKey)}|2".toByteArray()
        val blob = ConversationCrypto.encrypt(wrapKey, byteArrayOf(1, 0) + IdentityKeyringCodec.encode(skipped), aad)

        assertThat(openRotated(SealedKeyring(4, 1, ephemeralPub, blob.nonce, blob.ciphertext, authEpoch = 2))).isNull()
    }

    @Test
    fun `a rotation built with the documented key schedule opens`() {
        val (ephemeralPrivate, ephemeralPub) = ConversationCrypto.generateKeyPair()
        val shared = X25519.computeSharedSecret(ephemeralPrivate, device.publicKey)
        val authSecret = Hkdf.computeHkdf("HMACSHA256", authKey.privateKey, ByteArray(0), "msgr-wrap-auth|$UID|2".toByteArray(), 32)
        val salt = MessageDigest.getInstance("SHA-256").digest("$UID|$DEVICE_ID".toByteArray())
        val wrapKey = Hkdf.computeHkdf("HMACSHA256", shared + authSecret, salt, "msgr-wrap-v1|rotate|3".toByteArray(), 32)
        val aad = "$UID|$DEVICE_ID|3|1|${b64(ephemeralPub)}|${b64(device.publicKey)}|2".toByteArray()
        val blob = ConversationCrypto.encrypt(wrapKey, byteArrayOf(1, 0) + IdentityKeyringCodec.encode(rotated), aad)

        val opened = openRotated(SealedKeyring(3, 1, ephemeralPub, blob.nonce, blob.ciphertext, authEpoch = 2))!!

        assertThat(opened.ring.newest.epoch).isEqualTo(3)
        assertThat(opened.retireRecoveryCode).isFalse()
    }
}
