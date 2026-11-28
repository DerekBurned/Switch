package com.example.messenger.e2e

import android.content.Context
import android.util.Base64
import com.example.messenger.data.crypto.E2eeMessageCodec
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.KeyWrapper
import com.example.messenger.data.crypto.ObxParticipantResolver
import com.example.messenger.data.crypto.PeerKeyRegistry
import com.example.messenger.data.crypto.PublishResult
import com.example.messenger.data.local.obx.MyObjectBox
import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxPeerKey
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.dto.message.RemoteMessageDto
import com.example.messenger.data.remote.firebase.FirestoreService
import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.Message
import com.example.messenger.domain.model.User
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.delay
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.File
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class HeadlessClient(context: Context, name: String) {

    private val app = FirebaseApp.initializeApp(context, FirebaseApp.getInstance().options, name)
    private val auth = FirebaseAuth.getInstance(app).apply {
        useEmulator(FirebaseEmulators.HOST, FirebaseEmulators.AUTH_PORT)
    }
    private val firestore = FirebaseFirestore.getInstance(app).apply {
        useEmulator(FirebaseEmulators.HOST, FirebaseEmulators.FIRESTORE_PORT)
    }
    private val directory = File(context.filesDir, "e2e/$name")
    private val store = MyObjectBox.builder().directory(File(directory, "objectbox")).build()
    private val keysDirectory = File(directory, "e2ee")
    private val keys = IdentityKeyStore(keysDirectory, PlainKeyWrapper)
    private val peers = PeerKeyRegistry(firestore, store.boxFor(ObxPeerKey::class.java))
    private val authService = FirebaseAuthService(auth)
    private val codec = E2eeMessageCodec(
        keys,
        peers,
        authService,
        ObxParticipantResolver(store.boxFor(ObxConversation::class.java), firestore),
    )
    private val service = FirestoreService(firestore, codec, authService)

    val uid: String
        get() = checkNotNull(auth.currentUser) { "not signed in" }.uid

    suspend fun signIn(uid: String) {
        auth.signInWithCustomToken("""{"uid":"$uid"}""").await()
    }

    suspend fun signUp(uid: String, username: String) {
        signIn(uid)
        service.createUserProfile(
            User(id = uid, username = username, usernameLower = username.lowercase()),
        ).getOrThrow()
        val published = peers.publishIfNeeded(uid, keys.create(uid))
        check(published == PublishResult.Published) { "key publish returned $published" }
    }

    suspend fun startConversationWith(otherUid: String, otherName: String, myName: String): String {
        val conversation = Conversation(
            id = service.newConversationId(),
            participantIds = listOf(uid, otherUid),
            participantNames = listOf(myName, otherName),
        )
        service.createConversation(conversation).await()
        return conversation.id
    }

    suspend fun send(conversationId: String, text: String) {
        val message = Message.Text(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId,
            senderId = uid,
            timestamp = System.currentTimeMillis(),
            text = text,
        )
        service.sendMessage(message, confirmWithin = CONFIRM_TIMEOUT).getOrThrow()
    }

    suspend fun readTexts(conversationId: String): List<String> =
        service.fetchRecentMessagesOnce(conversationId, limit = READ_LIMIT).getOrThrow()
            .filterIsInstance<Message.Text>()
            .map { it.text }

    suspend fun awaitText(conversationId: String, text: String) {
        withTimeout(AWAIT_TIMEOUT) {
            while (text !in readTexts(conversationId)) delay(AWAIT_POLL)
        }
    }

    suspend fun storedMessages(conversationId: String): List<RemoteMessageDto> =
        firestore.collection("conversations").document(conversationId)
            .collection("messages")
            .get().await()
            .toObjects(RemoteMessageDto::class.java)

    suspend fun publishedEpochs(uid: String): Set<Int> = peers.publishedKeysOnServer(uid).keys

    suspend fun cacheKeyOf(uid: String, epoch: Int) {
        checkNotNull(peers.peerKeyForEpoch(uid, epoch)) { "$uid has no key at epoch $epoch" }
    }

    fun exportKeys(): String {
        val files = JSONObject()
        keysDirectory.listFiles().orEmpty().forEach { file ->
            files.put(file.name, Base64.encodeToString(file.readBytes(), Base64.NO_WRAP))
        }
        return files.toString()
    }

    fun importKeys(exported: String) {
        keysDirectory.mkdirs()
        val files = JSONObject(exported)
        files.keys().forEach { name ->
            File(keysDirectory, name).writeBytes(Base64.decode(files.getString(name), Base64.NO_WRAP))
        }
    }

    private object PlainKeyWrapper : KeyWrapper {
        override fun wrap(plain: ByteArray): ByteArray = plain
        override fun unwrap(wrapped: ByteArray): ByteArray = wrapped
    }

    private companion object {
        const val READ_LIMIT = 100L
        val CONFIRM_TIMEOUT = 10.seconds
        val AWAIT_TIMEOUT = 20.seconds
        val AWAIT_POLL = 0.5.seconds
    }
}
