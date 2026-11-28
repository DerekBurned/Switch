package com.example.messenger.presentation.components.search

import androidx.lifecycle.viewModelScope
import com.example.messenger.R
import com.example.messenger.data.repository.RecentContactsRepository
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlags
import com.example.messenger.domain.featureflag.refuses
import com.example.messenger.domain.model.User
import com.example.messenger.domain.usecase.conversation.OpenConversationUseCase
import com.example.messenger.domain.usecase.user.SearchUsersUseCase
import com.example.messenger.presentation.base.UiText
import com.example.messenger.presentation.base.mvi.StateViewModel
import com.example.messenger.presentation.base.toUiText
import com.example.messenger.util.Resource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class SearchUsersViewModel @Inject constructor(
    private val searchUsersUseCase: SearchUsersUseCase,
    private val openConversationUseCase: OpenConversationUseCase,
    private val recentContactsRepository: RecentContactsRepository,
    private val featureFlags: FeatureFlags,
) : StateViewModel<SearchUsersUiState, SearchUsersEffect>(initialState = SearchUsersUiState()) {

    private var searchJob: Job? = null

    init {
        val recentsShown = featureFlags.state
            .map { it.isEnabled(FeatureFlag.SEARCH_RECENT) }
            .distinctUntilChanged()
        combine(recentContactsRepository.observeRecentSearched(), recentsShown) { recents, shown ->
            if (shown) recents else emptyList()
        }
            .onEach { recents -> setState { copy(recentSearched = recents) } }
            .launchIn(viewModelScope)
        combine(recentContactsRepository.observeRecentOpened(), recentsShown) { recents, shown ->
            if (shown) recents else emptyList()
        }
            .onEach { recents -> setState { copy(recentOpened = recents) } }
            .launchIn(viewModelScope)
    }

    fun searchUsers(query: String) {
        searchJob?.cancel()
        if (query.isBlank()) {
            setState { copy(users = emptyList(), isLoading = false, error = null) }
            return
        }
        if (featureFlags.refuses(FeatureFlag.SEARCH)) return
        searchJob = viewModelScope.launch {
            searchUsersUseCase(query).collect { resource ->
                when (resource) {
                    is Resource.Loading -> setState { copy(isLoading = true, error = null) }
                    is Resource.Success -> {
                        setState { copy(isLoading = false, users = resource.data, error = null) }
                    }
                    is Resource.Error -> setState { copy(isLoading = false, error = resource.message.toUiText()) }
                    is Resource.Failure -> setState { copy(isLoading = false, error = resource.exception.message?.toUiText()) }
                }
            }
        }
    }

    fun openConversationWithUser(user: User) {
        if (featureFlags.refuses(FeatureFlag.SEARCH)) return
        viewModelScope.launch {
            recentContactsRepository.recordSearched(user)
            setState { copy(isOpeningConversation = true) }
            val result = openConversationUseCase(user.id)
            result.fold(
                onSuccess = { conversation ->
                    setState { copy(isOpeningConversation = false) }
                    emitEffect(SearchUsersEffect.ConversationOpened(conversation))
                },
                onFailure = { e ->
                    setState {
                        copy(
                            isOpeningConversation = false,
                            error = e.message?.toUiText()
                                ?: UiText.StringResource(R.string.search_error_create_conversation_failed),
                        )
                    }
                },
            )
        }
    }
}
