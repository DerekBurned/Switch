package com.example.messenger.e2e

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.messenger.e2e.ReinstallScenario.Companion.NEW_FROM_PARTNER
import com.example.messenger.e2e.ReinstallScenario.Companion.PARTNER
import com.example.messenger.presentation.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartFreshStaleKeyE2eTest {

    @get:Rule(order = 0)
    val notifications = notificationPermissionRule()

    @get:Rule(order = 1)
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val robot = AppRobot()
    private val scenario = ReinstallScenario(robot)

    @Test
    fun phase1(): Unit = runBlocking {
        scenario.beforeReinstall(createRecoveryCode = false, clearBlockStore = true)
    }

    @Test
    fun phase2(): Unit = runBlocking {
        scenario.afterReinstall()
        scenario.partner.cacheKeyOf(scenario.appUid, epoch = 1)
        robot.logInByPhone()
        robot.startFresh()
        robot.dismissRecoveryPromptIfShown()
        robot.waitForChatsList()
        assertEquals(setOf(1, 2), scenario.partner.publishedEpochs(scenario.appUid))

        robot.openChat(PARTNER)
        scenario.partner.send(scenario.conversation, NEW_FROM_PARTNER)
        val newest = scenario.partner.storedMessages(scenario.conversation).maxBy { it.timestamp }
        scenario.report("The partner encrypted its new message for epoch ${newest.recipientEpoch}")

        scenario.assertEveryoneReads(listOf(NEW_FROM_PARTNER))
    }
}
