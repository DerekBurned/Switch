package com.example.messenger.e2e

import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.messenger.e2e.AppRobot.Companion.CHATS_TAB
import com.example.messenger.e2e.AppRobot.Companion.LINK_TITLE
import com.example.messenger.e2e.AppRobot.Companion.RECOVERY_PROMPT_TITLE
import com.example.messenger.e2e.ReinstallScenario.Companion.NEW_FROM_APP
import com.example.messenger.e2e.ReinstallScenario.Companion.NEW_FROM_PARTNER
import com.example.messenger.e2e.ReinstallScenario.Companion.OLD_FROM_APP
import com.example.messenger.e2e.ReinstallScenario.Companion.OLD_FROM_PARTNER
import com.example.messenger.e2e.ReinstallScenario.Companion.PARTNER
import com.example.messenger.presentation.MainActivity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReinstallBlockStoreE2eTest {

    @get:Rule(order = 0)
    val notifications = notificationPermissionRule()

    @get:Rule(order = 1)
    val activity = ActivityScenarioRule(MainActivity::class.java)

    private val robot = AppRobot()
    private val scenario = ReinstallScenario(robot)

    @Test
    fun phase1(): Unit = runBlocking {
        scenario.beforeReinstall(createRecoveryCode = false, clearBlockStore = false)
        assertTrue("Block Store didn't save the key, so this scenario tests nothing", scenario.blockStoreHasKey())
    }

    @Test
    fun phase2(): Unit = runBlocking {
        scenario.afterReinstall()
        assertTrue("Block Store lost the key in the reinstall, so this scenario tests nothing", scenario.blockStoreHasKey())
        robot.logInByPhone()
        val landedOn = robot.waitForFirstOf(CHATS_TAB, RECOVERY_PROMPT_TITLE, LINK_TITLE)
        assertNotEquals("Block Store holds the key, but the app didn't restore it", LINK_TITLE, landedOn)
        assertEquals(setOf(1), scenario.partner.publishedEpochs(scenario.appUid))

        robot.dismissRecoveryPromptIfShown()
        robot.openChat(PARTNER)
        scenario.partner.send(scenario.conversation, NEW_FROM_PARTNER)
        robot.sendMessage(NEW_FROM_APP)
        scenario.partner.awaitText(scenario.conversation, NEW_FROM_APP)

        scenario.assertEveryoneReads(listOf(OLD_FROM_APP, OLD_FROM_PARTNER, NEW_FROM_PARTNER, NEW_FROM_APP))
    }
}
