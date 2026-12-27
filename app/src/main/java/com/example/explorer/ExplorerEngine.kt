package com.example.explorer

import android.content.Context
import android.content.Intent
import com.example.accessibility.VayuAccessibilityService
import com.example.core.AgentStateHolder
import com.example.core.ExplorerMode
import com.example.core.SafetyPolicy
import com.example.data.AppMapEntity
import com.example.data.MemoryStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest

data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long
)

data class ExplorerCheckpoint(
    val currentAppIndex: Int = 0,
    val currentPackage: String = "",
    val visitedSignatures: Set<String> = emptySet(),
    val totalScreensMapped: Int = 0,
    val totalButtonsMapped: Int = 0,
    val lastUpdatedMs: Long = 0L
)

data class AppVersionDiff(
    val packageName: String,
    val appName: String,
    val savedVersion: String,
    val currentVersion: String,
    val savedScreenCount: Int,
    val savedButtonCount: Int,
    val isOutdated: Boolean
)

/**
 * Autonomous Deep Phone Explorer Engine (Unlimited Crawl Edition):
 * - NO artificial maxScreens, maxSteps, candidate .take(18), element .take(60), or visited .take(500) caps.
 * - Full-phone mode deeply crawls Phone UI -> Settings -> EVERY installed app.
 * - Single/multi-app mode deeply crawls every selected app (scrolls to bottom + explores all clickable items).
 * - Persists visited signatures in an uncapped checkpoint file inside app filesDir.
 * - Respects Power Saving mode by slowing down or pausing gracefully.
 * - HARD-LOCK: NEVER taps Factory Reset or final Payment Confirm in ANY mode!
 */
class ExplorerEngine(
    private val context: Context,
    private val memoryStore: MemoryStore,
    private val stateHolder: AgentStateHolder,
    private val onEdgeDiscovered: (suspend (packageName: String, fromScreen: String, actionKey: String, toScreen: String) -> Unit)? = null
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val visitedFile: File by lazy { File(context.filesDir, "explorer_visited_sigs.json") }

    @Volatile private var running: Boolean = false
    @Volatile private var paused: Boolean = false
    @Volatile private var checkpoint: ExplorerCheckpoint = loadCheckpoint()

    fun isRunning(): Boolean = running
    fun isPaused(): Boolean = paused
    fun getCheckpoint(): ExplorerCheckpoint = checkpoint

    fun getInstalledApps(): List<InstalledAppInfo> {
        val pm = context.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val resolved = pm.queryIntentActivities(intent, 0)
        return resolved.mapNotNull { ri ->
            val pkg = ri.activityInfo?.packageName ?: return@mapNotNull null
            val info = runCatching { pm.getPackageInfo(pkg, 0) }.getOrNull() ?: return@mapNotNull null
            val label = ri.loadLabel(pm)?.toString().orEmpty().ifBlank { pkg }
            InstalledAppInfo(
                packageName = pkg,
                appName = label,
                versionName = info.versionName.orEmpty().ifBlank { "1.0" },
                versionCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                    info.longVersionCode
                } else {
                    @Suppress("DEPRECATION")
                    info.versionCode.toLong()
                }
            )
        }.distinctBy { it.packageName }.sortedBy { it.appName.lowercase() }
    }

    fun getInstalledVersion(packageName: String): Pair<String, Long>? {
        val info = runCatching { context.packageManager.getPackageInfo(packageName, 0) }.getOrNull()
            ?: return null
        val vCode = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            info.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toLong()
        }
        return info.versionName.orEmpty().ifBlank { "1.0" } to vCode
    }

    suspend fun findUpdatedAppsNeedingReExplore(): List<InstalledAppInfo> {
        val installed = getInstalledApps()
        val maps = memoryStore.getAllAppMaps().groupBy { it.packageName }
        return installed.filter { app ->
            val saved = maps[app.packageName]?.maxByOrNull { it.updatedAtMs } ?: return@filter false
            saved.versionCode != app.versionCode || saved.versionName != app.versionName
        }
    }

    /**
     * Never deletes older app maps; surfaces outdated versions, screen counts, and total button counts.
     */
    suspend fun getAppVersionDiffs(): List<AppVersionDiff> {
        val installed = getInstalledApps().associateBy { it.packageName }
        val grouped = memoryStore.getAllAppMaps().groupBy { it.packageName }
        return grouped.mapNotNull { (pkg, screens) ->
            val app = installed[pkg]
            val latest = screens.maxByOrNull { it.updatedAtMs } ?: return@mapNotNull null
            val savedVer = "${latest.versionName} (${latest.versionCode})"
            val curVer = if (app != null) "${app.versionName} (${app.versionCode})" else "Uninstalled"
            val outdated = app != null && (latest.versionCode != app.versionCode || latest.versionName != app.versionName)
            val buttonCount = screens.sumOf { entity ->
                AppMapSerializer.decodeElements(entity.elementsJson).count { it.clickable }
            }
            AppVersionDiff(
                packageName = pkg,
                appName = app?.appName ?: latest.appName.ifBlank { pkg.substringAfterLast('.') },
                savedVersion = savedVer,
                currentVersion = curVer,
                savedScreenCount = screens.size,
                savedButtonCount = buttonCount,
                isOutdated = outdated
            )
        }.sortedWith(compareByDescending<AppVersionDiff> { it.isOutdated }.thenBy { it.appName.lowercase() })
    }

    /**
     * Supplies compact saved app-map context to AgentLoop (Phase 7 self-recovery & planning).
     */
    suspend fun formatAppMapHint(packageName: String, maxScreens: Int = 6): String {
        if (packageName.isBlank()) return ""
        val screens = memoryStore.getAppMapsForPackage(packageName)
            .sortedByDescending { it.updatedAtMs }
            .take(maxScreens)
        val deepLinks = runCatching {
            com.example.tools.DeepLinkHelper.discoverDeepLinks(context, packageName)
        }.getOrDefault(emptyList())
        if (screens.isEmpty() && deepLinks.isEmpty()) return ""
        return buildString {
            if (deepLinks.isNotEmpty()) {
                appendLine("Known deep links for $packageName (prefer open_deeplink over tapping menus):")
                deepLinks.take(8).forEach { dl -> appendLine("- $dl") }
            }
            if (screens.isNotEmpty()) {
                appendLine("Saved App Map for $packageName (${screens.size} recent screens):")
                screens.forEach { s ->
                    val labels = AppMapSerializer.decodeElements(s.elementsJson)
                        .filter { it.clickable && it.label.isNotBlank() }
                        .map { it.label }
                        .distinct()
                        .take(12)
                    if (labels.isNotEmpty()) {
                        appendLine("- ${s.screenName}: [${labels.joinToString(", ")}]")
                    }
                }
            }
        }.trim()
    }

    /**
     * Deep single-app crawl with NO screen/step/candidate limits.
     */
    suspend fun exploreSingleAppWithAi(
        targetApp: InstalledAppInfo,
        mode: ExplorerMode,
        allowPermissionController: Boolean,
        customRiskyWords: List<String>,
        onlyChangedScreens: Boolean = true,
        isPowerSavingProvider: () -> Boolean = { false },
        aiPickNextControl: (suspend (appName: String, screenSummary: String, candidates: List<String>, alreadyVisited: Set<String>) -> String?)? = null,
        onAskConfirmation: suspend (prompt: String, packageName: String, targetLabel: String) -> Boolean,
        onStatus: (String) -> Unit
    ) = exploreSelectedApps(
        targetApps = listOf(targetApp),
        mode = mode,
        allowPermissionController = allowPermissionController,
        customRiskyWords = customRiskyWords,
        onlyChangedScreens = onlyChangedScreens,
        isPowerSavingProvider = isPowerSavingProvider,
        aiPickNextControl = aiPickNextControl,
        onAskConfirmation = onAskConfirmation,
        onStatus = onStatus
    )

    /**
     * Deep crawl for one OR multiple user-selected apps with zero artificial limits.
     */
    suspend fun exploreSelectedApps(
        targetApps: List<InstalledAppInfo>,
        mode: ExplorerMode,
        allowPermissionController: Boolean,
        customRiskyWords: List<String>,
        onlyChangedScreens: Boolean = true,
        isPowerSavingProvider: () -> Boolean = { false },
        aiPickNextControl: (suspend (appName: String, screenSummary: String, candidates: List<String>, alreadyVisited: Set<String>) -> String?)? = null,
        onAskConfirmation: suspend (prompt: String, packageName: String, targetLabel: String) -> Boolean,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        if (targetApps.isEmpty()) {
            onStatus("Koi app select nahi kiya gaya.")
            return@withContext
        }
        val acc = VayuAccessibilityService.instance
        if (acc == null) {
            onStatus("Accessibility service disabled — Explorer cannot read screens.")
            return@withContext
        }
        running = true
        paused = false
        val totalApps = targetApps.size
        var totalMapped = 0
        var totalButtons = 0

        try {
            for ((idx, app) in targetApps.withIndex()) {
                if (!running || paused) break
                val remaining = (totalApps - idx).coerceAtLeast(0)
                if (isPowerSavingProvider()) {
                    pauseForPowerSaving(app.appName, onStatus)
                    break
                }
                if (SafetyPolicy.isPackageBlocked(app.packageName, context.packageName, allowPermissionController)) {
                    onStatus("Skipped blocked app: ${app.appName}")
                    continue
                }
                val (mapped, buttons, unchanged) = crawlAppDeeply(
                    acc = acc,
                    app = app,
                    mode = mode,
                    allowPermissionController = allowPermissionController,
                    customRiskyWords = customRiskyWords,
                    onlyChangedScreens = onlyChangedScreens,
                    remainingApps = remaining,
                    totalApps = totalApps,
                    visitedGlobal = checkpoint.visitedSignatures.toMutableSet(),
                    isPowerSavingProvider = isPowerSavingProvider,
                    aiPickNextControl = aiPickNextControl,
                    onAskConfirmation = onAskConfirmation,
                    onStatus = onStatus
                )
                totalMapped += mapped
                totalButtons += buttons
                onStatus("${app.appName} complete: $mapped new screens, $buttons buttons ($unchanged unchanged).")
            }
            if (running && !paused) {
                val summary = "Selected apps complete: $totalApps app(s), $totalMapped screens, $totalButtons buttons mapped."
                onStatus(summary)
                stateHolder.update {
                    it.copy(
                        explorerRunning = false,
                        explorerAppsRemaining = 0,
                        explorerPausedForBattery = false,
                        explorerProgressText = summary
                    )
                }
            }
        } catch (ce: CancellationException) {
            saveCheckpoint(checkpoint)
            throw ce
        } catch (e: Throwable) {
            onStatus("Explorer paused: ${e.message}")
            stateHolder.update {
                it.copy(explorerRunning = false, explorerProgressText = "Paused: ${e.message}")
            }
        } finally {
            running = false
        }
    }

    /**
     * Full-phone unlimited deep crawl:
     * Order: Phone UI (Home, Notification Shade, Quick Settings, Recents) -> Settings -> EVERY installed app.
     */
    suspend fun runFullExploration(
        mode: ExplorerMode,
        allowPermissionController: Boolean,
        customRiskyWords: List<String>,
        resumeFromCheckpoint: Boolean,
        onlyChangedScreens: Boolean = true,
        isPowerSavingProvider: () -> Boolean = { false },
        onAskConfirmation: suspend (prompt: String, packageName: String, targetLabel: String) -> Boolean,
        onStatus: (String) -> Unit
    ) = withContext(Dispatchers.Default) {
        val acc = VayuAccessibilityService.instance
        if (acc == null) {
            onStatus("Accessibility service disabled — Explorer cannot read screens.")
            return@withContext
        }
        running = true
        paused = false
        if (!resumeFromCheckpoint) {
            checkpoint = ExplorerCheckpoint()
            saveCheckpoint(checkpoint)
        }
        stateHolder.update {
            it.copy(
                explorerRunning = true,
                explorerPausedForBattery = false,
                explorerProgressText = if (resumeFromCheckpoint) "Resuming full deep crawl..." else "Starting Phone UI deep crawl..."
            )
        }

        try {
            val visited = checkpoint.visitedSignatures.toMutableSet()
            var totalSaved = checkpoint.totalScreensMapped
            var totalButtons = checkpoint.totalButtonsMapped

            // Step 1: Phone UI (Home, Notification Shade, Quick Settings, Recents)
            if (!resumeFromCheckpoint || checkpoint.currentAppIndex == 0) {
                val systemTargets = listOf(
                    "phone_ui.home" to { acc.performGlobal("home"); Unit },
                    "phone_ui.notifications" to { acc.performGlobal("notifications"); Unit },
                    "phone_ui.quick_settings" to { acc.performGlobal("quick_settings"); Unit },
                    "phone_ui.recents" to { acc.performGlobal("recents"); Unit }
                )
                for ((screenName, opener) in systemTargets) {
                    if (!running || paused) break
                    if (isPowerSavingProvider()) {
                        pauseForPowerSaving(screenName, onStatus)
                        return@withContext
                    }
                    opener()
                    delay(850)
                    val (saved, btns) = captureAndSaveCurrentScreen(
                        acc = acc,
                        fallbackPkg = "com.android.systemui",
                        fallbackAppName = "Phone UI",
                        screenNameHint = screenName,
                        backMethod = "system_back",
                        visited = visited
                    )
                    if (saved) {
                        totalSaved++
                        totalButtons += btns
                    }
                    checkpoint = checkpoint.copy(
                        currentPackage = screenName,
                        visitedSignatures = visited,
                        totalScreensMapped = totalSaved,
                        totalButtonsMapped = totalButtons,
                        lastUpdatedMs = System.currentTimeMillis()
                    )
                    saveCheckpoint(checkpoint)
                    stateHolder.update {
                        it.copy(explorerProgressText = "Phone UI: $screenName ($totalSaved screens, $totalButtons buttons)")
                    }
                    acc.performGlobal("back")
                    delay(450)
                }
            }

            // Step 2: Settings + EVERY installed app (deep crawl inside each!)
            val allApps = buildList {
                add(
                    InstalledAppInfo(
                        packageName = "com.android.settings",
                        appName = "Settings",
                        versionName = getInstalledVersion("com.android.settings")?.first ?: "sys",
                        versionCode = getInstalledVersion("com.android.settings")?.second ?: 0L
                    )
                )
                addAll(
                    getInstalledApps().filter {
                        it.packageName != context.packageName && it.packageName != "com.android.settings"
                    }
                )
            }

            val startIdx = checkpoint.currentAppIndex.coerceIn(0, allApps.size)
            for (idx in startIdx until allApps.size) {
                if (!running || paused) break
                val app = allApps[idx]
                val remaining = (allApps.size - idx).coerceAtLeast(0)
                if (isPowerSavingProvider()) {
                    pauseForPowerSaving(app.appName, onStatus)
                    return@withContext
                }
                if (SafetyPolicy.isPackageBlocked(app.packageName, context.packageName, allowPermissionController)) {
                    onStatus("Skipped blocked app: ${app.appName}")
                    continue
                }
                checkpoint = checkpoint.copy(
                    currentAppIndex = idx,
                    currentPackage = app.packageName,
                    lastUpdatedMs = System.currentTimeMillis()
                )
                saveCheckpoint(checkpoint)

                val (appScreens, appButtons, _) = crawlAppDeeply(
                    acc = acc,
                    app = app,
                    mode = mode,
                    allowPermissionController = allowPermissionController,
                    customRiskyWords = customRiskyWords,
                    onlyChangedScreens = onlyChangedScreens,
                    remainingApps = remaining,
                    totalApps = allApps.size,
                    visitedGlobal = visited,
                    isPowerSavingProvider = isPowerSavingProvider,
                    aiPickNextControl = null,
                    onAskConfirmation = onAskConfirmation,
                    onStatus = onStatus
                )
                totalSaved += appScreens
                totalButtons += appButtons

                checkpoint = checkpoint.copy(
                    currentAppIndex = idx + 1,
                    visitedSignatures = visited,
                    totalScreensMapped = totalSaved,
                    totalButtonsMapped = totalButtons,
                    lastUpdatedMs = System.currentTimeMillis()
                )
                saveCheckpoint(checkpoint)
                acc.performGlobal("home")
                delay(400)
            }

            if (running && !paused) {
                val msg = "Full exploration complete! $totalSaved screens, $totalButtons buttons mapped across ${allApps.size} apps."
                onStatus(msg)
                stateHolder.update {
                    it.copy(
                        explorerRunning = false,
                        explorerAppsRemaining = 0,
                        explorerPausedForBattery = false,
                        explorerProgressText = msg
                    )
                }
                resetCheckpoint()
            }
        } catch (ce: CancellationException) {
            saveCheckpoint(checkpoint)
            throw ce
        } catch (e: Throwable) {
            saveCheckpoint(checkpoint)
            onStatus("Explorer paused due to error: ${e.message}. Resume ready.")
            stateHolder.update {
                it.copy(explorerRunning = false, explorerProgressText = "Paused (resume available)")
            }
        } finally {
            running = false
        }
    }

    /**
     * Uncapped deep crawler for a single app:
     * - Maps ALL visible elements (no .take(60) or .take(18) truncation).
     * - Scrolls down repeatedly until bottom signature stops changing.
     * - Explores every unique clickable control via tap -> save -> back.
     * - Guards against infinite loops via screen signature set + tapped-control set.
     * - Respects Factory Reset hard-ban & final Payment Confirm lock in ALL modes.
     */
    private suspend fun crawlAppDeeply(
        acc: VayuAccessibilityService,
        app: InstalledAppInfo,
        mode: ExplorerMode,
        allowPermissionController: Boolean,
        customRiskyWords: List<String>,
        onlyChangedScreens: Boolean,
        remainingApps: Int,
        totalApps: Int,
        visitedGlobal: MutableSet<String>,
        isPowerSavingProvider: () -> Boolean,
        aiPickNextControl: (suspend (appName: String, screenSummary: String, candidates: List<String>, alreadyVisited: Set<String>) -> String?)?,
        onAskConfirmation: suspend (prompt: String, packageName: String, targetLabel: String) -> Boolean,
        onStatus: (String) -> Unit
    ): Triple<Int, Int, Int> {
        val launchIntent = context.packageManager.getLaunchIntentForPackage(app.packageName)
            ?: return Triple(0, 0, 0)
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val existingForApp = memoryStore.getAppMapsForPackage(app.packageName)
        val matchingVersionSigs = if (onlyChangedScreens) {
            existingForApp
                .filter { it.versionCode == app.versionCode && it.versionName == app.versionName }
                .map { computeScreenSignature(it.packageName, AppMapSerializer.decodeElements(it.elementsJson)) }
                .toSet()
        } else emptySet()

        val visitedSigs = (visitedGlobal + matchingVersionSigs).toMutableSet()
        val tappedLabels = mutableSetOf<String>()
        val discoveredQueue = ArrayDeque<String>()
        var appScreens = 0
        var appButtons = 0
        var unchangedSkipped = 0
        var consecutiveNoNewScroll = 0

        stateHolder.update {
            it.copy(
                explorerRunning = true,
                explorerPausedForBattery = false,
                explorerCurrentAppScreens = 0,
                explorerCurrentAppButtons = 0,
                explorerAppsRemaining = remainingApps,
                explorerTotalApps = totalApps,
                explorerProgressText = "Deep crawling ${app.appName} (0 screens • $remainingApps left)..."
            )
        }
        onStatus("Opening ${app.appName} ($remainingApps/$totalApps left)...")
        runCatching { context.startActivity(launchIntent) }
        delay(1200)

        while (running && !paused) {
            if (isPowerSavingProvider()) {
                pauseForPowerSaving(app.appName, onStatus)
                break
            }
            val snap = acc.readScreenSnapshot()
            if (SafetyPolicy.isPackageBlocked(snap.packageName, context.packageName, allowPermissionController)) {
                onStatus("Blocked screen detected — skipping inside ${app.appName}")
                break
            }
            if (snap.packageName.isNotBlank() && snap.packageName != app.packageName) {
                // Attempt to return to target app once
                val backOk = acc.performGlobal("back")
                delay(600)
                val check = acc.readScreenSnapshot()
                if (!backOk || (check.packageName.isNotBlank() && check.packageName != app.packageName)) {
                    runCatching { context.startActivity(launchIntent) }
                    delay(900)
                    val relaunch = acc.readScreenSnapshot()
                    if (relaunch.packageName.isNotBlank() && relaunch.packageName != app.packageName) break
                }
                continue
            }

            val elements = normalizeElements(acc, snap)
            val sig = computeScreenSignature(app.packageName, elements)
            val isNew = visitedSigs.add(sig)
            if (isNew) {
                visitedGlobal.add(sig)
                val screenTitle = "${app.appName} > ${inferScreenTitle(elements, appScreens + 1)}"
                memoryStore.saveAppMap(
                    AppMapEntity(
                        packageName = app.packageName,
                        appName = AppMapSerializer.sanitizeLabel(app.appName),
                        versionName = app.versionName,
                        versionCode = app.versionCode,
                        screenName = AppMapSerializer.sanitizeLabel(screenTitle),
                        elementsJson = AppMapSerializer.encodeElements(elements),
                        backMethod = "system_back",
                        updatedAtMs = System.currentTimeMillis()
                    )
                )
                appScreens++
                appButtons += elements.count { it.clickable }
                consecutiveNoNewScroll = 0
                val status = "${app.appName}: $appScreens screens, $appButtons buttons • $remainingApps app(s) left"
                onStatus(status)
                stateHolder.update {
                    it.copy(
                        explorerCurrentAppScreens = appScreens,
                        explorerCurrentAppButtons = appButtons,
                        explorerProgressText = status
                    )
                }
            } else {
                unchangedSkipped++
            }

            // Collect ALL safe clickable candidates (NO .take(18) cap!)
            val visibleCandidates = snap.elements
                .filter { el ->
                    val lbl = el.label.trim()
                    el.clickable && lbl.length in 2..64 &&
                        lbl.lowercase() !in tappedLabels &&
                        !SafetyPolicy.isSensitiveInputField(el.password, null, el.contentDesc, el.viewId)
                }
                .map { it.label.trim() }
                .distinct()

            visibleCandidates.forEach { label ->
                if (label.lowercase() !in tappedLabels && label !in discoveredQueue) {
                    discoveredQueue.addLast(label)
                }
            }

            if (discoveredQueue.isEmpty()) {
                // Scroll down to uncover more items until bottom stops changing
                val prevSig = sig
                val scrolled = acc.scrollDirection("down")
                delay(650)
                val afterScroll = acc.readScreenSnapshot()
                val afterScrollSig = computeScreenSignature(app.packageName, normalizeElements(acc, afterScroll))
                if (!scrolled || afterScrollSig == prevSig) {
                    consecutiveNoNewScroll++
                    if (consecutiveNoNewScroll >= 2) break // Reached real bottom with zero new controls
                } else {
                    consecutiveNoNewScroll = 0
                }
                continue
            }

            val aiChoice = if (aiPickNextControl != null && visibleCandidates.isNotEmpty()) {
                runCatching {
                    aiPickNextControl(app.appName, visibleCandidates.joinToString(", ").take(900), visibleCandidates, tappedLabels)
                }.getOrNull()
            } else null

            val nextLabel = visibleCandidates.firstOrNull { !aiChoice.isNullOrBlank() && it.equals(aiChoice.trim(), ignoreCase = true) }
                ?: discoveredQueue.removeFirstOrNull()
                ?: break
            discoveredQueue.remove(nextLabel)
            tappedLabels.add(nextLabel.lowercase())

            // HARD-LOCK: Never tap Factory Reset in ANY mode!
            if (SafetyPolicy.isFactoryResetAction("tap", nextLabel, "deep_explorer", app.packageName)) {
                memoryStore.saveAppLesson(app.packageName, "HARD BAN: Never tap '$nextLabel' (Factory Reset).", "explorer_ban")
                continue
            }
            val isPayConfirm = SafetyPolicy.isPaymentFinalConfirm(nextLabel, "deep_explorer", app.packageName)
            val isRisky = SafetyPolicy.isRiskyAction("tap", nextLabel, "deep_explorer", customRiskyWords)
            if (SafetyPolicy.requiresExplorerConfirmation(mode, isRisky, isPayConfirm)) {
                val allowed = onAskConfirmation(
                    "Explorer (${mode.name}): '${app.appName}' mein '$nextLabel' tap karun?",
                    app.packageName,
                    nextLabel
                )
                if (!allowed) {
                    recordUserDeclinedLesson(app.packageName, nextLabel)
                    continue
                }
            }

            val tapRes = acc.tapElement(nextLabel)
            if (tapRes.success) {
                delay(750)
                val afterSnap = acc.readScreenSnapshot()
                if (afterSnap.packageName == app.packageName) {
                    val afterEls = normalizeElements(acc, afterSnap)
                    val afterSig = computeScreenSignature(app.packageName, afterEls)
                    if (visitedSigs.add(afterSig)) {
                        visitedGlobal.add(afterSig)
                        memoryStore.saveAppMap(
                            AppMapEntity(
                                packageName = app.packageName,
                                appName = AppMapSerializer.sanitizeLabel(app.appName),
                                versionName = app.versionName,
                                versionCode = app.versionCode,
                                screenName = AppMapSerializer.sanitizeLabel("${app.appName} > $nextLabel"),
                                elementsJson = AppMapSerializer.encodeElements(afterEls),
                                backMethod = "system_back",
                                updatedAtMs = System.currentTimeMillis()
                            )
                        )
                        val fromScr = com.example.rl.RlStateEncoder.classifyScreenType(snap)
                        val toScr = com.example.rl.RlStateEncoder.classifyScreenType(afterSnap)
                        val actKey = com.example.rl.RlStateEncoder.normalizeActionKey("tap_text", targetLabel = nextLabel)
                        runCatching { onEdgeDiscovered?.invoke(app.packageName, fromScr, actKey, toScr) }
                        appScreens++
                        appButtons += afterEls.count { it.clickable }
                        val status = "${app.appName}: $appScreens screens, $appButtons buttons ($nextLabel) • $remainingApps left"
                        onStatus(status)
                        stateHolder.update {
                            it.copy(
                                explorerCurrentAppScreens = appScreens,
                                explorerCurrentAppButtons = appButtons,
                                explorerProgressText = status
                            )
                        }
                    }
                    acc.performGlobal("back")
                    delay(480)
                }
            }
        }
        return Triple(appScreens, appButtons, unchangedSkipped)
    }

    private fun pauseForPowerSaving(targetName: String, onStatus: (String) -> Unit) {
        paused = true
        saveCheckpoint(checkpoint)
        val msg = "Power Saving mode active — Explorer paused safely at $targetName (Resume ready)."
        onStatus(msg)
        stateHolder.update {
            it.copy(
                explorerRunning = false,
                explorerPausedForBattery = true,
                explorerProgressText = msg
            )
        }
    }

    fun pause() {
        paused = true
        saveCheckpoint(checkpoint)
        stateHolder.update {
            it.copy(
                explorerRunning = false,
                explorerProgressText = "Paused at ${checkpoint.currentPackage}"
            )
        }
    }

    fun stop() {
        running = false
        paused = false
        saveCheckpoint(checkpoint)
        stateHolder.update {
            it.copy(
                explorerRunning = false,
                explorerPausedForBattery = false,
                explorerProgressText = "Stopped (${checkpoint.totalScreensMapped} screens, ${checkpoint.totalButtonsMapped} buttons saved)"
            )
        }
    }

    fun resetCheckpoint() {
        checkpoint = ExplorerCheckpoint()
        prefs.edit().clear().apply()
        runCatching { if (visitedFile.exists()) visitedFile.delete() }
        stateHolder.update {
            it.copy(
                explorerCurrentAppScreens = 0,
                explorerCurrentAppButtons = 0,
                explorerAppsRemaining = 0,
                explorerPausedForBattery = false,
                explorerProgressText = "Ready to explore"
            )
        }
    }

    suspend fun recordUserDeclinedLesson(packageName: String, targetLabel: String) {
        val text = "User said NO to tapping '$targetLabel' during exploration. Avoid this action automatically."
        memoryStore.saveAppLesson(packageName, text, source = "explorer_no")
    }

    private suspend fun captureAndSaveCurrentScreen(
        acc: VayuAccessibilityService,
        fallbackPkg: String,
        fallbackAppName: String,
        screenNameHint: String,
        backMethod: String,
        visited: MutableSet<String>,
        versionName: String = "1.0",
        versionCode: Long = 0L
    ): Pair<Boolean, Int> {
        val snap = acc.readScreenSnapshot()
        val pkg = snap.packageName.ifBlank { fallbackPkg }
        val normalized = normalizeElements(acc, snap)
        val sig = computeScreenSignature(pkg, normalized)
        if (!visited.add(sig)) return false to 0

        val entity = AppMapEntity(
            packageName = pkg,
            appName = AppMapSerializer.sanitizeLabel(fallbackAppName),
            versionName = versionName,
            versionCode = versionCode,
            screenName = AppMapSerializer.sanitizeLabel(screenNameHint),
            elementsJson = AppMapSerializer.encodeElements(normalized),
            backMethod = backMethod,
            updatedAtMs = System.currentTimeMillis()
        )
        memoryStore.saveAppMap(entity)
        return true to normalized.count { it.clickable }
    }

    private fun normalizeElements(
        acc: VayuAccessibilityService,
        snap: com.example.accessibility.ScreenSnapshot
    ): List<NormalizedElement> {
        val (w, h) = acc.getFreshScreenSize()
        val wf = w.coerceAtLeast(1).toFloat()
        val hf = h.coerceAtLeast(1).toFloat()
        // No .take(60) cap — preserve every discovered element on screen!
        return snap.elements.map { el ->
            val b = el.bounds
            NormalizedElement(
                label = AppMapSerializer.sanitizeLabel(el.label),
                type = el.className.substringAfterLast('.').ifBlank { "View" },
                cx = ((b.left + b.right) * 0.5f / wf).coerceIn(0f, 1f),
                cy = ((b.top + b.bottom) * 0.5f / hf).coerceIn(0f, 1f),
                w = ((b.right - b.left).coerceAtLeast(0) / wf).coerceIn(0f, 1f),
                h = ((b.bottom - b.top).coerceAtLeast(0) / hf).coerceIn(0f, 1f),
                clickable = el.clickable
            )
        }
    }

    private fun inferScreenTitle(elements: List<NormalizedElement>, index: Int): String {
        val header = elements.firstOrNull { it.cy < 0.16f && it.label.length in 2..28 }?.label
        return header ?: "Screen $index"
    }

    fun computeScreenSignature(pkg: String, elements: List<NormalizedElement>): String {
        return hashSignature(pkg + "|" + elements.joinToString(",") { "${it.label}:${it.clickable}" })
    }

    private fun hashSignature(input: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(input.toByteArray())
        return bytes.take(8).joinToString("") { "%02x".format(it) }
    }

    private fun saveCheckpoint(cp: ExplorerCheckpoint) {
        prefs.edit()
            .putInt("idx", cp.currentAppIndex)
            .putString("pkg", cp.currentPackage)
            .putInt("total", cp.totalScreensMapped)
            .putInt("buttons", cp.totalButtonsMapped)
            .putLong("ts", cp.lastUpdatedMs)
            .apply()
        // Persist ALL visited signatures with zero truncation
        runCatching {
            val arr = JSONArray()
            cp.visitedSignatures.forEach { arr.put(it) }
            visitedFile.writeText(arr.toString())
        }
    }

    private fun loadCheckpoint(): ExplorerCheckpoint {
        val visited = runCatching {
            if (!visitedFile.exists()) return@runCatching emptySet<String>()
            val arr = JSONArray(visitedFile.readText())
            buildSet {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i)
                    if (s.isNotBlank()) add(s)
                }
            }
        }.getOrDefault(emptySet())
        return ExplorerCheckpoint(
            currentAppIndex = prefs.getInt("idx", 0),
            currentPackage = prefs.getString("pkg", "").orEmpty(),
            visitedSignatures = visited,
            totalScreensMapped = prefs.getInt("total", 0),
            totalButtonsMapped = prefs.getInt("buttons", 0),
            lastUpdatedMs = prefs.getLong("ts", 0L)
        )
    }

    companion object {
        private const val PREFS_NAME = "vayu_explorer_checkpoint"
    }
}
