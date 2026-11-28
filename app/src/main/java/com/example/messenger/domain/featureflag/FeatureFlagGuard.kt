package com.example.messenger.domain.featureflag

import android.util.Log

fun FeatureFlags.refuses(flag: FeatureFlag): Boolean {
    if (isEnabled(flag)) return false
    Log.w(TAG, "Refused: ${flag.key} is switched off")
    return true
}

private const val TAG = "FeatureFlagGuard"
