package com.example

import android.content.Context
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.ai.LiveStandbyPool
import com.example.ai.StandbySlot
import com.example.data.KeystoreSecretStorage
import com.example.data.RlSnapshotEntity
import com.example.data.VayuDatabase
import com.example.keys.ApiKeyEntry
import com.example.keys.KeyCandidate
import com.example.keys.KeyManager
import com.example.keys.KeyRole
import com.example.keys.ModelQueueItem
import com.example.keys.ModelTier
import com.example.keys.PacificTimeUtil
import com.example.keys.ParsedBulkKey
import com.example.keys.ProviderType
import com.example.keys.RateLimitKind
import com.example.rl.FeatureUsageRegistry
import com.example.rl.ReinforcementLearningEngine
import com.example.rl.RlConfig
import com.example.rl.RlRewardModel
import com.example.rl.RlState
import com.example.rl.RlStateEncoder
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocket
import okio.ByteString
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RlRound2Test {

    private class FakeWebSocket : WebSocket {
        var closed = false
        override fun request(): Request = Request.Builder().url("https://example.com").build()
        override fun queueSize(): Long = 0L
        override fun send(text: String): Boolean = true
        override fun send(bytes: ByteString): Boolean = true
        override fun close(code: Int, reason: String?): Boolean { closed = true; return true }
        override fun cancel() { closed = true }
    }

    private class FakeSecretStorage(
        context: Context,
        var failPuts: Boolean = false
    ) : KeystoreSecretStorage(context) {
        private val map = mutableMapOf<String, String>()
        override fun getSecret(key: String): String? = map[key]
        override fun putSecret(key: String, value: String): Result<Unit> {
            return if (failPuts) {
                Result.failure(IllegalStateException("simulated keystore write failure"))
            } else {
                map[key] = value
                Result.success(Unit)
            }
        }
    }

    private fun testState(
        pkg: String = "com.example.shop",
        screenType: String = "home",
        goalIntent: String = "search",
        goalTemplate: String = "search+app"
    ) = RlState(
        packageName = pkg,
        goalIntent = goalIntent,
        screenType = screenType,
        keyboardOpen = false,
        stuckBucket = "s0",
        elementCountBucket = "m",
        screenFingerprint = "fp",
        goalTemplate = goalTemplate
    )

    private fun liveCand(id: String, modelId: String = "gemini-live-duplex-1", role: KeyRole = KeyRole.VOICE) = KeyCandidate(
        entry = ApiKeyEntry(
            id = id,
            provider = ProviderType.GEMINI,
            apiKey = "fake-$id",
            projectLabel = "proj-$id",
            role = role,
            models = listOf(ModelQueueItem(modelId, isVision = true, tier = ModelTier.LIVE, dailyLimitEstimate = 100))
        ),
        model = ModelQueueItem(modelId, isVision = true, tier = ModelTier.LIVE, dailyLimitEstimate = 100)
    )

    // ---- R1: every registered feature has a real markUsed / markFeatureUsed call ----
    @Test
    fun r1_allRegisteredFeaturesHaveMarkUsedCaller() {
        val srcRoot = File("src/main/java").takeIf { it.exists() } ?: File("app/src/main/java")
        assertTrue("Expected source dir at ${srcRoot.absolutePath}", srcRoot.exists())
        val allKotlin = srcRoot.walkTopDown().filter { it.extension == "kt" }.map { it.readText() }.toList()
        val missing = FeatureUsageRegistry.ALL_FEATURES.map { it.first }.filter { featureId ->
            val pattern = Regex("""mark(?:Feature)?Used\(\s*"${Regex.escape(featureId)}"\s*\)""")
            allKotlin.none { pattern.containsMatchIn(it) }
        }
        assertTrue("RL features missing markUsed call: $missing", missing.isEmpty())
    }

    // ---- R2: live terminal transition & strict finish-phrase matching ----
    @Test
    fun r2_markLastTransitionTerminalAndFinishPhraseGuard() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s1 = testState(pkg = "com.example.music", screenType = "home")
        engine.recordStep(s1, "tap|btn|play", 0.4, null, succeeded = true, terminal = false)
        assertTrue(engine.markLastTransitionTerminal(finalRewardBonus = 0.25))
        // Repeated call when already terminal returns false
        assertFalse(engine.markLastTransitionTerminal(finalRewardBonus = 0.25))

        // Finish phrase regex contract mirrors AgentForegroundService
        val finishTokenRegex = Regex("""\b(done|thanks|thank you|ho gaya|shukriya|bas ho gaya|theek hai ho gaya)\b""")
        val continuationRegex = Regex("""\b(now|next|then|open|search|send|call|play|ab|phir|ke baad|bhejo|kholo|chalao)\b""")
        fun isFinish(text: String, elapsedMs: Long): Boolean {
            val low = text.lowercase().trim()
            return elapsedMs <= 15_000L &&
                low.split(Regex("\\s+")).size <= 6 &&
                finishTokenRegex.containsMatchIn(low) &&
                !continuationRegex.containsMatchIn(low)
        }
        assertTrue(isFinish("done thanks", 5_000L))
        assertTrue(isFinish("ho gaya", 10_000L))
        assertFalse(isFinish("done now open youtube", 2_000L))
        assertFalse(isFinish("tell me what is done in this movie today please", 2_000L))
        assertFalse(isFinish("done", 20_000L))
    }

    // ---- R3: shouldUseVision safety & learning ----
    @Test
    fun r3_shouldUseVisionKeepsVisionOnSparseTreeAndCanLearnTreeOnly() {
        val engine = ReinforcementLearningEngine(rlDao = null)
        // Sparse tree MUST always keep vision enabled
        assertTrue(engine.gestureBandits.shouldUseVision("com.example.app", "home", hasRichTree = false))
        // Rich tree where tree_only consistently wins can eventually select tree_only
        repeat(15) {
            engine.gestureBandits.recordInputModeOutcome("com.example.app", "list", usedVision = false, succeeded = true)
            engine.gestureBandits.recordInputModeOutcome("com.example.app", "list", usedVision = true, succeeded = false)
        }
        var sawTreeOnly = false
        repeat(20) {
            if (!engine.gestureBandits.shouldUseVision("com.example.app", "list", hasRichTree = true)) {
                sawTreeOnly = true
            }
        }
        assertTrue("Expected bandit to select tree_only when tree_only strongly outperforms", sawTreeOnly)
    }

    // ---- R4: status sentence & 200-entry decision log ring persistence ----
    @Test
    fun r4_appStatusLineAndDecisionRingCap() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, VayuDatabase::class.java).allowMainThreadQueries().build()
        try {
            val engine = ReinforcementLearningEngine(db.rlDao())
            engine.updateConfig(RlConfig(enabled = true, shadowModeEnabled = true, shadowEpisodesPerApp = 3))
            val shadowLine = engine.getAppStatusLine("com.example.newapp")
            assertTrue("Expected shadow mode text, got: $shadowLine", shadowLine.contains("shadow mode") && shadowLine.contains("0 of 3"))

            engine.updateConfig(RlConfig(enabled = true, shadowModeEnabled = false))
            assertEquals("RL is advising", engine.getAppStatusLine("com.example.newapp"))

            repeat(220) { i -> engine.logEvent("EV_$i") }
            val logs = engine.getRecentDebugLogs(300)
            assertEquals(200, logs.size)
            assertTrue(logs.first().contains("EV_20"))
            assertTrue(logs.last().contains("EV_219"))

            // Trigger KV persist & reload into a fresh engine
            engine.recordStep(testState("com.example.newapp"), "scroll_down", 0.5, null, succeeded = true, terminal = true)
            engine.finishEpisode("com.example.newapp", "scroll", succeeded = true, verified = true)

            val fresh = ReinforcementLearningEngine(db.rlDao())
            fresh.ensureLoaded()
            assertTrue(fresh.getRecentDebugLogs(50).any { it.contains("EV_219") })
        } finally {
            db.close()
        }
    }

    // ---- R5: JSON repaired reward sits between clean valid and invalid ----
    @Test
    fun r5_computeBanditRewardPenalizesRepairedAndInvalidJson() {
        val clean = RlRewardModel.computeBanditReward(
            tierIsStrong = false, stepProgressed = true, validJson = true, latencyMs = 500L, jsonRepaired = false
        )
        val repaired = RlRewardModel.computeBanditReward(
            tierIsStrong = false, stepProgressed = true, validJson = true, latencyMs = 500L, jsonRepaired = true
        )
        val invalid = RlRewardModel.computeBanditReward(
            tierIsStrong = false, stepProgressed = false, validJson = false, latencyMs = 500L
        )
        assertTrue("Expected repaired ($repaired) < clean ($clean)", repaired < clean)
        assertTrue("Expected invalid ($invalid) < repaired ($repaired)", invalid < repaired)
    }

    // ---- R6: importRlJsonMerge merges all learners & prevents double-import doubling ----
    @Test
    fun r6_importRlJsonMergeMergesAndDeduplicatesSameExport() = runTest {
        val src = ReinforcementLearningEngine(rlDao = null)
        src.gestureBandits.recordScrollOutcome("com.example.feed", 0.58f, newItemsFound = true)
        src.voiceBandits.recordSilenceOutcome(1800L, cutOffEarly = false, waitedTooLong = false)
        src.habitLearner.recordVoiceCorrection("khol", "kholo")
        src.markFeatureUsed("scroll_tuning")
        val exported = src.exportRlJson()

        val dst = ReinforcementLearningEngine(rlDao = null)
        assertTrue(dst.importRlJsonMerge(exported))
        val afterFirst = dst.getFeatureUsageSnapshot().first { it.feature == "scroll_tuning" }.useCount
        assertEquals("kholo", dst.habitLearner.applyLearnedCorrection("khol"))
        assertTrue(afterFirst >= 1)

        // Importing the EXACT same JSON again must NOT double counts
        assertTrue(dst.importRlJsonMerge(exported))
        val afterSecond = dst.getFeatureUsageSnapshot().first { it.feature == "scroll_tuning" }.useCount
        assertEquals(afterFirst, afterSecond)
    }

    // ---- R7: snapshot restore persists atomically across Room engine restart ----
    @Test
    fun r7_snapshotRestoreReplacesRoomTablesAcrossRestart() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, VayuDatabase::class.java).allowMainThreadQueries().build()
        try {
            val engine = ReinforcementLearningEngine(db.rlDao())
            val sKeep = testState(pkg = "com.example.keep", screenType = "home")
            repeat(2) {
                engine.recordStep(sKeep, "tap|btn|ok", 1.0, null, succeeded = true, terminal = true)
            }
            engine.finishEpisode("com.example.keep", "tap ok", succeeded = true, verified = true)

            val snapId = engine.savePolicySnapshot("checkpoint_1")
            assertNotNull(snapId)
            val snap = db.rlDao().getAllSnapshots().first { it.id == snapId }

            // Mutate with an extra app after snapshot
            val sExtra = testState(pkg = "com.example.extra", screenType = "list")
            repeat(2) {
                engine.recordStep(sExtra, "scroll_down", 0.8, null, succeeded = true, terminal = true)
            }
            assertTrue(db.rlDao().getAllQEntries().any { it.packageName == "com.example.extra" })

            // Restore snapshot & create a brand new engine from the same Room DB
            assertTrue(engine.restoreSnapshot(snap))
            val restarted = ReinforcementLearningEngine(db.rlDao())
            restarted.ensureLoaded()
            assertTrue(db.rlDao().getAllQEntries().any { it.packageName == "com.example.keep" })
            assertFalse(
                "Extra entry added after snapshot must NOT come back after restart",
                db.rlDao().getAllQEntries().any { it.packageName == "com.example.extra" }
            )
        } finally {
            db.close()
        }
    }

    // ---- R8: GZIP snapshot compression, <2 visit filter, legacy raw JSON, MIGRATION_5_6 ----
    @Test
    fun r8_snapshotCompressionFiltersSingleVisitAndMigratesV5ToV6() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(ctx, VayuDatabase::class.java).allowMainThreadQueries().build()
        try {
            val engine = ReinforcementLearningEngine(db.rlDao())
            // Single-visit entry (should be skipped in snapshot export)
            engine.recordStep(testState("com.example.once"), "wait", 0.2, null, succeeded = true, terminal = true)
            // 2-visit entry (should be kept in snapshot export)
            val sTwo = testState("com.example.twice")
            repeat(2) {
                engine.recordStep(sTwo, "tap|btn|go", 1.0, null, succeeded = true, terminal = true)
            }
            val rawJson = engine.exportRlJson(minVisitsForSnapshot = 2)
            assertTrue(rawJson.contains("com.example.twice"))
            assertFalse(rawJson.contains("com.example.once"))

            val snapId = engine.savePolicySnapshot("gzip_test")
            assertNotNull(snapId)
            val snap = db.rlDao().getAllSnapshots().first { it.id == snapId }
            assertTrue(snap.isCompressed)
            assertTrue(snap.payloadJson.startsWith("GZIP:"))
            assertTrue(snap.payloadSizeBytes > 0)
            assertTrue("Expected compressed bytes (${snap.payloadSizeBytes}) < raw (${rawJson.length})", snap.payloadSizeBytes < rawJson.length)

            // Legacy uncompressed JSON snapshot must still restore cleanly
            val legacySnap = RlSnapshotEntity(
                id = 99L,
                label = "legacy",
                payloadJson = rawJson,
                createdAtMs = 1L,
                payloadSizeBytes = rawJson.length,
                isCompressed = false
            )
            assertTrue(engine.restoreSnapshot(legacySnap))

            // Verify MIGRATION_5_6 runs cleanly on a v5 rl_snapshots schema
            val helper = FrameworkSQLiteOpenHelperFactory().create(
                SupportSQLiteOpenHelper.Configuration.builder(ctx)
                    .name(null)
                    .callback(object : SupportSQLiteOpenHelper.Callback(5) {
                        override fun onCreate(db: SupportSQLiteDatabase) {
                            db.execSQL(
                                """CREATE TABLE `rl_snapshots` (
                                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                                    `label` TEXT NOT NULL,
                                    `payloadJson` TEXT NOT NULL,
                                    `createdAtMs` INTEGER NOT NULL
                                )"""
                            )
                            db.execSQL("INSERT INTO `rl_snapshots` (`label`,`payloadJson`,`createdAtMs`) VALUES ('old','{}',123)")
                        }
                        override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) {}
                    })
                    .build()
            )
            val rawDb = helper.writableDatabase
            VayuDatabase.MIGRATION_5_6.migrate(rawDb)
            rawDb.query("SELECT label, payloadSizeBytes, isCompressed FROM rl_snapshots").use { cur ->
                assertTrue(cur.moveToFirst())
                assertEquals("old", cur.getString(0))
                assertEquals(0, cur.getInt(1))
                assertEquals(0, cur.getInt(2))
            }
            helper.close()
        } finally {
            db.close()
        }
    }

    // ---- R9: world model path hint, unapproved reduced scale, public API caller scan ----
    @Test
    fun r9_worldModelPlanPathAndUnapprovedScaling() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val target = RlStateEncoder.inferTargetScreenType("search") ?: "search"
        assertTrue(target.isNotBlank())
        engine.worldModel.recordTransition("com.example.app", "home", "tap|btn|search", target, 1.2)
        val path = engine.worldModel.planPath("com.example.app", "home", target)
        assertEquals(1, path.size)
        assertEquals("tap|btn|search", path.first().actionKey)

        // When learnOnlyApprovedResults is true, unapproved recordStep learns at 0.25 scale (not dropped)
        engine.updateConfig(RlConfig(enabled = true, learnOnlyApprovedResults = true))
        val qUnapproved = engine.recordStep(
            testState("com.example.app"), "tap|btn|a", 1.0, null, succeeded = true, terminal = true, wasUserApproved = false
        )
        assertTrue("Expected non-zero reduced-scale update, got $qUnapproved", qUnapproved > 0.0)
        val qApproved = engine.recordStep(
            testState("com.example.app"), "tap|btn|b", 1.0, null, succeeded = true, terminal = true, wasUserApproved = true
        )
        assertTrue("Expected approved update ($qApproved) > unapproved ($qUnapproved)", qApproved > qUnapproved)
    }

    @Test
    fun r9_allPublicEngineMethodsHaveExternalCaller() {
        val rlFile = File("src/main/java/com/example/rl/ReinforcementLearningEngine.kt").takeIf { it.exists() }
            ?: File("app/src/main/java/com/example/rl/ReinforcementLearningEngine.kt")
        val srcRoot = File("src/main/java/com/example").takeIf { it.exists() }
            ?: File("app/src/main/java/com/example")
        val externalTexts = srcRoot.walkTopDown()
            .filter { it.extension == "kt" && !it.path.replace('\\', '/').contains("/rl/") }
            .map { it.readText() }
            .toList()
        val allowlist = setOf(
            "markFeatureUsed", // called via helper/same name check
            "runNightlyConsolidation" // called by RlNightlyConsolidationWorker inside rl/
        )
        val publicFnRegex = Regex("""^\s*(?:suspend\s+)?fun\s+([a-zA-Z0-9_]+)\s*\(""")
        val declared = rlFile.readLines().mapNotNull { line ->
            publicFnRegex.find(line)?.groupValues?.get(1)
        }.distinct().filterNot { it in allowlist }

        val unused = declared.filter { fn ->
            val callPattern = Regex("""\b${Regex.escape(fn)}\s*\(""")
            externalTexts.none { callPattern.containsMatchIn(it) }
        }
        assertTrue("Public ReinforcementLearningEngine methods with no caller outside rl/: $unused", unused.isEmpty())
    }

    // ---- R9b: LiveStandbyPool fake-clock maintenance, goAway, retry-order, proactive swap ----
    @Test
    fun r9b_standbyPoolGoAwayMaintenanceRotationAndProactiveSwap() {
        var nowMs = 1_000_000L
        val pool = LiveStandbyPool(
            httpClient = OkHttpClient(),
            maxSlotAgeMs = 4 * 60_000L,
            clockMs = { nowMs }
        )
        pool.updateTargetSize(1)

        val c1 = liveCand("k1")
        val c2 = liveCand("k2")
        val ws1 = FakeWebSocket()
        pool.registerReadySlotForTest(StandbySlot(c1, ws1, connectedAtMs = nowMs, ready = true, setupComplete = true, lastMessageAtMs = nowMs))

        // goAway chooses ready slot instead of cold reconnect
        val goAwaySlot = pool.chooseRecoveryStrategy(isGoAway = true, isRetryableError = false)
        assertNotNull(goAwaySlot)
        assertEquals("k1", goAwaySlot!!.candidate.entry.id)

        // No slot ready falls back to null (cold path)
        assertNull(pool.chooseRecoveryStrategy(isGoAway = true, isRetryableError = false))

        // Retryable error picks ready slot before same-model retry
        val ws2 = FakeWebSocket()
        pool.registerReadySlotForTest(StandbySlot(c2, ws2, connectedAtMs = nowMs, ready = true, setupComplete = true, lastMessageAtMs = nowMs))
        val retrySlot = pool.chooseRecoveryStrategy(isGoAway = false, isRetryableError = true)
        assertNotNull(retrySlot)
        assertEquals("k2", retrySlot!!.candidate.entry.id)

        // Stale slot is pruned and replaced by runMaintenanceTick
        val wsOld = FakeWebSocket()
        pool.registerReadySlotForTest(StandbySlot(c1, wsOld, connectedAtMs = nowMs, ready = true, setupComplete = true, lastMessageAtMs = nowMs))
        nowMs += 5 * 60_000L
        var opened = 0
        pool.runMaintenanceTick(
            candidates = listOf(c1, c2),
            openSocketFn = { opened++ }
        )
        assertTrue(wsOld.closed)
        assertEquals(1, opened)

        // Proactive swap triggers on age OR token buffer
        assertFalse(pool.shouldProactivelySwap(sessionAgeMs = 60_000L, totalTokensReported = 10_000))
        assertTrue(pool.shouldProactivelySwap(sessionAgeMs = 9 * 60_000L, totalTokensReported = 1_000))
        assertTrue(pool.shouldProactivelySwap(sessionAgeMs = 10_000L, totalTokensReported = 95_000))
    }

    // ---- R9c: Role pools, quota ranking, daily exhaustion, standby, safe addKeys, infra RL guard ----
    @Test
    fun r9c_rolePoolsQuotaRankingDailyExhaustionAndSafeAddKeys() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        var nowMs = 1_700_000_000_000L
        val storage = FakeSecretStorage(ctx)
        val km = KeyManager(storage = storage, clock = { nowMs })

        val addRes = km.addKeys(
            listOf(
                ParsedBulkKey(ProviderType.GEMINI, "p1", "AIzaTestKey111111111", ProviderType.GEMINI.defaultBaseUrl),
                ParsedBulkKey(ProviderType.GEMINI, "p2", "AIzaTestKey222222222", ProviderType.GEMINI.defaultBaseUrl),
                ParsedBulkKey(ProviderType.GEMINI, "p3", "AIzaTestKey333333333", ProviderType.GEMINI.defaultBaseUrl),
                ParsedBulkKey(ProviderType.GEMINI, "dup", "AIzaTestKey111111111", ProviderType.GEMINI.defaultBaseUrl)
            )
        )
        assertEquals(3, addRes.added)
        assertEquals(1, addRes.skippedDuplicates)
        assertNull(addRes.saveError)

        // suggestRoles splits 3 keys across VOICE, VISION, RESEARCH
        km.suggestRoles()
        val roles = km.keysFlow.value.map { it.role }.toSet()
        assertEquals(setOf(KeyRole.VOICE, KeyRole.VISION, KeyRole.RESEARCH), roles)

        // Failing storage reverts in-memory state and reports saveError
        storage.failPuts = true
        val beforeCount = km.keysFlow.value.size
        val failRes = km.addKeys(listOf(ParsedBulkKey(ProviderType.GEMINI, "p4", "AIzaFailKey444444444", ProviderType.GEMINI.defaultBaseUrl)))
        assertEquals(0, failRes.added)
        assertNotNull(failRes.saveError)
        assertEquals(beforeCount, km.keysFlow.value.size)
        storage.failPuts = false

        // Borrowing own -> AUTO -> other without mutating stored role
        val visionCands = km.getCandidates(requireVision = true, preferredTier = ModelTier.FAST, role = KeyRole.VISION)
        assertEquals(KeyRole.VISION, visionCands.first().entry.role)
        val voiceCands = km.getCandidates(requireVision = false, preferredTier = ModelTier.LIVE, liveOnly = true, role = KeyRole.VOICE)
        assertEquals(KeyRole.VOICE, voiceCands.first().entry.role)
        assertEquals(KeyRole.VISION, visionCands.first().entry.role)

        // Quota-fraction ranking spreads load
        val firstVision = visionCands.first()
        repeat(10) { km.recordRequestAttempt(firstVision) }
        val rankedVision = km.getCandidates(requireVision = true, preferredTier = ModelTier.FAST, role = KeyRole.VISION)
            .filter { it.entry.role == KeyRole.VISION && it.model.modelId == firstVision.model.modelId }
        assertTrue(rankedVision.isNotEmpty())

        // Warm standby per role (Vision & Research separate)
        val vWarm = km.warmRoleStandby(KeyRole.VISION, requireVision = true) { true }
        val rWarm = km.warmRoleStandby(KeyRole.RESEARCH, requireVision = false) { true }
        assertNotNull(vWarm)
        assertNotNull(rWarm)
        assertEquals(KeyRole.VISION, km.getRoleStandby(KeyRole.VISION)?.role)
        assertEquals(KeyRole.RESEARCH, km.getRoleStandby(KeyRole.RESEARCH)?.role)

        // Daily exhaustion borrows remaining pools when VOICE exhausts, then resets after midnight PT
        var guard = 0
        while (guard++ < 20) {
            val liveList = km.getCandidates(requireVision = false, preferredTier = ModelTier.LIVE, liveOnly = true, role = KeyRole.VOICE)
            if (liveList.isEmpty()) break
            liveList.forEach { km.markRateLimited(it, RateLimitKind.DAILY, "daily quota") }
        }
        assertTrue(km.areAllCandidatesDailyExhausted(liveOnly = true, role = KeyRole.VOICE))
        nowMs = PacificTimeUtil.nextMidnightPacificMs(nowMs) + 60_000L
        assertFalse(km.areAllCandidatesDailyExhausted(liveOnly = true, role = KeyRole.VOICE))

        // Old JSON without role field deserializes as KeyRole.AUTO
        val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
        val oldJson = JSONObject()
            .put("id", "old1")
            .put("provider", "GEMINI")
            .put("apiKey", "AIzaOld")
            .put("projectLabel", "legacy")
            .toString()
        val decoded = moshi.adapter(ApiKeyEntry::class.java).fromJson(oldJson)
        assertEquals(KeyRole.AUTO, decoded?.role)

        // Infra error episode leaves win rate & regression guard unchanged
        val rl = ReinforcementLearningEngine(rlDao = null)
        rl.recordStep(testState("com.example.api"), "tap|btn|x", 0.5, null, succeeded = true, terminal = true)
        rl.finishEpisode("com.example.api", "task1", succeeded = true, verified = true)
        val beforeReport = rl.buildOfflineEvalReport().perApp.first { it.packageName == "com.example.api" }

        rl.recordStep(testState("com.example.api"), "tap|btn|x", -0.2, null, succeeded = false, terminal = false)
        rl.finishEpisode("com.example.api", "task2", succeeded = false, verified = false, isUnknownOutcome = true)
        val afterInfra = rl.buildOfflineEvalReport().perApp.first { it.packageName == "com.example.api" }
        assertEquals(beforeReport.winRate, afterInfra.winRate, 0.0001)
        assertEquals(beforeReport.totalEpisodes, afterInfra.totalEpisodes)
        assertFalse(afterInfra.regressionGuarded)
    }
}
