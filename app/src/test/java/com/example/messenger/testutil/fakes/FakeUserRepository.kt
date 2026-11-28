package com.example.messenger.testutil.fakes

import android.net.Uri
import com.example.messenger.domain.model.RemoteUserSnapshot
import com.example.messenger.domain.model.User
import com.example.messenger.domain.repository.IUserRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow

class FakeUserRepository : IUserRepository {

    val usersById = mutableMapOf<String, User>()
    var searchResults: List<User> = emptyList()
    var profilePhotos: List<String> = emptyList()
    val contactAliases = MutableStateFlow<Map<String, String>>(emptyMap())
    val remoteUsers = MutableStateFlow(RemoteUserSnapshot(user = null, authoritative = true))
    val cachedUsers = MutableStateFlow<Map<String, User>>(emptyMap())

    val updatedContactNames = mutableListOf<Pair<String, String>>()
    var lastProfileUpdate: Map<String, Any>? = null
    var profileUpdateGate: CompletableDeferred<Unit>? = null
    var uploadedAvatarUrl: String = "https://avatar/uploaded"

    var failWith: Throwable? = null

    private fun <T> result(value: T): Result<T> =
        failWith?.let { Result.failure(it) } ?: Result.success(value)

    val requestedUserIds = mutableListOf<String>()

    override suspend fun getUserById(userId: String): Result<User?> {
        requestedUserIds += userId
        return result(usersById[userId])
    }

    override suspend fun searchUsers(query: String): Result<List<User>> = result(searchResults)

    val uploadedAvatars = mutableListOf<Uri>()

    override suspend fun uploadAvatar(imageUri: Uri): Result<String> {
        uploadedAvatars += imageUri
        return result(uploadedAvatarUrl)
    }

    override suspend fun getProfilePhotos(userId: String): Result<List<String>> = result(profilePhotos)

    override fun observeUser(userId: String): Flow<User?> = MutableStateFlow(usersById[userId])

    override fun observeRemoteUser(userId: String): Flow<RemoteUserSnapshot> = remoteUsers

    override fun observeCachedUsers(): Flow<Map<String, User>> = cachedUsers

    override suspend fun updateUserStatus(isOnline: Boolean): Result<Unit> = result(Unit)

    override suspend fun updateLastSeen(): Result<Unit> = result(Unit)

    override suspend fun updateUserProfile(updates: Map<String, Any>): Result<Unit> {
        profileUpdateGate?.await()
        lastProfileUpdate = updates
        return result(Unit)
    }

    override suspend fun updateContactName(contactId: String, newName: String): Result<Unit> {
        updatedContactNames += contactId to newName
        return result(Unit)
    }

    override fun observeContactAliases(): Flow<Map<String, String>> = contactAliases

    override suspend fun refreshContactAliases(): Result<Unit> = result(Unit)
}
