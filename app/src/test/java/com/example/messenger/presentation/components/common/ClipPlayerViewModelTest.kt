package com.example.messenger.presentation.components.common

import com.example.messenger.data.media.ClipPlaybackController
import com.example.messenger.data.media.ClipPlaybackState
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeConversationRepository
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class ClipPlayerViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val controller = mockk<ClipPlaybackController>(relaxed = true) {
        every { state } returns MutableStateFlow(ClipPlaybackState())
    }
    private val featureFlags = FakeFeatureFlags()

    private fun createViewModel() = ClipPlayerViewModel(
        controller = controller,
        conversationRepository = FakeConversationRepository(),
        authService = mockk<FirebaseAuthService>(relaxed = true),
        featureFlags = featureFlags,
    )

    @Test
    fun `the mini player resumes while it is switched on`() {
        createViewModel().resume()

        verify(exactly = 1) { controller.resume() }
    }

    @Test
    fun `the mini player does not resume while it is switched off`() {
        featureFlags.setOff(FeatureFlag.CLIP_MINI_PLAYER)

        createViewModel().resume()

        verify(exactly = 0) { controller.resume() }
    }

    @Test
    fun `the mini player still resumes while only playback speed is switched off`() {
        featureFlags.setOff(FeatureFlag.CLIP_PLAYBACK_SPEED)

        createViewModel().resume()

        verify(exactly = 1) { controller.resume() }
    }

    @Test
    fun `playback can still be paused and stopped while the mini player is switched off`() {
        featureFlags.setOff(FeatureFlag.CLIP_MINI_PLAYER)
        val viewModel = createViewModel()

        viewModel.pause()
        viewModel.stop()

        verify(exactly = 1) { controller.pause() }
        verify(exactly = 1) { controller.stop() }
    }

    @Test
    fun `speed changes only while playback speed is switched on`() {
        val viewModel = createViewModel()
        viewModel.setSpeed(1.5f)

        featureFlags.setOff(FeatureFlag.CLIP_PLAYBACK_SPEED)
        viewModel.setSpeed(2f)

        verify(exactly = 1) { controller.setSpeed(1.5f) }
        verify(exactly = 0) { controller.setSpeed(2f) }
    }
}
