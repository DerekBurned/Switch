package com.example.messenger.data.crypto

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import com.example.messenger.data.local.obx.MyObjectBox
import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.domain.model.MessageStatus
import io.objectbox.Box
import io.objectbox.BoxStore
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.io.File

class UndecryptableCachePurgeTest {

    @TempDir
    lateinit var dir: File

    private lateinit var store: BoxStore
    private lateinit var messages: Box<ObxMessage>
    private lateinit var conversations: Box<ObxConversation>

    @BeforeEach
    fun setUp() {
        store = MyObjectBox.builder().directory(dir).build()
        messages = store.boxFor(ObxMessage::class.java)
        conversations = store.boxFor(ObxConversation::class.java)
    }

    @AfterEach
    fun tearDown() {
        store.close()
        store.deleteAllFiles()
    }

    private fun message(
        uid: String,
        conversationId: String,
        text: String = "hello",
        status: MessageStatus = MessageStatus.SENT,
    ) = ObxMessage(uid = uid, conversationId = conversationId, text = text, status = status.name)

    private fun purge() = UndecryptableCachePurge(messages, conversations).purge()

    @Test
    fun `unsent messages survive the purge of their conversation`() {
        messages.put(
            listOf(
                message("undecryptable", "c1", text = E2eeMessageCodec.UNDECRYPTABLE_TEXT),
                message("read", "c1", status = MessageStatus.READ),
                message("sent", "c1"),
                message("sending", "c1", status = MessageStatus.SENDING),
                message("failed", "c1", status = MessageStatus.FAILED),
            ),
        )

        purge()

        assertThat(messages.all.map { it.uid }).containsExactlyInAnyOrder("sending", "failed")
    }

    @Test
    fun `conversations without placeholders keep every message`() {
        messages.put(
            listOf(
                message("locked", "c1", text = E2eeMessageCodec.LOCKED_TEXT),
                message("untouched", "c2"),
            ),
        )

        purge()

        assertThat(messages.all.map { it.uid }).containsExactly("untouched")
    }

    @Test
    fun `messages sent to a newer key are refetched once the key arrives`() {
        messages.put(
            listOf(
                message("behind", "c1", text = E2eeMessageCodec.BEHIND_TEXT),
                message("older", "c1"),
                message("untouched", "c2"),
            ),
        )
        conversations.put(ObxConversation(uid = "c1", latestMessageText = E2eeMessageCodec.BEHIND_TEXT, latestMessageTimestamp = 7))

        purge()

        assertThat(messages.all.map { it.uid }).containsExactly("untouched")
        assertThat(conversations.all.single().latestMessageText).isNull()
    }

    @Test
    fun `placeholder previews are cleared`() {
        conversations.put(
            ObxConversation(uid = "c1", latestMessageText = E2eeMessageCodec.UNDECRYPTABLE_TEXT, latestMessageTimestamp = 42),
        )

        purge()

        val conversation = conversations.all.single()
        assertThat(conversation.latestMessageText).isNull()
        assertThat(conversation.latestMessageTimestamp).isEqualTo(0L)
    }
}
