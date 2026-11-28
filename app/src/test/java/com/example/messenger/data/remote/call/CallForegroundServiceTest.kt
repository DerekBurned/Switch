package com.example.messenger.data.remote.call

import assertk.assertThat
import assertk.assertions.containsExactly
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test

class CallForegroundServiceTest {

    private val events = mutableListOf<String>()
    private val signalWritten = CompletableDeferred<Unit>()

    @Test
    fun `the caller fetches its token only after the call signal is written`() = runTest {
        signalThenJoin(
            sendSignal = {
                signalWritten.await()
                events += "signal written"
            },
            meanwhile = { events += "local setup" },
            join = { events += "token fetched" },
        )
        runCurrent()

        assertThat(events).containsExactly("local setup")

        signalWritten.complete(Unit)
        advanceUntilIdle()

        assertThat(events).containsExactly("local setup", "signal written", "token fetched")
    }
}
