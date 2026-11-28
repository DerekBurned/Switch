package com.example.messenger.presentation.screens.link

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.crypto.LinkQr
import com.example.messenger.data.crypto.LinkResult
import com.example.messenger.data.device.DeviceLinker
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.presentation.base.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

data class LinkThisDeviceState(
    val qrText: String? = null,
    val preparing: Boolean = false,
    val error: UiText? = null,
)

@HiltViewModel
class LinkThisDeviceViewModel @Inject constructor(
    private val linker: DeviceLinker,
    private val authService: FirebaseAuthService,
) : ViewModel() {

    private val _state = MutableStateFlow(LinkThisDeviceState())
    val state: StateFlow<LinkThisDeviceState> = _state.asStateFlow()

    private var linkJob: Job? = null

    fun start() {
        if (linkJob?.isActive == true) return
        val uid = authService.getCurrentUserId() ?: return
        _state.value = LinkThisDeviceState(preparing = true)
        linkJob = viewModelScope.launch {
            val request = try {
                linker.beginLink(uid)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "could not prepare a link code", e)
                _state.value = LinkThisDeviceState(error = UiText.StringResource(R.string.link_error_prepare))
                return@launch
            }
            _state.value = LinkThisDeviceState(qrText = LinkQr.encode(request))
            val result = try {
                linker.awaitLink(request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "waiting for the keyring failed", e)
                LinkResult.Failed
            }
            _state.value = when (result) {
                LinkResult.Linked -> LinkThisDeviceState()
                LinkResult.Outdated -> LinkThisDeviceState(error = UiText.StringResource(R.string.link_error_outdated))
                LinkResult.Failed -> LinkThisDeviceState(error = UiText.StringResource(R.string.link_error_receive))
            }
        }
    }

    fun stop() {
        linkJob?.cancel()
        linkJob = null
        _state.value = LinkThisDeviceState()
    }

    private companion object {
        const val TAG = "LinkThisDevice"
    }
}
