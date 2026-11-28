package com.example.messenger.e2e

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.messenger.data.crypto.E2eeMessageCodec
import com.example.messenger.e2e.ReinstallScenario.Companion.NEW_FROM_APP
import com.example.messenger.e2e.ReinstallScenario.Companion.NEW_FROM_PARTNER
import com.example.messenger.e2e.ReinstallScenario.Companion.OLD_FROM_APP
import com.example.messenger.e2e.ReinstallScenario.Companion.OLD_FROM_PARTNER
import com.example.messenger.e2e.ReinstallScenario.Companion.PARTNER
import com.example.messenger.presentation.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReinstallStartFreshE2eTest {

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
        robot.logInByPhone()
        robot.startFresh()
        robot.dismissRecoveryPromptIfShown()
        robot.waitForChatsList()
        assertEquals(setOf(1, 2), scenario.partner.publishedEpochs(scenario.appUid))

        robot.openChat(PARTNER)
        scenario.partner.send(scenario.conversation, NEW_FROM_PARTNER)
        robot.sendMessage(NEW_FROM_APP)
        scenario.partner.awaitText(scenario.conversation, NEW_FROM_APP)

        scenario.assertEveryoneReads(
            appExpected = listOf(NEW_FROM_PARTNER, NEW_FROM_APP),
            partnerExpected = listOf(OLD_FROM_APP, OLD_FROM_PARTNER, NEW_FROM_PARTNER, NEW_FROM_APP),
        )
        assertEquals(2, robot.countOnScreen(E2eeMessageCodec.LOCKED_TEXT))
        assertEquals(0, robot.countOnScreen(E2eeMessageCodec.UNDECRYPTABLE_TEXT))
    }
}
