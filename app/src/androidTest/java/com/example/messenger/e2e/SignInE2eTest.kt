package com.example.messenger.e2e

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.messenger.presentation.MainActivity
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.tasks.await
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SignInE2eTest {

    @get:Rule(order = 0)
    val notifications = notificationPermissionRule()

    @get:Rule(order = 1)
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val robot = AppRobot()

    @Test
    fun registeringByPhoneReachesTheChatsListWithAPublishedKey(): Unit = runBlocking {
        clearBlockStore(ApplicationProvider.getApplicationContext())
        robot.registerByPhone(username = "E2E User")
        robot.dismissRecoveryPrompt()
        robot.waitForChatsList()

        val uid = checkNotNull(FirebaseAuth.getInstance().currentUser).uid
        val key = FirebaseFirestore.getInstance()
            .collection("users").document(uid)
            .collection("keys").document("1")
            .get().await()
        assertEquals(1L, key.getLong("epoch"))
    }
}
