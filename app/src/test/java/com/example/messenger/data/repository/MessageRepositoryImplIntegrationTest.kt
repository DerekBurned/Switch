package com.example.messenger.data.repository

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isTrue
import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.ObxSyncQueueItem
import com.example.messenger.data.local.obx.mappers.toObx
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.firebase.FirestoreService
import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.MediaItem
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.MessageStatus
import com.example.messenger.domain.model.User
import com.example.messenger.domain.model.sync.SyncAction
import com.example.messenger.domain.model.sync.SyncEntityType
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.ObjectBoxExtension
import com.example.messenger.testutil.fakes.FakeUserRepository
import com.google.android.gms.tasks.Tasks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class MessageRepositoryImplIntegrationTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    @JvmField
    @RegisterExtension
    val obx = ObjectBoxExtension()

    private val firestore = mockk<FirestoreService>()
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "me" }

    private val conversations by lazy {
        ConversationRepositoryImpl(
            firestoreService = firestore,
            conversationBox = obx.box(),
            messageBox = obx.box(),
            authService = auth,
        )
    }

    private val repository by lazy {
        MessageRepositoryImpl(
            messageBox = obx.box(),
            conversationBox = obx.box(),
            syncQueueBox = obx.box(),
            firestoreService = firestore,
            authService = auth,
            conversationRepository = conversations,
        )
    }

    private val sync by lazy {
        SyncRepositoryImpl(
            syncQueueBox = obx.box(),
            messageBox = obx.box(),
            firestoreService = firestore,
            conversationRepository = conversations,
            userRepository = FakeUserRepository(),
        )
    }

    private suspend fun openChatWithBob(): Conversation {
        coEvery { firestore.findExistingConversation(listOf("me", "bob"), "me") } returns Result.success(null)
        coEvery { firestore.getUserProfile(any()) } returns Result.success(User(id = "bob", username = "Bob"))
        every { firestore.newConversationId() } returns "c-new"
        every { firestore.createConversation(any()) } returns Tasks.forResult(null)
        return conversations.openConversation(listOf("me", "bob")).getOrThrow()
    }

    private fun seedConversation(clearedAtForMe: Long = 0) {
        obx.box<ObxConversation>().put(
            Conversation(id = "c1", participantIds = listOf("me", "bob")).toObx()
                .apply { this.clearedAtForMe = clearedAtForMe },
        )
    }

    private fun text(
        id: String,
        senderId: String = "me",
        timestamp: Long = 1,
        body: String = "hi",
    ) = Message.Text(
        id = id,
        conversationId = "c1",
        senderId = senderId,
        timestamp = timestamp,
        status = MessageStatus.SENDING,
        text = body,
    )

    private fun storedRow(id: String): ObxMessage = obx.box<ObxMessage>().all.single { it.uid == id }

    private fun conversationRow(): ObxConversation = obx.box<ObxConversation>().all.single()

    @Test
    fun `sent message is stored and appears in the conversation stream`() = runTest {
        seedConversation()
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)

        repository.sendMessage(text("m1"))

        repository.getMessagesStream("c1").test {
            val messages = awaitItem()
            assertThat(messages.map { it.id }).containsExactly("m1")
            assertThat(messages.single().status).isEqualTo(MessageStatus.SENDING)
            cancelAndIgnoreRemainingEvents()
        }
        coVerify { firestore.sendMessage(match { it.id == "m1" && it.status == MessageStatus.SENT }, any()) }
    }

    @Test
    fun `the first message in an opened chat creates the conversation before it is sent`() = runTest {
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)
        val chat = openChatWithBob()

        repository.sendMessage(
            Message.Text(id = "m1", conversationId = chat.id, senderId = "me", text = "hi", timestamp = 5),
        )

        coVerifyOrder {
            firestore.createConversation(match { it.id == "c-new" && it.participantIds == listOf("me", "bob") })
            firestore.sendMessage(match { it.id == "m1" }, any())
        }
        val stored = obx.box<ObxConversation>().all.single()
        assertThat(stored.uid).isEqualTo("c-new")
        assertThat(stored.lastMessage).isEqualTo("hi")
    }

    @Test
    fun `the first message in a chat the partner started meanwhile goes to the partner's conversation`() = runTest {
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)
        val chat = openChatWithBob()
        coEvery { firestore.findExistingConversation(listOf("me", "bob"), "me") } returns Result.success(
            Conversation(id = "c-partner", participantIds = listOf("bob", "me")),
        )

        repository.sendMessage(Message.Text(id = "m1", conversationId = chat.id, senderId = "me", text = "hi"))

        coVerify { firestore.sendMessage(match { it.id == "m1" && it.conversationId == "c-partner" }, any()) }
        verify(exactly = 0) { firestore.createConversation(any()) }
        assertThat(storedRow("m1").conversationId).isEqualTo("c-partner")
        val stored = obx.box<ObxConversation>().all.single()
        assertThat(stored.uid).isEqualTo("c-partner")
        assertThat(stored.lastMessage).isEqualTo("hi")
    }

    @Test
    fun `two messages from a new chat create the conversation only once`() = runTest {
        coEvery { firestore.sendMessage(any(), any()) } returns Result.failure(Exception("offline"))
        val chat = openChatWithBob()

        repository.sendMessage(Message.Text(id = "m1", conversationId = chat.id, senderId = "me", text = "hi"))
        repository.sendMessage(Message.Text(id = "m2", conversationId = chat.id, senderId = "me", text = "again"))

        verify(exactly = 1) { firestore.createConversation(any()) }
        assertThat(obx.box<ObxConversation>().all.map { it.uid }).containsExactly("c-new")
        assertThat(obx.box<ObxMessage>().all.map { it.uid }).containsExactly("m1", "m2")
    }

    @Test
    fun `a failed first message resent by sync is delivered with one conversation and no duplicate`() = runTest {
        coEvery { firestore.sendMessage(any(), any()) } returnsMany listOf(
            Result.failure(Exception("offline")),
            Result.success(Unit),
        )
        val chat = openChatWithBob()

        repository.sendMessage(Message.Text(id = "m1", conversationId = chat.id, senderId = "me", text = "hi"))
        assertThat(storedRow("m1").status).isEqualTo(MessageStatus.FAILED.name)

        sync.processSyncQueue()

        verify(exactly = 1) { firestore.createConversation(any()) }
        coVerify(exactly = 2) { firestore.sendMessage(match { it.id == "m1" }, any()) }
        assertThat(obx.box<ObxMessage>().all.map { it.uid }).containsExactly("m1")
        assertThat(storedRow("m1").status).isEqualTo(MessageStatus.SENT.name)
        assertThat(obx.box<ObxSyncQueueItem>().all).isEmpty()
    }

    @Test
    fun `a message to a conversation that is neither stored, opened nor on the server fails and is queued`() = runTest {
        coEvery { firestore.fetchConversation("c1") } returns Result.failure(Exception("denied"))

        val result = repository.sendMessage(text("m1"))

        assertThat(result.isFailure).isTrue()
        assertThat(storedRow("m1").status).isEqualTo(MessageStatus.FAILED.name)
        assertThat(obx.box<ObxSyncQueueItem>().all.single().entityId).isEqualTo("m1")
        coVerify(exactly = 0) { firestore.sendMessage(any(), any()) }
    }

    @Test
    fun `a reply to a conversation only the server has is sent without creating one`() = runTest {
        coEvery { firestore.fetchConversation("c1") } returns Result.success(
            Conversation(id = "c1", participantIds = listOf("bob", "me")),
        )
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)

        repository.sendMessage(text("m1"))

        coVerify { firestore.sendMessage(match { it.id == "m1" }, any()) }
        verify(exactly = 0) { firestore.createConversation(any()) }
        assertThat(conversationRow().uid).isEqualTo("c1")
    }

    @Test
    fun `a first message after restoring a draft creates the conversation under the same id`() = runTest {
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)
        coEvery { firestore.fetchConversation("c1") } returns Result.failure(Exception("denied"))
        coEvery { firestore.findExistingConversation(any(), "me") } returns Result.success(null)
        coEvery { firestore.getUserProfile(any()) } returns Result.success(User(id = "bob", username = "Bob"))
        every { firestore.createConversation(any()) } returns Tasks.forResult(null)

        conversations.restoreConversation("c1", listOf("me", "bob"))
        repository.sendMessage(text("m1"))

        coVerifyOrder {
            firestore.createConversation(match { it.id == "c1" && it.participantIds == listOf("me", "bob") })
            firestore.sendMessage(match { it.id == "m1" && it.conversationId == "c1" }, any())
        }
    }

    @Test
    fun `failed send marks the message FAILED and queues a SEND retry`() = runTest {
        seedConversation()
        coEvery { firestore.sendMessage(any(), any()) } returns Result.failure(Exception("offline"))

        val result = repository.sendMessage(text("m1"))

        assertThat(result.isSuccess).isTrue()
        assertThat(storedRow("m1").status).isEqualTo("FAILED")
        val queued = obx.box<ObxSyncQueueItem>().all.single()
        assertThat(queued.entityId).isEqualTo("m1")
        assertThat(queued.entityType).isEqualTo(SyncEntityType.MESSAGE)
        assertThat(queued.action).isEqualTo(SyncAction.SEND)
    }

    @Test
    fun `sending updates the conversation preview`() = runTest {
        seedConversation()
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)

        repository.sendMessage(text("m1", timestamp = 42, body = "hello"))

        val conversation = conversationRow()
        assertThat(conversation.lastMessage).isEqualTo("hello")
        assertThat(conversation.latestMessageText).isEqualTo("hello")
        assertThat(conversation.lastMessageSenderId).isEqualTo("me")
        assertThat(conversation.lastMessageTimestamp).isEqualTo(42L)
    }

    @Test
    fun `three photos without a caption preview as 3 photos`() = runTest {
        seedConversation()
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)
        val media = Message.Media(
            id = "m2",
            conversationId = "c1",
            senderId = "me",
            items = List(3) { MediaItem(id = "i$it", kind = MediaItem.IMAGE) },
        )

        repository.sendMessage(media)

        assertThat(conversationRow().lastMessage).isEqualTo("3 photos")
    }

    @Test
    fun `a photo and a video without a caption preview as 2 media`() = runTest {
        seedConversation()
        coEvery { firestore.sendMessage(any(), any()) } returns Result.success(Unit)
        val media = Message.Media(
            id = "m3",
            conversationId = "c1",
            senderId = "me",
            items = listOf(
                MediaItem(id = "i1", kind = MediaItem.IMAGE),
                MediaItem(id = "i2", kind = MediaItem.VIDEO),
            ),
        )

        repository.sendMessage(media)

        assertThat(conversationRow().lastMessage).isEqualTo("2 media")
    }

    @Test
    fun `deleting someone else's message for everyone is refused and keeps it`() = runTest {
        val incoming = text("m1", senderId = "bob")
        repository.persistIncomingMessage(incoming)

        val result = repository.deleteMessageForEveryone(incoming)

        assertThat(result.exceptionOrNull()).isNotNull().isInstanceOf(SecurityException::class)
        assertThat(storedRow("m1").deleted).isFalse()
        coVerify(exactly = 0) { firestore.deleteMessage(any()) }
    }

    @Test
    fun `deleting for me hides the message even when Firestore fails`() = runTest {
        val incoming = text("m1", senderId = "bob")
        repository.persistIncomingMessage(incoming)
        coEvery { firestore.deleteMessageForMe(any()) } returns Result.failure(Exception("offline"))

        val result = repository.deleteMessageForMe(incoming)

        assertThat(result.isSuccess).isTrue()
        assertThat(repository.getMessagesStream("c1").first()).isEmpty()
        val queued = obx.box<ObxSyncQueueItem>().all.single()
        assertThat(queued.entityId).isEqualTo("m1")
        assertThat(queued.action).isEqualTo(SyncAction.DELETE_FOR_ME)
    }

    @Test
    fun `incoming duplicate is stored once`() = runTest {
        repository.persistIncomingMessage(text("m1", senderId = "bob"))
        repository.persistIncomingMessage(text("m1", senderId = "bob", body = "edited"))

        assertThat(obx.box<ObxMessage>().count()).isEqualTo(1L)
        assertThat(storedRow("m1").text).isEqualTo("hi")
    }

    @Test
    fun `re-fetched history keeps local read, deleted and played flags`() = runTest {
        obx.box<ObxMessage>().put(
            ObxMessage(
                uid = "m1",
                conversationId = "c1",
                senderId = "bob",
                text = "old",
                status = MessageStatus.READ.name,
                isRead = true,
                deleted = true,
                clipPlayed = true,
            ),
        )
        coEvery { firestore.fetchRecentMessagesOnce("c1", 30, 0) } returns Result.success(
            listOf(
                Message.Text(
                    id = "m1",
                    conversationId = "c1",
                    senderId = "bob",
                    status = MessageStatus.SENT,
                    text = "new",
                ),
            ),
        )

        val result = repository.backfillRecentMessages("c1")

        assertThat(result).isEqualTo(Result.success(1))
        assertThat(obx.box<ObxMessage>().count()).isEqualTo(1L)
        val row = storedRow("m1")
        assertThat(row.text).isEqualTo("new")
        assertThat(row.isRead).isTrue()
        assertThat(row.deleted).isTrue()
        assertThat(row.clipPlayed).isTrue()
        assertThat(row.status).isEqualTo(MessageStatus.READ.name)
    }

    @Test
    fun `loading older messages passes the clear-for-me cutoff`() = runTest {
        seedConversation(clearedAtForMe = 500)
        repository.persistIncomingMessage(text("m1", senderId = "bob", timestamp = 600))
        coEvery { firestore.fetchOlderMessages("c1", "m1", 100, 500) } returns Result.success(emptyList())

        val result = repository.loadOlderMessages("c1")

        assertThat(result).isEqualTo(Result.success(0))
        coVerify { firestore.fetchOlderMessages("c1", "m1", 100, 500) }
    }

    @Test
    fun `loading older with no local messages returns zero without calling Firestore`() = runTest {
        val result = repository.loadOlderMessages("c1")

        assertThat(result).isEqualTo(Result.success(0))
        coVerify(exactly = 0) { firestore.fetchOlderMessages(any(), any(), any(), any()) }
    }
}
