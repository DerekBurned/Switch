package com.example.messenger.presentation.screens.recovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.E2eeStatus
import com.example.messenger.data.crypto.RestoreResult
import com.example.messenger.presentation.base.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class KeyRestoreUiState(
    val code: String = "",
    val busy: Boolean = false,
    val error: UiText? = null,
    val confirmStartFresh: Boolean = false,
)

@HiltViewModel
class KeyRestoreViewModel @Inject constructor(
    private val bootstrap: E2eeBootstrap,
) : ViewModel() {

    val status: StateFlow<E2eeStatus> = bootstrap.status

    private val _ui = MutableStateFlow(KeyRestoreUiState())
    val ui: StateFlow<KeyRestoreUiState> = _ui.asStateFlow()

    fun refresh() {
        bootstrap.refresh()
    }

    fun onCodeChange(value: String) {
        _ui.update { it.copy(code = value, error = null) }
    }

    fun restore() {
        if (_ui.value.busy) return
        val input = _ui.value.code
        _ui.update { it.copy(busy = true, error = null) }
        viewModelScope.launch {
            val result = bootstrap.restoreWithCode(input)
            _ui.update {
                if (result == RestoreResult.Restored) {
                    KeyRestoreUiState()
                } else {
                    it.copy(busy = false, error = UiText.StringResource(errorFor(result)))
                }
            }
        }
    }

    fun requestStartFresh() {
        _ui.update { it.copy(confirmStartFresh = true) }
    }

    fun dismissStartFresh() {
        _ui.update { it.copy(confirmStartFresh = false) }
    }

    fun startFresh() {
        if (_ui.value.busy) return
        _ui.update { it.copy(confirmStartFresh = false, busy = true, error = null) }
        viewModelScope.launch {
            val started = bootstrap.startFresh()
            _ui.update {
                if (started) {
                    KeyRestoreUiState()
                } else {
                    it.copy(busy = false, error = UiText.StringResource(R.string.recovery_start_fresh_failed))
                }
            }
        }
    }

    private fun errorFor(result: RestoreResult): Int = when (result) {
        RestoreResult.InvalidFormat -> R.string.recovery_error_format
        RestoreResult.WrongCode -> R.string.recovery_error_wrong
        RestoreResult.Outdated -> R.string.recovery_error_outdated
        RestoreResult.NoVault -> R.string.recovery_error_no_vault
        RestoreResult.NetworkError, RestoreResult.Restored -> R.string.recovery_error_network
    }
}
