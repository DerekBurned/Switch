package com.example.messenger.data.repository

import assertk.assertThat
import assertk.assertions.isEqualTo
import com.example.messenger.data.crypto.E2eeMessageCodec
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.ObxMessage_
import com.example.messenger.data.local.obx.mappers.toObx
import com.example.messenger.data.local.obx.queryFlow
import com.example.messenger.data.media.MediaCache
import com.example.messenger.data.media.MediaFileTransfer
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.MessageStatus
import com.example.messenger.domain.model.voicemessage.Clip
import com.example.messenger.domain.repository.IConversationRepository
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.ObjectBoxExtension
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.api.io.TempDir
import java.io.File

class ClipRepositoryImplTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    @JvmField
    @RegisterExtension
    val obx = ObjectBoxExtension()

    @TempDir
    lateinit var dir: File

    private val clip = Clip.Voice()
    private val conversations = mockk<IConversationRepository>()
    private val fileTransfer = mockk<MediaFileTransfer>()
    private val codec = mockk<E2eeMessageCodec> { coEvery { isEncryptable(any()) } returns false }
    private val mediaCache = mockk<MediaCache>(relaxed = true) { every { outboxFiles() } returns emptyList() }

    private val repository by lazy {
        ClipRepositoryImpl(
            messageBox = obx.box(),
            conversationBox = obx.box(),
            firestoreService = mockk(),
            manager = mockk(relaxed = true),
            fileTransfer = fileTransfer,
            mediaCache = mediaCache,
            authService = mockk(),
            codec = codec,
            conversationRepository = conversations,
        )
    }

    private fun seedFailedClip() {
        val outbox = File(dir, "m1.${clip.fileExtension}").apply { writeText("clip") }
        every { mediaCache.outboxFileFor("m1", clip.fileExtension) } returns outbox
        every { mediaCache.clipFileFor("m1", clip.fileExtension) } returns File(dir, "cached")
        obx.box<ObxMessage>().put(
            Message.Clip(
                id = "m1",
                conversationId = "c-new",
                senderId = "me",
                timestamp = System.currentTimeMillis(),
                status = MessageStatus.FAILED,
                clip = clip,
            ).toObx(),
        )
    }

    private suspend fun awaitFailed() {
        queryFlow { obx.box<ObxMessage>().query(ObxMessage_.uid.equal("m1")).build() }
            .first { it.single().status == MessageStatus.FAILED.name }
    }

    @Test
    fun `a retried clip whose conversation can't be created fails without uploading`() = runTest {
        seedFailedClip()
        val reached = CompletableDeferred<Unit>()
        coEvery { conversations.startConversation("c-new", true) } coAnswers {
            reached.complete(Unit)
            Result.failure(IllegalStateException("not created"))
        }

        repository.retry("m1")
        reached.await()
        awaitFailed()

        coVerify(exactly = 0) { fileTransfer.upload(any(), any(), any(), any()) }
    }

    @Test
    fun `a retried clip uploads only after its conversation is created`() = runTest {
        seedFailedClip()
        val uploading = CompletableDeferred<Unit>()
        coEvery { conversations.startConversation("c-new", true) } returns Result.success("c-new")
        coEvery { fileTransfer.upload(any(), any(), any(), any()) } coAnswers {
            uploading.complete(Unit)
            Result.failure(Exception("offline"))
        }

        repository.retry("m1")
        uploading.await()
        awaitFailed()

        coVerifyOrder {
            conversations.startConversation("c-new", true)
            fileTransfer.upload("m1", any(), "chatMedia/c-new/m1/clip.${clip.fileExtension}", false)
        }
    }

    @Test
    fun `a retried clip whose draft was adopted moves to the partner's conversation and uploads there`() = runTest {
        seedFailedClip()
        val uploading = CompletableDeferred<Unit>()
        coEvery { conversations.startConversation("c-new", true) } returns Result.success("c-partner")
        coEvery { fileTransfer.upload(any(), any(), any(), any()) } coAnswers {
            uploading.complete(Unit)
            Result.failure(Exception("offline"))
        }

        repository.retry("m1")
        uploading.await()
        awaitFailed()

        coVerify { fileTransfer.upload("m1", any(), "chatMedia/c-partner/m1/clip.${clip.fileExtension}", false) }
        assertThat(obx.box<ObxMessage>().all.single().conversationId).isEqualTo("c-partner")
    }
}
