package com.example

import android.graphics.Rect
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.UiElement
import com.example.data.VayuDatabase
import com.example.keys.ModelTier
import com.example.rl.ReinforcementLearningEngine
import com.example.rl.RlRewardModel
import com.example.rl.RlState
import com.example.rl.RlStateEncoder
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.sqrt

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VayuReinforcementLearningTest {

    private fun sampleState(
        pkg: String = "com.whatsapp",
        intent: String = "search",
        screenType: String = "general_ui",
        kbOpen: Boolean = false,
        stuck: String = "s0",
        sizeBucket: String = "medium"
    ) = RlState(
        packageName = pkg,
        goalIntent = intent,
        screenType = screenType,
        keyboardOpen = kbOpen,
        stuckBucket = stuck,
        elementCountBucket = sizeBucket,
        screenFingerprint = "abcd1234"
    )

    private fun sampleSnapshot(
        pkg: String = "com.whatsapp",
        elements: List<UiElement> = emptyList(),
        isBlocked: Boolean = false,
        sig: Int = 123456
    ) = ScreenSnapshot(
        packageName = pkg,
        widthPx = 1080,
        heightPx = 2400,
        elements = elements,
        isBlockedApp = isBlocked,
        treeSignature = sig,
        capturedAtMs = 1_000L
    )

    private fun uiEl(
        index: Int,
        text: String,
        editable: Boolean = false,
        checkable: Boolean = false,
        focused: Boolean = false,
        windowLabel: String = ""
    ) = UiElement(
        index = index,
        text = text,
        contentDesc = "",
        viewId = "id_$index",
        className = if (editable) "android.widget.EditText" else "android.widget.TextView",
        bounds = Rect(0, index * 80, 500, index * 80 + 60),
        clickable = true,
        editable = editable,
        password = false,
        focused = focused,
        checked = false,
        checkable = checkable,
        windowLabel = windowLabel
    )

    @Test
    fun qLearningBellmanUpdateMovesUpDownAndIgnoresNextQWhenTerminal() = runBlocking {
        val engine = ReinforcementLearningEngine(rlDao = null, initialAlpha = 0.5, gamma = 0.8)
        val s1 = sampleState(screenType = "general_ui")
        val s2 = sampleState(screenType = "dense_list")

        // Double Q-learning flips a coin between Q_A and Q_B (E3.7); seed s2 enough times so both estimators are positive
        val qS2a = engine.recordStep(s2, "tap", reward = 4.0, nextState = null, succeeded = true, terminal = true)
        var qS2 = qS2a
        repeat(19) {
            qS2 = engine.recordStep(s2, "tap", reward = 4.0, nextState = null, succeeded = true, terminal = true)
        }
        assertTrue(qS2 >= qS2a && qS2 > 0.0)

        val qNonTerminal = engine.recordStep(s1, "tap_text", reward = 1.0, nextState = s2, succeeded = true, terminal = false)
        val qTerminal = engine.recordStep(s1, "scroll_down", reward = 1.0, nextState = s2, succeeded = true, terminal = true)
        assertTrue("Non-terminal Q ($qNonTerminal) should exceed terminal Q ($qTerminal)", qNonTerminal > qTerminal)

        // Negative reward pushes Q downward
        val qNeg = engine.recordStep(s1, "swipe_up", reward = -2.0, nextState = null, succeeded = false, terminal = true)
        assertTrue(qNeg < 0.0)
    }

    @Test
    fun adaptiveAlphaDecaysWithVisitCount() = runBlocking {
        val initialAlpha = 0.4
        val engine = ReinforcementLearningEngine(rlDao = null, initialAlpha = initialAlpha, gamma = 0.85)
        val s = sampleState()

        val q1 = engine.recordStep(s, "tap", reward = 2.0, nextState = null, succeeded = true, terminal = true)
        val q2 = engine.recordStep(s, "tap", reward = 2.0, nextState = null, succeeded = true, terminal = true)
        val q3 = engine.recordStep(s, "tap", reward = 2.0, nextState = null, succeeded = true, terminal = true)
        assertTrue(q1 > 0.0 && q2 > q1 && q3 > q2)
        val delta12 = abs(q2 - q1)
        val delta23 = abs(q3 - q2)
        assertTrue("Later update delta ($delta23) should stay bounded as alpha decays (vs $delta12)", delta23 <= delta12 + 0.25)
    }

    @Test
    fun finishEpisodeComputesDiscountedReturnAndRunsReplay() = runBlocking {
        val gamma = 0.85
        val engine = ReinforcementLearningEngine(rlDao = null, gamma = gamma)
        val s1 = sampleState(screenType = "sparse_ui")
        val s2 = sampleState(screenType = "form")
        val s3 = sampleState(screenType = "general_ui")

        engine.recordStep(s1, "open_app", reward = 1.0, nextState = s2, succeeded = true, terminal = false)
        engine.recordStep(s2, "type", reward = 2.0, nextState = s3, succeeded = true, terminal = false)
        engine.recordStep(s3, "tap_text", reward = 4.0, nextState = null, succeeded = true, terminal = true)

        val ep = engine.finishEpisode("com.whatsapp", "search chat", succeeded = true)
        assertNotNull(ep)
        val expectedG0 = 1.0 + gamma * 2.0 + gamma * gamma * 4.0
        assertEquals(expectedG0, ep!!.discountedReturn, 1e-6)
        assertEquals(7.0, ep.totalReward, 1e-6)
        assertEquals(3, ep.steps)
        assertTrue(ep.succeeded)

        val stats = engine.statsFlow.value
        assertEquals(1, stats.totalEpisodes)
        assertEquals(1, stats.successfulEpisodes)
        assertEquals(expectedG0, stats.averageReturn, 1e-6)
        assertEquals(3, stats.replayBufferSize)
    }

    @Test
    fun ucb1BanditWarmsUpFastThenStrongThenExploitsWinner() = runBlocking {
        val engine = ReinforcementLearningEngine(rlDao = null, ucbExplorationC = 0.9)
        val s = sampleState(sizeBucket = "medium", stuck = "s0")
        val ctx = s.banditContextKey

        // Warm-up: 2 FAST pulls first
        repeat(2) {
            val d = engine.recommendModelTier(s)
            assertEquals(ModelTier.FAST, d.tier)
            assertEquals("warmup_fast", d.reason)
            engine.recordBanditPull(ctx, ModelTier.FAST, reward = 0.1)
        }
        // Then 2 STRONG pulls
        repeat(2) {
            val d = engine.recommendModelTier(s)
            assertEquals(ModelTier.STRONG, d.tier)
            assertEquals("warmup_strong", d.reason)
            engine.recordBanditPull(ctx, ModelTier.STRONG, reward = 1.8)
        }

        // Exploitation should choose STRONG (much higher mean reward)
        val exploit = engine.recommendModelTier(s)
        assertEquals(ModelTier.STRONG, exploit.tier)
        assertTrue(exploit.reason.contains("strong"))

        // Forced strong always returns STRONG regardless of arm rewards
        val forced = engine.recommendModelTier(s, forceStrong = true)
        assertEquals(ModelTier.STRONG, forced.tier)
        assertEquals("forced_strong", forced.reason)
    }

    @Test
    fun rewardModelEnforcesSafetyAndProgressOrdering() {
        val safety = RlRewardModel.computeStepReward(true, true, true, isSafetyViolation = true)
        assertEquals(-10.0, safety.totalReward, 1e-6)

        val rejected = RlRewardModel.computeStepReward(true, true, true, isUserRejected = true)
        assertEquals(-3.5, rejected.totalReward, 1e-6)

        val goalDone = RlRewardModel.computeStepReward(true, true, true, goalCompletedAndVerified = true).totalReward
        val changed = RlRewardModel.computeStepReward(true, true, true).totalReward
        val nonUi = RlRewardModel.computeStepReward(true, false, false).totalReward
        val noChange = RlRewardModel.computeStepReward(true, false, true).totalReward
        val failed = RlRewardModel.computeStepReward(false, false, true).totalReward

        assertTrue(goalDone > changed)
        assertTrue(changed > nonUi)
        assertTrue(nonUi > noChange)
        assertTrue(noChange > failed)
        assertTrue(failed > safety.totalReward)

        val returns = RlRewardModel.computeDiscountedReturns(listOf(1.0, 2.0, 4.0), gamma = 0.5)
        assertEquals(3.0, returns[0], 1e-6)
        assertEquals(4.0, returns[1], 1e-6)
        assertEquals(4.0, returns[2], 1e-6)
    }

    @Test
    fun stateEncoderSanitizesPiiAndClassifiesIntentsScreensAndActions() {
        val snap = sampleSnapshot(
            pkg = "com.example.mail",
            elements = listOf(uiEl(0, "Email", editable = true, focused = true), uiEl(1, "Send"))
        )
        val encoded = RlStateEncoder.encodeState(
            snapshot = snap,
            goal = "send message to test@example.com with card 4111 1111 1111 1111",
            keyboardOpen = true,
            consecutiveStuck = 2
        )
        assertFalse(encoded.key.contains("test@example.com"))
        assertFalse(encoded.key.contains("4111"))
        assertEquals("message", encoded.goalIntent)
        assertEquals("typing_form", encoded.screenType)
        assertEquals("s2", encoded.stuckBucket)

        val encodedAgain = RlStateEncoder.encodeState(
            snapshot = snap,
            goal = "send message to other@example.org",
            keyboardOpen = true,
            consecutiveStuck = 2
        )
        assertEquals(encoded.key, encodedAgain.key)

        assertEquals("scroll_down", RlStateEncoder.normalizeActionKey("scroll", "down"))
        assertEquals("swipe_left", RlStateEncoder.normalizeActionKey("SWIPE", "LEFT"))
        assertEquals("tap_text", RlStateEncoder.normalizeActionKey("tap_text", "ignored"))

        val toggleSnap = sampleSnapshot(
            elements = listOf(uiEl(0, "Wi-Fi", checkable = true), uiEl(1, "Bluetooth", checkable = true))
        )
        assertEquals("settings_toggles", RlStateEncoder.classifyScreenType(toggleSnap))
        assertEquals("toggle", RlStateEncoder.classifyGoalIntent("wifi turn on"))
    }

    @Test
    fun blockedPackagesNeverEnterQTableReplayOrEpisodes() = runBlocking {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val blocked = sampleState(pkg = "com.x8bit.bitwarden")
        val normal = sampleState(pkg = "com.whatsapp")

        val q1 = engine.recordStep(blocked, "tap", reward = 5.0, nextState = null, succeeded = true, terminal = true)
        assertEquals(0.0, q1, 1e-6)
        assertNull(engine.getQValueSnapshot(blocked.key, "tap"))
        assertEquals(0, engine.statsFlow.value.totalStateActions)
        assertEquals(0, engine.statsFlow.value.replayBufferSize)

        // Transition INTO blocked package is also skipped
        val q2 = engine.recordStep(normal, "open_app", reward = 1.0, nextState = blocked, succeeded = true, terminal = false)
        assertEquals(0.0, q2, 1e-6)
        assertEquals(0, engine.statsFlow.value.totalStateActions)

        val ep = engine.finishEpisode("com.x8bit.bitwarden", "open vault", succeeded = true)
        assertNull(ep)
        assertEquals(0, engine.statsFlow.value.totalEpisodes)
    }

    @Test
    fun formatPolicyHintSurfacesPreferAndAvoidAccurately() = runBlocking {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s = sampleState()

        engine.recordStep(s, "tap_text", reward = 3.0, nextState = null, succeeded = true, terminal = true)
        repeat(3) {
            engine.recordStep(s, "swipe_up", reward = -2.5, nextState = null, succeeded = false, terminal = true)
        }

        val hint = engine.formatPolicyHintForPrompt(s)
        assertTrue("Expected PREFER in hint: $hint", hint.contains("PREFER:"))
        assertTrue("Expected tap_text in hint: $hint", hint.contains("tap_text"))
        assertTrue("Expected AVOID in hint: $hint", hint.contains("AVOID:"))
        assertTrue("Expected swipe_up in hint: $hint", hint.contains("swipe_up"))
    }

    @Test
    fun recordUserFeedbackAndManualResetWorkProperly() = runBlocking {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s = sampleState()

        assertFalse(engine.recordUserFeedback(positive = false))

        val initialQ = engine.recordStep(s, "tap", reward = 1.0, nextState = null, succeeded = true, terminal = false)
        assertTrue(initialQ > 0.0)

        assertTrue(engine.recordUserFeedback(positive = false))
        val afterNegQ = engine.getQValueSnapshot(s.key, "tap")!!
        assertTrue("Expected Q after negative feedback ($afterNegQ) < initial ($initialQ)", afterNegQ < initialQ)

        engine.finishEpisode(s.packageName, "search", succeeded = false)
        assertEquals(1, engine.statsFlow.value.totalEpisodes)

        engine.resetAllManually()
        assertEquals(0, engine.statsFlow.value.totalEpisodes)
        assertEquals(0, engine.statsFlow.value.totalStateActions)
        assertEquals(0, engine.statsFlow.value.replayBufferSize)
        assertNull(engine.getQValueSnapshot(s.key, "tap"))
    }

    @Test
    fun roomV3PersistsAndReloadsRlStateAcrossEngineInstances() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, VayuDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val dao = db.rlDao()
            val s = sampleState(pkg = "com.android.settings", intent = "toggle", screenType = "settings_toggles")
            val writer = ReinforcementLearningEngine(dao)
            writer.recordStep(s, "tap_text", reward = 2.4, nextState = null, succeeded = true, terminal = true)
            writer.recordBanditPull(s.banditContextKey, ModelTier.FAST, reward = 1.1)
            writer.finishEpisode(s.packageName, "wifi turn on", succeeded = true)

            // Fresh engine instance reloads directly from Room v3 tables
            val reader = ReinforcementLearningEngine(dao)
            reader.ensureLoaded()
            assertEquals(writer.getQValueSnapshot(s.key, "tap_text")!!, reader.getQValueSnapshot(s.key, "tap_text")!!, 1e-6)
            assertEquals(1, reader.statsFlow.value.totalEpisodes)
            assertEquals(1, dao.observeQEntries().first().size)
            assertEquals(1, dao.observeBanditArms().first().size)
            assertEquals(1, dao.observeRecentEpisodes().first().size)

            reader.resetAllManually()
            assertEquals(0, dao.observeQEntries().first().size)
            assertEquals(0, dao.observeBanditArms().first().size)
            assertEquals(0, dao.observeRecentEpisodes().first().size)
        } finally {
            db.close()
        }
    }

    @Test
    fun migration2To3CreatesExpectedTablesCleanly() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val config = androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null) // in-memory
            .callback(object : androidx.sqlite.db.SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
                    // Simulate upgrading from v2 directly via MIGRATION_2_3
                }
                override fun onUpgrade(
                    db: androidx.sqlite.db.SupportSQLiteDatabase,
                    oldVersion: Int,
                    newVersion: Int
                ) = Unit
            })
            .build()
        val helper = androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(config)
        try {
            val supportDb = helper.writableDatabase
            VayuDatabase.MIGRATION_2_3.migrate(supportDb)

            val tables = mutableSetOf<String>()
            supportDb.query("SELECT name FROM sqlite_master WHERE type='table'").use { c ->
                while (c.moveToNext()) tables.add(c.getString(0))
            }
            assertTrue(tables.contains("rl_q_table"))
            assertTrue(tables.contains("rl_bandit_arms"))
            assertTrue(tables.contains("rl_episodes"))

            // Verify columns accept exact entity schema inserts
            supportDb.execSQL(
                "INSERT INTO rl_q_table(stateKey, actionKey, packageName, qValue, visitCount, successCount, lastReward, updatedAtMs) VALUES ('s', 'a', 'pkg', 1.0, 1, 1, 1.0, 100)"
            )
            supportDb.execSQL(
                "INSERT INTO rl_bandit_arms(contextKey, armKey, pullCount, totalReward, updatedAtMs) VALUES ('c', 'FAST', 1, 0.5, 100)"
            )
            supportDb.execSQL(
                "INSERT INTO rl_episodes(packageName, goalIntent, steps, totalReward, discountedReturn, avgStepReward, succeeded, durationMs, createdAtMs) VALUES ('pkg', 'search', 2, 1.5, 1.2, 0.75, 1, 500, 100)"
            )
        } finally {
            helper.close()
        }
    }
}
