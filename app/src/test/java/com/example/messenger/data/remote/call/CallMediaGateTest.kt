package com.example.messenger.data.remote.call

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.example.messenger.domain.featureflag.FeatureFlag
import com.example.messenger.testutil.AndroidLogExtension
import com.example.messenger.testutil.fakes.FakeFeatureFlags
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

class CallMediaGateTest {

    @JvmField
    @RegisterExtension
    val log = AndroidLogExtension()

    private val featureFlags = FakeFeatureFlags()
    private val gate = CallMediaGate(featureFlags)

    @Test
    fun `a video call with the camera granted starts the camera and the speaker`() {
        assertThat(gate.media(requestedVideo = true, cameraGranted = true))
            .isEqualTo(CallMedia(video = true, camera = true, speaker = true))
    }

    @Test
    fun `a video call without camera permission stays a video call with the camera off`() {
        assertThat(gate.media(requestedVideo = true, cameraGranted = false))
            .isEqualTo(CallMedia(video = true, camera = false, speaker = true))
    }

    @Test
    fun `a voice call never starts the camera or forces the speaker`() {
        assertThat(gate.media(requestedVideo = false, cameraGranted = true))
            .isEqualTo(CallMedia(video = false, camera = false, speaker = false))
    }

    @Test
    fun `a video call is audio only while video calls are switched off`() {
        featureFlags.setOff(FeatureFlag.CALLS_VIDEO)

        assertThat(gate.media(requestedVideo = true, cameraGranted = true))
            .isEqualTo(CallMedia(video = false, camera = false, speaker = false))
    }

    @Test
    fun `switching calls off also refuses video`() {
        featureFlags.setOff(FeatureFlag.CALLS)

        assertThat(gate.media(requestedVideo = true, cameraGranted = true).camera).isFalse()
        assertThat(gate.allowsVideo()).isFalse()
    }

    @Test
    fun `a video call keeps the earpiece while the speaker is switched off`() {
        featureFlags.setOff(FeatureFlag.CALLS_SPEAKER)

        assertThat(gate.media(requestedVideo = true, cameraGranted = true))
            .isEqualTo(CallMedia(video = true, camera = true, speaker = false))
        assertThat(gate.allowsSpeaker()).isFalse()
    }

    @Test
    fun `flipping the camera is refused while it is switched off`() {
        assertThat(gate.allowsFlipCamera()).isTrue()

        featureFlags.setOff(FeatureFlag.CALLS_FLIP_CAMERA)

        assertThat(gate.allowsFlipCamera()).isFalse()
    }

    @Test
    fun `remote video is hidden while video calls are switched off`() {
        assertThat(gate.showsRemoteVideo(true)).isTrue()
        assertThat(gate.showsRemoteVideo(false)).isFalse()

        featureFlags.setOff(FeatureFlag.CALLS_VIDEO)

        assertThat(gate.showsRemoteVideo(true)).isFalse()
    }

    @Test
    fun `each decision follows the latest flag state`() {
        featureFlags.setOff(FeatureFlag.CALLS_VIDEO)
        assertThat(gate.allowsVideo()).isFalse()

        featureFlags.setOff()

        assertThat(gate.allowsVideo()).isTrue()
        assertThat(gate.media(requestedVideo = true, cameraGranted = true).camera).isTrue()
    }
}
