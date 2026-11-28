package com.example.messenger.presentation.screens.recovery

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.messenger.data.crypto.E2eeBootstrap
import com.example.messenger.data.crypto.RecoveryStatus
import com.example.messenger.data.local.prefs.RecoveryPromptStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

data class RecoveryPromptState(
    val showPrompt: Boolean = false,
    val showBanner: Boolean = false,
    val saved: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class RecoveryPromptViewModel @Inject constructor(
    private val bootstrap: E2eeBootstrap,
    private val promptStore: RecoveryPromptStore,
) : ViewModel() {

    private val prompted = bootstrap.status
        .map { it.uid }
        .distinctUntilChanged()
        .flatMapLatest { uid -> if (uid == null) flowOf(true) else promptStore.prompted(uid) }

    val state: StateFlow<RecoveryPromptState> =
        combine(bootstrap.recovery, prompted) { status, wasPrompted ->
            val missing = status == RecoveryStatus.None
            RecoveryPromptState(
                showPrompt = missing && !wasPrompted,
                showBanner = missing,
                saved = status is RecoveryStatus.Saved,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), RecoveryPromptState())

    fun onPromptAnswered() {
        val uid = bootstrap.status.value.uid ?: return
        viewModelScope.launch { promptStore.markPrompted(uid) }
    }
}
