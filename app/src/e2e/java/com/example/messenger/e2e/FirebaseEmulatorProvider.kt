package com.example.messenger.e2e

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.firestore.FirebaseFirestore

class FirebaseEmulatorProvider : ContentProvider() {

    override fun onCreate(): Boolean {
        FirebaseAuth.getInstance().useEmulator(FirebaseEmulators.HOST, FirebaseEmulators.AUTH_PORT)
        FirebaseFirestore.getInstance().useEmulator(FirebaseEmulators.HOST, FirebaseEmulators.FIRESTORE_PORT)
        FirebaseDatabase.getInstance().useEmulator(FirebaseEmulators.HOST, FirebaseEmulators.DATABASE_PORT)
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
