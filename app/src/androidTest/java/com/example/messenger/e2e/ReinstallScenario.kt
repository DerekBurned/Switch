package com.example.messenger.e2e

import android.content.Context
import android.os.Bundle
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.messenger.data.crypto.BlockStoreIdentityBackup
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.firebase.auth.FirebaseAuth
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

class ReinstallScenario(private val robot: AppRobot) {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val backup = BlockStoreIdentityBackup(Blockstore.getClient(context))

    lateinit var partner: HeadlessClient
        private set
    lateinit var appUid: String
        private set
    lateinit var conversation: String
        private set
    var recoveryCode: String? = null
        private set

    suspend fun beforeReinstall(createRecoveryCode: Boolean, clearBlockStore: Boolean) {
        clearBlockStore(context)
        robot.registerByPhone(APP_USER)
        if (createRecoveryCode) {
            recoveryCode = robot.createRecoveryCodeFromPrompt()
        } else {
            robot.dismissRecoveryPrompt()
        }
        robot.waitForChatsList()
        appUid = checkNotNull(FirebaseAuth.getInstance().currentUser).uid

        partner = HeadlessClient(context, PARTNER_APP)
        partner.signUp(PARTNER_UID, PARTNER)
        conversation = partner.startConversationWith(appUid, APP_USER, PARTNER)

        robot.openChat(PARTNER)
        robot.sendMessage(OLD_FROM_APP)
        partner.awaitText(conversation, OLD_FROM_APP)
        partner.send(conversation, OLD_FROM_PARTNER)
        robot.waitForMessage(OLD_FROM_PARTNER)

        val backedUp = awaitBlockStoreBackup()
        report("Block Store holds the key before the reinstall: $backedUp")
        if (clearBlockStore) {
            backup.delete(appUid)
            check(backup.load(appUid) == null) { "Block Store still holds the key" }
        }
        EmulatorBackend.saveFixture(
            JSONObject()
                .put(KEY_APP_UID, appUid)
                .put(KEY_CONVERSATION, conversation)
                .put(KEY_PARTNER_KEYS, partner.exportKeys())
                .put(KEY_RECOVERY_CODE, recoveryCode.orEmpty())
                .toString(),
        )
    }

    suspend fun afterReinstall() {
        val fixture = JSONObject(EmulatorBackend.loadFixture())
        appUid = fixture.getString(KEY_APP_UID)
        conversation = fixture.getString(KEY_CONVERSATION)
        recoveryCode = fixture.getString(KEY_RECOVERY_CODE).ifEmpty { null }
        partner = HeadlessClient(context, PARTNER_APP)
        partner.importKeys(fixture.getString(KEY_PARTNER_KEYS))
        partner.signIn(PARTNER_UID)
    }

    suspend fun assertEveryoneReads(appExpected: List<String>, partnerExpected: List<String> = appExpected) {
        val appRead = robot.readableMessages(appExpected)
        val partnerTexts = partner.readTexts(conversation)
        val partnerRead = partnerExpected.filter { it in partnerTexts }
        val stored = partner.storedMessages(conversation)
        val encrypted = stored.count { it.enc == 1 && it.text.isEmpty() }
        report(
            "partner read ${partnerRead.size}/${partnerExpected.size}, " +
                "app read ${appRead.size}/${appExpected.size}, " +
                "stored encrypted ${encrypted}/${stored.size}",
        )
        assertTrue(
            "The app can't read ${appExpected - appRead.toSet()}. " +
                "The partner can't read ${partnerExpected - partnerRead.toSet()}.",
            appRead.size == appExpected.size && partnerRead.size == partnerExpected.size,
        )
        assertEquals("A stored message isn't encrypted", stored.size, encrypted)
    }

    suspend fun blockStoreHasKey(): Boolean = backup.load(appUid) != null

    fun report(text: String) {
        val status = Bundle().apply { putString("stream", "$text\n") }
        InstrumentationRegistry.getInstrumentation().sendStatus(0, status)
    }

    private suspend fun awaitBlockStoreBackup(): Boolean {
        val deadline = SystemClock.elapsedRealtime() + BACKUP_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (backup.load(appUid) != null) return true
            SystemClock.sleep(BACKUP_POLL_MS)
        }
        return false
    }

    companion object {
        const val APP_USER = "E2E User"
        const val PARTNER = "E2E Partner"
        const val OLD_FROM_APP = "before the reinstall, from the app"
        const val OLD_FROM_PARTNER = "before the reinstall, from the partner"
        const val NEW_FROM_APP = "after the reinstall, from the app"
        const val NEW_FROM_PARTNER = "after the reinstall, from the partner"
        private const val PARTNER_UID = "e2e-partner"
        private const val PARTNER_APP = "partner"
        private const val BACKUP_TIMEOUT_MS = 10_000L
        private const val BACKUP_POLL_MS = 500L
        private const val KEY_APP_UID = "appUid"
        private const val KEY_CONVERSATION = "conversation"
        private const val KEY_PARTNER_KEYS = "partnerKeys"
        private const val KEY_RECOVERY_CODE = "recoveryCode"
    }
}
