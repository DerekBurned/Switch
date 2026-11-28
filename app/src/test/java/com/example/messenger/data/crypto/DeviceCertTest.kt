package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.crypto.tink.subtle.Hkdf
import org.junit.jupiter.api.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val UID = "uid1"
private const val DEVICE_ID = "123e4567-e89b-42d3-a456-426614174000"

class DeviceCertTest {

    private val epochKey = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, 3) }
    private val devicePub = ConversationCrypto.generateKeyPair().second

    @Test
    fun `a certificate verifies for the device it was made for`() {
        val cert = DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey)

        assertThat(cert.size).isEqualTo(32)
        assertThat(DeviceCert.isValid(UID, DEVICE_ID, devicePub, cert, epochKey)).isTrue()
        assertThat(DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey).toList()).isEqualTo(cert.toList())
    }

    @Test
    fun `a certificate does not cover another account, device or device key`() {
        val cert = DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey)

        assertThat(DeviceCert.isValid("uid2", DEVICE_ID, devicePub, cert, epochKey)).isFalse()
        assertThat(DeviceCert.isValid(UID, "223e4567-e89b-42d3-a456-426614174000", devicePub, cert, epochKey)).isFalse()
        assertThat(DeviceCert.isValid(UID, DEVICE_ID, ConversationCrypto.generateKeyPair().second, cert, epochKey)).isFalse()
    }

    @Test
    fun `a certificate made under another epoch or epoch key does not count`() {
        val cert = DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey)
        val sameKeyNextEpoch = IdentityKey(epochKey.privateKey, epochKey.publicKey, 4)
        val otherKeySameEpoch = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, 3) }

        assertThat(DeviceCert.isValid(UID, DEVICE_ID, devicePub, cert, sameKeyNextEpoch)).isFalse()
        assertThat(DeviceCert.isValid(UID, DEVICE_ID, devicePub, cert, otherKeySameEpoch)).isFalse()
    }

    @Test
    fun `a revoke proof verifies only for the device it names`() {
        val proof = DeviceCert.revokeProof(UID, DEVICE_ID, epochKey)

        assertThat(proof.size).isEqualTo(32)
        assertThat(DeviceCert.isValidRevokeProof(UID, DEVICE_ID, proof, epochKey)).isTrue()
        assertThat(DeviceCert.isValidRevokeProof(UID, "223e4567-e89b-42d3-a456-426614174000", proof, epochKey)).isFalse()
        assertThat(DeviceCert.isValidRevokeProof("uid2", DEVICE_ID, proof, epochKey)).isFalse()
    }

    @Test
    fun `a revoke proof made under another epoch or epoch key does not count`() {
        val proof = DeviceCert.revokeProof(UID, DEVICE_ID, epochKey)
        val sameKeyNextEpoch = IdentityKey(epochKey.privateKey, epochKey.publicKey, 4)
        val otherKeySameEpoch = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, 3) }

        assertThat(DeviceCert.isValidRevokeProof(UID, DEVICE_ID, proof, sameKeyNextEpoch)).isFalse()
        assertThat(DeviceCert.isValidRevokeProof(UID, DEVICE_ID, proof, otherKeySameEpoch)).isFalse()
    }

    @Test
    fun `a device certificate is not a revoke proof`() {
        val cert = DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey)

        assertThat(DeviceCert.isValidRevokeProof(UID, DEVICE_ID, cert, epochKey)).isFalse()
    }

    @Test
    fun `the revoke proof follows the documented derivation`() {
        val proofKey = Hkdf.computeHkdf("HMACSHA256", epochKey.privateKey, ByteArray(0), "msgr-revoke|$UID|3".toByteArray(), 32)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(proofKey, "HmacSHA256")) }

        assertThat(DeviceCert.revokeProof(UID, DEVICE_ID, epochKey).toList())
            .isEqualTo(mac.doFinal("revoke|$UID|$DEVICE_ID".toByteArray()).toList())
    }

    @Test
    fun `the certificate follows the documented derivation`() {
        val certKey = Hkdf.computeHkdf("HMACSHA256", epochKey.privateKey, ByteArray(0), "msgr-device-cert|$UID|3".toByteArray(), 32)
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(certKey, "HmacSHA256")) }
        val expected = mac.doFinal("$UID|$DEVICE_ID|${b64(devicePub)}".toByteArray())

        assertThat(DeviceCert.sign(UID, DEVICE_ID, devicePub, epochKey).toList()).isEqualTo(expected.toList())
    }
}
