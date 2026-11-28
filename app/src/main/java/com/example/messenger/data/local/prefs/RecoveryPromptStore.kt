package com.example.messenger.data.local.prefs

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.recoveryPromptDataStore by preferencesDataStore(name = "recovery_prompt")

@Singleton
class RecoveryPromptStore @Inject constructor(
    @ApplicationContext private val context: Context,
) {

    fun prompted(uid: String): Flow<Boolean> =
        context.recoveryPromptDataStore.data.map { prefs -> prefs[key(uid)] == true }

    suspend fun markPrompted(uid: String) {
        context.recoveryPromptDataStore.edit { prefs -> prefs[key(uid)] = true }
    }

    private fun key(uid: String) = booleanPreferencesKey("prompted_$uid")
}
