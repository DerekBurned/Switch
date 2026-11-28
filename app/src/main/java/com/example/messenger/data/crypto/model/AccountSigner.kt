package com.example.messenger.data.crypto.model

class AccountSigner(
    val generation: Int,
    val fromEpoch: Int,
    val pending: Boolean,
    val seed: ByteArray,
    val publicKey: ByteArray,
)
