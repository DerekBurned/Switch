package com.example.messenger.presentation.screens.devices

import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.device.DeviceStatus
import com.example.messenger.data.device.LinkedDevice
import com.example.messenger.data.device.LinkedDevices
import com.example.messenger.data.device.RevokeResult
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import com.example.messenger.presentation.base.mvi.MviViewModel
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class LinkedDevicesViewModel @Inject constructor(
    private val linkedDevices: LinkedDevices,
    private val authService: FirebaseAuthService,
) : MviViewModel<LinkedDevicesState, LinkedDevicesIntent, LinkedDevicesEffect>(LinkedDevicesState()) {

    private var loadJob: Job? = null

    init {
        load()
    }

    override fun handleIntent(intent: LinkedDevicesIntent) {
        when (intent) {
            LinkedDevicesIntent.Refresh, LinkedDevicesIntent.Retry -> if (!currentState.working) load()
            is LinkedDevicesIntent.RemoveClicked -> startRemoval(intent.device)
            is LinkedDevicesIntent.StolenChanged -> setState {
                val current = removal as? Removal.Revoke
                if (current == null || working || unlocking) this else copy(removal = current.copy(stolen = intent.stolen))
            }
            LinkedDevicesIntent.DismissRemoval -> if (!currentState.working && !currentState.unlocking) {
                setState { copy(removal = null) }
            }
            LinkedDevicesIntent.UnlockStarted -> if (
                currentState.removal is Removal.Revoke && !currentState.working && !currentState.unlocking
            ) {
                setState { copy(unlocking = true) }
            }
            is LinkedDevicesIntent.ConfirmRemoval -> confirmRemoval(intent.expected)
            LinkedDevicesIntent.CredentialFailed -> if (!currentState.working) {
                setState {
                    copy(
                        removal = null,
                        unlocking = false,
                        message = UiText.StringResource(R.string.devices_error_unlock),
                        messageOffersRecovery = false,
                    )
                }
            }
            LinkedDevicesIntent.DismissMessage -> setState { copy(message = null, messageOffersRecovery = false) }
            LinkedDevicesIntent.DismissOutcome -> setState { copy(outcome = null) }
            LinkedDevicesIntent.RetrySignOut -> retrySignOut()
            LinkedDevicesIntent.CreateRecoveryCode -> {
                setState { copy(outcome = null, message = null, messageOffersRecovery = false) }
                emitEffect(LinkedDevicesEffect.OpenRecoveryCode)
            }
        }
    }

    private fun load(): Job {
        loadJob?.cancel()
        val job = viewModelScope.launch { fetch() }
        loadJob = job
        return job
    }

    private suspend fun fetch() {
        setState { copy(loading = devices.isEmpty(), refreshing = devices.isNotEmpty(), loadFailed = false) }
        val uid = authService.getCurrentUserId()
        val rows = uid?.let { linkedDevices.list(it) }
        if (rows == null) {
            setState { copy(loading = false, refreshing = false, loadFailed = true) }
        } else {
            setState {
                copy(
                    loading = false,
                    refreshing = false,
                    loadFailed = false,
                    devices = rows.filter { it.status != DeviceStatus.Revoked },
                )
            }
        }
    }

    private fun startRemoval(device: LinkedDevice) {
        if (currentState.working || currentState.unlocking || device.thisDevice) return
        val known = currentState.devices.firstOrNull { it.id == device.id } ?: return
        val removal = if (known.status == DeviceStatus.Pending) {
            Removal.Pending(known)
        } else {
            Removal.Revoke(known, receiversFor(known, currentState.devices))
        }
        setState { copy(removal = removal, message = null, messageOffersRecovery = false) }
    }

    private fun receiversFor(target: LinkedDevice, all: List<LinkedDevice>): List<LinkedDevice> =
        all.filter { it.id != target.id && !it.thisDevice && it.certified && it.status == DeviceStatus.Active }

    private fun confirmRemoval(expected: Removal) {
        val removal = currentState.removal
        if (removal == null || removal != expected || currentState.working) {
            setState { copy(unlocking = false) }
            return
        }
        val uid = authService.getCurrentUserId()
        if (uid == null) {
            setState { copy(unlocking = false) }
            return
        }
        setState { copy(working = true, unlocking = false) }
        viewModelScope.launch {
            when (removal) {
                is Removal.Pending -> removePending(uid, removal)
                is Removal.Revoke -> revoke(uid, removal)
            }
            setState { copy(working = false) }
        }
    }

    private suspend fun removePending(uid: String, removal: Removal.Pending) {
        val removed = linkedDevices.removePending(uid, removal.device.id)
        setState {
            copy(
                removal = null,
                message = if (removed) null else UiText.StringResource(R.string.devices_error_pending),
                messageOffersRecovery = false,
            )
        }
        load().join()
    }

    private suspend fun revoke(uid: String, removal: Removal.Revoke) {
        val recipients = removal.receivers.map { it.id }.toSet()
        val result = linkedDevices.revoke(uid, removal.device.id, recipients, removal.stolen)
        setState { copy(removal = null) }
        when (result) {
            RevokeResult.Revoked, RevokeResult.RevokedSignOutFailed -> {
                setState {
                    copy(outcome = RevokeOutcome(stolen = removal.stolen, signOutFailed = result == RevokeResult.RevokedSignOutFailed))
                }
                load().join()
            }
            RevokeResult.NotFound -> {
                showMessage(R.string.devices_error_not_found, offersRecovery = false)
                load().join()
            }
            RevokeResult.RecipientsChanged -> {
                showMessage(R.string.devices_error_recipients_changed, offersRecovery = true)
                load().join()
            }
            RevokeResult.KeyTaken -> {
                showMessage(R.string.devices_error_key_taken, offersRecovery = true)
                load().join()
            }
            RevokeResult.NotCurrent -> showMessage(R.string.devices_error_not_current, offersRecovery = false)
            RevokeResult.Failed -> showMessage(R.string.devices_error_failed, offersRecovery = true)
        }
    }

    private fun showMessage(id: Int, offersRecovery: Boolean) {
        setState { copy(message = UiText.StringResource(id), messageOffersRecovery = offersRecovery) }
    }

    private fun retrySignOut() {
        val outcome = currentState.outcome
        if (outcome == null || !outcome.signOutFailed || currentState.working) return
        setState { copy(working = true) }
        viewModelScope.launch {
            val signedOut = linkedDevices.signOutEverywhere()
            setState {
                copy(
                    working = false,
                    outcome = this.outcome?.copy(signOutFailed = !signedOut, retryFailed = !signedOut),
                )
            }
        }
    }
}
