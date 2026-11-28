package com.example.messenger.data.crypto

import android.text.TextUtils
import android.util.Log
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isLessThanOrEqualTo
import com.example.messenger.data.crypto.model.AccountSigner
import com.example.messenger.data.crypto.model.IdentityKey
import com.google.android.gms.auth.blockstore.BlockstoreClient
import com.google.android.gms.auth.blockstore.RetrieveBytesResponse
import com.google.android.gms.auth.blockstore.StoreBytesData
import com.google.android.gms.tasks.Tasks
import com.google.crypto.tink.subtle.Ed25519Sign
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkStatic
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

private const val BLOCK_STORE_ENTRY_LIMIT = 4096

class BlockStoreIdentityBackupTest {

    private val client = mockk<BlockstoreClient>()
    private val stored = slot<StoreBytesData>()

    private fun key(epoch: Int) = ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class, TextUtils::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.w(any(), any<String>(), any()) } answers { throw thirdArg<Throwable>() }
        every { TextUtils.isEmpty(any()) } answers { firstArg<CharSequence?>().isNullOrEmpty() }
        every { client.isEndToEndEncryptionAvailable() } returns Tasks.forResult(false)
        every { client.storeBytes(capture(stored)) } returns Tasks.forResult(1)
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class, TextUtils::class)
    }

    @Test
    fun `only the newest epochs that fit in block store are saved`() = runTest {
        val ring = IdentityKeyring((1..BlockStoreIdentityBackup.MAX_KEYS + 5).map { key(it) })

        BlockStoreIdentityBackup(client).save("uid1", ring)

        val saved = IdentityKeyringCodec.decode(stored.captured.bytes)!!
        assertThat(saved.keys.size).isEqualTo(BlockStoreIdentityBackup.MAX_KEYS)
        assertThat(saved.keys.first().epoch).isEqualTo(6)
        assertThat(saved.newest.epoch).isEqualTo(BlockStoreIdentityBackup.MAX_KEYS + 5)
    }

    @Test
    fun `the largest saved keyring fits in one block store entry`() = runTest {
        val pair = Ed25519Sign.KeyPair.newKeyPair()
        val signer = AccountSigner(1, fromEpoch = 1, pending = false, seed = pair.privateKey, publicKey = pair.publicKey)
        val ring = IdentityKeyring((1..BlockStoreIdentityBackup.MAX_KEYS * 2).map { key(it) }, signer)

        BlockStoreIdentityBackup(client).save("uid1", ring)

        assertThat(stored.captured.bytes.size).isLessThanOrEqualTo(BLOCK_STORE_ENTRY_LIMIT)
    }

    @Test
    fun `a saved keyring loads with every epoch`() = runTest {
        backupHolds(IdentityKeyringCodec.encode(IdentityKeyring(listOf(key(1), key(2)))))

        val loaded = BlockStoreIdentityBackup(client).load("uid1")!!

        assertThat(loaded.keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `a backup from before the keyring loads as a one-key ring`() = runTest {
        val old = key(3)
        backupHolds(IdentityKeyCodec.encode(old))

        val loaded = BlockStoreIdentityBackup(client).load("uid1")!!

        assertThat(loaded.keys.map { it.epoch }).containsExactly(3)
        assertThat(loaded.newest.privateKey.toList()).isEqualTo(old.privateKey.toList())
    }

    private fun backupHolds(blob: ByteArray) {
        val data = mockk<RetrieveBytesResponse.BlockstoreData> { every { bytes } returns blob }
        val response = mockk<RetrieveBytesResponse> { every { blockstoreDataMap } returns mapOf("e2ee_identity_v1_uid1" to data) }
        every { client.retrieveBytes(any()) } returns Tasks.forResult(response)
    }
}
