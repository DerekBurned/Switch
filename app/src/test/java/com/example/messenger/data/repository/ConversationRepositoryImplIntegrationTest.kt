package com.example.messenger.data.repository

import app.cash.turbine.test
import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.containsExactlyInAnyOrder
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.mappers.toObx
import com.example.messenger.data.local.obx.queryFlow
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.firebase.FirestoreService
import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.User
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.ObjectBoxExtension
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class ConversationRepositoryImplIntegrationTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    @JvmField
    @RegisterExtension
    val obx = ObjectBoxExtension()

    private val firestore = mockk<FirestoreService>()
    private val auth = mockk<FirebaseAuthService> { every { getCurrentUserId() } returns "me" }

    private val repository by lazy {
        ConversationRepositoryImpl(
            firestoreService = firestore,
            conversationBox = obx.box(),
            messageBox = obx.box(),
            authService = auth,
        )
    }

    private fun seedConversation(
        id: String,
        lastMessageTimestamp: Long = 0,
        unreadCount: Int = 0,
        latestMessageTimestamp: Long = 0,
    ) {
        obx.box<ObxConversation>().put(
            Conversation(
                id = id,
                participantIds = listOf("me", "bob"),
                lastMessageTimestamp = lastMessageTimestamp,
                unreadCount = unreadCount,
            ).toObx().apply { this.latestMessageTimestamp = latestMessageTimestamp },
        )
    }

    private fun seedMessage(
        id: String,
        conversationId: String = "c1",
        senderId: String = "bob",
        timestamp: Long = 1,
        isRead: Boolean = false,
    ) {
        obx.box<ObxMessage>().put(
            ObxMessage(
                uid = id,
                conversationId = conversationId,
                senderId = senderId,
                timestamp = timestamp,
                isRead = isRead,
            ),
        )
    }

    private fun message(id: String): ObxMessage = obx.box<ObxMessage>().all.single { it.uid == id }

    private fun conversation(id: String): ObxConversation =
        obx.box<ObxConversation>().all.single { it.uid == id }

    private fun conversationIds(): List<String> = obx.box<ObxConversation>().all.map { it.uid }

    private fun messageIds(): List<String> = obx.box<ObxMessage>().all.map { it.uid }

    @Test
    fun `marking read zeroes unread and marks only partner messages read`() = runTest {
        seedConversation("c1", unreadCount = 3)
        seedMessage("m1", senderId = "bob")
        seedMessage("m2", senderId = "me")
        seedMessage("m3", conversationId = "c2", senderId = "bob")
        coEvery { firestore.resetUnreadCount("c1", "me") } returns Result.success(Unit)

        val result = repository.markConversationAsRead("c1")

        assertThat(result.isSuccess).isTrue()
        assertThat(conversation("c1").unreadCount).isEqualTo(0)
        assertThat(message("m1").isRead).isTrue()
        assertThat(message("m2").isRead).isFalse()
        assertThat(message("m3").isRead).isFalse()
        coVerify { firestore.resetUnreadCount("c1", "me") }
    }

    @Test
    fun `marking unread flips only the latest partner message and sets unread to at least 1`() = runTest {
        seedConversation("c1", unreadCount = 0)
        seedMessage("m1", senderId = "bob", timestamp = 1, isRead = true)
        seedMessage("m2", senderId = "bob", timestamp = 2, isRead = true)
        seedMessage("m3", senderId = "me", timestamp = 3, isRead = true)

        repository.markConversationAsUnread("c1")

        assertThat(message("m1").isRead).isTrue()
        assertThat(message("m2").isRead).isFalse()
        assertThat(message("m3").isRead).isTrue()
        assertThat(conversation("c1").unreadCount).isEqualTo(1)
    }

    @Test
    fun `sync prunes conversations the server no longer has, with their messages`() = runTest {
        seedConversation("c1")
        seedConversation("c2")
        seedMessage("m1", conversationId = "c1")
        seedMessage("m2", conversationId = "c2")
        coEvery { firestore.fetchAllConversationsOnce("me") } returns Result.success(
            listOf(Conversation(id = "c1", participantIds = listOf("me", "bob"))),
        )

        repository.syncConversations()

        assertThat(conversationIds()).containsExactly("c1")
        assertThat(messageIds()).containsExactly("m1")
    }

    @Test
    fun `sync keeps everything when the server fetch fails`() = runTest {
        seedConversation("c1")
        seedConversation("c2")
        coEvery { firestore.fetchAllConversationsOnce("me") } returns Result.failure(Exception("offline"))

        repository.syncConversations()

        assertThat(conversationIds()).containsExactlyInAnyOrder("c1", "c2")
    }

    @Test
    fun `creating reuses an existing remote conversation`() = runTest {
        coEvery { firestore.findExistingConversation(listOf("bob"), "me") } returns Result.success(
            Conversation(id = "c9", participantIds = listOf("me", "bob")),
        )

        val result = repository.createConversation(listOf("bob"))

        assertThat(result.getOrNull()?.id).isEqualTo("c9")
        assertThat(conversationIds()).containsExactly("c9")
        coVerify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `creating with a deleted account fails and stores nothing`() = runTest {
        coEvery { firestore.findExistingConversation(listOf("bob"), "me") } returns Result.success(null)
        coEvery { firestore.getUserProfile("bob") } returns Result.success(User(id = "bob", deleted = true))

        val result = repository.createConversation(listOf("bob"))

        assertThat(result.isFailure).isTrue()
        assertThat(conversationIds()).isEmpty()
        coVerify(exactly = 0) { firestore.createConversation(any()) }
    }

    private fun noConversationWithBob(newId: String = "c-new") {
        coEvery { firestore.findExistingConversation(any(), "me") } returns Result.success(null)
        coEvery { firestore.getUserProfile(any()) } returns Result.success(User(id = "bob", username = "Bob"))
        every { firestore.newConversationId() } returns newId
        every { firestore.createConversation(any()) } returns Tasks.forResult(null)
    }

    @Test
    fun `opening a chat with no conversation writes nothing remotely or locally`() = runTest {
        noConversationWithBob()

        val opened = repository.openConversation(listOf("me", "bob")).getOrThrow()

        assertThat(opened.id).isEqualTo("c-new")
        assertThat(opened.participantIds).containsExactly("me", "bob")
        assertThat(conversationIds()).isEmpty()
        assertThat(repository.observeConversationCreated("c-new").first()).isFalse()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `opening the same chat again reuses its draft`() = runTest {
        noConversationWithBob()

        val first = repository.openConversation(listOf("me", "bob")).getOrThrow()
        every { firestore.newConversationId() } returns "c-other"
        val second = repository.openConversation(listOf("bob", "me")).getOrThrow()

        assertThat(second.id).isEqualTo(first.id)
    }

    @Test
    fun `starting an opened chat creates it remotely once and stores it locally`() = runTest {
        noConversationWithBob()
        repository.openConversation(listOf("me", "bob"))

        repository.startConversation("c-new")
        repository.startConversation("c-new", awaitServer = true)

        verify(exactly = 1) {
            firestore.createConversation(match { it.id == "c-new" && it.participantIds == listOf("me", "bob") })
        }
        assertThat(conversationIds()).containsExactly("c-new")
        assertThat(repository.observeConversationCreated("c-new").first { it }).isTrue()
    }

    @Test
    fun `starting a draft adopts the conversation the partner created since it was opened`() = runTest {
        noConversationWithBob()
        repository.openConversation(listOf("me", "bob"))
        coEvery { firestore.findExistingConversation(any(), "me") } returns Result.success(
            Conversation(id = "c-partner", participantIds = listOf("bob", "me")),
        )

        val first = repository.startConversation("c-new").getOrThrow()
        val again = repository.startConversation("c-new", awaitServer = true).getOrThrow()

        assertThat(first).isEqualTo("c-partner")
        assertThat(again).isEqualTo("c-partner")
        assertThat(conversationIds()).containsExactly("c-partner")
        assertThat(repository.observeAdoptedConversation("c-new").first()).isEqualTo("c-partner")
        verify(exactly = 0) { firestore.createConversation(any()) }
        coVerify(exactly = 2) { firestore.findExistingConversation(any(), "me") }
    }

    @Test
    fun `a draft still gets created when the lookup at its first start fails`() = runTest {
        noConversationWithBob()
        repository.openConversation(listOf("me", "bob"))
        coEvery { firestore.findExistingConversation(any(), "me") } returns Result.failure(Exception("offline"))

        val id = repository.startConversation("c-new").getOrThrow()

        assertThat(id).isEqualTo("c-new")
        verify(exactly = 1) { firestore.createConversation(match { it.id == "c-new" }) }
        assertThat(conversationIds()).containsExactly("c-new")
    }

    @Test
    fun `a draft whose creation already started isn't looked up again`() = runTest {
        noConversationWithBob()
        every { firestore.createConversation(any()) } returns TaskCompletionSource<Void>().task
        repository.openConversation(listOf("me", "bob"))
        repository.startConversation("c-new")

        val id = repository.startConversation("c-new").getOrThrow()

        assertThat(id).isEqualTo("c-new")
        coVerify(exactly = 2) { firestore.findExistingConversation(any(), "me") }
        verify(exactly = 1) { firestore.createConversation(any()) }
    }

    @Test
    fun `a call to someone with an opened chat creates that chat's conversation`() = runTest {
        noConversationWithBob()
        repository.openConversation(listOf("me", "bob"))

        val created = repository.createConversation(listOf("bob", "me")).getOrThrow()

        assertThat(created.id).isEqualTo("c-new")
        verify(exactly = 1) { firestore.createConversation(match { it.id == "c-new" }) }
        assertThat(conversationIds()).containsExactly("c-new")
    }

    @Test
    fun `a call to someone with no conversation creates one`() = runTest {
        noConversationWithBob(newId = "c-call")

        val created = repository.createConversation(listOf("me", "bob")).getOrThrow()

        assertThat(created.id).isEqualTo("c-call")
        verify(exactly = 1) { firestore.createConversation(match { it.id == "c-call" }) }
        assertThat(conversationIds()).containsExactly("c-call")
    }

    @Test
    fun `sync doesn't bring back a chat that was opened and left`() = runTest {
        noConversationWithBob()
        repository.openConversation(listOf("me", "bob"))
        coEvery { firestore.fetchAllConversationsOnce("me") } returns Result.success(emptyList())

        repository.syncConversations()

        assertThat(conversationIds()).isEmpty()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `sync keeps a started conversation that hasn't reached the server yet`() = runTest {
        noConversationWithBob()
        every { firestore.createConversation(any()) } returns TaskCompletionSource<Void>().task
        repository.openConversation(listOf("me", "bob"))
        repository.startConversation("c-new")
        coEvery { firestore.fetchAllConversationsOnce("me") } returns Result.success(emptyList())

        repository.syncConversations()

        assertThat(conversationIds()).containsExactly("c-new")
        assertThat(repository.observeConversationCreated("c-new").first()).isFalse()
    }

    @Test
    fun `an id that is neither stored, opened nor on the server is not created and can't be started`() = runTest {
        coEvery { firestore.fetchConversation("c-restored") } returns Result.failure(Exception("denied"))

        val result = repository.startConversation("c-restored")

        assertThat(result.isFailure).isTrue()
        assertThat(repository.observeConversationCreated("c-restored").first()).isFalse()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `starting an id only the server has stores it and creates nothing`() = runTest {
        coEvery { firestore.fetchConversation("c-partner") } returns Result.success(
            Conversation(id = "c-partner", participantIds = listOf("bob", "me")),
        )

        val result = repository.startConversation("c-partner")

        assertThat(result.isSuccess).isTrue()
        assertThat(conversationIds()).containsExactly("c-partner")
        assertThat(repository.observeConversationCreated("c-partner").first()).isTrue()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `a stored conversation counts as created and starting it writes nothing`() = runTest {
        seedConversation("c1")

        val result = repository.startConversation("c1")

        assertThat(result.isSuccess).isTrue()
        assertThat(repository.observeConversationCreated("c1").first()).isTrue()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `restoring a draft from its route keeps its id until the first start creates it`() = runTest {
        noConversationWithBob()
        coEvery { firestore.fetchConversation("c-restored") } returns Result.failure(Exception("denied"))

        repository.restoreConversation("c-restored", listOf("me", "bob"))

        assertThat(conversationIds()).isEmpty()
        assertThat(repository.observeConversationCreated("c-restored").first()).isFalse()
        verify(exactly = 0) { firestore.createConversation(any()) }

        repository.startConversation("c-restored")

        verify(exactly = 1) {
            firestore.createConversation(match { it.id == "c-restored" && it.participantIds == listOf("me", "bob") })
        }
        assertThat(repository.observeConversationCreated("c-restored").first { it }).isTrue()
    }

    @Test
    fun `restoring a chat the server already has stores it instead of drafting over it`() = runTest {
        noConversationWithBob()
        coEvery { firestore.fetchConversation("c-partner") } returns Result.success(
            Conversation(id = "c-partner", participantIds = listOf("bob", "me")),
        )

        repository.restoreConversation("c-partner", listOf("me", "bob"))
        repository.startConversation("c-partner")

        assertThat(conversationIds()).containsExactly("c-partner")
        assertThat(repository.observeConversationCreated("c-partner").first()).isTrue()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `restoring a stored conversation doesn't ask the server`() = runTest {
        seedConversation("c1")

        val result = repository.restoreConversation("c1", listOf("me", "bob"))

        assertThat(result.isSuccess).isTrue()
        coVerify(exactly = 0) { firestore.fetchConversation(any()) }
    }

    @Test
    fun `a server copy replaces a draft with the same id that hasn't started`() = runTest {
        noConversationWithBob()
        coEvery { firestore.fetchConversation("c-restored") } returns Result.failure(Exception("offline"))
        repository.restoreConversation("c-restored", listOf("me", "bob"))
        coEvery { firestore.fetchAllConversationsOnce("me") } returns Result.success(
            listOf(Conversation(id = "c-restored", participantIds = listOf("bob", "me"))),
        )

        repository.syncConversations()
        repository.startConversation("c-restored")

        assertThat(repository.observeConversationCreated("c-restored").first()).isTrue()
        verify(exactly = 0) { firestore.createConversation(any()) }
    }

    @Test
    fun `a create the server refuses keeps the draft, and the next start tries again`() = runTest {
        noConversationWithBob()
        every { firestore.createConversation(any()) } returnsMany listOf(
            Tasks.forException<Void>(Exception("denied")),
            Tasks.forResult<Void>(null),
        )
        repository.openConversation(listOf("me", "bob"))

        val refused = repository.startConversation("c-new", awaitServer = true)
        queryFlow { obx.box<ObxConversation>().query().build() }.first { it.isEmpty() }

        assertThat(refused.isFailure).isTrue()
        assertThat(repository.observeConversationCreated("c-new").first()).isFalse()

        val retried = repository.startConversation("c-new", awaitServer = true)

        assertThat(retried.isSuccess).isTrue()
        verify(exactly = 2) { firestore.createConversation(match { it.id == "c-new" }) }
        assertThat(conversationIds()).containsExactly("c-new")
        assertThat(repository.observeConversationCreated("c-new").first { it }).isTrue()
    }

    @Test
    fun `clearing for me sends the latest timestamp as cutoff and prunes locally`() = runTest {
        seedConversation("c1", lastMessageTimestamp = 10, latestMessageTimestamp = 20)
        seedMessage("m1", conversationId = "c1")
        coEvery { firestore.clearConversationForMe("c1", "me", 20) } returns Result.success(Unit)

        val result = repository.clearConversationForMe("c1")

        assertThat(result.isSuccess).isTrue()
        assertThat(conversationIds()).isEmpty()
        assertThat(messageIds()).isEmpty()
        coVerify { firestore.clearConversationForMe("c1", "me", 20) }
    }

    @Test
    fun `getAllConversations emits local rows newest first`() = runTest {
        every { auth.getCurrentUserId() } returns null
        seedConversation("c1", lastMessageTimestamp = 1)
        seedConversation("c2", lastMessageTimestamp = 2)

        repository.getAllConversations().test {
            assertThat(awaitItem().map { it.id }).containsExactly("c2", "c1")
            cancelAndIgnoreRemainingEvents()
        }
    }
}
