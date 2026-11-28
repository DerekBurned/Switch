package com.example.messenger.testutil.fakes

import com.example.messenger.domain.model.Conversation
import com.example.messenger.domain.model.Profile
import com.example.messenger.domain.repository.IConversationRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.update

class FakeConversationRepository : IConversationRepository {

    val conversations = MutableStateFlow<List<Conversation>>(emptyList())
    var conversationsError: Throwable? = null
    var createdConversation: Conversation = Conversation(id = "conv1")
    val createdParticipants = mutableListOf<List<String>>()
    val openedParticipants = mutableListOf<List<String>>()
    val startedIds = mutableListOf<String>()
    val uncreatedIds = MutableStateFlow<Set<String>>(emptySet())
    var syncCount = 0
    var syncError: Throwable? = null

    var failWith: Throwable? = null

    private fun <T> result(value: T): Result<T> =
        failWith?.let { Result.failure(it) } ?: Result.success(value)

    override fun getAllConversations(): Flow<List<Conversation>> =
        conversationsError?.let { error -> flow { throw error } } ?: conversations

    override suspend fun getConversationById(conversationId: String): Result<Conversation?> =
        result(conversations.value.find { it.id == conversationId })

    override suspend fun getConversationsForProfile(profile: Profile): Result<List<Conversation>> =
        result(conversations.value)

    override suspend fun openConversation(participantIds: List<String>): Result<Conversation> {
        openedParticipants += participantIds
        return result(createdConversation)
    }

    val restored = mutableListOf<Pair<String, List<String>>>()

    override suspend fun restoreConversation(conversationId: String, participantIds: List<String>): Result<Unit> {
        restored += conversationId to participantIds
        return result(Unit)
    }

    override suspend fun createConversation(participantIds: List<String>): Result<Conversation> {
        createdParticipants += participantIds
        return result(createdConversation)
    }

    val adoptions = MutableStateFlow<Map<String, String>>(emptyMap())

    override suspend fun startConversation(conversationId: String, awaitServer: Boolean): Result<String> {
        startedIds += conversationId
        uncreatedIds.update { it - conversationId }
        return result(adoptions.value[conversationId] ?: conversationId)
    }

    override fun observeConversationCreated(conversationId: String): Flow<Boolean> =
        uncreatedIds.map { conversationId !in it }

    override fun observeAdoptedConversation(conversationId: String): Flow<String> =
        adoptions.mapNotNull { it[conversationId] }

    val deletedIds = mutableListOf<String>()

    override suspend fun deleteConversation(conversationId: String): Result<Unit> {
        deletedIds += conversationId
        return result(Unit)
    }

    val deletedForEveryoneIds = mutableListOf<String>()
    val clearedForMeIds = mutableListOf<String>()
    val markedReadIds = mutableListOf<String>()
    val markedUnreadIds = mutableListOf<String>()

    override suspend fun deleteConversationForEveryone(conversationId: String): Result<Unit> {
        deletedForEveryoneIds += conversationId
        return result(Unit)
    }

    override suspend fun clearConversationForMe(conversationId: String): Result<Unit> {
        clearedForMeIds += conversationId
        return result(Unit)
    }

    override suspend fun markConversationAsRead(conversationId: String): Result<Unit> {
        markedReadIds += conversationId
        return result(Unit)
    }

    override suspend fun markConversationAsUnread(conversationId: String): Result<Unit> {
        markedUnreadIds += conversationId
        return result(Unit)
    }

    override suspend fun observeRemoteConversations(): Flow<List<Conversation>> = conversations

    override suspend fun syncConversations() {
        syncCount++
        syncError?.let { throw it }
    }
}
