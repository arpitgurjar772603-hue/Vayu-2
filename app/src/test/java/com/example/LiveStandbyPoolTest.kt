package com.example

import com.example.ai.LiveStandbyPool
import com.example.ai.StandbySlot
import com.example.keys.ApiKeyEntry
import com.example.keys.KeyCandidate
import com.example.keys.ModelQueueItem
import com.example.keys.ModelTier
import com.example.keys.ProviderType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveStandbyPoolTest {

    private class FakeWebSocket : WebSocket {
        val sent = mutableListOf<String>()
        var closed = false
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean { sent.add(text); return true }
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean { closed = true; return true }
        override fun cancel() { closed = true }
    }

    private fun testCandidate(id: String = "k1", modelId: String = "gemini-live-duplex-1") = KeyCandidate(
        entry = ApiKeyEntry(
            id = id,
            provider = ProviderType.GEMINI,
            apiKey = "fake-key-for-unit-test",
            projectLabel = "Test Project"
        ),
        model = ModelQueueItem(
            modelId = modelId,
            isVision = true,
            tier = ModelTier.LIVE,
            dailyLimitEstimate = 100
        )
    )

    @Test
    fun healthySetupCompletedSlotIsAcquiredAndReplaysBufferedMessages() {
        val pool = LiveStandbyPool(OkHttpClient())
        val ws = FakeWebSocket()
        val now = System.currentTimeMillis()
        val slot = StandbySlot(
            candidate = testCandidate(),
            webSocket = ws,
            connectedAtMs = now,
            ready = true,
            setupComplete = true,
            lastMessageAtMs = now
        )
        slot.bufferOrForwardText("""{"serverContent":{"turnComplete":true}}""")
        pool.registerReadySlotForTest(slot)

        assertEquals(1, pool.stats().readyCount)
        val taken = pool.acquireNextReady()
        assertNotNull(taken)
        assertEquals(0, pool.stats().readyCount)

        val replayed = mutableListOf<String>()
        taken!!.attachListener(object : WebSocketListener() {
            override fun onMessage(webSocket: WebSocket, text: String) {
                replayed.add(text)
            }
        })
        assertEquals(1, replayed.size)
        assertTrue(replayed.first().contains("turnComplete"))
    }

    @Test
    fun incompleteOrStaleOrClosedSlotsAreRejectedAndPruned() {
        val ws = FakeWebSocket()
        val now = System.currentTimeMillis()

        val notSetup = StandbySlot(
            candidate = testCandidate("k1"),
            webSocket = ws,
            connectedAtMs = now,
            ready = true,
            setupComplete = false,
            lastMessageAtMs = now
        )
        assertFalse(notSetup.isHealthy(nowMs = now))

        val stale = StandbySlot(
            candidate = testCandidate("k2"),
            webSocket = ws,
            connectedAtMs = now - 5 * 60_000L,
            ready = true,
            setupComplete = true,
            lastMessageAtMs = now - 5 * 60_000L
        )
        assertFalse(stale.isHealthy(nowMs = now, maxAgeMs = 4 * 60_000L))

        val closed = StandbySlot(
            candidate = testCandidate("k3"),
            webSocket = ws,
            connectedAtMs = now,
            ready = true,
            setupComplete = true,
            lastMessageAtMs = now
        )
        closed.markClosed()
        assertFalse(closed.isHealthy(nowMs = now))

        val pool = LiveStandbyPool(OkHttpClient(), maxSlotAgeMs = 4 * 60_000L)
        pool.registerReadySlotForTest(stale)
        assertNull("Stale slot must be pruned instead of returned", pool.acquireNextReady())
    }
}
