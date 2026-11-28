package com.example.messenger.data.crypto

import android.util.Log
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.data.crypto.model.DeviceKey
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.device.DeviceIdentity
import com.example.messenger.data.device.Revocation
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.firebase.FcmTokenSyncer
import com.example.messenger.data.sync.INetworkObserver
import com.example.messenger.util.NetworkUtils
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.runs
import io.mockk.unmockkStatic
import io.mockk.verify
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File
import java.io.IOException

private const val UID = "uid1"
private const val OTHER_UID = "uid2"
private const val DEVICE_ID = "123e4567-e89b-42d3-a456-426614174000"
private val STALE_DIGEST = b64(ByteArray(32))

private class FakeBackup : IdentityBackup {
    var ring: IdentityKeyring? = null
    var stored: IdentityKey?
        get() = ring?.newest
        set(value) {
            ring = value?.let { IdentityKeyring.of(it) }
        }
    val savedFor = mutableListOf<String>()
    override suspend fun load(uid: String): IdentityKeyring? = ring
    override suspend fun save(uid: String, ring: IdentityKeyring) {
        this.ring = ring
        savedFor += uid
    }
    override suspend fun delete(uid: String) {
        ring = null
    }
}

private class SilentNetwork : INetworkObserver {
    override val isConnected: Flow<NetworkUtils<Nothing>> = MutableSharedFlow()
}

@OptIn(ExperimentalCoroutinesApi::class)
class E2eeBootstrapTest {

    @TempDir
    lateinit var dir: File

    private lateinit var keyStore: IdentityKeyStore
    private lateinit var codeStore: RecoveryCodeStore
    private val backup = FakeBackup()
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns UID }
    private val registry = mockk<PeerKeyRegistry> {
        coEvery { publishIfNeeded(any(), any(), any()) } returns PublishResult.Published
        coEvery { publishedKeysOnServer(any()) } returns emptyMap()
        every { observeNewestKey(any()) } returns emptyFlow()
    }
    private val vault = mockk<RecoveryVault> {
        coEvery { existsCached(any()) } returns false
        coEvery { ensureReachable(any()) } just runs
        coEvery { store(any(), any(), any()) } just runs
        every { rewrapAsync(any(), any(), any()) } returns CompletableDeferred(RewrapResult.Rewrapped)
        coEvery { delete(any()) } just runs
    }
    private val purge = mockk<UndecryptableCachePurge> { every { purge() } just runs }
    private val deviceKey = ConversationCrypto.generateKeyPair().let { (priv, pub) -> DeviceKey(priv, pub) }
    private val deviceIdentity = mockk<DeviceIdentity>(relaxed = true) {
        every { linkingEnabled } returns true
        every { deviceId } returns DEVICE_ID
        every { keyFor(any()) } returns deviceKey
        coEvery { rotationWraps(any()) } returns emptyList()
        coEvery { revocation(any()) } returns null
    }
    private val fcmTokenSyncer = mockk<FcmTokenSyncer>(relaxed = true)

    @BeforeEach
    fun setUp() {
        mockkStatic(Log::class)
        every { Log.w(any(), any<String>(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.d(any(), any()) } returns 0
        keyStore = IdentityKeyStore(dir, FakeWrapper())
        codeStore = RecoveryCodeStore(dir, FakeWrapper())
    }

    @AfterEach
    fun tearDown() {
        unmockkStatic(Log::class)
    }

    private fun TestScope.bootstrap() = E2eeBootstrap(
        authService = auth,
        peerKeyRegistry = registry,
        identityKeyStore = keyStore,
        backup = backup,
        vault = vault,
        recoveryCodeStore = codeStore,
        cachePurge = purge,
        deviceIdentity = deviceIdentity,
        networkObserver = SilentNetwork(),
        fcmTokenSyncer = fcmTokenSyncer,
        ioDispatcher = StandardTestDispatcher(testScheduler),
    )

    private fun newKey(epoch: Int = 1): IdentityKey =
        ConversationCrypto.generateKeyPair().let { (priv, pub) -> IdentityKey(priv, pub, epoch) }

    private fun publishedAs(vararg keys: IdentityKey) {
        coEvery { registry.publishedKeysOnServer(UID) } returns keys.associate { it.epoch to b64(it.publicKey) }
    }

    @Test
    fun `existing local key is ready at once and gets backed up`() = runTest {
        val local = keyStore.create(UID)
        val bootstrap = bootstrap()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(backup.stored!!.publicKey.toList()).isEqualTo(local.publicKey.toList())
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
    }

    @Test
    fun `block store key matching the newest published key is restored`() = runTest {
        val saved = newKey()
        backup.stored = saved
        publishedAs(saved)

        val bootstrap = bootstrap()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Resolving)
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(saved.publicKey.toList())
        verify { purge.purge() }
        coVerify(exactly = 0) { vault.existsOnServer(any()) }
    }

    @Test
    fun `block store key that is no longer the newest brings back history and waits for the newest`() = runTest {
        val stale = newKey(epoch = 1)
        backup.stored = stale
        publishedAs(stale, newKey(epoch = 2))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(stale.publicKey.toList())
    }

    @Test
    fun `an unreadable key file is replaced by the block store copy`() = runTest {
        File(dir, "identity_v1_$UID.bin").writeBytes(byteArrayOf(9, 9, 9))
        val saved = newKey()
        backup.stored = saved
        publishedAs(saved)

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(saved.publicKey.toList())
    }

    @Test
    fun `an unreadable key file is replaced by a recovery code restore`() = runTest {
        File(dir, "identity_v1_$UID.bin").writeBytes(byteArrayOf(9, 9, 9))
        val saved = newKey()
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring.of(saved)
        publishedAs(saved)

        val result = bootstrap().restoreWithCode(code.formatted)

        assertThat(result).isEqualTo(RestoreResult.Restored)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(saved.publicKey.toList())
    }

    @Test
    fun `start fresh works over an unreadable key file`() = runTest {
        File(dir, "identity_v1_$UID.bin").writeBytes(byteArrayOf(9, 9, 9))
        publishedAs(newKey(epoch = 1))

        val started = bootstrap().startFresh()
        advanceUntilIdle()

        assertThat(started).isTrue()
        assertThat(keyStore.current(UID)!!.epoch).isEqualTo(2)
    }

    @Test
    fun `block store key is restored when the account has no published key yet`() = runTest {
        val saved = newKey()
        backup.stored = saved

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(saved.publicKey.toList())
    }

    @Test
    fun `vault on the server means restore is needed and no key is created`() = runTest {
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        coVerify(exactly = 0) { registry.publishIfNeeded(any(), any(), any()) }
    }

    @Test
    fun `a second device with published keys and no vault creates no key`() = runTest {
        publishedAs(newKey(epoch = 1))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        coVerify(exactly = 0) { registry.publishIfNeeded(any(), any(), any()) }
    }

    @Test
    fun `a new key that loses the publish race is discarded`() = runTest {
        coEvery { vault.existsOnServer(UID) } returns false
        coEvery { registry.publishIfNeeded(UID, any(), any()) } returns PublishResult.Conflict

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        assertThat(backup.savedFor).isEmpty()
    }

    @Test
    fun `a new key that could not be published is not kept`() = runTest {
        coEvery { vault.existsOnServer(UID) } returns false
        coEvery { registry.publishIfNeeded(UID, any(), any()) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Offline)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a status for an account that signed out meanwhile is not published`() = runTest {
        var signedIn: String? = UID
        every { auth.getCurrentUserId() } answers { signedIn }
        coEvery { vault.existsOnServer(UID) } answers {
            signedIn = OTHER_UID
            false
        }

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Resolving)
    }

    @Test
    fun `confirmed missing vault creates and publishes a new key`() = runTest {
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)).isNotNull()
        coVerify { registry.publishIfNeeded(UID, any(), any()) }
    }

    @Test
    fun `unreachable server goes offline and never creates a key`() = runTest {
        coEvery { vault.existsOnServer(UID) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Offline)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        coVerify(exactly = 0) { registry.publishIfNeeded(any(), any(), any()) }
    }

    @Test
    fun `right recovery code restores the key and keeps the code viewable`() = runTest {
        val saved = newKey()
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring.of(saved)
        coEvery { vault.existsOnServer(UID) } returns true
        publishedAs(saved)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        val result = bootstrap.restoreWithCode(code.formatted.lowercase())
        advanceUntilIdle()

        assertThat(result).isEqualTo(RestoreResult.Restored)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(saved.publicKey.toList())
        assertThat(bootstrap.savedRecoveryCode()).isEqualTo(code)
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = true))
        verify { purge.purge() }
    }

    @Test
    fun `wrong recovery code is reported and installs nothing`() = runTest {
        coEvery { vault.open(UID, any()) } throws WrongRecoveryCodeException()

        val result = bootstrap().restoreWithCode(RecoveryCode.generate().formatted)

        assertThat(result).isEqualTo(RestoreResult.WrongCode)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `malformed input is rejected before any server call`() = runTest {
        val result = bootstrap().restoreWithCode("definitely not a code")

        assertThat(result).isEqualTo(RestoreResult.InvalidFormat)
        coVerify(exactly = 0) { vault.open(any(), any()) }
    }

    @Test
    fun `restoring a key that was replaced on another device is refused`() = runTest {
        val old = newKey(epoch = 1)
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring.of(old)
        publishedAs(old, newKey(epoch = 2))

        val result = bootstrap().restoreWithCode(code.formatted)

        assertThat(result).isEqualTo(RestoreResult.Outdated)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a vault keyring that contradicts a published key this device holds is refused`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring(listOf(newKey(epoch = 1), theirs))

        val result = bootstrap().restoreWithCode(code.formatted)

        assertThat(result).isEqualTo(RestoreResult.Outdated)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(codeStore.load(UID)).isNull()
    }

    @Test
    fun `start fresh deletes the vault before creating a key`() = runTest {
        var keyExistedWhenVaultDeleted: Boolean? = null
        coEvery { vault.delete(UID) } answers { keyExistedWhenVaultDeleted = keyStore.hasLocalKey(UID) }

        val started = bootstrap().startFresh()
        advanceUntilIdle()

        assertThat(started).isTrue()
        assertThat(keyExistedWhenVaultDeleted).isEqualTo(false)
        assertThat(keyStore.current(UID)).isNotNull()
        coVerify { registry.publishIfNeeded(UID, any(), any()) }
    }

    @Test
    fun `start fresh publishes the epoch after the newest one on the server`() = runTest {
        publishedAs(newKey(epoch = 1), newKey(epoch = 2))

        val started = bootstrap().startFresh()
        advanceUntilIdle()

        assertThat(started).isTrue()
        assertThat(keyStore.current(UID)!!.epoch).isEqualTo(3)
    }

    @Test
    fun `start fresh on an account with no published key starts at the first epoch`() = runTest {
        val started = bootstrap().startFresh()
        advanceUntilIdle()

        assertThat(started).isTrue()
        assertThat(keyStore.current(UID)!!.epoch).isEqualTo(1)
    }

    @Test
    fun `start fresh that loses the publish race leaves no key`() = runTest {
        coEvery { registry.publishIfNeeded(UID, any(), any()) } returns PublishResult.Conflict

        val bootstrap = bootstrap()
        val started = bootstrap.startFresh()
        advanceUntilIdle()

        assertThat(started).isFalse()
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Resolving)
    }

    @Test
    fun `start fresh that cannot publish leaves no key`() = runTest {
        coEvery { registry.publishIfNeeded(UID, any(), any()) } throws IOException("offline")

        val started = bootstrap().startFresh()

        assertThat(started).isFalse()
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `start fresh that loses the publish race keeps the older epochs`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        coEvery { registry.publishIfNeeded(UID, any(), true) } returns PublishResult.Conflict

        val started = bootstrap().startFresh()

        assertThat(started).isFalse()
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `start fresh that cannot publish keeps the older epochs`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        coEvery { registry.publishIfNeeded(UID, any(), true) } throws IOException("offline")

        val started = bootstrap().startFresh()

        assertThat(started).isFalse()
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `start fresh is the only path allowed to publish a new epoch`() = runTest {
        bootstrap().startFresh()
        advanceUntilIdle()

        coVerify { registry.publishIfNeeded(UID, any(), allowNewEpoch = true) }
    }

    @Test
    fun `a ready device whose key the account never published is sent to link`() = runTest {
        keyStore.create(UID, epoch = 3)
        publishedAs(newKey(epoch = 1))
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true))
        assertThat(backup.savedFor).isEmpty()
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a device sent to link stays there after the next resolve`() = runTest {
        keyStore.create(UID, epoch = 3)
        publishedAs(newKey(epoch = 1))
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } returns false
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        bootstrap.refresh()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false))
        assertThat(bootstrap().status.value.state).isEqualTo(E2eeState.Resolving)
        coVerify(exactly = 1) { registry.publishIfNeeded(UID, any(), any()) }
    }

    @Test
    fun `a device sent to link while the vault check fails is not offered a code`() = runTest {
        keyStore.create(UID, epoch = 3)
        publishedAs(newKey(epoch = 1))
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false))
    }

    @Test
    fun `a ready device whose key publish fails stays ready and is backed up`() = runTest {
        keyStore.create(UID)
        coEvery { registry.publishIfNeeded(UID, any(), false) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        assertThat(backup.savedFor).containsExactly(UID)
    }

    @Test
    fun `a key restored while the conflict was checked stays ready`() = runTest {
        keyStore.create(UID, epoch = 3)
        val restored = newKey(epoch = 2)
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } answers {
            keyStore.install(UID, IdentityKeyring.of(restored), mapOf(2 to b64(restored.publicKey)))
            true
        }

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `start fresh while offline changes nothing`() = runTest {
        coEvery { vault.ensureReachable(UID) } throws IOException("offline")

        val started = bootstrap().startFresh()

        assertThat(started).isFalse()
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        coVerify(exactly = 0) { vault.delete(any()) }
    }

    @Test
    fun `saving a recovery code wraps the current key`() = runTest {
        val local = keyStore.create(UID)
        val bootstrap = bootstrap()
        val code = bootstrap.newRecoveryCode()

        val saved = bootstrap.saveRecoveryCode(code)

        assertThat(saved).isTrue()
        coVerify { vault.store(UID, code, match { it.newest.publicKey.contentEquals(local.publicKey) }) }
        assertThat(bootstrap.savedRecoveryCode()).isEqualTo(code)
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = true))
    }

    @Test
    fun `local code whose vault was deleted elsewhere is dropped`() = runTest {
        val local = keyStore.create(UID)
        codeStore.save(UID, RecoveryCode.generate(), keyStore.ring(UID)!!.digest())
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
        assertThat(codeStore.load(UID)).isNull()
    }

    @Test
    fun `a vault found missing does not drop a code saved meanwhile`() = runTest {
        val local = keyStore.create(UID)
        codeStore.save(UID, RecoveryCode.generate(), keyStore.ring(UID)!!.digest())
        val check = CompletableDeferred<Unit>()
        coEvery { vault.existsOnServer(UID) } coAnswers { check.await(); false }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        val code = bootstrap.newRecoveryCode()
        bootstrap.saveRecoveryCode(code)

        check.complete(Unit)
        advanceUntilIdle()

        assertThat(codeStore.load(UID)!!.code).isEqualTo(code)
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = true))
    }

    @Test
    fun `a late recovery status for the previous account is not shown for the next one`() = runTest {
        keyStore.create(UID)
        val check = CompletableDeferred<Unit>()
        coEvery { vault.existsCached(UID) } coAnswers { check.await(); true }
        coEvery { vault.existsOnServer(OTHER_UID) } returns true
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        backup.stored = null
        every { auth.getCurrentUserId() } returns OTHER_UID
        bootstrap.refresh()
        advanceUntilIdle()

        check.complete(Unit)
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true))
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Unknown)
    }

    @Test
    fun `a re-wrap is not sent once a new code was saved during the vault check`() = runTest {
        keyStore.create(UID, epoch = 2)
        val old = RecoveryCode.generate()
        codeStore.save(UID, old, STALE_DIGEST)
        val check = CompletableDeferred<Unit>()
        coEvery { vault.existsOnServer(UID) } coAnswers { check.await(); true }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        val code = bootstrap.newRecoveryCode()
        bootstrap.saveRecoveryCode(code)

        check.complete(Unit)
        advanceUntilIdle()

        verify(exactly = 0) { vault.rewrapAsync(UID, old, any()) }
        assertThat(codeStore.load(UID)!!.code).isEqualTo(code)
    }

    @Test
    fun `a sync cancelled during the key publish does not back up the previous account`() = runTest {
        keyStore.create(UID)
        coEvery { registry.publishIfNeeded(UID, any(), any()) } coAnswers { awaitCancellation() }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        keyStore.create(OTHER_UID)
        every { auth.getCurrentUserId() } returns OTHER_UID

        bootstrap.refresh()
        advanceUntilIdle()

        assertThat(backup.savedFor).containsExactly(OTHER_UID)
    }

    @Test
    fun `a sync cancelled during the vault check sends no re-wrap`() = runTest {
        keyStore.create(UID, epoch = 2)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } coAnswers { awaitCancellation() }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        keyStore.create(OTHER_UID)
        every { auth.getCurrentUserId() } returns OTHER_UID

        bootstrap.refresh()
        advanceUntilIdle()

        verify(exactly = 0) { vault.rewrapAsync(UID, any(), any()) }
    }

    @Test
    fun `an existing key is published again once ready`() = runTest {
        keyStore.create(UID)
        val bootstrap = bootstrap()

        bootstrap.resolve()
        advanceUntilIdle()

        coVerify { registry.publishIfNeeded(UID, any(), any()) }
    }

    @Test
    fun `a code saved during the cached vault check stays reported as saved`() = runTest {
        keyStore.create(UID)
        val check = CompletableDeferred<Unit>()
        coEvery { vault.existsCached(UID) } coAnswers { check.await(); false }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        bootstrap.saveRecoveryCode(bootstrap.newRecoveryCode())

        check.complete(Unit)
        advanceUntilIdle()

        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = true))
    }

    @Test
    fun `a code removed during the vault check is not reported as saved`() = runTest {
        val local = keyStore.create(UID)
        codeStore.save(UID, RecoveryCode.generate(), keyStore.ring(UID)!!.digest())
        val check = CompletableDeferred<Unit>()
        coEvery { vault.existsOnServer(UID) } coAnswers { check.await(); true }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        bootstrap.forget(UID)

        check.complete(Unit)
        advanceUntilIdle()

        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Unknown)
    }

    @Test
    fun `a new key is published before the account is ready`() = runTest {
        coEvery { vault.existsOnServer(UID) } returns false
        val statesAtPublish = mutableListOf<E2eeState>()
        lateinit var subject: E2eeBootstrap
        coEvery { registry.publishIfNeeded(UID, any(), any()) } answers {
            statesAtPublish += subject.status.value.state
            PublishResult.Published
        }
        subject = bootstrap()

        subject.resolve()

        assertThat(statesAtPublish.first()).isEqualTo(E2eeState.Resolving)
    }

    @Test
    fun `start fresh publishes the new key before the account is ready`() = runTest {
        val statesAtPublish = mutableListOf<E2eeState>()
        lateinit var subject: E2eeBootstrap
        coEvery { registry.publishIfNeeded(UID, any(), any()) } answers {
            statesAtPublish += subject.status.value.state
            PublishResult.Published
        }
        subject = bootstrap()

        subject.startFresh()

        assertThat(statesAtPublish.first()).isEqualTo(E2eeState.Resolving)
    }

    @Test
    fun `a sync stuck for the previous account does not hold up the next one`() = runTest {
        keyStore.create(UID)
        coEvery { registry.publishIfNeeded(UID, any(), any()) } coAnswers { awaitCancellation() }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        val next = keyStore.create(OTHER_UID)
        every { auth.getCurrentUserId() } returns OTHER_UID

        bootstrap.refresh()
        advanceUntilIdle()

        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
        assertThat(backup.stored!!.publicKey.toList()).isEqualTo(next.publicKey.toList())
    }

    @Test
    fun `a key publish stuck offline does not block saving a recovery code`() = runTest {
        keyStore.create(UID)
        coEvery { registry.publishIfNeeded(UID, any(), any()) } coAnswers { awaitCancellation() }
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        val code = bootstrap.newRecoveryCode()
        val saved = bootstrap.saveRecoveryCode(code)

        assertThat(saved).isTrue()
        assertThat(codeStore.load(UID)!!.code).isEqualTo(code)
    }

    @Test
    fun `a vault re-wrap stuck offline does not block saving a recovery code`() = runTest {
        keyStore.create(UID, epoch = 2)
        val old = RecoveryCode.generate()
        codeStore.save(UID, old, STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true
        every { vault.rewrapAsync(UID, old, any()) } returns CompletableDeferred()
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        val code = bootstrap.newRecoveryCode()
        val saved = bootstrap.saveRecoveryCode(code)

        assertThat(saved).isTrue()
        assertThat(codeStore.load(UID)!!.code).isEqualTo(code)
        assertThat(codeStore.load(UID)!!.ringDigest).isEqualTo(keyStore.ring(UID)!!.digest())
    }

    @Test
    fun `a re-wrapped vault records the current keyring with the code`() = runTest {
        val local = keyStore.create(UID, epoch = 2)
        val code = RecoveryCode.generate()
        codeStore.save(UID, code, STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        verify { vault.rewrapAsync(UID, code, match { it.newest.publicKey.contentEquals(local.publicKey) }) }
        assertThat(codeStore.load(UID)!!.ringDigest).isEqualTo(keyStore.ring(UID)!!.digest())
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = true))
    }

    @Test
    fun `a re-wrap that lands after a new code was saved keeps the new code`() = runTest {
        keyStore.create(UID, epoch = 2)
        val old = RecoveryCode.generate()
        codeStore.save(UID, old, STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true
        val pending = CompletableDeferred<RewrapResult>()
        every { vault.rewrapAsync(UID, old, any()) } returns pending
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        val code = bootstrap.newRecoveryCode()
        bootstrap.saveRecoveryCode(code)

        pending.complete(RewrapResult.Rewrapped)
        advanceUntilIdle()

        assertThat(codeStore.load(UID)!!.code).isEqualTo(code)
    }

    @Test
    fun `a vault another device replaced with its own code is left alone`() = runTest {
        keyStore.create(UID, epoch = 2)
        val old = RecoveryCode.generate()
        codeStore.save(UID, old, STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true
        every { vault.rewrapAsync(UID, old, any()) } returns CompletableDeferred(RewrapResult.Replaced)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(codeStore.load(UID)).isNull()
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.Saved(viewableHere = false))
    }

    @Test
    fun `a vault deleted before the re-wrap drops the local code`() = runTest {
        keyStore.create(UID, epoch = 2)
        val old = RecoveryCode.generate()
        codeStore.save(UID, old, STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true
        every { vault.rewrapAsync(UID, old, any()) } returns CompletableDeferred(RewrapResult.Missing)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(codeStore.load(UID)).isNull()
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
    }

    @Test
    fun `a vault already holding this keyring is not re-wrapped`() = runTest {
        keyStore.create(UID, epoch = 2)
        codeStore.save(UID, RecoveryCode.generate(), keyStore.ring(UID)!!.digest())
        coEvery { vault.existsOnServer(UID) } returns true

        bootstrap().resolve()
        advanceUntilIdle()

        verify(exactly = 0) { vault.rewrapAsync(any(), any(), any()) }
    }

    @Test
    fun `the whole keyring is backed up`() = runTest {
        keyStore.create(UID)
        keyStore.addEpoch(UID, epoch = 2)

        bootstrap().resolve()
        advanceUntilIdle()

        assertThat(backup.ring!!.keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `a block store keyring brings back the older epochs too`() = runTest {
        val one = newKey(epoch = 1)
        val two = newKey(epoch = 2)
        backup.ring = IdentityKeyring(listOf(one, two))
        publishedAs(one, two)

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.keyFor(UID, 1)!!.publicKey.toList()).isEqualTo(one.publicKey.toList())
    }

    @Test
    fun `a recovery code brings back every epoch in the vault`() = runTest {
        val one = newKey(epoch = 1)
        val two = newKey(epoch = 2)
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring(listOf(one, two))
        publishedAs(one, two)

        val result = bootstrap().restoreWithCode(code.formatted)

        assertThat(result).isEqualTo(RestoreResult.Restored)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(codeStore.load(UID)!!.ringDigest).isEqualTo(IdentityKeyring(listOf(one, two)).digest())
    }

    @Test
    fun `a newer key from another device moves a ready device to behind and keeps its keys`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `the newest key this device already holds keeps it ready`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        every { registry.observeNewestKey(UID) } returns flowOf(1 to b64(mine.publicKey))

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a different key published under this device's own epoch is set aside`() = runTest {
        keyStore.create(UID)
        val theirs = newKey(epoch = 1)
        publishedAs(theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(1 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a newer key that disappears before the grace period ends keeps the device ready`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(newKey(epoch = 2).publicKey))

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a local key the account contradicts is set aside and the older keys stay`() = runTest {
        val one = keyStore.create(UID)
        keyStore.addEpoch(UID, epoch = 2)
        publishedAs(one, newKey(epoch = 2))
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = false))
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(File(dir, "identity_v1_$UID.rejected.bin").exists()).isTrue()
    }

    @Test
    fun `an extra local epoch the account never published is dropped and the device stays ready`() = runTest {
        val one = keyStore.create(UID)
        keyStore.addEpoch(UID, epoch = 2)
        publishedAs(one)
        coEvery { registry.publishIfNeeded(UID, any(), false) } returns PublishResult.Conflict
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `restoring the newer key from behind keeps the older epochs`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        val code = RecoveryCode.generate()
        coEvery { vault.open(UID, code) } returns IdentityKeyring.of(theirs)
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        val result = bootstrap.restoreWithCode(code.formatted)
        advanceUntilIdle()

        assertThat(result).isEqualTo(RestoreResult.Restored)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(keyStore.behindState(UID)).isNull()
        assertThat(bootstrap().status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a device that was behind is still behind after a restart`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        bootstrap().resolve()
        advanceUntilIdle()

        val restarted = bootstrap()
        assertThat(restarted.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        restarted.resolve()
        advanceUntilIdle()

        assertThat(restarted.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
    }

    @Test
    fun `a behind device that cannot reach the server is not let into the app`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        bootstrap().resolve()
        advanceUntilIdle()
        coEvery { registry.publishedKeysOnServer(UID) } throws IOException("offline")

        val restarted = bootstrap()
        restarted.resolve()
        restarted.resolve()

        assertThat(restarted.status.value.state).isEqualTo(E2eeState.Offline)
        assertThat(keyStore.behindState(UID)).isEqualTo(E2eeState.Behind(hasVault = true))
    }

    @Test
    fun `starting fresh from behind keeps the older epochs`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))

        val started = bootstrap().startFresh()
        advanceUntilIdle()

        assertThat(started).isTrue()
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 3)
        verify { purge.purge() }
    }

    @Test
    fun `a block store keyring that is behind is installed for its history`() = runTest {
        val one = newKey(epoch = 1)
        backup.ring = IdentityKeyring.of(one)
        publishedAs(one, newKey(epoch = 2))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = false))
        assertThat(keyStore.keyFor(UID, 1)!!.publicKey.toList()).isEqualTo(one.publicKey.toList())
    }

    @Test
    fun `a block store keyring the account never published is not installed`() = runTest {
        backup.ring = IdentityKeyring.of(newKey(epoch = 1))
        publishedAs(newKey(epoch = 1))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a block store keyring is installed when only its older keys are the account's`() = runTest {
        val one = newKey(epoch = 1)
        backup.ring = IdentityKeyring(listOf(one, newKey(epoch = 2)))
        publishedAs(one, newKey(epoch = 2))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = false))
        assertThat(keyStore.keyFor(UID, 1)!!.publicKey.toList()).isEqualTo(one.publicKey.toList())
    }

    @Test
    fun `checking again while still behind does not show the app`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        val states = mutableListOf<E2eeState>()
        val collector = backgroundScope.launch { bootstrap.status.collect { states += it.state } }

        bootstrap.refresh()
        advanceUntilIdle()
        collector.cancel()

        assertThat(states.none { it == E2eeState.Ready }).isTrue()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
    }

    @Test
    fun `a newer key is only acted on after the grace period`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        val bootstrap = bootstrap()
        bootstrap.resolve()
        runCurrent()

        advanceTimeBy(4_000)
        runCurrent()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)

        advanceTimeBy(2_000)
        runCurrent()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
    }

    @Test
    fun `a newer key found after the account signed out is not applied to it`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true
        val bootstrap = bootstrap()
        bootstrap.resolve()
        runCurrent()

        every { auth.getCurrentUserId() } returns OTHER_UID
        advanceUntilIdle()

        assertThat(bootstrap.status.value.uid).isEqualTo(UID)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.behindState(UID)).isNull()
    }

    @Test
    fun `an epoch this device adds during the grace period is not set aside`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(newKey(epoch = 2).publicKey))
        val bootstrap = bootstrap()
        bootstrap.resolve()
        runCurrent()

        keyStore.addEpoch(UID, epoch = 2)
        advanceUntilIdle()

        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `forgetting the account ends the watch for a newer key`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        val newest = MutableSharedFlow<Pair<Int, String>>()
        every { registry.observeNewestKey(UID) } returns newest
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()
        assertThat(newest.subscriptionCount.value).isEqualTo(1)

        bootstrap.forget(UID)
        advanceUntilIdle()

        assertThat(newest.subscriptionCount.value).isEqualTo(0)
    }

    @Test
    fun `stopping ends the watch for a newer key`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        val newest = MutableSharedFlow<Pair<Int, String>>()
        every { registry.observeNewestKey(UID) } returns newest
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        bootstrap.stop()
        advanceUntilIdle()
        newest.emit(2 to b64(theirs.publicKey))
        advanceUntilIdle()

        assertThat(newest.subscriptionCount.value).isEqualTo(0)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `leaving ready ends the watch for a newer key`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        coEvery { vault.existsOnServer(UID) } returns true
        val newest = MutableSharedFlow<Pair<Int, String>>()
        every { registry.observeNewestKey(UID) } returns newest
        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        newest.emit(2 to b64(theirs.publicKey))
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        assertThat(newest.subscriptionCount.value).isEqualTo(0)
    }

    @Test
    fun `a watch that fails leaves the device ready`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        every { registry.observeNewestKey(UID) } returns flow { throw IOException("listener failed") }

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a device certifies itself with the key it just published`() = runTest {
        val local = keyStore.create(UID)
        publishedAs(local)

        bootstrap().resolve()
        advanceUntilIdle()

        coVerify { deviceIdentity.certify(UID, match { it.epoch == 1 && it.publicKey.contentEquals(local.publicKey) }) }
    }

    @Test
    fun `a device whose key could not be published does not certify itself`() = runTest {
        keyStore.create(UID)
        coEvery { registry.publishIfNeeded(UID, any(), any()) } throws IOException("offline")

        bootstrap().resolve()
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceIdentity.certify(any(), any()) }
    }

    @Test
    fun `a device whose key is no longer the account's newest does not certify itself`() = runTest {
        val local = keyStore.create(UID)
        publishedAs(local, newKey(epoch = 2))
        coEvery { registry.publishIfNeeded(UID, any(), any()) } returns PublishResult.AlreadyPublished

        bootstrap().resolve()
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceIdentity.certify(any(), any()) }
    }

    @Test
    fun `nothing is certified or read for it while linking is off`() = runTest {
        val local = keyStore.create(UID)
        publishedAs(local)
        every { deviceIdentity.linkingEnabled } returns false

        bootstrap().resolve()
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceIdentity.certify(any(), any()) }
        coVerify(exactly = 0) { registry.publishedKeysOnServer(UID) }
    }

    @Test
    fun `a failed certification does not stop the recovery status check`() = runTest {
        val local = keyStore.create(UID)
        publishedAs(local)
        coEvery { deviceIdentity.certify(any(), any()) } throws IOException("offline")
        val bootstrap = bootstrap()

        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
    }

    @Test
    fun `a keyring received by link makes the device ready with every epoch`() = runTest {
        val one = newKey(epoch = 1)
        val two = newKey(epoch = 2)
        publishedAs(one, two)
        coEvery { vault.existsOnServer(UID) } returns false
        val bootstrap = bootstrap()
        bootstrap.resolve()

        val result = bootstrap.acceptLinkedRing(OpenedKeyring(IdentityKeyring(listOf(one, two)), retireRecoveryCode = false))
        advanceUntilIdle()

        assertThat(result).isEqualTo(LinkResult.Linked)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        verify { purge.purge() }
    }

    @Test
    fun `a linked keyring keeps the older epochs a behind device already had`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)

        val result = bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(theirs), retireRecoveryCode = false))

        assertThat(result).isEqualTo(LinkResult.Linked)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `a linked keyring that is not the account's newest is refused`() = runTest {
        val one = newKey(epoch = 1)
        publishedAs(one, newKey(epoch = 2))

        val result = bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(one), retireRecoveryCode = false))

        assertThat(result).isEqualTo(LinkResult.Outdated)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a linked keyring for an account with no published key is refused`() = runTest {
        val result = bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(newKey(epoch = 1)), retireRecoveryCode = false))

        assertThat(result).isEqualTo(LinkResult.Outdated)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a linked keyring that contradicts a published key this device holds is refused`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)

        val result = bootstrap().acceptLinkedRing(
            OpenedKeyring(IdentityKeyring(listOf(newKey(epoch = 1), theirs)), retireRecoveryCode = false),
        )

        assertThat(result).isEqualTo(LinkResult.Outdated)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `a link that retires the recovery code removes it here`() = runTest {
        val one = newKey(epoch = 1)
        publishedAs(one)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)

        bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(one), retireRecoveryCode = true))

        assertThat(codeStore.load(UID)).isNull()
    }

    @Test
    fun `a link that keeps the recovery code leaves it here`() = runTest {
        val one = newKey(epoch = 1)
        publishedAs(one)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)

        bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(one), retireRecoveryCode = false))

        assertThat(codeStore.load(UID)).isNotNull()
    }

    @Test
    fun `a link that cannot reach the server installs nothing`() = runTest {
        coEvery { registry.publishedKeysOnServer(UID) } throws IOException("offline")

        val result = bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(newKey(epoch = 1)), retireRecoveryCode = false))

        assertThat(result).isEqualTo(LinkResult.Failed)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    @Test
    fun `a link after signing out installs nothing`() = runTest {
        val one = newKey(epoch = 1)
        publishedAs(one)
        every { auth.getCurrentUserId() } returns null

        val result = bootstrap().acceptLinkedRing(OpenedKeyring(IdentityKeyring.of(one), retireRecoveryCode = false))

        assertThat(result).isEqualTo(LinkResult.Failed)
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
    }

    private fun rotation(authKey: IdentityKey, vararg keys: IdentityKey, retire: Boolean = false) =
        KeyringSealer.sealForRotation(UID, DEVICE_ID, deviceKey.publicKey, authKey, IdentityKeyring(keys.toList()), retire)

    private fun wrapsAre(vararg wraps: SealedKeyring) {
        coEvery { deviceIdentity.rotationWraps(UID) } returns wraps.toList()
    }

    @Test
    fun `a rotation from another device keeps a ready device ready on the new key`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        wrapsAre(rotation(mine, mine, next))
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(next.publicKey))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(next.publicKey.toList())
        verify { purge.purge() }
    }

    @Test
    fun `a rotation that retires the recovery code removes it here`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)
        wrapsAre(rotation(mine, mine, next, retire = true))
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(next.publicKey))
        coEvery { vault.existsOnServer(UID) } returns false

        bootstrap().resolve()
        advanceUntilIdle()

        assertThat(codeStore.load(UID)).isNull()
    }

    @Test
    fun `a rotation whose new key is not the account's is ignored`() = runTest {
        val mine = keyStore.create(UID)
        val theirs = newKey(epoch = 2)
        publishedAs(mine, theirs)
        wrapsAre(rotation(mine, mine, newKey(epoch = 2)))
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(theirs.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `a rotation made without this device's key is ignored`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        wrapsAre(rotation(newKey(epoch = 1), mine, next))
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(next.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
    }

    @Test
    fun `a wrap from an earlier rotation is not applied again`() = runTest {
        val one = keyStore.create(UID)
        val two = keyStore.addEpoch(UID, epoch = 2)
        val three = newKey(epoch = 3)
        publishedAs(one, two, three)
        wrapsAre(rotation(one, one, newKey(epoch = 2)))
        every { registry.observeNewestKey(UID) } returns flowOf(3 to b64(three.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
    }

    @Test
    fun `two rotations in a row are applied in order`() = runTest {
        val one = keyStore.create(UID)
        val two = newKey(epoch = 2)
        val three = newKey(epoch = 3)
        publishedAs(one, two, three)
        wrapsAre(rotation(two, one, two, three), rotation(one, one, two))
        every { registry.observeNewestKey(UID) } returns flowOf(3 to b64(three.publicKey))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2, 3)
    }

    @Test
    fun `a device that was behind picks up a rotation that arrived meanwhile`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        keyStore.rememberBehind(UID, E2eeState.Behind(hasVault = true))
        wrapsAre(rotation(mine, mine, next))

        val bootstrap = bootstrap()
        bootstrap.resolve()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.current(UID)!!.epoch).isEqualTo(2)
        assertThat(keyStore.behindState(UID)).isNull()
    }

    @Test
    fun `no rotation wraps are read while linking is off`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        wrapsAre(rotation(mine, mine, next))
        every { deviceIdentity.linkingEnabled } returns false
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(next.publicKey))
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Behind(hasVault = true))
        coVerify(exactly = 0) { deviceIdentity.rotationWraps(any()) }
    }

    private fun revokedBy(proofKey: IdentityKey, epoch: Int = proofKey.epoch) {
        coEvery { deviceIdentity.revocation(UID) } returns Revocation(DeviceCert.revokeProof(UID, DEVICE_ID, proofKey), epoch)
    }

    @Test
    fun `a device revoked with a verified proof wipes itself and asks to be linked again`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(mine)
        backup.stored = mine
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)
        coEvery { vault.existsOnServer(UID) } returns true

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        assertThat(codeStore.load(UID)).isNull()
        assertThat(backup.ring).isNull()
        verify(exactly = 1) { deviceIdentity.deleteKey(UID) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
        verify(exactly = 0) { fcmTokenSyncer.resync(any()) }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true, removed = true))
    }

    @Test
    fun `a device revoked while it watches the account wipes itself`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine)
        val newest = MutableSharedFlow<Pair<Int, String>>()
        every { registry.observeNewestKey(UID) } returns newest
        backup.stored = mine
        coEvery { vault.existsOnServer(UID) } returns true
        val bootstrap = bootstrap()
        bootstrap.resolve()
        runCurrent()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)

        revokedBy(mine)
        publishedAs(mine, next)
        newest.emit(2 to b64(next.publicKey))
        runCurrent()
        advanceTimeBy(5_001)
        runCurrent()

        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = true, removed = true))
        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        assertThat(backup.ring).isNull()
        verify(exactly = 1) { deviceIdentity.deleteKey(UID) }
    }

    @Test
    fun `a wrap read that fails stops the wipe and the new device id`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(mine)
        coEvery { deviceIdentity.rotationWraps(UID) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
    }

    @Test
    fun `a behind device revoked with a verified proof wipes itself`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(mine)
        keyStore.rememberBehind(UID, E2eeState.Behind(hasVault = false))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        verify(exactly = 1) { deviceIdentity.deleteKey(UID) }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.NeedsLink(hasVault = false, removed = true))
    }

    @Test
    fun `a current device whose revocation has a bad proof keeps its keys, rotates its id and registers again`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        revokedBy(newKey(epoch = 1))
        backup.stored = mine

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        assertThat(backup.ring).isNotNull()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 1) { deviceIdentity.rotateId() }
        verify(exactly = 1) { fcmTokenSyncer.resync(UID) }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a current device whose revocation is malformed rotates its id and never wipes`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)
        coEvery { deviceIdentity.revocation(UID) } returns Revocation(null, null)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 1) { deviceIdentity.rotateId() }
        verify(exactly = 1) { fcmTokenSyncer.resync(UID) }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a device that is not current keeps its id when the revocation has a bad proof`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(newKey(epoch = 1))
        backup.stored = mine

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
        verify(exactly = 0) { fcmTokenSyncer.resync(any()) }
    }

    @Test
    fun `a revocation for another epoch than the newest local one does not wipe`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(mine, epoch = 2)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a revocation does not wipe when the server is more than one epoch ahead`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2), newKey(epoch = 3))
        revokedBy(mine)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
    }

    @Test
    fun `a revocation does not wipe a device that a rotation wrap lifts past the revoked epoch`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        wrapsAre(rotation(mine, mine, next))
        revokedBy(mine)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 1) { deviceIdentity.rotateId() }
        verify(exactly = 1) { fcmTokenSyncer.resync(UID) }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a behind device that a rotation wrap lifts to current during the revocation check becomes ready`() = runTest {
        val mine = keyStore.create(UID)
        val next = newKey(epoch = 2)
        publishedAs(mine, next)
        coEvery { deviceIdentity.rotationWraps(UID) } returnsMany listOf(emptyList(), listOf(rotation(mine, mine, next)))
        revokedBy(mine)
        keyStore.rememberBehind(UID, E2eeState.Behind(hasVault = false))
        coEvery { vault.existsOnServer(UID) } returns false

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
    }

    @Test
    fun `the revocation is never read while linking is off`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        revokedBy(mine)
        every { deviceIdentity.linkingEnabled } returns false

        bootstrap().resolve()
        advanceUntilIdle()

        coVerify(exactly = 0) { deviceIdentity.revocation(any()) }
        assertThat(keyStore.hasLocalKey(UID)).isTrue()
    }

    @Test
    fun `a device row that cannot be read is treated as not revoked`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine, newKey(epoch = 2))
        coEvery { deviceIdentity.revocation(UID) } throws IOException("offline")

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a device whose row is not revoked is left alone`() = runTest {
        val mine = keyStore.create(UID)
        publishedAs(mine)

        val bootstrap = bootstrap()
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.hasLocalKey(UID)).isTrue()
        verify(exactly = 0) { deviceIdentity.deleteKey(any()) }
        verify(exactly = 0) { deviceIdentity.rotateId() }
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a rotation hands the commit both keyrings and installs the rotated one only after it succeeds`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        var committedCurrent: IdentityKeyring? = null
        var committedRotated: IdentityKeyring? = null
        var epochsDuringCommit: List<Int>? = null
        var currentEpochDuringCommit: Int? = null
        val bootstrap = bootstrap()

        val result = bootstrap.rotateEpoch { current, rotated ->
            committedCurrent = current
            committedRotated = rotated
            epochsDuringCommit = keyStore.ring(UID)!!.keys.map { it.epoch }
            currentEpochDuringCommit = keyStore.current(UID)!!.epoch
        }

        assertThat(result).isEqualTo(RotateResult.Rotated)
        assertThat(committedCurrent!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(committedRotated!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(epochsDuringCommit!!).containsExactly(1)
        assertThat(currentEpochDuringCommit).isEqualTo(1)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(committedRotated!!.newest.publicKey.toList())
        assertThat(keyStore.keyFor(UID, 1)!!.publicKey.toList()).isEqualTo(one.publicKey.toList())
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a rotation deletes the vault and the local code before it commits`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)
        val bootstrap = bootstrap()
        var codeAtCommit: Any? = Unit

        bootstrap.rotateEpoch { _, _ ->
            coVerify(exactly = 1) { vault.delete(UID) }
            codeAtCommit = codeStore.load(UID)
        }

        assertThat(codeAtCommit).isNull()
        assertThat(codeStore.load(UID)).isNull()
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
    }

    @Test
    fun `a device that is not on the account's newest key cannot rotate`() = runTest {
        val one = keyStore.create(UID)
        var committed = false

        publishedAs(one, newKey(epoch = 2))
        assertThat(bootstrap().rotateEpoch { _, _ -> committed = true }).isEqualTo(RotateResult.NotCurrent)

        coEvery { registry.publishedKeysOnServer(UID) } returns emptyMap()
        assertThat(bootstrap().rotateEpoch { _, _ -> committed = true }).isEqualTo(RotateResult.NotCurrent)

        assertThat(committed).isFalse()
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
        coVerify(exactly = 0) { vault.delete(any()) }
    }

    @Test
    fun `a device without keys cannot rotate`() = runTest {
        publishedAs(newKey(epoch = 1))

        assertThat(bootstrap().rotateEpoch { _, _ -> }).isEqualTo(RotateResult.NotCurrent)
    }

    @Test
    fun `a failed commit leaves the keyring untouched and reports the failure`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        codeStore.save(UID, RecoveryCode.generate(), STALE_DIGEST)
        val bootstrap = bootstrap()

        val result = runCatching { bootstrap.rotateEpoch { _, _ -> throw IOException("denied") } }

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf(IOException::class)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(codeStore.load(UID)).isNull()
        assertThat(bootstrap.recovery.value).isEqualTo(RecoveryStatus.None)
    }

    @Test
    fun `a cancelled commit leaves the keyring untouched`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)

        runCatching { bootstrap().rotateEpoch { _, _ -> throw CancellationException("left the screen") } }

        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(one.publicKey.toList())
    }

    @Test
    fun `a rotation marks this device as behind while it commits and clears the mark once installed`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        var markedDuringCommit: E2eeState.Behind? = null
        val bootstrap = bootstrap()

        val result = bootstrap.rotateEpoch { _, _ -> markedDuringCommit = keyStore.behindState(UID) }

        assertThat(result).isEqualTo(RotateResult.Rotated)
        assertThat(markedDuringCommit).isNotNull()
        assertThat(keyStore.behindState(UID)).isNull()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `a rejected commit clears the behind mark so the next start is not sent to the behind screen`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        val bootstrap = bootstrap()

        runCatching { bootstrap.rotateEpoch { _, _ -> throw IOException("denied") } }

        assertThat(keyStore.behindState(UID)).isNull()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `a cancelled commit keeps the behind mark and the next resolve of a current device clears it`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        val bootstrap = bootstrap()

        runCatching { bootstrap.rotateEpoch { _, _ -> throw CancellationException("left the screen") } }

        assertThat(keyStore.behindState(UID)).isNotNull()

        bootstrap.resolve()

        assertThat(keyStore.behindState(UID)).isNull()
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)
    }

    @Test
    fun `a rotation that landed but was never installed is recovered from this device's own wrap`() = runTest {
        val one = keyStore.create(UID)
        publishedAs(one)
        var landed: IdentityKeyring? = null
        val bootstrap = bootstrap()

        runCatching {
            bootstrap.rotateEpoch { _, rotated ->
                landed = rotated
                throw CancellationException("left the screen after the send")
            }
        }
        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1)

        val two = landed!!.newest
        publishedAs(one, two)
        wrapsAre(rotation(one, one, two, retire = true))
        every { registry.observeNewestKey(UID) } returns flowOf(2 to b64(two.publicKey))
        coEvery { vault.existsOnServer(UID) } returns false
        bootstrap.resolve()
        advanceUntilIdle()

        assertThat(keyStore.ring(UID)!!.keys.map { it.epoch }).containsExactly(1, 2)
        assertThat(keyStore.current(UID)!!.publicKey.toList()).isEqualTo(two.publicKey.toList())
        assertThat(bootstrap.status.value.state).isEqualTo(E2eeState.Ready)
    }

    @Test
    fun `forget wipes the key, the code and the backup`() = runTest {
        val local = keyStore.create(UID)
        codeStore.save(UID, RecoveryCode.generate(), keyStore.ring(UID)!!.digest())
        backup.stored = local

        bootstrap().forget(UID)

        assertThat(keyStore.hasLocalKey(UID)).isFalse()
        assertThat(codeStore.load(UID)).isNull()
        assertThat(backup.stored).isNull()
    }
}
