package com.example.messenger.presentation.screens.recovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.RecoveryCode
import com.example.messenger.data.crypto.RecoveryStatus
import com.example.messenger.presentation.base.UiText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RecoveryCodeUiState(
    val status: RecoveryStatus = RecoveryStatus.Unknown,
    val visibleCode: String? = null,
    val pendingCode: String? = null,
    val saving: Boolean = false,
    val error: UiText? = null,
    val confirmReplace: Boolean = false,
)

@HiltViewModel
class RecoveryCodeViewModel @Inject constructor(
    private val bootstrap: E2eeBootstrap,
) : ViewModel() {

    private var pending: RecoveryCode? = null
    private val local = MutableStateFlow(RecoveryCodeUiState())

    val state: StateFlow<RecoveryCodeUiState> =
        combine(local, bootstrap.recovery) { ui, status -> ui.copy(status = status) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecoveryCodeUiState())

    fun create() {
        if (bootstrap.recovery.value is RecoveryStatus.Saved) {
            local.update { it.copy(confirmReplace = true) }
        } else {
            generate()
        }
    }

    fun confirmReplace() {
        local.update { it.copy(confirmReplace = false) }
        generate()
    }

    fun dismissReplace() {
        local.update { it.copy(confirmReplace = false) }
    }

    fun cancelPending() {
        pending = null
        local.update { it.copy(pendingCode = null, error = null) }
    }

    fun confirmSaved() {
        val code = pending ?: return
        if (local.value.saving) return
        local.update { it.copy(saving = true, error = null) }
        viewModelScope.launch {
            val saved = bootstrap.saveRecoveryCode(code)
            if (saved) pending = null
            local.update {
                if (saved) {
                    it.copy(saving = false, pendingCode = null)
                } else {
                    it.copy(saving = false, error = UiText.StringResource(R.string.recovery_save_failed))
                }
            }
        }
    }

    fun show() {
        viewModelScope.launch {
            val code = bootstrap.savedRecoveryCode()
            local.update { it.copy(visibleCode = code?.formatted) }
        }
    }

    fun hide() {
        local.update { it.copy(visibleCode = null) }
    }

    private fun generate() {
        val code = bootstrap.newRecoveryCode()
        pending = code
        local.update { it.copy(pendingCode = code.formatted, visibleCode = null, error = null) }
    }
}
