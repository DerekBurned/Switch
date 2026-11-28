package com.example.messenger.presentation.components.chat

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.example.messenger.domain.model.Conversation
import com.example.messenger.presentation.components.list.ConversationListItem
import com.example.messenger.presentation.components.list.ForwardConversationRow
import com.example.messenger.presentation.theme.MessengerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MarkupStrippingTest {

    @get:Rule
    val compose = createComposeRule()

    private fun conversation(lastMessage: String, senderId: String) = Conversation(
        id = "c1",
        participantIds = listOf("me", "u2"),
        participantNames = listOf("", "Alice"),
        lastMessage = lastMessage,
        lastMessageSenderId = senderId,
        lastMessageTimestamp = 1_700_000_000_000L,
        unreadCount = 0,
    )

    private fun renderListItem(conversation: Conversation) {
        compose.setContent {
            MessengerTheme {
                ConversationListItem(
                    conversation = conversation,
                    partnerId = "u2",
                    displayName = "Alice",
                    presence = null,
                    currentUserId = "me",
                    onClick = {},
                )
            }
        }
    }

    @Test
    fun `a list preview from the other person shows stripped text`() {
        renderListItem(conversation("hey **there** ||secret||", senderId = "u2"))

        compose.onNodeWithText("hey there *****").assertExists()
        compose.onNodeWithText("secret", substring = true).assertDoesNotExist()
        compose.onNodeWithText("**there**", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a list preview of your own message is prefixed and stripped`() {
        renderListItem(conversation("hey **there** ||secret||", senderId = "me"))

        compose.onNodeWithText("You: hey there *****").assertExists()
        compose.onNodeWithText("secret", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a reply quote shows stripped text`() {
        compose.setContent {
            MessengerTheme {
                ReplyQuote(
                    senderLabel = "Alice",
                    text = "||secret|| and **bold**",
                    contentColor = Color.Black,
                    onClick = {},
                )
            }
        }

        compose.onNodeWithText("***** and bold").assertExists()
        compose.onNodeWithText("secret", substring = true).assertDoesNotExist()
    }

    @Test
    fun `a forward row shows stripped text`() {
        compose.setContent {
            MessengerTheme {
                ForwardConversationRow(
                    conversation = conversation("||secret|| and **bold**", senderId = "u2"),
                    currentUserId = "me",
                    onClick = {},
                )
            }
        }

        compose.onNodeWithText("***** and bold").assertExists()
        compose.onNodeWithText("secret", substring = true).assertDoesNotExist()
        compose.onNodeWithText("**bold**", substring = true).assertDoesNotExist()
    }
}
