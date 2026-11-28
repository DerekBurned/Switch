package com.example.messenger.presentation.screens.chat

import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.hasSize
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.example.messenger.R
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.media.ClipPlaybackController
import com.example.messenger.data.media.ClipPlaybackState
import com.example.messenger.data.media.ClipRecording
import com.example.messenger.data.media.VideoNoteRecorder
import com.example.messenger.data.media.VideoRecordState
import com.example.messenger.data.media.VoiceDraftStore
import com.example.messenger.data.media.VoiceRecordState
import com.example.messenger.data.media.VoiceRecorder
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.repository.RecentContactsRepository
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.model.MediaItem
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.MessageStatus
import com.example.messenger.domain.model.User
import com.example.messenger.domain.model.voicemessage.Clip
import com.example.messenger.domain.model.voicemessage.ClipKind
import com.example.messenger.domain.usecase.auth.GetCurrentUserUseCase
import com.example.messenger.domain.usecase.conversation.MarkConversationAsReadUseCase
import com.example.messenger.domain.usecase.message.DeleteMessageUseCase
import com.example.messenger.domain.usecase.message.GetMessagesUseCase
import com.example.messenger.domain.usecase.message.LoadOlderMessagesUseCase
import com.example.messenger.domain.usecase.message.MarkMessageAsReadUseCase
import com.example.messenger.domain.usecase.message.SendMessageUseCase
import com.example.messenger.domain.usecase.message.SyncMessagesUseCase
import com.example.messenger.domain.usecase.presence.ObserveUserPresenceUseCase
import com.example.messenger.domain.usecase.typing.ObserveTypingUseCase
import com.example.messenger.presentation.base.UiText
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.MainDispatcherExtension
import com.example.messenger.testutil.fakes.FakeAuthRepository
import com.example.messenger.testutil.fakes.FakeClipRepository
import com.example.messenger.testutil.fakes.FakeConversationRepository
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import com.example.messenger.testutil.fakes.FakeMediaRepository
import com.example.messenger.testutil.fakes.FakeMessageRepository
import com.example.messenger.testutil.fakes.FakePresenceService
import com.example.messenger.testutil.fakes.FakeTypingService
import com.example.messenger.testutil.fakes.FakeUserRepository
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.io.File

class ChatViewModelTest {

    @JvmField
    @RegisterExtension
    val mainDispatcher = MainDispatcherExtension()

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val messageRepository = FakeMessageRepository()
    private val conversationRepository = FakeConversationRepository()
    private val authRepository = FakeAuthRepository().apply { loggedInUser = User(id = "me") }
    private val mediaRepository = FakeMediaRepository()
    private val clipRepository = FakeClipRepository()
    private val typingService = FakeTypingService()
    private val voiceRecorder = mockk<VoiceRecorder>(relaxed = true) {
        every { state } returns MutableStateFlow<VoiceRecordState>(VoiceRecordState.Idle)
    }
    private val videoNoteRecorder = mockk<VideoNoteRecorder>(relaxed = true) {
        every { state } returns MutableStateFlow<VideoRecordState>(VideoRecordState.Idle)
    }
    private val voiceDrafts = mockk<VoiceDraftStore>(relaxed = true) {
        every { observe(any()) } returns flowOf(null)
    }
    private val playbackState = MutableStateFlow(ClipPlaybackState())
    private val playbackController = mockk<ClipPlaybackController>(relaxed = true) {
        every { state } returns playbackState
    }
    private val authService = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "me" }
    private val featureFlags = FakeFeatureFlags()

    private val peerKeyRegistry = mockk<PeerKeyRegistry> {
        every { observeLatest(any()) } returns emptyFlow()
    }

    private fun createViewModel(partnerId: String = "") = ChatViewModel(
        sendMessageUseCase = SendMessageUseCase(messageRepository, GetCurrentUserUseCase(authRepository)),
        getMessagesUseCase = GetMessagesUseCase(messageRepository),
        syncMessagesUseCase = SyncMessagesUseCase(messageRepository),
        loadOlderMessagesUseCase = LoadOlderMessagesUseCase(messageRepository),
        markMessageAsReadUseCase = MarkMessageAsReadUseCase(messageRepository),
        markConversationAsReadUseCase = MarkConversationAsReadUseCase(conversationRepository),
        deleteMessageUseCase = DeleteMessageUseCase(messageRepository, clipRepository),
        observeUserPresenceUseCase = ObserveUserPresenceUseCase(FakePresenceService()),
        observeTypingUseCase = ObserveTypingUseCase(typingService),
        typingService = typingService,
        mediaRepository = mediaRepository,
        clipRepository = clipRepository,
        voiceRecorder = voiceRecorder,
        videoNoteRecorder = videoNoteRecorder,
        voiceDrafts = voiceDrafts,
        playbackController = playbackController,
        userRepository = FakeUserRepository(),
        recentContactsRepository = mockk<RecentContactsRepository>(relaxed = true),
        conversationRepository = conversationRepository,
        featureFlags = featureFlags,
        peerKeyRegistry = peerKeyRegistry,
        firebaseAuthService = authService,
        savedStateHandle = SavedStateHandle(
            listOfNotNull("conversationId" to "c1", partnerId?.let { "partnerId" to it }).toMap(),
        ),
    )

    private fun text(id: String, senderId: String = "bob", status: MessageStatus = MessageStatus.SENT) =
        Message.Text(id = id, conversationId = "c1", senderId = senderId, status = status, text = id)

    private fun voice(id: String) =
        Message.Clip(id = id, conversationId = "c1", senderId = "bob", clip = Clip.Voice(durationMs = 1_000))

    @Test
    fun `opening a chat starts observing the partner's newest key`() = runTest {
        var collecting = false
        every { peerKeyRegistry.observeLatest("bob") } returns flow {
            collecting = true
            awaitCancellation()
        }

        val viewModel = createViewModel(partnerId = "bob")

        try {
            assertThat(collecting).isTrue()
            verify(exactly = 1) { peerKeyRegistry.observeLatest("bob") }
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a chat without a partner id observes no key`() = runTest {
        createViewModel(partnerId = "")

        verify(exactly = 0) { peerKeyRegistry.observeLatest(any()) }
    }

    @Test
    fun `a partner key observer error leaves the chat working`() = runTest {
        every { peerKeyRegistry.observeLatest("bob") } returns flow { throw IllegalStateException("listener failed") }
        messageRepository.messages.value = listOf(text("m1"))

        val viewModel = createViewModel(partnerId = "bob")

        try {
            assertThat(viewModel.state.value.messages.map { it.id }).containsExactly("m1")
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `messages from the repository land in state and loading clears`() = runTest {
        messageRepository.messages.value = listOf(text("m1"))

        val viewModel = createViewModel()

        assertThat(viewModel.state.value.messages.map { it.id }).containsExactly("m1")
        assertThat(viewModel.state.value.isLoading).isFalse()
    }

    @Test
    fun `first unread partner message becomes the unread anchor and stays fixed`() = runTest {
        messageRepository.messages.value = listOf(
            text("m1", status = MessageStatus.READ),
            text("m2"),
        )
        val viewModel = createViewModel()

        messageRepository.messages.value = listOf(
            text("m1", status = MessageStatus.READ),
            text("m2", status = MessageStatus.READ),
            text("m3"),
        )

        assertThat(viewModel.state.value.firstUnreadMessageId).isEqualTo("m2")
    }

    @Test
    fun `sending text sends the reply target and then clears it`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.SetReplyTo(text("r1")))

        viewModel.dispatch(ChatIntent.SendMessage("hi"))

        val sent = messageRepository.sent.single() as Message.Text
        assertThat(sent.replyToMessageId).isEqualTo("r1")
        assertThat(viewModel.state.value.replyingTo).isNull()
        assertThat(viewModel.state.value.isSending).isFalse()
    }

    @Test
    fun `pending attachments are sent as one media message instead of text`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.AddAttachment(mockk<Uri>(), "IMAGE"))
        viewModel.dispatch(ChatIntent.AddAttachment(mockk<Uri>(), "VIDEO"))

        viewModel.dispatch(ChatIntent.SendMessage("  look  "))

        val (conversationId, uris, caption) = mediaRepository.sentMedia.single()
        assertThat(conversationId).isEqualTo("c1")
        assertThat(uris).hasSize(2)
        assertThat(caption).isEqualTo("look")
        assertThat(messageRepository.sent).isEmpty()
        assertThat(viewModel.state.value.pendingAttachments).isEmpty()
    }

    @Test
    fun `adding the same attachment twice keeps one`() = runTest {
        val viewModel = createViewModel()
        val uri = mockk<Uri>()

        viewModel.dispatch(ChatIntent.AddAttachment(uri, "IMAGE"))
        viewModel.dispatch(ChatIntent.AddAttachment(uri, "IMAGE"))

        assertThat(viewModel.state.value.pendingAttachments).hasSize(1)
    }

    @Test
    fun `seen messages are marked read once each`() = runTest {
        val viewModel = createViewModel()
        val message = text("m1")

        viewModel.dispatch(ChatIntent.MessagesSeen(listOf(message)))
        viewModel.dispatch(ChatIntent.MessagesSeen(listOf(message)))

        assertThat(messageRepository.markedRead).containsExactly(message)
    }

    @Test
    fun `read receipts are skipped while the user id is blank`() = runTest {
        every { authService.getCurrentUserId() } returns null
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.MessagesSeen(listOf(text("m1"))))

        assertThat(messageRepository.markedRead).isEmpty()
    }

    @Test
    fun `jumping to a loaded message highlights it for 2500 ms`() = runTest(mainDispatcher.dispatcher) {
        messageRepository.messages.value = listOf(text("m1"))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.JumpToMessage("m1"))
        assertThat(viewModel.state.value.highlightedMessageId).isEqualTo("m1")

        advanceTimeBy(2501)
        assertThat(viewModel.state.value.highlightedMessageId).isNull()
    }

    @Test
    fun `jumping to a message that never loads emits Original message not found`() =
        runTest(mainDispatcher.dispatcher) {
            messageRepository.messages.value = listOf(text("m1"))
            messageRepository.loadOlderResult = Result.success(0)
            val viewModel = createViewModel()

            viewModel.effect.test {
                viewModel.dispatch(ChatIntent.JumpToMessage("missing"))

                assertThat(awaitItem())
                    .isEqualTo(ChatEffect.ShowError(UiText.DynamicString("Original message not found")))
            }
        }

    @Test
    fun `older pages stop once a page returns fewer than 100`() = runTest {
        messageRepository.loadOlderResult = Result.success(40)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.LoadOlderMessages)

        assertThat(viewModel.state.value.hasMoreOlder).isFalse()
        assertThat(viewModel.state.value.isLoadingOlder).isFalse()
    }

    @Test
    fun `a failed older page keeps paging enabled`() = runTest {
        messageRepository.loadOlderResult = Result.failure(Exception("offline"))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.LoadOlderMessages)

        assertThat(viewModel.state.value.hasMoreOlder).isTrue()
    }

    @Test
    fun `typing sets typing and clears it after 2 s of silence`() = runTest(mainDispatcher.dispatcher) {
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.TextChanged("h"))
        assertThat(typingService.setCount).isEqualTo(1)
        assertThat(typingService.clearCount).isEqualTo(0)

        advanceTimeBy(2001)
        assertThat(typingService.clearCount).isEqualTo(1)
    }

    @Test
    fun `a chat whose conversation isn't created yet syncs, marks read and types nothing`() =
        runTest(mainDispatcher.dispatcher) {
            conversationRepository.uncreatedIds.value = setOf("c1")
            val viewModel = createViewModel()

            viewModel.dispatch(ChatIntent.TextChanged("h"))
            advanceTimeBy(2001)

            assertThat(typingService.setCount).isEqualTo(0)
            assertThat(typingService.clearCount).isEqualTo(0)
            assertThat(messageRepository.observedRecent).isEmpty()
            assertThat(conversationRepository.markedReadIds).isEmpty()
        }

    @Test
    fun `a chat with a partner restores its conversation and still waits for creation`() = runTest {
        conversationRepository.uncreatedIds.value = setOf("c1")

        val viewModel = createViewModel(partnerId = "bob")

        try {
            assertThat(conversationRepository.restored).containsExactly("c1" to listOf("me", "bob"))
            assertThat(messageRepository.observedRecent).isEmpty()
        } finally {
            viewModel.viewModelScope.cancel()
        }
    }

    @Test
    fun `a chat without a partner restores nothing`() = runTest {
        createViewModel()

        assertThat(conversationRepository.restored).isEmpty()
    }

    @Test
    fun `a chat whose draft was replaced by the partner's conversation asks to reopen on it`() = runTest {
        conversationRepository.uncreatedIds.value = setOf("c1")
        val viewModel = createViewModel()

        viewModel.effect.test {
            conversationRepository.adoptions.value = mapOf("c1" to "c9")

            assertThat(awaitItem()).isEqualTo(ChatEffect.ConversationReplaced("c9"))
        }
    }

    @Test
    fun `the chat starts syncing and marking read once its conversation is created`() = runTest {
        conversationRepository.uncreatedIds.value = setOf("c1")
        createViewModel()

        conversationRepository.uncreatedIds.value = emptySet()

        assertThat(messageRepository.observedRecent).containsExactly("c1")
        assertThat(conversationRepository.markedReadIds).containsExactly("c1")
    }

    @Test
    fun `delete failure emits ShowError`() = runTest {
        messageRepository.deleteResult = Result.failure(Exception("nope"))
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.dispatch(ChatIntent.DeleteMessage(text("m1"), forEveryone = false))

            assertThat(awaitItem()).isEqualTo(ChatEffect.ShowError(UiText.DynamicString("nope")))
        }
    }

    @Test
    fun `permanent mic denial shows the prompt`() = runTest {
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.MicPermissionDenied(permanently = true, video = true))

        assertThat(viewModel.state.value.micDenied).isTrue()
        assertThat(viewModel.state.value.micDeniedForVideo).isTrue()
    }

    @Test
    fun `temporary mic denial emits the voice permission error`() = runTest {
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.dispatch(ChatIntent.MicPermissionDenied(permanently = false))

            val effect = awaitItem() as ChatEffect.ShowError
            assertThat((effect.message as UiText.StringResource).id).isEqualTo(R.string.voice_permission_denied)
        }
        assertThat(viewModel.state.value.micDenied).isFalse()
    }

    @Test
    fun `starting a recording with no draft starts the voice recorder`() = runTest {
        every { voiceRecorder.start("c1") } returns true
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.StartRecording)

        verify { voiceRecorder.start("c1") }
    }

    @Test
    fun `starting a recording while a draft exists does not start the recorder`() = runTest {
        every { voiceDrafts.observe(any()) } returns flowOf(ClipRecording("c1", File("draft.m4a"), 1_000))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.StartRecording)

        verify(exactly = 0) { voiceRecorder.start(any()) }
    }

    @Test
    fun `a recorder that cannot start emits the unavailable error`() = runTest {
        every { voiceRecorder.start("c1") } returns false
        val viewModel = createViewModel()

        viewModel.effect.test {
            viewModel.dispatch(ChatIntent.StartRecording)

            val effect = awaitItem() as ChatEffect.ShowError
            assertThat((effect.message as UiText.StringResource).id).isEqualTo(R.string.voice_record_unavailable)
        }
    }

    @Test
    fun `replying is refused while replies are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_REPLY)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.SetReplyTo(text("r1")))

        assertThat(viewModel.state.value.replyingTo).isNull()
    }

    @Test
    fun `replying still works while only reply jumps are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_REPLY_JUMP)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.SetReplyTo(text("r1")))

        assertThat(viewModel.state.value.replyingTo?.id).isEqualTo("r1")
    }

    @Test
    fun `jumping to a reply is refused while reply jumps are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_REPLY_JUMP)
        messageRepository.messages.value = listOf(text("m1"))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.JumpToMessage("m1"))

        assertThat(viewModel.state.value.highlightedMessageId).isNull()
    }

    @Test
    fun `deleting for me works while only deleting for everyone is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_DELETE_FOR_EVERYONE)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.DeleteMessage(text("m1"), forEveryone = true))
        viewModel.dispatch(ChatIntent.DeleteMessage(text("m2"), forEveryone = false))

        assertThat(messageRepository.deletedForEveryone).isEmpty()
        assertThat(messageRepository.deletedForMe.map { it.id }).containsExactly("m2")
    }

    @Test
    fun `deleting for everyone works while only deleting for me is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_DELETE_FOR_ME)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.DeleteMessage(text("m1"), forEveryone = false))
        viewModel.dispatch(ChatIntent.DeleteMessage(text("m2"), forEveryone = true))

        assertThat(messageRepository.deletedForMe).isEmpty()
        assertThat(messageRepository.deletedForEveryone.map { it.id }).containsExactly("m2")
    }

    @Test
    fun `switching the message menu off refuses both deletes`() = runTest {
        featureFlags.setOff(FeatureFlag.MESSAGE_MENU)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.DeleteMessage(text("m1"), forEveryone = false))
        viewModel.dispatch(ChatIntent.DeleteMessage(text("m2"), forEveryone = true))

        assertThat(messageRepository.deletedForMe).isEmpty()
        assertThat(messageRepository.deletedForEveryone).isEmpty()
    }

    @Test
    fun `media downloads only while downloads are switched on`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.DownloadMedia(MediaItem(id = "i1")))

        featureFlags.setOff(FeatureFlag.MEDIA_DOWNLOAD)
        viewModel.dispatch(ChatIntent.DownloadMedia(MediaItem(id = "i2")))

        assertThat(mediaRepository.downloaded.map { it.id }).containsExactly("i1")
    }

    @Test
    fun `the viewer still fetches pages while downloads are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_DOWNLOAD)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.ViewerDownload(MediaItem(id = "i1")))

        assertThat(mediaRepository.downloaded.map { it.id }).containsExactly("i1")
    }

    @Test
    fun `the viewer does not fetch pages while the viewer is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_VIEWER)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.ViewerDownload(MediaItem(id = "i1")))

        assertThat(mediaRepository.downloaded).isEmpty()
    }

    @Test
    fun `transfers cancel only while cancelling is switched on`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.CancelUpload("m1", "i1"))
        viewModel.dispatch(ChatIntent.CancelDownload("i1"))

        featureFlags.setOff(FeatureFlag.MEDIA_CANCEL_TRANSFER)
        viewModel.dispatch(ChatIntent.CancelUpload("m2", "i2"))
        viewModel.dispatch(ChatIntent.CancelDownload("i2"))

        assertThat(mediaRepository.cancelledUploads).containsExactly("m1" to "i1")
        assertThat(mediaRepository.cancelledDownloads).containsExactly("i1")
    }

    @Test
    fun `gallery attachments are added only while media sending is switched on`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.ToggleAttachment(mockk<Uri>(), "IMAGE"))

        featureFlags.setOff(FeatureFlag.MEDIA_SENDING)
        viewModel.dispatch(ChatIntent.ToggleAttachment(mockk<Uri>(), "IMAGE"))

        assertThat(viewModel.state.value.pendingAttachments).hasSize(1)
    }

    @Test
    fun `gallery attachments are still added while only the camera is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_CAMERA)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.ToggleAttachment(mockk<Uri>(), "IMAGE"))

        assertThat(viewModel.state.value.pendingAttachments).hasSize(1)
    }

    @Test
    fun `captured attachments are refused while the camera is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.MEDIA_CAMERA)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.AddAttachment(mockk<Uri>(), "IMAGE"))

        assertThat(viewModel.state.value.pendingAttachments).isEmpty()
    }

    @Test
    fun `voice recording does not start while voice messages are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.VOICE_MESSAGES)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.StartRecording)

        verify(exactly = 0) { voiceRecorder.start(any()) }
    }

    @Test
    fun `video note recording does not start while video notes are switched off`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.ToggleClipMode)
        assertThat(viewModel.state.value.clipMode).isEqualTo(ClipKind.VIDEO)
        featureFlags.setOff(FeatureFlag.VIDEO_NOTES)

        viewModel.dispatch(ChatIntent.StartRecording)

        verify(exactly = 0) { videoNoteRecorder.start(any()) }
    }

    @Test
    fun `clip mode does not switch to video notes while they are switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.VIDEO_NOTES)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.ToggleClipMode)

        assertThat(viewModel.state.value.clipMode).isEqualTo(ClipKind.VOICE)
    }

    @Test
    fun `clip mode can leave video notes once they are switched off`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.ToggleClipMode)
        featureFlags.setOff(FeatureFlag.VIDEO_NOTES)

        viewModel.dispatch(ChatIntent.ToggleClipMode)

        assertThat(viewModel.state.value.clipMode).isEqualTo(ClipKind.VOICE)
    }

    @Test
    fun `recording locks only while the lock is switched on`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.LockRecording)

        featureFlags.setOff(FeatureFlag.RECORDING_LOCK)
        viewModel.dispatch(ChatIntent.LockRecording)

        verify(exactly = 1) { voiceRecorder.lock("c1") }
    }

    @Test
    fun `a clip plays while playback is switched on`() = runTest {
        messageRepository.messages.value = listOf(voice("v1"))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.PlayClip("v1"))

        verify(exactly = 1) { playbackController.toggle(any()) }
    }

    @Test
    fun `a clip does not start playing while playback is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.CLIP_PLAYBACK)
        messageRepository.messages.value = listOf(voice("v1"))
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.PlayClip("v1"))

        verify(exactly = 0) { playbackController.toggle(any()) }
    }

    @Test
    fun `a playing clip can still be paused while playback is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.CLIP_PLAYBACK)
        messageRepository.messages.value = listOf(voice("v1"))
        playbackState.value = ClipPlaybackState(messageId = "v1", isPlaying = true)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.PlayClip("v1"))

        verify(exactly = 1) { playbackController.toggle(any()) }
    }

    @Test
    fun `another clip does not start while one plays and playback is switched off`() = runTest {
        featureFlags.setOff(FeatureFlag.CLIP_PLAYBACK)
        messageRepository.messages.value = listOf(voice("v1"), voice("v2"))
        playbackState.value = ClipPlaybackState(messageId = "v1", isPlaying = true)
        val viewModel = createViewModel()

        viewModel.dispatch(ChatIntent.PlayClip("v2"))

        verify(exactly = 0) { playbackController.toggle(any()) }
    }

    @Test
    fun `seeking works only while seeking is switched on`() = runTest {
        val viewModel = createViewModel()
        viewModel.dispatch(ChatIntent.SeekClip(0.25f))

        featureFlags.setOff(FeatureFlag.CLIP_SEEK)
        viewModel.dispatch(ChatIntent.SeekClip(0.5f))

        verify(exactly = 1) { playbackController.seek(0.25f) }
        verify(exactly = 0) { playbackController.seek(0.5f) }
    }
}
