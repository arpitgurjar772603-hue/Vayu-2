package com.example

import com.example.accessibility.ScreenSnapshot
import com.example.accessibility.UiElement
import com.example.rl.ReinforcementLearningEngine
import com.example.rl.RlAppStatus
import com.example.rl.RlConfig
import com.example.rl.RlExplorationMode
import com.example.rl.RlRewardModel
import com.example.rl.RlState
import com.example.rl.RlStateEncoder
import com.example.rl.RlTraceSimulator
import android.graphics.Rect
import com.example.keys.ModelTier
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RlAuditFixesTest {

    private fun testState(
        pkg: String = "com.example.shop",
        screenType: String = "general_ui",
        goalIntent: String = "search",
        goalTemplate: String = "search+app",
        kb: Boolean = false
    ) = RlState(
        packageName = pkg,
        goalIntent = goalIntent,
        screenType = screenType,
        keyboardOpen = kb,
        stuckBucket = "s0",
        elementCountBucket = "m",
        screenFingerprint = "fp1",
        goalTemplate = goalTemplate
    )

    @Test
    fun a1_safeExploration_respectsModeAndSafeActions() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        engine.updateConfig(RlConfig(enabled = true, explorationMode = RlExplorationMode.OFF, shadowModeEnabled = false))
        assertNull(engine.maybeExploreSafeAction(testState(), listOf("scroll_down", "back")))

        engine.updateConfig(RlConfig(enabled = true, explorationMode = RlExplorationMode.NORMAL, shadowModeEnabled = false))
        // Unsafe candidates must never be picked
        assertNull(engine.maybeExploreSafeAction(testState(), listOf("tap|btn|delete", "pay_now")))
        // Safe candidates are allowed
        var picked: String? = null
        repeat(60) {
            if (picked == null) {
                picked = engine.maybeExploreSafeAction(testState(), listOf("scroll_down", "scroll_up", "back", "wait"))
            }
        }
        if (picked != null) {
            assertTrue(picked in setOf("scroll_down", "scroll_up", "back", "wait"))
        }
    }

    @Test
    fun a2_b2_provenRoutine_requiresVerifiedSuccessAndDropsOnFailure() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s1 = testState(pkg = "com.example.notes", goalTemplate = "create_note")
        val s2 = testState(pkg = "com.example.notes", screenType = "typing_form", goalTemplate = "create_note")

        // Unverified successes must NOT save a routine
        repeat(2) {
            engine.recordStep(s1, "tap|btn|new", 0.5, s2, succeeded = true, terminal = false)
            engine.recordStep(s2, "type|input|body", 2.0, null, succeeded = true, terminal = true)
            engine.finishEpisode("com.example.notes", "create note", succeeded = true, verified = false)
        }
        assertTrue(engine.getProvenRoutine("com.example.notes", "create_note").isEmpty())

        // Verified successes DO save a routine (>=2)
        repeat(2) {
            engine.recordStep(s1, "tap|btn|new", 0.5, s2, succeeded = true, terminal = false)
            engine.recordStep(s2, "type|input|body", 2.0, null, succeeded = true, terminal = true)
            engine.finishEpisode("com.example.notes", "create note", succeeded = true, verified = true)
        }
        assertTrue(engine.getProvenRoutine("com.example.notes", "create_note").isNotEmpty())

        // Repeated failures disable the routine
        repeat(3) {
            engine.incrementRoutineFailure("com.example.notes", "create_note")
        }
        assertTrue(engine.getProvenRoutine("com.example.notes", "create_note").isEmpty())
    }

    @Test
    fun a3_b4_seedFromTeaching_activatesEarlyShadowAndAppMapSeedsEdge() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        engine.updateConfig(RlConfig(enabled = true, shadowModeEnabled = true, shadowEpisodesPerApp = 5))
        assertEquals(RlAppStatus.SHADOW, engine.getAppRlStatus("com.example.music"))

        engine.seedFromTeaching(
            packageName = "com.example.music",
            screenType = "general_ui",
            actionKeys = listOf("tap|btn|search", "type|input|song")
        )
        assertEquals(RlAppStatus.ACTIVE, engine.getAppRlStatus("com.example.music"))
        assertTrue((engine.getQValueSnapshot("com.example.music|general_ui|kb0", "tap|btn|search") ?: 0.0) > 0.0)

        engine.seedFromAppMap("com.example.music", "general_ui", "tap|btn|library", "list")
        val hint = engine.formatPolicyHintForPrompt(
            testState(pkg = "com.example.music", goalIntent = "open"),
            targetScreenType = "list"
        )
        assertTrue(hint.contains("LEARNED PATH") || hint.contains("tap|btn|search"))
    }

    @Test
    fun a4_nightlyConsolidation_respectsChargingFlagAndCooldown() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s1 = testState(pkg = "com.example.calc")
        engine.recordStep(s1, "tap|btn|plus", 1.2, null, succeeded = true, terminal = true)
        engine.finishEpisode("com.example.calc", "add", succeeded = true, verified = true)

        assertEquals(0, engine.runNightlyConsolidation(isChargingAndIdle = false))
        val replayed = engine.runNightlyConsolidation(isChargingAndIdle = true)
        assertTrue(replayed >= 1)
    }

    @Test
    fun a5_implicitFeedbackAndActiveFeedback_work() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s1 = testState(pkg = "com.example.mail")
        engine.recordStep(s1, "tap|btn|archive", 1.0, null, succeeded = true, terminal = true)
        val qBefore = engine.getQValueSnapshot(s1.key, "tap|btn|archive")!!
        engine.recordImplicitFeedback(undidLastAction = true)
        val qAfterNeg = engine.getQValueSnapshot(s1.key, "tap|btn|archive")!!
        assertTrue("Implicit undo should lower Q", qAfterNeg < qBefore)

        engine.recordImplicitFeedback(undidLastAction = false)
        val qAfterPos = engine.getQValueSnapshot(s1.key, "tap|btn|archive")!!
        assertTrue("Implicit accept should raise Q", qAfterPos > qAfterNeg)
    }

    @Test
    fun a6_voiceBanditsAndHabitCorrections_work() {
        val engine = ReinforcementLearningEngine(rlDao = null)
        engine.habitLearner.recordVoiceCorrection("open you tube", "open youtube")
        assertEquals("open youtube", engine.habitLearner.applyLearnedCorrection("open you tube"))

        repeat(3) { engine.habitLearner.recordAppHabit("play_music", "com.spotify.music") }
        assertEquals("com.spotify.music", engine.habitLearner.preferredAppForIntent("play_music"))

        engine.voiceBandits.recordWakeFeedback("strict", falseWake = false, missedWake = true)
        assertNotNull(engine.voiceBandits.chooseWakeSensitivity())
        engine.voiceBandits.recordSilenceOutcome(1800L, cutOffEarly = true, waitedTooLong = false)
        assertTrue(engine.voiceBandits.chooseSilenceTimeoutMs() >= 900L)
        engine.voiceBandits.recordTalkBackFeedback("detailed", userInterruptedOrDisliked = true)
        assertNotNull(engine.voiceBandits.chooseTalkBackLength())
    }

    @Test
    fun b1_gestureBandits_recordRealOutcomesAndUpdateSelection() {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val pkg = "com.example.feed"
        repeat(6) {
            engine.gestureBandits.recordTapOutcome(pkg, 0.01f, 0f, succeeded = true, screenChanged = true)
            engine.gestureBandits.recordTapOutcome(pkg, 0f, 0.01f, succeeded = false, screenChanged = false)
            engine.gestureBandits.recordScrollOutcome(pkg, 0.70f, newItemsFound = true)
            engine.gestureBandits.recordSwipeOutcome(pkg, 260L, succeeded = true)
            engine.gestureBandits.recordLongPressOutcome(pkg, 750L, succeeded = true)
            engine.gestureBandits.recordSettleWaitOutcome(pkg, "list", 450L, settledCleanly = true)
            engine.gestureBandits.recordScreenshotOutcome(pkg, 1024, succeeded = true, latencyMs = 200L)
            engine.gestureBandits.recordInputModeOutcome(pkg, "list", usedVision = true, succeeded = true)
            engine.gestureBandits.recordAskOrActOutcome(pkg, didAsk = true, userApproved = false)
        }
        assertTrue(engine.gestureBandits.chooseScrollDistance(pkg) in 0.2f..0.95f)
        assertTrue(engine.gestureBandits.chooseSwipeDurationMs(pkg) in 120L..900L)
        assertTrue(engine.gestureBandits.chooseLongPressMs(pkg) in 400L..1200L)
        assertTrue(engine.gestureBandits.chooseSettleWaitMs(pkg, "list") in 180L..1200L)
        assertTrue(engine.gestureBandits.chooseScreenshotSpec(pkg).first >= 640)
    }

    @Test
    fun b3_idleClose_isUnknownOutcomeAndDoesNotCountAsFailure() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val s1 = testState(pkg = "com.example.liveapp")
        engine.startLiveEpisodeIfNeeded("com.example.liveapp", "check orders")
        engine.recordStep(s1, "tap|btn|orders", 0.5, null, succeeded = true, terminal = false)
        val ep = engine.tickLiveIdleAndMaybeFinish(idleThresholdMs = 0L)
        // Unknown-outcome idle closures return null so they are never counted as failures
        assertNull(ep)
        val report = engine.buildOfflineEvalReport()
        assertEquals(0, report.perApp.count { it.packageName == "com.example.liveapp" && it.totalEpisodes > 0 })
    }

    @Test
    fun b7_coarseLayoutHash_doesNotFragmentStateKey() {
        val el1 = UiElement(index = 0, text = "Play", contentDesc = "", viewId = "btn_play", className = "android.widget.Button", bounds = Rect(10, 10, 100, 100), clickable = true, editable = false, password = false, focused = false)
        val el2 = UiElement(index = 1, text = "Settings", contentDesc = "", viewId = "btn_settings", className = "android.widget.Button", bounds = Rect(200, 10, 400, 100), clickable = true, editable = false, password = false, focused = false)
        val el3 = UiElement(index = 2, text = "Menu", contentDesc = "", viewId = "btn_menu", className = "android.widget.Button", bounds = Rect(420, 10, 620, 100), clickable = true, editable = false, password = false, focused = false)
        val el4 = UiElement(index = 3, text = "Help", contentDesc = "", viewId = "btn_help", className = "android.widget.Button", bounds = Rect(640, 10, 840, 100), clickable = true, editable = false, password = false, focused = false)
        val bottom = UiElement(index = 4, text = "Home", contentDesc = "", viewId = "tab_home", className = "android.widget.Button", bounds = Rect(10, 900, 200, 1000), clickable = true, editable = false, password = false, focused = false)
        val snapA = ScreenSnapshot(packageName = "com.example.vid", widthPx = 1080, heightPx = 2400, elements = listOf(el1, bottom), isBlockedApp = false, treeSignature = 1)
        val snapB = ScreenSnapshot(packageName = "com.example.vid", widthPx = 1080, heightPx = 2400, elements = listOf(el1, el2, el3, el4, bottom), isBlockedApp = false, treeSignature = 2)
        val stA = RlStateEncoder.encodeState(snapA, "open video", keyboardOpen = false, consecutiveStuck = 0)
        val stB = RlStateEncoder.encodeState(snapB, "open video", keyboardOpen = false, consecutiveStuck = 0)
        assertEquals(stA.key, stB.key)
        assertNotEquals(stA.coarseLayoutHash, stB.coarseLayoutHash)
    }

    @Test
    fun e1_popupDismiss_neverTouchesSensitiveDialogs() {
        val engine = ReinforcementLearningEngine(rlDao = null)
        assertNull(engine.habitLearner.choosePopupDismissAction("com.example.app", "Allow camera permission?"))
        assertNull(engine.habitLearner.choosePopupDismissAction("com.example.app", "Confirm payment of Rs 500"))
        assertNull(engine.habitLearner.choosePopupDismissAction("com.example.app", "Delete account permanently?"))
        assertNull(engine.habitLearner.choosePopupDismissAction("com.example.app", "Enter OTP to login"))
        assertNull(engine.habitLearner.choosePopupDismissAction("com.example.app", "Enter password"))
    }

    @Test
    fun e3_e4_tokenPenaltyAndForcedBanditContextSeparation() = runTest {
        val lowTok = RlRewardModel.computeBanditReward(tierIsStrong = false, stepProgressed = true, validJson = true, latencyMs = 500L, tokensUsed = 500)
        val highTok = RlRewardModel.computeBanditReward(tierIsStrong = false, stepProgressed = true, validJson = true, latencyMs = 500L, tokensUsed = 5000)
        assertTrue("High token usage should reduce bandit reward", highTok < lowTok)

        val engine = ReinforcementLearningEngine(rlDao = null)
        // Forced pulls must NOT pollute the non-forced context key
        engine.recordBanditPull("com.example.app|m|s0|f0", ModelTier.STRONG, -1.0, forced = true)
        engine.recordBanditPull("com.example.app|m|s0|f0", ModelTier.FAST, 1.0, forced = false)
        val dec = engine.recommendModelTier(testState(pkg = "com.example.app"), forceStrong = false)
        assertEquals(ModelTier.FAST, dec.tier)
    }

    @Test
    fun e1_rlTraceSimulator_200Episodes_learnedPolicyBeatsInitial20() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        engine.updateConfig(
            RlConfig(
                enabled = true,
                explorationMode = RlExplorationMode.NORMAL,
                shadowModeEnabled = false,
                learningRate = 0.45,
                gamma = 0.9
            )
        )
        val sim = RlTraceSimulator(packageName = "com.example.simshop", goalIntent = "search")
        val actionsByScreen = mapOf(
            "general_ui" to listOf("tap|btn|search", "scroll_down", "tap|btn|noise"),
            "dense_list" to listOf("tap|btn|search", "scroll_up", "back", "tap|btn|noise"),
            "typing_form" to listOf("type|input|query", "back", "tap|btn|noise")
        )
        val rng = java.util.Random(42L)
        val episodeReturns = mutableListOf<Double>()

        repeat(200) { epIdx ->
            sim.reset()
            var epReturn = 0.0
            for (step in 0 until 8) {
                val curScreen = sim.currentScreen
                val s = RlState(
                    packageName = sim.packageName,
                    goalIntent = "search",
                    screenType = curScreen,
                    keyboardOpen = curScreen == "typing_form",
                    stuckBucket = "s0",
                    elementCountBucket = "m",
                    screenFingerprint = curScreen,
                    goalTemplate = "search+app"
                )
                val candidates = actionsByScreen[curScreen].orEmpty()
                val recs = engine.getRecommendations(s, topK = 5)
                    .filter { it.actionKey in candidates }
                val epsilon = if (epIdx < 20) 0.9 else 0.05
                val action = if (rng.nextDouble() < epsilon || recs.isEmpty()) {
                    candidates[rng.nextInt(candidates.size)]
                } else {
                    recs.maxByOrNull { it.qValue }!!.actionKey
                }
                val out = sim.step(action)
                val ns = if (out.goalCompleted) null else RlState(
                    packageName = sim.packageName,
                    goalIntent = "search",
                    screenType = out.nextScreenType,
                    keyboardOpen = out.nextScreenType == "typing_form",
                    stuckBucket = "s0",
                    elementCountBucket = "m",
                    screenFingerprint = out.nextScreenType,
                    goalTemplate = "search+app"
                )
                val reward = RlRewardModel.computeStepReward(
                    actionSucceeded = out.actionSucceeded,
                    screenChanged = out.screenChanged,
                    expectsUiChange = true,
                    goalCompletedAndVerified = out.goalCompleted
                ).totalReward
                epReturn += reward
                engine.recordStep(s, action, reward, ns, out.actionSucceeded, out.goalCompleted)
                if (out.goalCompleted) {
                    engine.finishEpisode(sim.packageName, "search item", succeeded = true, verified = true)
                    break
                }
                if (step == 7) {
                    engine.finishEpisode(sim.packageName, "search item", succeeded = false, verified = false)
                }
            }
            episodeReturns.add(epReturn)
        }
        val first20Avg = episodeReturns.take(20).average()
        val last40Avg = episodeReturns.takeLast(40).average()
        assertTrue(
            "Expected learned policy (last40=$last40Avg) to clearly beat initial policy (first20=$first20Avg)",
            last40Avg > first20Avg + 1.0
        )
    }

    @Test
    fun safetyPolicy_blockedAppNeverEntersRl() = runTest {
        val engine = ReinforcementLearningEngine(rlDao = null)
        val blockedPkg = "com.phonepe.app"
        val s = testState(pkg = blockedPkg)
        engine.recordStep(s, "tap|btn|pay", 5.0, null, succeeded = true, terminal = true)
        engine.seedFromTeaching(blockedPkg, "general_ui", listOf("tap|btn|pay"))
        engine.seedFromAppMap(blockedPkg, "general_ui", "tap|btn|pay", "done")
        assertNull(engine.getQValueSnapshot(s.key, "tap|btn|pay"))
    }
}
