package com.example.messenger.data.crypto

import android.util.Log
import com.example.messenger.data.crypto.model.IdentityKey
import com.example.messenger.data.device.DeviceIdentity
import com.example.messenger.data.device.Revocation
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.firebase.FcmTokenSyncer
import com.example.messenger.data.sync.INetworkObserver
import com.example.messenger.util.NetworkUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class E2eeBootstrap @Inject constructor(
    private val authService: FirebaseAuthService,
    private val peerKeyRegistry: PeerKeyRegistry,
    private val identityKeyStore: IdentityKeyStore,
    private val backup: IdentityBackup,
    private val vault: RecoveryVault,
    private val recoveryCodeStore: RecoveryCodeStore,
    private val cachePurge: UndecryptableCachePurge,
    private val deviceIdentity: DeviceIdentity,
    private val networkObserver: INetworkObserver,
    private val fcmTokenSyncer: FcmTokenSyncer,
    private val ioDispatcher: CoroutineDispatcher,
) {

    private enum class RevocationOutcome { Unaffected, Wiped, Current }

    private class PendingRevocation(val deviceId: String, val revocation: Revocation)

    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val mutex = Mutex()
    private val syncMutex = Mutex()
    private var retryJob: Job? = null
    private var syncJob: Job? = null
    private val watchLock = Any()
    private var watchJob: Job? = null
    private var watchedUid: String? = null

    private val _status = MutableStateFlow(initialStatus(authService.getCurrentUserId()))
    val status: StateFlow<E2eeStatus> = _status.asStateFlow()

    private val _recovery = MutableStateFlow<RecoveryStatus>(RecoveryStatus.Unknown)
    val recovery: StateFlow<RecoveryStatus> = _recovery.asStateFlow()

    fun refresh() {
        val uid = authService.getCurrentUserId()
        if (uid != _status.value.uid) {
            _status.value = initialStatus(uid)
            _recovery.value = RecoveryStatus.Unknown
        }
        scope.launch { resolve() }
    }

    suspend fun resolve(): Unit = withContext(ioDispatcher) { resolveGuarded() }

    private suspend fun resolveGuarded() = mutex.withLock {
        val uid = authService.getCurrentUserId() ?: return@withLock
        try {
            resolveLocked(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "resolve failed", e)
            if (_status.value.stateFor(uid) != E2eeState.Ready) {
                publish(uid, E2eeState.Offline)
                scheduleRetry()
            }
        }
    }

    suspend fun restoreWithCode(input: String): RestoreResult = withContext(ioDispatcher) {
        restoreGuarded(input)
    }

    private suspend fun restoreGuarded(input: String): RestoreResult = mutex.withLock {
        val uid = authService.getCurrentUserId() ?: return@withLock RestoreResult.NetworkError
        val code = RecoveryCode.parse(input) ?: return@withLock RestoreResult.InvalidFormat
        try {
            val ring = vault.open(uid, code)
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            if (!isCurrent(published, ring.newest)) return@withLock RestoreResult.Outdated
            identityKeyStore.install(uid, ring, published) ?: return@withLock RestoreResult.Outdated
            recoveryCodeStore.save(uid, code, ring.digest())
            cachePurge.purge()
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            RestoreResult.Restored
        } catch (e: WrongRecoveryCodeException) {
            RestoreResult.WrongCode
        } catch (e: NoRecoveryVaultException) {
            RestoreResult.NoVault
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "restore failed", e)
            RestoreResult.NetworkError
        }
    }

    suspend fun startFresh(): Boolean = withContext(ioDispatcher) { startFreshGuarded() }

    private suspend fun startFreshGuarded(): Boolean = mutex.withLock {
        val uid = authService.getCurrentUserId() ?: return@withLock false
        try {
            vault.ensureReachable(uid)
            val nextEpoch = (peerKeyRegistry.publishedKeysOnServer(uid).keys.maxOrNull() ?: 0) + 1
            vault.delete(uid)
            recoveryCodeStore.delete(uid)
            val created = identityKeyStore.addEpoch(uid, nextEpoch)
            val outcome = try {
                peerKeyRegistry.publishIfNeeded(uid, created, allowNewEpoch = true)
            } catch (e: Exception) {
                identityKeyStore.discard(uid, nextEpoch)
                throw e
            }
            if (outcome == PublishResult.Conflict) {
                identityKeyStore.discard(uid, nextEpoch)
                return@withLock false
            }
            cachePurge.purge()
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "start fresh failed", e)
            false
        }
    }

    suspend fun acceptLinkedRing(opened: OpenedKeyring): LinkResult = withContext(ioDispatcher) {
        acceptLinkedGuarded(opened)
    }

    private suspend fun acceptLinkedGuarded(opened: OpenedKeyring): LinkResult = mutex.withLock {
        val uid = authService.getCurrentUserId() ?: return@withLock LinkResult.Failed
        try {
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            if (published.isEmpty() || !isCurrent(published, opened.ring.newest)) return@withLock LinkResult.Outdated
            identityKeyStore.install(uid, opened.ring, published) ?: return@withLock LinkResult.Outdated
            if (opened.retireRecoveryCode) recoveryCodeStore.delete(uid)
            cachePurge.purge()
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            LinkResult.Linked
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "installing a linked keyring failed", e)
            LinkResult.Failed
        }
    }

    suspend fun rotateEpoch(commit: suspend (current: IdentityKeyring, rotated: IdentityKeyring) -> Unit): RotateResult =
        withContext(ioDispatcher) { rotateGuarded(commit) }

    private suspend fun rotateGuarded(commit: suspend (IdentityKeyring, IdentityKeyring) -> Unit): RotateResult {
        var recoverFrom: String? = null
        var recoverUid: String? = null
        val result = mutex.withLock {
            val uid = authService.getCurrentUserId() ?: return@withLock RotateResult.NotCurrent
            val ring = identityKeyStore.ring(uid) ?: return@withLock RotateResult.NotCurrent
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            if (published.isEmpty() || !isCurrent(published, ring.newest)) return@withLock RotateResult.NotCurrent
            vault.delete(uid)
            recoveryCodeStore.delete(uid)
            publishRecovery(uid, RecoveryStatus.None)
            val (privateKey, publicKey) = ConversationCrypto.generateKeyPair()
            val next = IdentityKey(privateKey, publicKey, ring.newest.epoch + 1)
            val rotated = ring.with(next)
            runCatching { identityKeyStore.rememberBehind(uid, E2eeState.Behind(hasVault = false)) }
                .onFailure { Log.w(TAG, "could not record the behind state", it) }
            try {
                commit(ring, rotated)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                runCatching { identityKeyStore.forgetBehind(uid) }
                throw e
            }
            val installed = try {
                identityKeyStore.install(uid, rotated, published + (next.epoch to b64(next.publicKey)))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "installing the rotated keyring failed", e)
                null
            }
            if (installed == null) {
                Log.w(TAG, "the rotation was published but not installed here, recovering it from this device's own wrap")
                recoverUid = uid
                recoverFrom = ring.digest()
                publish(uid, E2eeState.Behind(hasVault = false))
                return@withLock RotateResult.Rotated
            }
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            RotateResult.Rotated
        }
        val retryUid = recoverUid
        val retryDigest = recoverFrom
        if (retryUid != null && retryDigest != null) {
            scope.launch {
                try {
                    recheck(retryUid, retryDigest)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "recovering the rotation failed", e)
                }
            }
        }
        return result
    }

    fun newRecoveryCode(): RecoveryCode = RecoveryCode.generate()

    suspend fun saveRecoveryCode(code: RecoveryCode): Boolean = withContext(ioDispatcher) {
        saveRecoveryCodeGuarded(code)
    }

    private suspend fun saveRecoveryCodeGuarded(code: RecoveryCode): Boolean = mutex.withLock {
        val uid = authService.getCurrentUserId() ?: return@withLock false
        try {
            val ring = identityKeyStore.ring(uid) ?: throw IdentityUnavailableException(uid)
            vault.ensureReachable(uid)
            vault.store(uid, code, ring)
            recoveryCodeStore.save(uid, code, ring.digest())
            _recovery.value = RecoveryStatus.Saved(viewableHere = true)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "saving recovery code failed", e)
            false
        }
    }

    suspend fun savedRecoveryCode(): RecoveryCode? = withContext(ioDispatcher) {
        val uid = authService.getCurrentUserId() ?: return@withContext null
        recoveryCodeStore.load(uid)?.code
    }

    fun stop() {
        stopWatching()
    }

    suspend fun forget(uid: String) = withContext(ioDispatcher) {
        stopWatching(uid)
        identityKeyStore.delete(uid)
        recoveryCodeStore.delete(uid)
        backup.delete(uid)
    }

    private suspend fun resolveLocked(uid: String) {
        val local = runCatching { identityKeyStore.current(uid) }
            .onFailure { Log.w(TAG, "local identity unreadable", it) }
            .getOrNull()
        if (local != null) {
            if (identityKeyStore.behindState(uid) != null || _status.value.stateFor(uid) is E2eeState.Behind) {
                val published = peerKeyRegistry.publishedKeysOnServer(uid)
                if (!isCurrent(published, local)) {
                    val rotated = identityKeyStore.ring(uid)?.let { applyRotations(uid, it, published, rotationWraps(uid)) }
                    if (rotated == null || !isCurrent(published, rotated.newest)) {
                        if (handleRevocationLocked(uid, readRevocation(uid))) return
                        publish(uid, E2eeState.Behind(vault.existsOnServer(uid)))
                        return
                    }
                    cachePurge.purge()
                }
            }
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            return
        }
        publish(uid, E2eeState.Resolving)
        val published = peerKeyRegistry.publishedKeysOnServer(uid)
        val installed = backup.load(uid)
            ?.takeIf { published.isEmpty() || it.keys.any { key -> published[key.epoch] == b64(key.publicKey) } }
            ?.let { identityKeyStore.install(uid, it, published) }
        if (installed != null) {
            cachePurge.purge()
            if (isCurrent(published, installed.newest)) {
                publish(uid, E2eeState.Ready)
                syncInBackground(uid)
            } else {
                if (handleRevocationLocked(uid, readRevocation(uid))) return
                publish(uid, E2eeState.Behind(vault.existsOnServer(uid)))
            }
            return
        }
        val hasVault = vault.existsOnServer(uid)
        if (published.isNotEmpty() || hasVault) {
            publish(uid, E2eeState.NeedsLink(hasVault))
            return
        }
        val created = identityKeyStore.create(uid)
        val outcome = try {
            peerKeyRegistry.publishIfNeeded(uid, created)
        } catch (e: Exception) {
            identityKeyStore.delete(uid)
            throw e
        }
        if (outcome == PublishResult.Conflict) {
            identityKeyStore.delete(uid)
            publish(uid, E2eeState.NeedsLink(hasVault = false))
            return
        }
        publish(uid, E2eeState.Ready)
        syncInBackground(uid)
    }

    private fun syncInBackground(uid: String) {
        syncJob?.cancel()
        syncJob = scope.launch {
            syncMutex.withLock {
                try {
                    sync(uid)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "sync after ready failed", e)
                }
            }
        }
    }

    private suspend fun sync(uid: String) {
        val pending = readRevocation(uid)
        if (pending != null && mutex.withLock { checkRevocationLocked(uid, pending) } == RevocationOutcome.Wiped) return
        val before = identityKeyStore.ring(uid) ?: return
        val identity = before.newest
        val outcome = try {
            peerKeyRegistry.publishIfNeeded(uid, identity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "publish failed", e)
            null
        }
        if (outcome == PublishResult.Conflict) {
            Log.w(TAG, "local key is not one the account published")
            recheck(uid, before.digest())
            return
        }
        val ring = identityKeyStore.ring(uid) ?: return
        backup.save(uid, ring)
        if (outcome != null && deviceIdentity.linkingEnabled) certifyDevice(uid, identity)
        refreshRecoveryStatus(uid, ring)
    }

    private suspend fun certifyDevice(uid: String, identity: IdentityKey) {
        try {
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            if (published.isNotEmpty() && isCurrent(published, identity)) deviceIdentity.certify(uid, identity)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "certifying this device failed", e)
        }
    }

    private fun watch(uid: String): Unit = synchronized(watchLock) {
        if (watchedUid == uid && watchJob?.isActive == true) return
        watchJob?.cancel()
        watchedUid = uid
        watchJob = scope.launch {
            peerKeyRegistry.observeNewestKey(uid)
                .catch { Log.w(TAG, "watching the account key failed", it) }
                .collectLatest { (epoch, pub) ->
                    try {
                        val ring = identityKeyStore.ring(uid) ?: return@collectLatest
                        if (!looksBehind(ring, epoch, pub)) return@collectLatest
                        delay(BEHIND_GRACE_MS)
                        recheck(uid, ring.digest())
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "checking for a newer account key failed", e)
                    }
                }
        }
    }

    private fun stopWatching(uid: String? = null): Unit = synchronized(watchLock) {
        if (uid != null && uid != watchedUid) return
        watchJob?.cancel()
        watchJob = null
        watchedUid = null
    }

    private fun looksBehind(ring: IdentityKeyring, epoch: Int, pub: String): Boolean {
        val mine = ring.keyFor(epoch) ?: return epoch > ring.newest.epoch
        return b64(mine.publicKey) != pub
    }

    private suspend fun recheck(uid: String, ringDigest: String) {
        val published = try {
            peerKeyRegistry.publishedKeysOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "checking the account key failed", e)
            return
        }
        val hasVault = try {
            vault.existsOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        val wraps = rotationWraps(uid)
        val pending = readRevocation(uid)
        mutex.withLock {
            val ring = identityKeyStore.ring(uid) ?: return
            if (ring.digest() != ringDigest) return
            if (handleRevocationLocked(uid, pending)) return
            settle(uid, ring, published, hasVault, wraps)
        }
    }

    private suspend fun readRevocation(uid: String): PendingRevocation? {
        if (!deviceIdentity.linkingEnabled) return null
        val deviceId = deviceIdentity.deviceId
        return try {
            deviceIdentity.revocation(uid)?.let { PendingRevocation(deviceId, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reading this device's revocation failed", e)
            null
        }
    }

    private suspend fun handleRevocationLocked(uid: String, pending: PendingRevocation?): Boolean =
        when (checkRevocationLocked(uid, pending)) {
            RevocationOutcome.Unaffected -> false
            RevocationOutcome.Wiped -> true
            RevocationOutcome.Current -> {
                publish(uid, E2eeState.Ready)
                syncInBackground(uid)
                true
            }
        }

    private suspend fun checkRevocationLocked(uid: String, pending: PendingRevocation?): RevocationOutcome {
        if (pending == null || !deviceIdentity.linkingEnabled) return RevocationOutcome.Unaffected
        if (pending.deviceId != deviceIdentity.deviceId) return RevocationOutcome.Unaffected
        try {
            val ring = identityKeyStore.ring(uid) ?: return RevocationOutcome.Unaffected
            val epoch = pending.revocation.epoch
            val proof = pending.revocation.proof
            val published = peerKeyRegistry.publishedKeysOnServer(uid)
            var after = ring
            if (epoch != null && proof != null && epoch == ring.newest.epoch &&
                DeviceCert.isValidRevokeProof(uid, pending.deviceId, proof, ring.newest)
            ) {
                after = applyRotations(uid, ring, published, deviceIdentity.rotationWraps(uid))
                if (after !== ring) cachePurge.purge()
                if (after.newest.epoch == epoch && published.keys.maxOrNull() == epoch + 1) {
                    wipeLocked(uid)
                    return RevocationOutcome.Wiped
                }
            }
            if (published.isEmpty() || !isCurrent(published, after.newest)) return RevocationOutcome.Unaffected
            Log.w(TAG, "this device's row is revoked but it is current, starting over with a new device id")
            deviceIdentity.rotateId()
            fcmTokenSyncer.resync(uid)
            return if (after !== ring) RevocationOutcome.Current else RevocationOutcome.Unaffected
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "checking whether this device was removed failed", e)
            return RevocationOutcome.Unaffected
        }
    }

    private suspend fun wipeLocked(uid: String) {
        val hasVault = try {
            vault.existsOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        val self = currentCoroutineContext()[Job]
        withContext(NonCancellable) {
            syncJob?.takeIf { it !== self }?.cancel()
            identityKeyStore.delete(uid)
            recoveryCodeStore.delete(uid)
            backup.delete(uid)
            deviceIdentity.deleteKey(uid)
            publishRecovery(uid, RecoveryStatus.None)
            publish(uid, E2eeState.NeedsLink(hasVault, removed = true))
        }
    }

    private suspend fun rotationWraps(uid: String): List<SealedKeyring> {
        if (!deviceIdentity.linkingEnabled) return emptyList()
        return try {
            deviceIdentity.rotationWraps(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "reading rotation wraps failed", e)
            emptyList()
        }
    }

    private fun applyRotations(
        uid: String,
        ring: IdentityKeyring,
        published: Map<Int, String>,
        wraps: List<SealedKeyring>,
    ): IdentityKeyring {
        if (wraps.isEmpty()) return ring
        val deviceKey = deviceIdentity.keyFor(uid)
        var current = ring
        var retire = false
        for (sealed in wraps.sortedBy { it.epoch }) {
            if (sealed.epoch <= current.newest.epoch || sealed.authEpoch != current.newest.epoch) continue
            val opened = KeyringSealer.openRotation(uid, deviceIdentity.deviceId, deviceKey, current.newest, sealed) ?: continue
            val newest = opened.ring.newest
            if (published[newest.epoch] != b64(newest.publicKey)) continue
            current = identityKeyStore.install(uid, opened.ring, published) ?: continue
            retire = retire || opened.retireRecoveryCode
        }
        if (retire) recoveryCodeStore.delete(uid)
        return current
    }

    private fun settle(
        uid: String,
        start: IdentityKeyring,
        published: Map<Int, String>,
        hasVault: Boolean,
        wraps: List<SealedKeyring>,
    ) {
        val newestPublished = published.keys.maxOrNull() ?: return
        val ring = applyRotations(uid, start, published, wraps)
        if (ring !== start && isCurrent(published, ring.newest)) {
            cachePurge.purge()
            publish(uid, E2eeState.Ready)
            syncInBackground(uid)
            return
        }
        val foreign = ring.keys.filter { key ->
            val server = published[key.epoch]
            if (server != null) server != b64(key.publicKey) else key.epoch > newestPublished
        }
        identityKeyStore.setAside(uid, foreign.map { it.epoch })
        val remaining = identityKeyStore.ring(uid)
        when {
            remaining == null -> publish(uid, E2eeState.NeedsLink(hasVault))
            !isCurrent(published, remaining.newest) -> publish(uid, E2eeState.Behind(hasVault))
        }
    }

    private suspend fun refreshRecoveryStatus(uid: String, ring: IdentityKeyring) {
        val stored = recoveryCodeStore.load(uid)
        if (stored == null) {
            val status = when (vault.existsCached(uid)) {
                true -> RecoveryStatus.Saved(viewableHere = false)
                false -> RecoveryStatus.None
                null -> RecoveryStatus.Unknown
            }
            mutex.withLock {
                if (recoveryCodeStore.load(uid) == null) publishRecovery(uid, status)
            }
            return
        }
        val vaultExists = try {
            vault.existsOnServer(uid)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
        if (vaultExists == false) {
            mutex.withLock {
                if (recoveryCodeStore.load(uid)?.code == stored.code) {
                    recoveryCodeStore.delete(uid)
                    publishRecovery(uid, RecoveryStatus.None)
                }
            }
            return
        }
        if (stored.ringDigest != ring.digest()) rewrapVault(uid, stored.code, ring)
        mutex.withLock {
            if (recoveryCodeStore.load(uid) != null) publishRecovery(uid, RecoveryStatus.Saved(viewableHere = true))
        }
    }

    private suspend fun rewrapVault(uid: String, code: RecoveryCode, ring: IdentityKeyring) {
        try {
            val write = mutex.withLock {
                if (recoveryCodeStore.load(uid)?.code != code) return
                vault.rewrapAsync(uid, code, ring)
            }
            val result = write.await()
            mutex.withLock {
                if (recoveryCodeStore.load(uid)?.code != code) return
                when (result) {
                    RewrapResult.Rewrapped -> recoveryCodeStore.save(uid, code, ring.digest())
                    RewrapResult.Missing -> {
                        recoveryCodeStore.delete(uid)
                        publishRecovery(uid, RecoveryStatus.None)
                    }
                    RewrapResult.Replaced -> {
                        recoveryCodeStore.delete(uid)
                        publishRecovery(uid, RecoveryStatus.Saved(viewableHere = false))
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "re-wrapping recovery vault failed", e)
        }
    }

    private fun publishRecovery(uid: String, status: RecoveryStatus) {
        if (_status.value.uid == uid) _recovery.value = status
    }

    private fun isCurrent(published: Map<Int, String>, identity: IdentityKey): Boolean {
        if (published.isEmpty()) return true
        val newest = published.keys.max()
        return identity.epoch == newest && published[identity.epoch] == b64(identity.publicKey)
    }

    private fun publish(uid: String, state: E2eeState) {
        if (authService.getCurrentUserId() != uid) return
        _status.value = E2eeStatus(uid, state)
        runCatching {
            when (state) {
                is E2eeState.Behind -> identityKeyStore.rememberBehind(uid, state)
                E2eeState.Ready -> identityKeyStore.forgetBehind(uid)
                else -> Unit
            }
        }.onFailure { Log.w(TAG, "could not record the behind state", it) }
        if (state == E2eeState.Ready) watch(uid) else stopWatching()
    }

    private fun scheduleRetry() {
        if (retryJob?.isActive == true) return
        retryJob = scope.launch {
            delay(RETRY_DELAY_MS)
            networkObserver.isConnected.first { it is NetworkUtils.Available }
            retryJob = null
            resolve()
        }
    }

    private fun initialStatus(uid: String?): E2eeStatus {
        if (uid == null || !identityKeyStore.hasLocalKey(uid)) return E2eeStatus(uid, E2eeState.Resolving)
        return E2eeStatus(uid, identityKeyStore.behindState(uid) ?: E2eeState.Ready)
    }

    private companion object {
        const val TAG = "E2eeBootstrap"
        const val RETRY_DELAY_MS = 5_000L
        const val BEHIND_GRACE_MS = 5_000L
    }
}
