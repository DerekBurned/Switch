package com.example.messenger.data.remote.call

import android.content.Context
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.fakes.FakeConversationRepository
import com.example.messenger.testutil.fakes.FakeMessageRepository
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class MissedCallRecorderTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val conversationRepository = FakeConversationRepository()
    private val messageRepository = FakeMessageRepository()
    private val recorder = MissedCallRecorder(
        context = mockk<Context>(relaxed = true),
        conversationRepository = conversationRepository,
        messageRepository = messageRepository,
    )

    @Test
    fun `placing a call creates the conversation with both participants and sends no message`() = runTest {
        recorder.recordPlaced(callerId = "alice", calleeId = "bob")

        assertThat(conversationRepository.createdParticipants).containsExactly(listOf("alice", "bob"))
        assertThat(messageRepository.sent).isEmpty()
    }

    @Test
    fun `placing a call with a blank id creates nothing`() = runTest {
        recorder.recordPlaced(callerId = "alice", calleeId = "")

        assertThat(conversationRepository.createdParticipants).isEmpty()
    }
}
