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
import com.example.messenger.domain.model.MediaItem
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.MessageStatus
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
import java.io.File

class MediaRepositoryImplTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    @JvmField
    @RegisterExtension
    val obx = ObjectBoxExtension()

    private val conversations = mockk<IConversationRepository>()
    private val fileTransfer = mockk<MediaFileTransfer>()
    private val mediaCache = mockk<MediaCache> { every { fileFor(any(), any()) } returns File("photo.jpg") }
    private val codec = mockk<E2eeMessageCodec> { coEvery { isEncryptable(any()) } returns false }

    private val repository by lazy {
        MediaRepositoryImpl(
            context = mockk(),
            messageBox = obx.box(),
            conversationBox = obx.box(),
            syncQueueBox = obx.box(),
            firestoreService = mockk(),
            manager = mockk(relaxed = true),
            mediaCache = mediaCache,
            fileTransfer = fileTransfer,
            mediaMetadata = mockk(),
            authService = mockk(),
            codec = codec,
            conversationRepository = conversations,
        )
    }

    private fun seedFailedPhoto() {
        obx.box<ObxMessage>().put(
            Message.Media(
                id = "m1",
                conversationId = "c-new",
                senderId = "me",
                status = MessageStatus.FAILED,
                items = listOf(MediaItem(id = "i1", kind = MediaItem.IMAGE)),
            ).toObx(),
        )
    }

    private suspend fun awaitFailed() {
        queryFlow { obx.box<ObxMessage>().query(ObxMessage_.uid.equal("m1")).build() }
            .first { it.single().status == MessageStatus.FAILED.name }
    }

    @Test
    fun `a retried photo whose conversation can't be created fails without uploading`() = runTest {
        seedFailedPhoto()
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
    fun `a retried photo uploads only after its conversation is created`() = runTest {
        seedFailedPhoto()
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
            fileTransfer.upload("i1", any(), "chatMedia/c-new/m1/i1.jpg", false)
        }
    }

    @Test
    fun `a retried photo whose draft was adopted moves to the partner's conversation and uploads there`() = runTest {
        seedFailedPhoto()
        val uploading = CompletableDeferred<Unit>()
        coEvery { conversations.startConversation("c-new", true) } returns Result.success("c-partner")
        coEvery { fileTransfer.upload(any(), any(), any(), any()) } coAnswers {
            uploading.complete(Unit)
            Result.failure(Exception("offline"))
        }

        repository.retry("m1")
        uploading.await()
        awaitFailed()

        coVerify { fileTransfer.upload("i1", any(), "chatMedia/c-partner/m1/i1.jpg", false) }
        assertThat(obx.box<ObxMessage>().all.single().conversationId).isEqualTo("c-partner")
    }
}
