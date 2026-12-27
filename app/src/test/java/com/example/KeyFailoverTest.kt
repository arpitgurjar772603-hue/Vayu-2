package com.example

import com.example.keys.ApiKeyEntry
import com.example.keys.ErrorKind
import com.example.keys.KeyManager
import com.example.keys.KeyParser
import com.example.keys.KeyRole
import com.example.keys.ModelQueueItem
import com.example.keys.ModelTier
import com.example.keys.ParsedBulkKey
import com.example.keys.ProviderType
import com.example.keys.RateLimitKind
import com.example.keys.RecoveryCircuitBreaker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class KeyFailoverTest {

    @Test
    fun bulkParserDetectsProvidersAndProjectLabels() {
        val raw = """
            gemini, proj-alpha, AIzaSyDummyKey1234567890
            sk-or-v1-dummyopenrouterkey123456
            http://127.0.0.1:11434
        """.trimIndent()
        val parsed = KeyParser.parseBulkText(raw)
        assertEquals(3, parsed.size)
        assertEquals(ProviderType.GEMINI, parsed[0].provider)
        assertEquals("proj-alpha", parsed[0].projectLabel)
        assertEquals(ProviderType.OPENAI_COMPATIBLE, parsed[1].provider)
        assertEquals(ProviderType.OLLAMA, parsed[2].provider)
    }

    @Test
    fun rateLimitCooldownSharesQuotaByProjectLabelAndFailsOver() {
        var fakeNow = 1_700_000_000_000L
        val mgr = KeyManager(storage = null, clock = { fakeNow })

        val sharedA1 = ApiKeyEntry(
            id = "a1", provider = ProviderType.GEMINI, apiKey = "k1",
            projectLabel = "team-proj", priority = 0,
            models = listOf(ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST))
        )
        val sharedA2 = ApiKeyEntry(
            id = "a2", provider = ProviderType.GEMINI, apiKey = "k2",
            projectLabel = "team-proj", priority = 1,
            models = listOf(ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST))
        )
        val backupB = ApiKeyEntry(
            id = "b1", provider = ProviderType.GEMINI, apiKey = "k3",
            projectLabel = "other-proj", priority = 2,
            models = listOf(ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST))
        )

        mgr.addSingleEntry(sharedA1)
        mgr.addSingleEntry(sharedA2)
        mgr.addSingleEntry(backupB)

        val initial = mgr.getCandidates(requireVision = true, preferredTier = ModelTier.FAST)
        assertEquals("a1", initial.first().entry.id)

        // Mark team-proj as RPM limited -> both a1 AND a2 should cool down together!
        mgr.markRateLimited(initial.first(), RateLimitKind.PER_MINUTE, "429 RPM")
        val afterLimit = mgr.getCandidates(requireVision = true, preferredTier = ModelTier.FAST)
        assertEquals(1, afterLimit.size)
        assertEquals("b1", afterLimit.first().entry.id)

        // After 61 seconds, team-proj recovers!
        fakeNow += 61_000L
        val recovered = mgr.getCandidates(requireVision = true, preferredTier = ModelTier.FAST)
        assertEquals(3, recovered.size)
        assertEquals("a1", recovered.first().entry.id)
    }

    @Test
    fun dailyLimitStaysDisabledBeyondOneMinute() {
        var fakeNow = 1_700_000_000_000L
        val mgr = KeyManager(storage = null, clock = { fakeNow })
        val entry = ApiKeyEntry(
            id = "d1", provider = ProviderType.GEMINI, apiKey = "k1",
            projectLabel = "daily-proj", priority = 0,
            models = listOf(ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST))
        )
        mgr.addSingleEntry(entry)
        val cand = mgr.getCandidates(true, ModelTier.FAST).first()
        mgr.markRateLimited(cand, RateLimitKind.DAILY, "quota exceeded perDay")

        fakeNow += 120_000L // 2 minutes later, still exhausted until Pacific midnight
        assertTrue(mgr.getCandidates(true, ModelTier.FAST).isEmpty())
        assertEquals(RateLimitKind.DAILY, mgr.classifyHttpRateLimit(429, "Quota exceeded for metric perDay"))
    }

    @Test
    fun exponentialBackoffScalesCooldownAndResetsOnSuccess() {
        var fakeNow = 1_700_000_000_000L
        val mgr = KeyManager(storage = null, clock = { fakeNow })
        val entry = ApiKeyEntry(
            id = "e1", provider = ProviderType.GEMINI, apiKey = "k1",
            projectLabel = "exp-proj", priority = 0,
            models = listOf(ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST))
        )
        mgr.addSingleEntry(entry)
        val cand = mgr.getCandidates(true, ModelTier.FAST).first()

        val firstCooldown = mgr.markRateLimited(cand, RateLimitKind.PER_MINUTE, "429 #1")
        assertEquals(60_000L, firstCooldown)
        val secondCooldown = mgr.markRateLimited(cand, RateLimitKind.PER_MINUTE, "429 #2")
        assertEquals(120_000L, secondCooldown)
        val thirdCooldown = mgr.markRateLimited(cand, RateLimitKind.PER_MINUTE, "429 #3")
        assertEquals(240_000L, thirdCooldown)

        mgr.recordSuccess(cand)
        val resetCooldown = mgr.markRateLimited(cand, RateLimitKind.PER_MINUTE, "429 after reset")
        assertEquals(60_000L, resetCooldown)

        assertEquals(RateLimitKind.AUTH_ERROR, mgr.classifyHttpRateLimit(401, "Invalid API key"))
        assertEquals(RateLimitKind.AUTH_ERROR, mgr.classifyHttpRateLimit(403, "Forbidden"))
        assertEquals(RateLimitKind.MODEL_NOT_FOUND, mgr.classifyHttpRateLimit(404, "Model not found"))
    }

    @Test
    fun model404DoesNotCoolDownOtherModelsOnSameKey() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val entry = ApiKeyEntry(
            id = "k404", provider = ProviderType.GEMINI, apiKey = "k1",
            projectLabel = "proj-404", priority = 0,
            models = listOf(
                ModelQueueItem("gemini-missing", true, ModelTier.FAST),
                ModelQueueItem("gemini-2.5-flash", true, ModelTier.STRONG)
            )
        )
        mgr.addSingleEntry(entry)
        val first = mgr.getCandidates(true, ModelTier.FAST).first()
        assertEquals("gemini-missing", first.model.modelId)

        val cooldown = mgr.markRateLimited(first, RateLimitKind.MODEL_NOT_FOUND, "404 Not Found")
        assertEquals(0L, cooldown)

        val remaining = mgr.getCandidates(true, ModelTier.FAST)
        assertEquals(1, remaining.size)
        assertEquals("gemini-2.5-flash", remaining.first().model.modelId)

        val snap = mgr.getUsageSnapshot(entry, entry.models[0])
        assertEquals(com.example.keys.KeyHealth.MODEL_UNAVAILABLE, snap.health)
    }

    @Test
    fun classifyErrorMapsAllHttpWsAndThrowableCases() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })

        assertEquals(ErrorKind.BadRequest, mgr.classifyError(httpCode = 400, body = "INVALID_ARGUMENT"))
        assertEquals(ErrorKind.AuthError, mgr.classifyError(httpCode = 401, body = "Unauthorized"))
        assertEquals(ErrorKind.AuthError, mgr.classifyError(httpCode = 403, body = "Forbidden"))
        assertEquals(ErrorKind.ModelNotFound, mgr.classifyError(httpCode = 404, body = "Not found"))
        assertEquals(ErrorKind.Timeout, mgr.classifyError(httpCode = 408, body = "Request timeout"))

        val rpm = mgr.classifyError(
            httpCode = 429,
            body = """{"error":{"message":"Quota exceeded","details":[{"retryDelay":"23s"}]}}"""
        )
        assertTrue(rpm is ErrorKind.RateLimitPerMinute)
        assertEquals(23_000L, (rpm as ErrorKind.RateLimitPerMinute).retryDelayMs)

        assertEquals(
            ErrorKind.DailyQuota,
            mgr.classifyError(httpCode = 429, body = "Quota exceeded for GenerateRequestsPerDay")
        )
        assertEquals(ErrorKind.ServerOverloaded, mgr.classifyError(httpCode = 500, body = "Internal error"))
        assertEquals(ErrorKind.ServerOverloaded, mgr.classifyError(httpCode = 503, body = "Service unavailable"))

        assertEquals(ErrorKind.ConnectionDropped, mgr.classifyError(wsCloseCode = 1006, body = "Abnormal closure"))
        assertEquals(ErrorKind.BadRequest, mgr.classifyError(wsCloseCode = 1007, body = "Invalid frame payload"))
        assertEquals(
            ErrorKind.ModelNotFound,
            mgr.classifyError(wsCloseCode = 1008, body = "models/foo is not found for API version v1beta")
        )
        assertEquals(
            ErrorKind.AuthError,
            mgr.classifyError(wsCloseCode = 1008, body = "Policy violation: bad key")
        )
        assertEquals(ErrorKind.ServerOverloaded, mgr.classifyError(wsCloseCode = 1011, body = "Internal server error"))

        assertEquals(ErrorKind.NoInternet, mgr.classifyError(throwable = UnknownHostException("offline")))
        assertEquals(ErrorKind.Timeout, mgr.classifyError(throwable = SocketTimeoutException("timed out")))
    }

    @Test
    fun pinnedLiveModelUnavailableSkipsToNextLiveCandidate() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val entry = ApiKeyEntry(
            id = "live-key",
            provider = ProviderType.GEMINI,
            apiKey = "k-live",
            projectLabel = "live-proj",
            priority = 0,
            models = listOf(
                ModelQueueItem("gemini-live-bad", true, ModelTier.LIVE),
                ModelQueueItem("gemini-2.5-flash-native-audio-preview-09-2025", true, ModelTier.LIVE)
            )
        )
        mgr.addSingleEntry(entry)

        val initial = mgr.getCandidates(
            requireVision = true,
            preferredTier = ModelTier.LIVE,
            pinnedModel = "gemini-live-bad",
            liveOnly = true
        )
        assertEquals("gemini-live-bad", initial.first().model.modelId)

        mgr.markModelUnavailable(initial.first(), "WS 1008 not found")

        val afterSkip = mgr.getCandidates(
            requireVision = true,
            preferredTier = ModelTier.LIVE,
            pinnedModel = "gemini-live-bad",
            liveOnly = true
        )
        assertEquals(1, afterSkip.size)
        assertEquals("gemini-2.5-flash-native-audio-preview-09-2025", afterSkip.first().model.modelId)
        assertNull(mgr.findPinnedCandidate("gemini-live-bad", liveOnly = true))
    }

    @Test
    fun recoveryCircuitBreakerStopsAfterEightAttemptsInWindow() {
        var fakeNow = 1_700_000_000_000L
        val breaker = RecoveryCircuitBreaker(maxAttempts = 8, windowMs = 60_000L, clock = { fakeNow })

        repeat(8) {
            assertTrue(breaker.allowNextAttempt())
            fakeNow += 1_000L
        }
        assertFalse(breaker.allowNextAttempt())
        assertEquals(8, breaker.attemptsInWindow())

        // Advance past the 60s sliding window -> attempts expire and recovery resumes
        fakeNow += 61_000L
        assertTrue(breaker.allowNextAttempt())
    }

    @Test
    fun fourKeysAutoAssignTwoVoiceAndTwoVision() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val parsed = (1..4).map { idx ->
            ParsedBulkKey(
                provider = ProviderType.GEMINI,
                projectLabel = "proj-$idx",
                apiKey = "key-$idx",
                baseUrl = ProviderType.GEMINI.defaultBaseUrl
            )
        }
        mgr.addKeys(parsed)
        val keys = mgr.keysFlow.value
        assertEquals(4, keys.size)
        assertEquals(KeyRole.VOICE, keys[0].role)
        assertEquals(KeyRole.VOICE, keys[1].role)
        assertEquals(KeyRole.VISION, keys[2].role)
        assertEquals(KeyRole.VISION, keys[3].role)
    }

    @Test
    fun voiceAndVisionRolesIsolateCandidatesAndQuotas() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val sharedModels = listOf(
            ModelQueueItem("gemini-2.5-flash-lite", true, ModelTier.FAST),
            ModelQueueItem("gemini-2.5-flash-native-audio-preview-09-2025", true, ModelTier.LIVE)
        )
        // Same projectLabel on purpose to prove role isolates quota scope keys
        mgr.addSingleEntry(
            ApiKeyEntry("v1", ProviderType.GEMINI, "k1", "shared-proj", priority = 0, models = sharedModels, role = KeyRole.VOICE)
        )
        mgr.addSingleEntry(
            ApiKeyEntry("v2", ProviderType.GEMINI, "k2", "shared-proj-2", priority = 1, models = sharedModels, role = KeyRole.VOICE)
        )
        mgr.addSingleEntry(
            ApiKeyEntry("vis1", ProviderType.GEMINI, "k3", "shared-proj", priority = 2, models = sharedModels, role = KeyRole.VISION)
        )
        mgr.addSingleEntry(
            ApiKeyEntry("vis2", ProviderType.GEMINI, "k4", "shared-proj-2", priority = 3, models = sharedModels, role = KeyRole.VISION)
        )

        val visionBefore = mgr.getCandidates(true, ModelTier.FAST, role = KeyRole.VISION)
        assertEquals(listOf("vis1", "vis2"), visionBefore.map { it.entry.id })

        val voiceBefore = mgr.getCandidates(true, ModelTier.LIVE, liveOnly = true, role = KeyRole.VOICE)
        assertEquals(listOf("v1", "v2"), voiceBefore.map { it.entry.id })

        // Rate limit vis1 on shared-proj -> vis1 cools down, v1 (VOICE) MUST remain unaffected
        mgr.markRateLimited(visionBefore.first(), RateLimitKind.PER_MINUTE, "429 RPM")
        val visionAfter = mgr.getCandidates(true, ModelTier.FAST, role = KeyRole.VISION)
        assertEquals(listOf("vis2"), visionAfter.map { it.entry.id })

        val voiceAfter = mgr.getCandidates(true, ModelTier.LIVE, liveOnly = true, role = KeyRole.VOICE)
        assertEquals(listOf("v1", "v2"), voiceAfter.map { it.entry.id })
    }

    @Test
    fun emptyRoleFallsBackToAvailableKeys() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val liveModel = listOf(ModelQueueItem("gemini-2.5-flash-native-audio-preview-09-2025", true, ModelTier.LIVE))
        mgr.addSingleEntry(
            ApiKeyEntry("only-vis", ProviderType.GEMINI, "k1", "proj-vis", priority = 0, models = liveModel, role = KeyRole.VISION)
        )
        // No VOICE key assigned -> gracefully falls back to available Gemini key
        val voiceFallback = mgr.getCandidates(true, ModelTier.LIVE, liveOnly = true, role = KeyRole.VOICE)
        assertEquals(listOf("only-vis"), voiceFallback.map { it.entry.id })
    }

    @Test
    fun gemini20ModelsAreRemovedAndBlockedEverywhere() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val entry = ApiKeyEntry(
            id = "mix-key",
            provider = ProviderType.GEMINI,
            apiKey = "k-mix",
            projectLabel = "proj-mix",
            priority = 0,
            models = listOf(
                ModelQueueItem("gemini-2.0-flash", true, ModelTier.FAST),
                ModelQueueItem("gemini-2.0-flash-live-001", true, ModelTier.LIVE),
                ModelQueueItem("gemini-3-flash-preview", true, ModelTier.FAST)
            )
        )
        mgr.addSingleEntry(entry)
        val storedIds = mgr.keysFlow.value.first().models.map { it.modelId }
        assertFalse(storedIds.any { it.contains("2.0") })
        assertEquals(listOf("gemini-3-flash-preview"), storedIds)
        assertNull(mgr.findPinnedCandidate("gemini-2.0-flash", liveOnly = false))
    }

    @Test
    fun preemptiveSwitchTriggersTenPointsBeforeLimit() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        val entryA = ApiKeyEntry(
            id = "a",
            provider = ProviderType.GEMINI,
            apiKey = "k1",
            projectLabel = "proj-a",
            priority = 0,
            models = listOf(ModelQueueItem("gemini-3-flash-preview", true, ModelTier.FAST, dailyLimitEstimate = 100))
        )
        val entryB = ApiKeyEntry(
            id = "b",
            provider = ProviderType.GEMINI,
            apiKey = "k2",
            projectLabel = "proj-b",
            priority = 1,
            models = listOf(ModelQueueItem("gemini-3-flash-preview", true, ModelTier.FAST, dailyLimitEstimate = 100))
        )
        mgr.addSingleEntry(entryA)
        mgr.addSingleEntry(entryB)

        val first = mgr.getCandidates(true, ModelTier.FAST, preemptiveBuffer = 10).first()
        assertEquals("a", first.entry.id)

        // Consume 90 requests -> exactly 10 remaining -> triggers proactive switch to entryB!
        repeat(90) { mgr.recordRequestAttempt(first) }
        assertTrue(mgr.isNearLimit(first, buffer = 10))
        assertTrue(mgr.getUsageSnapshot(entryA, entryA.models.first(), preemptiveBuffer = 10).isNearLimit)

        val afterNearLimit = mgr.getCandidates(
            requireVision = true,
            preferredTier = ModelTier.FAST,
            pinnedModel = "gemini-3-flash-preview",
            preemptiveBuffer = 10
        )
        assertEquals("b", afterNearLimit.first().entry.id)
    }

    @Test
    fun gemini3OnlyFilterPrefersGemini3Models() {
        val mgr = KeyManager(storage = null, clock = { 1_700_000_000_000L })
        mgr.addSingleEntry(
            ApiKeyEntry(
                id = "k3",
                provider = ProviderType.GEMINI,
                apiKey = "k1",
                projectLabel = "proj-3",
                priority = 0,
                models = listOf(
                    ModelQueueItem("gemini-2.5-flash", true, ModelTier.FAST),
                    ModelQueueItem("gemini-3-flash-preview", true, ModelTier.FAST),
                    ModelQueueItem("gemini-3.1-pro-preview", true, ModelTier.STRONG)
                )
            )
        )
        val only3 = mgr.getCandidates(
            requireVision = true,
            preferredTier = ModelTier.FAST,
            preferGemini3Only = true
        )
        assertEquals(listOf("gemini-3-flash-preview", "gemini-3.1-pro-preview"), only3.map { it.model.modelId })
    }
}
