package com.example.messenger.data.remote.call

import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.domain.featureflag.FeatureFlags
import com.example.messenger.domain.featureflag.refuses
import javax.inject.Inject
import javax.inject.Singleton

data class CallMedia(val video: Boolean, val camera: Boolean, val speaker: Boolean)

@Singleton
class CallMediaGate @Inject constructor(
    private val featureFlags: FeatureFlags,
) {

    fun media(requestedVideo: Boolean, cameraGranted: Boolean): CallMedia {
        val video = requestedVideo && allowsVideo()
        return CallMedia(
            video = video,
            camera = video && cameraGranted,
            speaker = video && allowsSpeaker(),
        )
    }

    fun allowsVideo(): Boolean = !featureFlags.refuses(FeatureFlag.CALLS_VIDEO)

    fun allowsSpeaker(): Boolean = !featureFlags.refuses(FeatureFlag.CALLS_SPEAKER)

    fun allowsFlipCamera(): Boolean = !featureFlags.refuses(FeatureFlag.CALLS_FLIP_CAMERA)

    fun showsRemoteVideo(on: Boolean): Boolean = on && allowsVideo()
}
