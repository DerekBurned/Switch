package com.example.messenger.presentation.screens.link

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.device.ApproveResult
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.device.LinkCandidate
import com.example.messenger.data.device.LinkInspection
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

sealed interface ApproveLinkStep {
    data object Unlock : ApproveLinkStep
    data object Scan : ApproveLinkStep
    data object Checking : ApproveLinkStep
    data class Confirm(val deviceName: String) : ApproveLinkStep
    data class Sending(val deviceName: String) : ApproveLinkStep
    data class Linked(val deviceName: String) : ApproveLinkStep
}

data class ApproveLinkState(
    val step: ApproveLinkStep = ApproveLinkStep.Unlock,
    val error: UiText? = null,
    val paused: Boolean = false,
) {
    val scanning: Boolean get() = step == ApproveLinkStep.Scan && error == null && !paused
}

@HiltViewModel
class ApproveLinkViewModel @Inject constructor(
    private val linker: DeviceLinker,
    private val authService: FirebaseAuthService,
) : ViewModel() {

    private val _state = MutableStateFlow(ApproveLinkState())
    val state: StateFlow<ApproveLinkState> = _state.asStateFlow()

    private var candidate: LinkCandidate? = null

    fun onUnlocked() {
        if (_state.value.step == ApproveLinkStep.Unlock) _state.value = ApproveLinkState(step = ApproveLinkStep.Scan)
    }

    fun onUnlockFailed() {
        if (_state.value.step == ApproveLinkStep.Unlock) {
            _state.value = ApproveLinkState(step = ApproveLinkStep.Unlock, error = UiText.StringResource(R.string.link_error_unlock))
        }
    }

    fun onScanned(text: String) {
        if (!_state.value.scanning) return
        val uid = authService.getCurrentUserId() ?: return
        _state.value = ApproveLinkState(step = ApproveLinkStep.Checking)
        viewModelScope.launch {
            val inspection = linker.inspect(uid, text)
            if (_state.value.step != ApproveLinkStep.Checking) return@launch
            _state.value = if (inspection is LinkInspection.Ready) {
                candidate = inspection.candidate
                ApproveLinkState(step = ApproveLinkStep.Confirm(inspection.candidate.deviceName))
            } else {
                ApproveLinkState(step = ApproveLinkStep.Scan, error = UiText.StringResource(messageFor(inspection)))
            }
        }
    }

    fun scanAgain() {
        if (_state.value.step == ApproveLinkStep.Scan) _state.value = ApproveLinkState(step = ApproveLinkStep.Scan)
    }

    fun confirm() {
        val chosen = candidate ?: return
        if (_state.value.step !is ApproveLinkStep.Confirm) return
        val uid = authService.getCurrentUserId() ?: return
        _state.value = ApproveLinkState(step = ApproveLinkStep.Sending(chosen.deviceName))
        viewModelScope.launch {
            _state.value = when (linker.approve(uid, chosen)) {
                ApproveResult.Linked -> {
                    candidate = null
                    ApproveLinkState(step = ApproveLinkStep.Linked(chosen.deviceName))
                }
                ApproveResult.NotCurrent -> {
                    candidate = null
                    ApproveLinkState(step = ApproveLinkStep.Scan, error = UiText.StringResource(R.string.link_error_not_current))
                }
                ApproveResult.Failed -> ApproveLinkState(
                    step = ApproveLinkStep.Confirm(chosen.deviceName),
                    error = UiText.StringResource(R.string.link_error_send),
                )
            }
        }
    }

    fun cancelConfirm() {
        if (_state.value.step !is ApproveLinkStep.Confirm) return
        candidate = null
        _state.value = ApproveLinkState(step = ApproveLinkStep.Scan, paused = true)
    }

    fun lock() {
        val step = _state.value.step
        if (step == ApproveLinkStep.Unlock || step is ApproveLinkStep.Sending || step is ApproveLinkStep.Linked) return
        candidate = null
        _state.value = ApproveLinkState()
    }

    @StringRes
    private fun messageFor(inspection: LinkInspection): Int = when (inspection) {
        LinkInspection.NotALinkCode -> R.string.link_error_not_a_code
        LinkInspection.OtherAccount -> R.string.link_error_other_account
        LinkInspection.ThisDevice -> R.string.link_error_this_device
        LinkInspection.Mismatch -> R.string.link_error_mismatch
        LinkInspection.Removed -> R.string.link_error_removed
        LinkInspection.LimitReached -> R.string.link_error_limit
        LinkInspection.NetworkError, is LinkInspection.Ready -> R.string.link_error_check
    }
}
