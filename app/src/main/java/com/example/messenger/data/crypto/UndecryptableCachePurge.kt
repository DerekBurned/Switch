package com.example.messenger.data.crypto

import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxConversation_
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.ObxMessage_
import com.example.messenger.domain.model.MessageStatus
import io.objectbox.Box
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class UndecryptableCachePurge @Inject constructor(
    private val messageBox: Box<ObxMessage>,
    private val conversationBox: Box<ObxConversation>,
) {

    fun purge() {
        val placeholders = E2eeMessageCodec.PLACEHOLDERS
        val affected = messageBox.query(ObxMessage_.text.oneOf(placeholders)).build()
            .use { it.find() }
            .map { it.conversationId }
            .toSet()
        affected.forEach { conversationId ->
            messageBox.query(
                ObxMessage_.conversationId.equal(conversationId)
                    .and(ObxMessage_.status.notEqual(MessageStatus.SENDING.name))
                    .and(ObxMessage_.status.notEqual(MessageStatus.FAILED.name)),
            ).build().use { it.remove() }
        }
        val conversations = conversationBox.query(ObxConversation_.latestMessageText.oneOf(placeholders)).build()
            .use { it.find() }
        conversations.forEach { conversation ->
            conversation.latestMessageText = null
            conversation.latestMessageTimestamp = 0
        }
        if (conversations.isNotEmpty()) conversationBox.put(conversations)
    }
}
