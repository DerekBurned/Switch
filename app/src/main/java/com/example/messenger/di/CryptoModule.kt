package com.example.messenger.di

import android.content.Context
import android.os.Build
import com.example.messenger.BuildConfig
import com.example.messenger.data.crypto.BlockStoreIdentityBackup
import com.example.messenger.data.crypto.DeviceKeyStore
import com.example.messenger.data.crypto.IdentityBackup
import com.example.messenger.data.crypto.IdentityKeyStore
import com.example.messenger.data.crypto.KeyWrapper
import com.example.messenger.data.crypto.KeystoreKeyWrapper
import com.example.messenger.data.crypto.ObxParticipantResolver
import com.example.messenger.data.crypto.ParticipantResolver
import com.example.messenger.data.crypto.RecoveryCodeStore
import com.example.messenger.data.device.LocalDevice
import com.example.messenger.data.local.obx.ObxConversation
import com.google.android.gms.auth.blockstore.Blockstore
import com.google.firebase.firestore.FirebaseFirestore
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.objectbox.Box
import java.io.File
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CryptoModule {

    private const val E2EE_DIR = "e2ee"

    @Provides
    @Singleton
    fun provideKeyWrapper(): KeyWrapper = KeystoreKeyWrapper()

    @Provides
    @Singleton
    fun provideIdentityKeyStore(
        @ApplicationContext context: Context,
        keyWrapper: KeyWrapper,
    ): IdentityKeyStore = IdentityKeyStore(File(context.filesDir, E2EE_DIR), keyWrapper)

    @Provides
    @Singleton
    fun provideDeviceKeyStore(
        @ApplicationContext context: Context,
        keyWrapper: KeyWrapper,
    ): DeviceKeyStore = DeviceKeyStore(File(context.filesDir, E2EE_DIR), keyWrapper)

    @Provides
    @Singleton
    fun provideRecoveryCodeStore(
        @ApplicationContext context: Context,
        keyWrapper: KeyWrapper,
    ): RecoveryCodeStore = RecoveryCodeStore(File(context.filesDir, E2EE_DIR), keyWrapper)

    @Provides
    @Singleton
    fun provideIdentityBackup(
        @ApplicationContext context: Context,
    ): IdentityBackup = BlockStoreIdentityBackup(Blockstore.getClient(context))

    @Provides
    @Singleton
    fun provideLocalDevice(
        @ApplicationContext context: Context,
    ): LocalDevice = LocalDevice(
        baseDir = File(context.filesDir, E2EE_DIR),
        name = LocalDevice.displayName(Build.MANUFACTURER.orEmpty(), Build.MODEL.orEmpty()),
        appVersion = BuildConfig.VERSION_NAME,
    )

    @Provides
    @Singleton
    fun provideParticipantResolver(
        conversationBox: Box<ObxConversation>,
        firestore: FirebaseFirestore,
    ): ParticipantResolver = ObxParticipantResolver(conversationBox, firestore)
}
