package com.example.messenger.e2e

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.test.rule.GrantPermissionRule
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.android.gms.auth.blockstore.DeleteBytesRequest
import kotlinx.coroutines.tasks.await

suspend fun clearBlockStore(context: Context) {
    runCatching {
        Blockstore.getClient(context)
            .deleteBytes(DeleteBytesRequest.Builder().setDeleteAll(true).build())
            .await()
    }
}

fun notificationPermissionRule(): GrantPermissionRule =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        GrantPermissionRule.grant(Manifest.permission.POST_NOTIFICATIONS)
    } else {
        GrantPermissionRule.grant()
    }
