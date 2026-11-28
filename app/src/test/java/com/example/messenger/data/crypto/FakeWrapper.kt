package com.example.messenger.data.crypto

internal class FakeWrapper : KeyWrapper {
    override fun wrap(plain: ByteArray): ByteArray = plain.map { (it + 1).toByte() }.toByteArray()
    override fun unwrap(wrapped: ByteArray): ByteArray = wrapped.map { (it - 1).toByte() }.toByteArray()
}
