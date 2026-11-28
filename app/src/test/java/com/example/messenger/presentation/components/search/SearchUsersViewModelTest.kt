package com.example.messenger.presentation.components.search

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import com.example.messenger.data.repository.RecentContactsRepository
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.User
import com.example.messenger.domain.usecase.auth.GetCurrentUserUseCase
import com.example.messenger.domain.usecase.conversation.OpenConversationUseCase
import com.example.messenger.domain.usecase.user.SearchUsersUseCase
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeAuthRepository
import com.example.messenger.testutil.fakes.FakeConversationRepository
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import com.example.messenger.testutil.fakes.FakeUserRepository
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class SearchUsersViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val featureFlags = FakeFeatureFlags()
    private val userRepository = FakeUserRepository()
    private val authRepository = FakeAuthRepository()
    private val conversationRepository = FakeConversationRepository()
    private val recentContactsRepository = mockk<RecentContactsRepository>(relaxed = true).apply {
        every { observeRecentSearched(any()) } returns emptyFlow()
        every { observeRecentOpened(any()) } returns emptyFlow()
    }

    private fun createViewModel() = SearchUsersViewModel(
        searchUsersUseCase = SearchUsersUseCase(userRepository),
        openConversationUseCase = OpenConversationUseCase(
            conversationRepository = conversationRepository,
            getCurrentUserUseCase = GetCurrentUserUseCase(authRepository),
        ),
        recentContactsRepository = recentContactsRepository,
        featureFlags = featureFlags,
    )

    @Test
    fun `blank query clears users without loading`() = runTest {
        val viewModel = createViewModel()

        viewModel.searchUsers("")

        assertThat(viewModel.state.value.users).isEmpty()
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `valid query populates users from the repository`() = runTest {
        val alice = User(id = "u1", username = "alice")
        userRepository.searchResults = listOf(alice)
        val viewModel = createViewModel()

        viewModel.searchUsers("alice")

        assertThat(viewModel.state.value.users).containsExactly(alice)
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `opening a conversation emits the ConversationOpened effect and creates nothing`() = runTest {
        authRepository.loggedInUser = User(id = "me")
        conversationRepository.createdConversation = Conversation(id = "c9")
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.openConversationWithUser(User(id = "other"))
            assertThat(awaitItem())
                .isEqualTo(SearchUsersEffect.ConversationOpened(Conversation(id = "c9")))
        }
        assertThat(conversationRepository.createdParticipants).isEmpty()
    }

    @Test
    fun `searching is refused while search is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.SEARCH)
        userRepository.searchResults = listOf(User(id = "u1", username = "alice"))
        val viewModel = createViewModel()

        viewModel.searchUsers("alice")

        assertThat(viewModel.state.value.users).isEmpty()
    }

    @Test
    fun `opening a result is refused while search is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.SEARCH)
        authRepository.loggedInUser = User(id = "me")
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.openConversationWithUser(User(id = "other"))

            expectNoEvents()
        }
        assertThat(conversationRepository.openedParticipants).isEmpty()
    }

    @Test
    fun `opening a result still works while only recents are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.SEARCH_RECENT)
        authRepository.loggedInUser = User(id = "me")
        conversationRepository.createdConversation = Conversation(id = "c9")
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.openConversationWithUser(User(id = "other"))
            assertThat(awaitItem())
                .isEqualTo(SearchUsersEffect.ConversationOpened(Conversation(id = "c9")))
        }
    }

    @Test
    fun `recent contacts are shown while recents are switched on`() = runTest {
        val alice = User(id = "u1", username = "alice")
        val bob = User(id = "u2", username = "bob")
        every { recentContactsRepository.observeRecentSearched(any()) } returns flowOf(listOf(alice))
        every { recentContactsRepository.observeRecentOpened(any()) } returns flowOf(listOf(bob))

        val viewModel = createViewModel()

        assertThat(viewModel.state.value.recentSearched).containsExactly(alice)
        assertThat(viewModel.state.value.recentOpened).containsExactly(bob)
    }

    @Test
    fun `recent contacts are hidden as soon as recents are switched off`() = runTest {
        every { recentContactsRepository.observeRecentSearched(any()) } returns
            flowOf(listOf(User(id = "u1", username = "alice")))
        every { recentContactsRepository.observeRecentOpened(any()) } returns
            flowOf(listOf(User(id = "u2", username = "bob")))
        val viewModel = createViewModel()

        featureFlags.setOff(FeatureFlag.SEARCH_RECENT)

        assertThat(viewModel.state.value.recentSearched).isEmpty()
        assertThat(viewModel.state.value.recentOpened).isEmpty()
    }
}
