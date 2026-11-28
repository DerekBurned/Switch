package com.example.messenger.e2e

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.messenger.presentation.MainActivity
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MessagesE2eTest {

    @get:Rule(order = 0)
    val notifications = notificationPermissionRule()

    @get:Rule(order = 1)
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val robot = AppRobot()

    @Test
    fun messagesAreEncryptedAndReadableInBothDirections(): Unit = runBlocking {
        clearBlockStore(ApplicationProvider.getApplicationContext())
        robot.registerByPhone(username = APP_USER)
        robot.dismissRecoveryPrompt()
        robot.waitForChatsList()
        val appUid = checkNotNull(FirebaseAuth.getInstance().currentUser).uid

        val partner = HeadlessClient(ApplicationProvider.getApplicationContext(), "partner")
        partner.signUp(PARTNER_UID, PARTNER)
        val conversation = partner.startConversationWith(appUid, APP_USER, PARTNER)

        robot.openChat(PARTNER)
        robot.sendMessage(FROM_APP)
        partner.awaitText(conversation, FROM_APP)

        partner.send(conversation, FROM_PARTNER)
        robot.waitForMessage(FROM_PARTNER)

        assertEquals(listOf(FROM_APP, FROM_PARTNER), partner.readTexts(conversation))
        val stored = partner.storedMessages(conversation)
        assertEquals(2, stored.size)
        assertTrue("A stored message isn't encrypted: $stored", stored.all { it.enc == 1 && it.text.isEmpty() })
    }

    private companion object {
        const val APP_USER = "E2E User"
        const val PARTNER = "E2E Partner"
        const val PARTNER_UID = "e2e-partner"
        const val FROM_APP = "hello from the app"
        const val FROM_PARTNER = "hello from the partner"
    }
}
