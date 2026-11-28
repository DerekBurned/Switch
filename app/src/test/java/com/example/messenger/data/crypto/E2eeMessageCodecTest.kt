package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotEmpty
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.crypto.model.PeerKey
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.domain.model.MediaItem
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.call.CallType
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class E2eeMessageCodecTest {

    private val aliceKeys = ConversationCrypto.generateKeyPair()
    private val bobKeys = ConversationCrypto.generateKeyPair()
    private val aliceIdentity = IdentityKey(aliceKeys.first, aliceKeys.second, 1)
    private val bobIdentity = IdentityKey(bobKeys.first, bobKeys.second, 1)

    private fun storeFor(myUid: String, ring: IdentityKeyring) = mockk<IdentityKeyStore> {
        every { require(myUid) } returns ring.newest
        every { current(myUid) } returns ring.newest
        every { ring(myUid) } returns ring
        every { keyFor(myUid, any()) } answers { ring.keyFor(secondArg()) }
    }

    private fun codecFor(
        myUid: String,
        myIdentity: IdentityKey,
        peerUid: String,
        peerIdentity: IdentityKey,
        myOlderKeys: List<IdentityKey> = emptyList(),
    ): E2eeMessageCodec {
        val identityStore = storeFor(myUid, IdentityKeyring(myOlderKeys + myIdentity))
        val peer = PeerKey(peerUid, peerIdentity.publicKey, peerIdentity.epoch, false)
        val registry = mockk<PeerKeyRegistry> {
            coEvery { ensurePeerKey(peerUid) } returns peer
            every { cachedPeerKey(peerUid, peerIdentity.epoch) } returns peer
            coEvery { peerKeyForEpoch(peerUid, peerIdentity.epoch) } returns peer
            coEvery { refreshPeerKey(peerUid, peerIdentity.epoch) } returns peer
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns myUid
        }
        return E2eeMessageCodec(identityStore, registry, auth, { _, _ -> peerUid })
    }

    private val original = Message.Text(
        id = "m1",
        conversationId = "c1",
        senderId = "alice",
        timestamp = 42L,
        text = "secret text",
        replyToText = "earlier message",
        replyToMessageId = "m0",
    )

    @Test
    fun `encode hides plaintext and decode on the other side restores it`() = runTest {
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val dto = aliceCodec.encode(original)

        assertThat(dto.enc).isEqualTo(1)
        assertThat(dto.text).isEmpty()
        assertThat(dto.replyToText ?: "").isEmpty()
        assertThat(dto.ciphertext).isNotEmpty()

        val bobCodec = codecFor("bob", bobIdentity, "alice", aliceIdentity)
        val decoded = bobCodec.decode(dto)

        assertThat(decoded).isInstanceOf(Message.Text::class)
        assertThat((decoded as Message.Text).text).isEqualTo("secret text")
        assertThat(decoded.replyToText).isEqualTo("earlier message")
        assertThat(decoded.replyToMessageId).isEqualTo("m0")
    }

    @Test
    fun `sender can decode their own echoed message`() = runTest {
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val dto = aliceCodec.encode(original)
        val decoded = aliceCodec.decode(dto) as Message.Text
        assertThat(decoded.text).isEqualTo("secret text")
    }

    @Test
    fun `tampered envelope decodes to a placeholder instead of crashing`() = runTest {
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val dto = aliceCodec.encode(original)
        val corrupted = dto.copy(ciphertext = dto.ciphertext.dropLast(4) + "AAAA")
        val bobCodec = codecFor("bob", bobIdentity, "alice", aliceIdentity)
        val decoded = bobCodec.decode(corrupted) as Message.Text
        assertThat(decoded.text).isEqualTo(E2eeMessageCodec.UNDECRYPTABLE_TEXT)
    }

    @Test
    fun `stale cached peer key is refreshed and the message decodes`() = runTest {
        // Alice sends a message encrypted to Bob's real key.
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val dto = aliceCodec.encode(original)

        // Bob's device holds a WRONG (stale) public key for Alice, as if Alice regenerated her
        // identity and republished. refreshPeerKey fetches the correct key and updates the cache,
        // exactly as the ObjectBox-backed registry does in production.
        val wrongKeys = ConversationCrypto.generateKeyPair()
        val stalePeer = PeerKey("alice", wrongKeys.second, aliceIdentity.epoch, false)
        val freshPeer = PeerKey("alice", aliceIdentity.publicKey, aliceIdentity.epoch, false)
        var bobViewOfAlice = stalePeer

        val identityStore = storeFor("bob", IdentityKeyring.of(bobIdentity))
        val registry = mockk<PeerKeyRegistry> {
            every { cachedPeerKey("alice", aliceIdentity.epoch) } answers { bobViewOfAlice }
            coEvery { peerKeyForEpoch("alice", aliceIdentity.epoch) } answers { bobViewOfAlice }
            coEvery { refreshPeerKey("alice", aliceIdentity.epoch) } answers {
                freshPeer.also { bobViewOfAlice = it }
            }
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns "bob"
        }
        val bobCodec = E2eeMessageCodec(identityStore, registry, auth, { _, _ -> "alice" })

        val decoded = bobCodec.decode(dto) as Message.Text
        assertThat(decoded.text).isEqualTo("secret text")
    }

    @Test
    fun `call messages pass through unencrypted`() = runTest {
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val call = Message.Call(
            id = "m2", conversationId = "c1", senderId = "alice",
            timestamp = 42L, callType = CallType.MISSED,
        )
        val dto = aliceCodec.encode(call)
        assertThat(dto.enc).isEqualTo(0)
    }

    @Test
    fun `missing peer key falls back to plaintext`() = runTest {
        val identityStore = mockk<IdentityKeyStore> {
            every { require("alice") } returns aliceIdentity
        }
        val registry = mockk<PeerKeyRegistry> {
            coEvery { ensurePeerKey("bob") } returns null
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns "alice"
        }
        val codec = E2eeMessageCodec(identityStore, registry, auth, { _, _ -> "bob" })
        val dto = codec.encode(original)
        assertThat(dto.enc).isEqualTo(0)
        assertThat(dto.text).isEqualTo("secret text")
    }

    @Test
    fun `plaintext media with no peer key still falls back to plaintext`() = runTest {
        val identityStore = mockk<IdentityKeyStore> {
            every { require("alice") } returns aliceIdentity
        }
        val registry = mockk<PeerKeyRegistry> {
            coEvery { ensurePeerKey("bob") } returns null
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns "alice"
        }
        val codec = E2eeMessageCodec(identityStore, registry, auth, { _, _ -> "bob" })
        val media = Message.Media(
            id = "m3", conversationId = "c1", senderId = "alice", timestamp = 1L,
            items = listOf(MediaItem(id = "i1")),
            caption = "hi",
        )
        val dto = codec.encode(media)
        assertThat(dto.enc).isEqualTo(0)
    }

    @Test
    fun `already-encrypted media with no peer key fails instead of stranding plaintext`() = runTest {
        val identityStore = mockk<IdentityKeyStore> {
            every { require("alice") } returns aliceIdentity
        }
        val registry = mockk<PeerKeyRegistry> {
            coEvery { ensurePeerKey("bob") } returns null
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns "alice"
        }
        val codec = E2eeMessageCodec(identityStore, registry, auth, { _, _ -> "bob" })
        val media = Message.Media(
            id = "m4", conversationId = "c1", senderId = "alice", timestamp = 1L,
            items = listOf(MediaItem(id = "i1", fileKey = "AAAAAAAAAAAAAAAAAAAAAA==")),
            caption = "hi",
        )
        val result = runCatching { codec.encode(media) }
        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `message sent to an earlier key of mine shows the locked text`() = runTest {
        val aliceCodec = codecFor("alice", aliceIdentity, "bob", bobIdentity)
        val dto = aliceCodec.encode(original)
        val bobAfterReset = ConversationCrypto.generateKeyPair()
            .let { (priv, pub) -> IdentityKey(priv, pub, bobIdentity.epoch + 1) }

        val bobCodec = codecFor("bob", bobAfterReset, "alice", aliceIdentity)
        val decoded = bobCodec.decode(dto) as Message.Text

        assertThat(decoded.text).isEqualTo(E2eeMessageCodec.LOCKED_TEXT)
    }

    @Test
    fun `message sent to an earlier key still in my keyring decodes`() = runTest {
        val dto = codecFor("alice", aliceIdentity, "bob", bobIdentity).encode(original)
        val bobNewer = ConversationCrypto.generateKeyPair()
            .let { (priv, pub) -> IdentityKey(priv, pub, bobIdentity.epoch + 1) }

        val bobCodec = codecFor("bob", bobNewer, "alice", aliceIdentity, myOlderKeys = listOf(bobIdentity))
        val decoded = bobCodec.decode(dto) as Message.Text

        assertThat(decoded.text).isEqualTo("secret text")
    }

    @Test
    fun `my own message sent with an earlier key still decodes`() = runTest {
        val dto = codecFor("alice", aliceIdentity, "bob", bobIdentity).encode(original)
        val aliceNewer = ConversationCrypto.generateKeyPair()
            .let { (priv, pub) -> IdentityKey(priv, pub, aliceIdentity.epoch + 1) }

        val aliceLater = codecFor("alice", aliceNewer, "bob", bobIdentity, myOlderKeys = listOf(aliceIdentity))

        assertThat((aliceLater.decode(dto) as Message.Text).text).isEqualTo("secret text")
    }

    @Test
    fun `a message between keys of different epochs decodes with the key of my epoch`() = runTest {
        val bobNewer = ConversationCrypto.generateKeyPair()
            .let { (priv, pub) -> IdentityKey(priv, pub, bobIdentity.epoch + 1) }
        val dto = codecFor("alice", aliceIdentity, "bob", bobNewer).encode(original)

        val decoded = codecFor("bob", bobNewer, "alice", aliceIdentity).decode(dto) as Message.Text

        assertThat(decoded.text).isEqualTo("secret text")
    }

    @Test
    fun `an unreadable message with no epoch for me shows the generic text`() = runTest {
        val dto = codecFor("alice", aliceIdentity, "bob", bobIdentity).encode(original).copy(recipientEpoch = 0)

        val decoded = codecFor("bob", bobIdentity, "alice", aliceIdentity).decode(dto) as Message.Text

        assertThat(decoded.text).isEqualTo(E2eeMessageCodec.UNDECRYPTABLE_TEXT)
    }

    @Test
    fun `message sent to a newer key than this device has shows the behind text`() = runTest {
        val bobNewer = ConversationCrypto.generateKeyPair()
            .let { (priv, pub) -> IdentityKey(priv, pub, bobIdentity.epoch + 1) }
        val dto = codecFor("alice", aliceIdentity, "bob", bobNewer).encode(original)

        val bobBehind = codecFor("bob", bobIdentity, "alice", aliceIdentity)
        val decoded = bobBehind.decode(dto) as Message.Text

        assertThat(decoded.text).isEqualTo(E2eeMessageCodec.BEHIND_TEXT)
    }

    @Test
    fun `without a local key encode fails instead of sending plaintext`() = runTest {
        val identityStore = mockk<IdentityKeyStore> {
            every { require("alice") } throws IdentityUnavailableException("alice")
        }
        val peer = PeerKey("bob", bobIdentity.publicKey, bobIdentity.epoch, false)
        val registry = mockk<PeerKeyRegistry> {
            coEvery { ensurePeerKey("bob") } returns peer
        }
        val auth = mockk<FirebaseAuthService> {
            every { getCurrentUserId() } returns "alice"
        }
        val codec = E2eeMessageCodec(identityStore, registry, auth, { _, _ -> "bob" })

        val result = runCatching { codec.encode(original) }

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf(IdentityUnavailableException::class)
    }

    @Test
    fun `placeholder check covers every placeholder text`() {
        assertThat(E2eeMessageCodec.isPlaceholder(E2eeMessageCodec.UNDECRYPTABLE_TEXT)).isTrue()
        assertThat(E2eeMessageCodec.isPlaceholder(E2eeMessageCodec.LOCKED_TEXT)).isTrue()
        assertThat(E2eeMessageCodec.isPlaceholder(E2eeMessageCodec.BEHIND_TEXT)).isTrue()
        assertThat(E2eeMessageCodec.isPlaceholder("hello")).isEqualTo(false)
    }
}
