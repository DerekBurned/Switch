package com.example.messenger.e2e

import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.example.messenger.presentation.components.auth.PhoneNumberRules
import com.example.messenger.presentation.components.auth.model.Countries
import com.google.i18n.phonenumbers.PhoneNumberUtil
import java.util.regex.Pattern

class AppRobot {

    private val device: UiDevice = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val country = Countries.default
    private val nationalNumber = PhoneNumberUtil.getInstance()
        .getExampleNumberForType(country.isoCode, PhoneNumberUtil.PhoneNumberType.MOBILE)
        .nationalNumber
        .toString()

    fun registerByPhone(username: String) {
        device.wakeUp()
        enter("auth_username", username)
        submitPhone("Sign in")
    }

    fun logInByPhone() {
        device.wakeUp()
        tap("Login")
        submitPhone("Log in")
    }

    fun dismissRecoveryPrompt() {
        tap("Later")
    }

    fun dismissRecoveryPromptIfShown() {
        device.wait(Until.findObject(By.text("Later")), PROMPT_TIMEOUT_MS)?.click()
    }

    fun createRecoveryCodeFromPrompt(): String {
        tap("Create code")
        tap("Create recovery code")
        val code = waitFor(By.res("recovery_code_value")).text
        tap("I've saved it")
        waitFor(By.text("Show recovery code"))
        device.pressBack()
        return code
    }

    fun restoreWithCode(code: String) {
        waitFor(By.text(RESTORE_TITLE))
        enter("recovery_code_input", code)
        tap("Restore")
    }

    fun startFresh() {
        waitFor(By.text(LINK_TITLE))
        tap("Start fresh")
        val title = waitFor(By.text("Start fresh?"))
        val dialog = generateSequence(title) { it.parent }.last()
        val confirm = dialog.findObject(By.text("Start fresh")) ?: error("The dialog has no confirm button")
        confirm.click()
    }

    fun waitForFirstOf(vararg texts: String): String {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val visible = visibleTexts()
            texts.firstOrNull { it in visible }?.let { return it }
            SystemClock.sleep(POLL_MS)
        }
        error("None of ${texts.toList()} appeared. On screen: ${visibleTexts()}")
    }

    fun readableMessages(expected: List<String>): List<String> {
        val deadline = SystemClock.elapsedRealtime() + TIMEOUT_MS
        var visible = visibleTexts()
        while (SystemClock.elapsedRealtime() < deadline && !visible.containsAll(expected)) {
            SystemClock.sleep(POLL_MS)
            visible = visibleTexts()
        }
        return expected.filter { it in visible }
    }

    fun countOnScreen(text: String): Int = visibleTexts().count { it == text }

    fun waitForChatsList() {
        waitFor(By.text(CHATS_TAB))
    }

    fun openChat(partnerName: String) {
        tap(partnerName)
    }

    fun sendMessage(text: String) {
        enter("chat_input", text)
        waitFor(By.res("chat_send")).click()
    }

    fun waitForMessage(text: String) {
        waitFor(By.text(text))
    }

    private fun submitPhone(button: String) {
        enter("auth_phone", nationalNumber)
        val phone = checkNotNull(PhoneNumberRules().toE164(country, nationalNumber)) {
            "$nationalNumber isn't a valid number for ${country.isoCode}"
        }
        val alreadySent = EmulatorBackend.codesFor(phone).size
        tap(button)
        enter("auth_code", EmulatorBackend.newCodeFor(phone, alreadySent))
        tap("Verify code")
    }

    private fun enter(tag: String, text: String) {
        retryingStaleNodes {
            val field = waitFor(By.res(tag)).findObject(By.clazz(EDIT_TEXT))
                ?: error("$tag has no text field")
            field.text = text
        }
        device.waitForIdle()
    }

    private fun tap(text: String) {
        retryingStaleNodes { waitFor(By.text(text)).click() }
    }

    private fun retryingStaleNodes(action: () -> Unit) {
        repeat(STALE_RETRIES) {
            try {
                action()
                return
            } catch (_: StaleObjectException) {
                SystemClock.sleep(POLL_MS)
            }
        }
        action()
    }

    private fun waitFor(selector: BySelector): UiObject2 =
        device.wait(Until.findObject(selector), TIMEOUT_MS)
            ?: error("Timed out waiting for $selector. On screen: ${visibleTexts()}")

    private fun visibleTexts(): List<String> =
        device.findObjects(By.text(Pattern.compile(".+"))).mapNotNull { node ->
            try {
                node.text
            } catch (_: StaleObjectException) {
                null
            }
        }

    companion object {
        const val RESTORE_TITLE = "Restore your messages"
        const val LINK_TITLE = "This account is in use on another device"
        const val CHATS_TAB = "Chats"
        const val RECOVERY_PROMPT_TITLE = "Protect your messages"
        private const val EDIT_TEXT = "android.widget.EditText"
        private const val TIMEOUT_MS = 20_000L
        private const val PROMPT_TIMEOUT_MS = 5_000L
        private const val POLL_MS = 250L
        private const val STALE_RETRIES = 3
    }
}
