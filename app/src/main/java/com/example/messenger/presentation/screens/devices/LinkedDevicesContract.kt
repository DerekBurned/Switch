package com.example.messenger.presentation.screens.devices

import com.example.messenger.data.device.LinkedDevice
import com.example.messenger.presentation.base.UiText
import com.example.messenger.presentation.base.mvi.UiEffect
import com.example.messenger.presentation.base.mvi.UiIntent
import com.example.messenger.presentation.base.mvi.UiState

sealed interface Removal {
    val device: LinkedDevice

    data class Pending(override val device: LinkedDevice) : Removal

    data class Revoke(
        override val device: LinkedDevice,
        val receivers: List<LinkedDevice>,
        val stolen: Boolean = false,
    ) : Removal
}

data class RevokeOutcome(
    val stolen: Boolean,
    val signOutFailed: Boolean,
    val retryFailed: Boolean = false,
)

data class LinkedDevicesState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val loadFailed: Boolean = false,
    val devices: List<LinkedDevice> = emptyList(),
    val removal: Removal? = null,
    val unlocking: Boolean = false,
    val working: Boolean = false,
    val message: UiText? = null,
    val messageOffersRecovery: Boolean = false,
    val outcome: RevokeOutcome? = null,
) : UiState

sealed interface LinkedDevicesIntent : UiIntent {
    data object Refresh : LinkedDevicesIntent
    data object Retry : LinkedDevicesIntent
    data class RemoveClicked(val device: LinkedDevice) : LinkedDevicesIntent
    data class StolenChanged(val stolen: Boolean) : LinkedDevicesIntent
    data object DismissRemoval : LinkedDevicesIntent
    data object UnlockStarted : LinkedDevicesIntent
    data class ConfirmRemoval(val expected: Removal) : LinkedDevicesIntent
    data object CredentialFailed : LinkedDevicesIntent
    data object DismissMessage : LinkedDevicesIntent
    data object DismissOutcome : LinkedDevicesIntent
    data object RetrySignOut : LinkedDevicesIntent
    data object CreateRecoveryCode : LinkedDevicesIntent
}

sealed interface LinkedDevicesEffect : UiEffect {
    data object OpenRecoveryCode : LinkedDevicesEffect
}

internal const val MAX_DEVICE_TEXT = 40
internal const val MAX_COMBINING_RUN = 2

private val HIDDEN_CODE_POINTS = setOf(0x2028, 0x2029, 0x115F, 0x1160, 0x3164, 0xFFA0)

private fun isHidden(codePoint: Int): Boolean {
    if (codePoint in HIDDEN_CODE_POINTS || Character.isISOControl(codePoint)) return true
    return when (Character.getType(codePoint).toByte()) {
        Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR -> true
        else -> false
    }
}

private fun isCombining(codePoint: Int): Boolean = when (Character.getType(codePoint).toByte()) {
    Character.NON_SPACING_MARK, Character.ENCLOSING_MARK, Character.COMBINING_SPACING_MARK -> true
    else -> false
}

private fun isBlank(codePoint: Int): Boolean = Character.isWhitespace(codePoint) || Character.isSpaceChar(codePoint)

internal fun cleanDeviceText(raw: String?): String? {
    if (raw == null) return null
    val kept = ArrayList<Int>(raw.length)
    var marks = 0
    var index = 0
    while (index < raw.length) {
        val codePoint = raw.codePointAt(index)
        index += Character.charCount(codePoint)
        if (isHidden(codePoint)) continue
        if (isCombining(codePoint)) {
            marks++
            if (marks > MAX_COMBINING_RUN) continue
        } else {
            marks = 0
        }
        kept.add(codePoint)
    }
    val trimmed = kept
        .dropWhile(::isBlank)
        .take(MAX_DEVICE_TEXT)
        .dropLastWhile(::isBlank)
    if (trimmed.isEmpty()) return null
    val out = StringBuilder(trimmed.size)
    trimmed.forEach { out.appendCodePoint(it) }
    return out.toString()
}
