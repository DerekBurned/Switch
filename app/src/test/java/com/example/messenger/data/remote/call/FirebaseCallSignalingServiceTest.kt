package com.example.messenger.data.remote.call

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEqualTo
import com.example.messenger.data.remote.dto.toDto
import com.example.messenger.domain.model.call.CallSignal
import com.example.messenger.domain.model.call.CallStatus
import com.google.android.gms.tasks.Tasks
import com.google.firebase.database.DatabaseReference
import com.google.firebase.database.FirebaseDatabase
import com.google.firebase.database.ServerValue
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class FirebaseCallSignalingServiceTest {

    private val written = slot<Map<String, Any>>()
    private val root = mockk<DatabaseReference> {
        every { updateChildren(capture(written)) } returns Tasks.forResult(null)
    }
    private val service = FirebaseCallSignalingService(mockk<FirebaseDatabase> { every { reference } returns root })

    private val signal = CallSignal(
        callId = "call1",
        callerId = "alice",
        calleeId = "bob",
        channelName = "call-123e4567-e89b-12d3-a456-426614174000",
        status = CallStatus.RINGING,
        timestamp = 1_000L,
        video = true,
    )

    @Test
    fun `sending a call signal writes the call and its channel entry in one update`() = runTest {
        service.sendCallSignal(signal)

        assertThat(written.captured.keys).containsOnly(
            "calls/bob/call1",
            "callChannels/call-123e4567-e89b-12d3-a456-426614174000",
        )
        assertThat(written.captured["calls/bob/call1"]).isEqualTo(signal.toDto())
    }

    @Test
    fun `the channel entry names the caller and the callee with a server timestamp`() = runTest {
        service.sendCallSignal(signal)

        assertThat(written.captured["callChannels/call-123e4567-e89b-12d3-a456-426614174000"]).isEqualTo(
            mapOf(
                "callerId" to "alice",
                "calleeId" to "bob",
                "createdAt" to ServerValue.TIMESTAMP,
            ),
        )
    }
}
