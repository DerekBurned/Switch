package com.example.messenger.data.repository

import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.ObxMessage_
import com.example.messenger.domain.model.Message
import io.objectbox.Box

internal fun Message.withConversationId(conversationId: String): Message = when (this) {
    is Message.Text -> copy(conversationId = conversationId)
    is Message.Media -> copy(conversationId = conversationId)
    is Message.Call -> copy(conversationId = conversationId)
    is Message.Clip -> copy(conversationId = conversationId)
}

internal fun Box<ObxMessage>.moveToConversation(messageId: String, conversationId: String) {
    val row = query(ObxMessage_.uid.equal(messageId)).build().use { it.findFirst() } ?: return
    if (row.conversationId == conversationId) return
    row.conversationId = conversationId
    put(row)
}
