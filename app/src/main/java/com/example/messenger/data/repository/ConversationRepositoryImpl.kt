package com.example.messenger.data.repository

import android.util.Log
import com.example.messenger.data.local.obx.ObxConversation
import com.example.messenger.data.local.obx.ObxConversation_
import com.example.messenger.data.local.obx.ObxMessage
import com.example.messenger.data.local.obx.ObxMessage_
import com.example.messenger.data.local.obx.asFlow
import com.example.messenger.data.local.obx.mappers.toDomain
import com.example.messenger.data.local.obx.mappers.toObx
import com.example.messenger.data.local.obx.queryFlow
import com.example.messenger.data.remote.auth.FirebaseAuthService
import com.example.messenger.data.remote.firebase.FirestoreService
import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.Profile
import com.example.messenger.domain.repository.IConversationRepository
import com.example.messenger.util.resolveDisplayName
import com.google.android.gms.tasks.Task
import io.objectbox.Box
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import javax.inject.Inject

class ConversationRepositoryImpl @Inject constructor(
    private val firestoreService: FirestoreService,
    private val conversationBox: Box<ObxConversation>,
    private val messageBox: Box<ObxMessage>,
    private val authService: FirebaseAuthService,
) : IConversationRepository {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pending = MutableStateFlow<Map<String, PendingConversation>>(emptyMap())
    private val adopted = MutableStateFlow<Map<String, String>>(emptyMap())
    private val startMutex = Mutex()

    override fun getAllConversations(): Flow<List<Conversation>> = channelFlow {
        val remoteJob = launch {
            val userId = authService.getCurrentUserId()
            if (userId.isNullOrBlank()) {
                Log.w(TAG, "getAllConversations: no signed-in user; skipping remote listener")
                return@launch
            }
            try {
                firestoreService.getAllConversations(userId).collect { sync ->
                    sync.conversations.forEach { upsertRemote(it) }
                    if (!sync.fromCache && sync.removedIds.isNotEmpty()) {
                        prune(sync.removedIds)
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Remote conversation listener errored", e)
            }
        }
        val localJob = launch {
            conversationBox.query()
                .orderDesc(ObxConversation_.lastMessageTimestamp)
                .build()
                .asFlow()
                .map { rows -> rows.map { it.toDomain() } }
                .collect { send(it) }
        }
        awaitClose {
            remoteJob.cancel()
            localJob.cancel()
        }
    }

    override suspend fun getConversationById(conversationId: String): Result<Conversation?> {
        return try {
            Result.success(findByUid(conversationId)?.toDomain())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun getConversationsForProfile(profile: Profile): Result<List<Conversation>> {
        return try {
            Result.success(emptyList())
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun openConversation(participantIds: List<String>): Result<Conversation> {
        return try {
            Result.success(existingOrPending(participantIds).getOrElse { return Result.failure(it) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun restoreConversation(conversationId: String, participantIds: List<String>): Result<Unit> {
        return try {
            if (isKnown(conversationId)) return Result.success(Unit)
            val remote = firestoreService.fetchConversation(conversationId).getOrNull()
            if (remote != null) {
                upsertRemote(remote)
                return Result.success(Unit)
            }
            val draft = draftConversation(participantIds, conversationId).getOrElse { return Result.failure(it) }
            startMutex.withLock {
                if (!isKnown(conversationId)) {
                    pending.update { it + (conversationId to PendingConversation(draft)) }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun createConversation(participantIds: List<String>): Result<Conversation> {
        return try {
            val conversation = existingOrPending(participantIds).getOrElse { return Result.failure(it) }
            val id = startConversation(conversation.id, awaitServer = true).getOrElse { return Result.failure(it) }
            Result.success(
                if (id == conversation.id) conversation else findByUid(id)?.toDomain() ?: conversation.copy(id = id),
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun startConversation(conversationId: String, awaitServer: Boolean): Result<String> {
        return try {
            adopted.value[conversationId]?.let { return Result.success(it) }
            if (!isKnown(conversationId)) {
                val remote = firestoreService.fetchConversation(conversationId).getOrNull()
                    ?: return Result.failure(
                        IllegalStateException("Conversation $conversationId is not stored or opened"),
                    )
                upsertRemote(remote)
                return Result.success(conversationId)
            }
            pending.value[conversationId]?.takeIf { it.creation == null }?.let { draft ->
                adoptExisting(draft.conversation)?.let { return Result.success(it) }
            }
            val creation = startMutex.withLock {
                adopted.value[conversationId]?.let { return Result.success(it) }
                val entry = pending.value[conversationId] ?: return Result.success(conversationId)
                entry.creation ?: firestoreService.createConversation(entry.conversation).also { task ->
                    upsert(entry.conversation)
                    pending.update { it + (conversationId to entry.copy(creation = task)) }
                    scope.launch {
                        runCatching { task.await() }
                            .onSuccess { pending.update { it - conversationId } }
                            .onFailure { error ->
                                Log.w(TAG, "Creating conversation $conversationId failed", error)
                                pending.update { it + (conversationId to entry) }
                                conversationBox.query(ObxConversation_.uid.equal(conversationId)).build()
                                    .use { it.remove() }
                            }
                    }
                }
            }
            if (awaitServer) creation.await()
            Result.success(conversationId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun adoptExisting(draft: Conversation): String? {
        val me = authService.getCurrentUserId()?.takeIf { it.isNotBlank() } ?: return null
        val existing = firestoreService.findExistingConversation(draft.participantIds, me).getOrNull()
            ?.takeIf { it.id != draft.id }
            ?: return null
        return startMutex.withLock {
            val entry = pending.value[draft.id]
            if (entry == null || entry.creation != null) {
                adopted.value[draft.id]
            } else {
                upsertRemote(existing)
                pending.update { it - draft.id }
                adopted.update { it + (draft.id to existing.id) }
                existing.id
            }
        }
    }

    override fun observeAdoptedConversation(conversationId: String): Flow<String> =
        adopted.mapNotNull { it[conversationId] }.distinctUntilChanged()

    override fun observeConversationCreated(conversationId: String): Flow<Boolean> =
        combine(
            pending,
            queryFlow { conversationBox.query(ObxConversation_.uid.equal(conversationId)).build() },
        ) { drafts, rows -> conversationId !in drafts && rows.isNotEmpty() }
            .distinctUntilChanged()

    private fun isKnown(conversationId: String): Boolean =
        conversationId in pending.value || findByUid(conversationId) != null

    private suspend fun existingOrPending(participantIds: List<String>): Result<Conversation> {
        val currentUserId = authService.getCurrentUserId()
        if (currentUserId.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Cannot open conversation: no signed-in user"))
        }

        val existing = firestoreService
            .findExistingConversation(participantIds, currentUserId)
            .getOrElse { return Result.failure(it) }
        if (existing != null) {
            upsertRemote(existing)
            return Result.success(existing)
        }
        pendingFor(participantIds)?.let { return Result.success(it) }

        val draft = draftConversation(participantIds).getOrElse { return Result.failure(it) }
        return Result.success(
            startMutex.withLock {
                pendingFor(participantIds)
                    ?: draft.also { pending.update { it + (draft.id to PendingConversation(draft)) } }
            },
        )
    }

    private suspend fun draftConversation(
        participantIds: List<String>,
        conversationId: String? = null,
    ): Result<Conversation> {
        val names = mutableListOf<String>()
        val avatars = mutableListOf<String?>()
        for (id in participantIds) {
            val user = firestoreService.getUserProfile(id).getOrNull()
            if (user?.deleted == true) {
                return Result.failure(
                    IllegalStateException("Cannot start a conversation with a deleted account"),
                )
            }
            names.add(resolveDisplayName(user?.username, alias = null))
            avatars.add(user?.avatarUrl)
        }
        return Result.success(
            Conversation(
                id = conversationId ?: firestoreService.newConversationId(),
                participantIds = participantIds,
                participantNames = names,
                participantAvatars = avatars,
                lastMessage = null,
                lastMessageTimestamp = System.currentTimeMillis(),
            ),
        )
    }

    private fun pendingFor(participantIds: List<String>): Conversation? {
        val wanted = participantIds.toSet()
        return pending.value.values.firstOrNull { it.conversation.participantIds.toSet() == wanted }?.conversation
    }

    override suspend fun deleteConversation(conversationId: String): Result<Unit> {
        return try {
            conversationBox.query(ObxConversation_.uid.equal(conversationId)).build()
                .use { it.remove() }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteConversationForEveryone(conversationId: String): Result<Unit> {
        return try {
            firestoreService.deleteConversation(conversationId).getOrThrow()
            prune(listOf(conversationId))
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "deleteConversationForEveryone failed", e)
            Result.failure(e)
        }
    }

    override suspend fun clearConversationForMe(conversationId: String): Result<Unit> {
        return try {
            val userId = authService.getCurrentUserId()
            if (userId.isNullOrBlank()) {
                return Result.failure(IllegalStateException("Cannot clear conversation: no signed-in user"))
            }
            val local = findByUid(conversationId)
                ?: return Result.failure(IllegalStateException("Conversation not found: $conversationId"))
            val cutoff = maxOf(local.lastMessageTimestamp, local.latestMessageTimestamp)
            firestoreService.clearConversationForMe(conversationId, userId, cutoff).getOrThrow()
            prune(listOf(conversationId))
            Result.success(Unit)
        } catch (e: Exception) {
            Log.w(TAG, "clearConversationForMe failed", e)
            Result.failure(e)
        }
    }

    override suspend fun markConversationAsRead(conversationId: String): Result<Unit> {
        return try {
            val userId = authService.getCurrentUserId()
            findByUid(conversationId)?.let { conv ->
                conv.unreadCount = 0
                conversationBox.put(conv)
            }
            if (!userId.isNullOrBlank()) {
                messageBox.query(
                    ObxMessage_.conversationId.equal(conversationId)
                        .and(ObxMessage_.senderId.notEqual(userId))
                        .and(ObxMessage_.isRead.equal(false)),
                ).build().use { query ->
                    val unread = query.find()
                    if (unread.isNotEmpty()) {
                        unread.forEach { it.isRead = true }
                        messageBox.put(unread)
                    }
                }
                firestoreService.resetUnreadCount(conversationId, userId)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun markConversationAsUnread(conversationId: String): Result<Unit> {
        return try {
            val userId = authService.getCurrentUserId()
            if (!userId.isNullOrBlank()) {
                messageBox.query(
                    ObxMessage_.conversationId.equal(conversationId)
                        .and(ObxMessage_.senderId.notEqual(userId))
                        .and(ObxMessage_.deleted.equal(false)),
                ).build().use { query ->
                    val latest = query.find().maxByOrNull { it.timestamp }
                    if (latest != null && latest.isRead) {
                        latest.isRead = false
                        messageBox.put(latest)
                    }
                }
            }
            findByUid(conversationId)?.let { conv ->
                conv.unreadCount = maxOf(conv.unreadCount, 1)
                conversationBox.put(conv)
            }
            Result.success(Unit)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun observeRemoteConversations(): Flow<List<Conversation>> {
        val userId = authService.getCurrentUserId() ?: ""
        return firestoreService.getAllConversations(userId)
            .onEach { sync ->
                sync.conversations.forEach { upsertRemote(it) }
                if (!sync.fromCache && sync.removedIds.isNotEmpty()) prune(sync.removedIds)
            }
            .map { it.conversations }
    }

    override suspend fun syncConversations() {
        try {
            val userId = authService.getCurrentUserId()
            if (userId.isNullOrBlank()) {
                Log.w(TAG, "syncConversations: no signed-in user")
                return
            }
            val result = firestoreService.fetchAllConversationsOnce(userId)
            val remote = result.getOrNull()
            if (remote == null) {
                Log.w(TAG, "syncConversations: server fetch failed; skipping prune", result.exceptionOrNull())
                return
            }
            remote.forEach { upsertRemote(it) }
            val staleIds = ConversationReconciler.staleIds(
                local = conversationBox.all.map { it.uid }.toSet() - pending.value.keys,
                remote = RemoteConversations.Server(remote.map { it.id }.toSet()),
            )
            prune(staleIds)
        } catch (e: Exception) {
            Log.w(TAG, "Conversation sync failed (SyncWorker will retry)", e)
        }
    }

    private fun findByUid(uid: String): ObxConversation? =
        conversationBox.query(ObxConversation_.uid.equal(uid)).build().use { it.findFirst() }

    private fun localUnread(conversationId: String, me: String): Int {
        if (me.isBlank()) return 0
        return messageBox.query(
            ObxMessage_.conversationId.equal(conversationId)
                .and(ObxMessage_.senderId.notEqual(me))
                .and(ObxMessage_.isRead.equal(false))
                .and(ObxMessage_.deleted.equal(false)),
        ).build().use { it.count().toInt() }
    }

    private fun prune(conversationIds: Collection<String>) {
        if (conversationIds.isEmpty()) return
        for (id in conversationIds) {
            conversationBox.query(ObxConversation_.uid.equal(id)).build().use { it.remove() }
            messageBox.query(ObxMessage_.conversationId.equal(id)).build().use { it.remove() }
        }
        Log.d(TAG, "Pruned ${conversationIds.size} remote-deleted conversation(s)")
    }

    private fun upsertRemote(conversation: Conversation) {
        upsert(conversation)
        pending.update { drafts ->
            if (drafts[conversation.id]?.creation == null) drafts - conversation.id else drafts
        }
    }

    private fun upsert(conversation: Conversation) {
        val incoming = conversation.toObx()
        val currentUserId = authService.getCurrentUserId()
        val serverClearedAt = currentUserId?.let { conversation.clearedAt[it] } ?: 0L
        val me = currentUserId ?: ""
        val serverUnread = conversation.unreadCounts[me] ?: 0
        incoming.unreadCount = maxOf(serverUnread, localUnread(conversation.id, me))
        findByUid(conversation.id)?.let { existing ->
            incoming.boxId = existing.boxId
            incoming.latestMessageText = existing.latestMessageText
            incoming.latestMessageSenderId = existing.latestMessageSenderId
            incoming.latestMessageTimestamp = existing.latestMessageTimestamp
        }
        incoming.clearedAtForMe = serverClearedAt
        conversationBox.put(incoming)
    }

    private companion object {
        const val TAG = "ConversationRepo"
    }
}

private data class PendingConversation(
    val conversation: Conversation,
    val creation: Task<Void>? = null,
)
