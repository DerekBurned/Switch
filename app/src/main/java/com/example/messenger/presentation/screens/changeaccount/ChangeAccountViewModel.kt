package com.example.messenger.presentation.screens.changeaccount

import androidx.lifecycle.ViewModel
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlags
import com.example.messenger.domain.featureflag.refuses
import com.example.messenger.domain.usecase.auth.GetCurrentUserUseCase
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import javax.inject.Inject

@HiltViewModel
class ChangeAccountViewModel @Inject constructor(
    private val getCurrentUserUseCase: GetCurrentUserUseCase,
    private val featureFlags: FeatureFlags,
) : ViewModel() {
    private val _uiState = MutableStateFlow(ChangeAccountUiState())
    val uiState: StateFlow<ChangeAccountUiState> = _uiState.asStateFlow()

    init {
        val user = getCurrentUserUseCase()
        if (user != null) {
            val account = user.toAccountSummary()
            _uiState.update { it.copy(accounts = listOf(account), currentAccountId = account.id) }
        }
    }

    fun selectAccount(id: String) {
        if (featureFlags.refuses(FeatureFlag.ACCOUNTS_SWITCH)) return
        _uiState.update { it.copy(currentAccountId = id) }
    }
}
