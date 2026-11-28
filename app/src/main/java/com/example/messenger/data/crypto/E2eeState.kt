package com.example.messenger.data.crypto

sealed interface E2eeState {
    data object Resolving : E2eeState
    data object Ready : E2eeState
    data class NeedsLink(val hasVault: Boolean, val removed: Boolean = false) : E2eeState
    data class Behind(val hasVault: Boolean) : E2eeState
    data object Offline : E2eeState
}

data class E2eeStatus(val uid: String?, val state: E2eeState) {
    fun stateFor(sessionUid: String): E2eeState = if (uid == sessionUid) state else E2eeState.Resolving
}

sealed interface RecoveryStatus {
    data object Unknown : RecoveryStatus
    data object None : RecoveryStatus
    data class Saved(val viewableHere: Boolean) : RecoveryStatus
}

enum class RestoreResult {
    Restored,
    InvalidFormat,
    WrongCode,
    Outdated,
    NoVault,
    NetworkError,
}

enum class LinkResult {
    Linked,
    Outdated,
    Failed,
}

enum class RotateResult {
    Rotated,
    NotCurrent,
}
