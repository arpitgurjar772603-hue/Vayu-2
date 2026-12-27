package com.example.data

import com.example.core.PiiSanitizer
import com.example.core.PlanStepUi
import com.example.core.SafetyPolicy
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.flow.Flow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

data class MemoryTurn(
    val command: String,
    val actionTaken: String,
    val result: String,
    val succeeded: Boolean,
    val timestampMs: Long
)

data class TaskStepRecord(
    val stepNumber: Int,
    val action: String,
    val result: String,
    val succeeded: Boolean,
    val beforeSummary: String = "",
    val afterSummary: String = "",
    val modelUsed: String = "",
    val timestampMs: Long = System.currentTimeMillis()
)

data class UnfinishedTaskRecord(
    val goal: String,
    val planSteps: List<String> = emptyList(),
    val currentStepNumber: Int = 0,
    val totalSteps: Int = 0,
    val completedSteps: List<String> = emptyList(),
    val remainingSteps: List<String> = emptyList(),
    val lastAction: String = "",
    val lastResult: String = "",
    val lastModelUsed: String = "",
    val history: List<TaskStepRecord> = emptyList(),
    val liveKeyPoints: List<String> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis(),
    val finished: Boolean = false
) {
    /**
     * Builds a compact resume context capped at <= 1500 chars, sanitized through PiiSanitizer.
     */
    fun toCompactResumeContext(maxChars: Int = 1500): String {
        val header = "UNFINISHED TASK RESUME:\nGoal: ${PiiSanitizer.sanitize(goal).take(220)}"
        val footer = "Continue from step ${currentStepNumber + 1}${if (totalSteps > 0) " of $totalSteps" else ""} without repeating done steps."
        val bodyBudget = (maxChars - header.length - footer.length - 4).coerceAtLeast(0)
        val body = buildString {
            if (completedSteps.isNotEmpty()) {
                appendLine("Done steps: ${completedSteps.joinToString(" | ") { PiiSanitizer.sanitize(it).take(70) }}")
            }
            if (lastAction.isNotBlank() || lastResult.isNotBlank()) {
                appendLine("Last action: ${PiiSanitizer.sanitize(lastAction).take(120)} -> ${PiiSanitizer.sanitize(lastResult).take(160)}")
            }
            if (remainingSteps.isNotEmpty()) {
                appendLine("Remaining: ${remainingSteps.joinToString(" | ") { PiiSanitizer.sanitize(it).take(70) }}")
            }
            if (liveKeyPoints.isNotEmpty()) {
                appendLine("Recent Live context: ${liveKeyPoints.takeLast(5).joinToString(" ; ") { PiiSanitizer.sanitize(it).take(110) }}")
            }
        }.trim().take(bodyBudget)

        val combined = if (body.isNotEmpty()) "$header\n$body\n$footer" else "$header\n$footer"
        return combined.take(maxChars)
    }
}

data class MemoryContextSnapshot(
    val rollingSummary: String,
    val facts: List<Pair<String, String>>,
    val recentTurns: List<MemoryTurn>
) {
    fun formatForPrompt(): String = buildString {
        if (facts.isNotEmpty()) {
            appendLine("Saved assistant notes:")
            facts.take(20).forEach { (k, v) ->
                appendLine("- ${PiiSanitizer.sanitize(k)}: ${PiiSanitizer.sanitize(v)}")
            }
        }
        if (rollingSummary.isNotBlank()) {
            appendLine("Rolling 24h summary:")
            appendLine(PiiSanitizer.sanitize(rollingSummary).take(600))
        }
        if (recentTurns.isNotEmpty()) {
            appendLine("Recent turns:")
            recentTurns.takeLast(MemorySummariser.RECENT_WINDOW_SIZE).forEach { t ->
                val outcome = if (t.succeeded) "ok" else "failed"
                val cmd = PiiSanitizer.sanitize(t.command).take(90)
                val act = PiiSanitizer.sanitize(t.actionTaken).take(70)
                val res = PiiSanitizer.sanitize(t.result).take(90)
                appendLine("- cmd='$cmd' act='$act' res='$res' [$outcome]")
            }
        }
    }.trim()
}

/**
 * Pure, deterministic summariser & compression helper maintaining a rolling 24-hour
 * memory window that survives model and key switches.
 */
object MemorySummariser {
    const val MAX_SUMMARY_CHARS = 550
    const val RECENT_WINDOW_SIZE = 6
    const val DAY_WINDOW_MS = 24L * 60L * 60L * 1000L

    fun needsSummaryRefresh(totalTurns: Int, turnsCovered: Int): Boolean {
        return totalTurns > RECENT_WINDOW_SIZE && (totalTurns - turnsCovered) >= 4
    }

    fun filterRollingWindow(turns: List<MemoryTurn>, nowMs: Long, windowMs: Long = DAY_WINDOW_MS): List<MemoryTurn> {
        val cutoff = nowMs - windowMs
        return turns.filter { it.timestampMs >= cutoff }
    }

    fun buildDeterministicSummary(
        existingSummary: String,
        turnsToFold: List<MemoryTurn>
    ): String {
        if (turnsToFold.isEmpty()) return PiiSanitizer.sanitize(existingSummary).take(MAX_SUMMARY_CHARS)
        val lines = mutableListOf<String>()
        if (existingSummary.isNotBlank()) {
            lines.add(PiiSanitizer.sanitize(existingSummary.trim()))
        }
        turnsToFold.forEach { t ->
            val mark = if (t.succeeded) "OK" else "ERR"
            val cmd = PiiSanitizer.sanitize(t.command).take(60)
            val res = PiiSanitizer.sanitize(t.result).take(60)
            lines.add("[$mark] $cmd -> $res")
        }
        val joined = lines.joinToString(" | ")
        return if (joined.length <= MAX_SUMMARY_CHARS) {
            joined
        } else {
            "..." + joined.takeLast(MAX_SUMMARY_CHARS - 3)
        }
    }

    fun buildSummaryPrompt(
        existingSummary: String,
        turnsToFold: List<MemoryTurn>
    ): String = buildString {
        appendLine("Summarize the user's phone agent activity briefly in under 80 words.")
        appendLine("Keep key apps, people, and outcomes. Never include API keys or PII. Output plain text only.")
        if (existingSummary.isNotBlank()) {
            appendLine("Previous summary: ${PiiSanitizer.sanitize(existingSummary)}")
        }
        appendLine("New turns:")
        turnsToFold.forEach { t ->
            appendLine("- ${PiiSanitizer.sanitize(t.command)} => ${PiiSanitizer.sanitize(t.actionTaken)} (${PiiSanitizer.sanitize(t.result)})")
        }
    }.trim()

    fun dayKeyFor(timestampMs: Long): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        fmt.timeZone = TimeZone.getDefault()
        return fmt.format(Date(timestampMs))
    }

    fun isForbiddenMemoryNote(key: String, value: String): Boolean {
        if (SafetyPolicy.looksLikeCardNumber(value)) return true
        val combined = "$key $value".lowercase()
        val forbidden = listOf("password", "passcode", "otp", "cvv", "cvc", "mpin", "upi pin", "card number", "credit card", "debit card")
        return forbidden.any { combined.contains(it) }
    }
}

class MemoryStore(
    private val dao: MemoryDao,
    private val logDao: ActionLogDao,
    private val vaultDao: PermanentVaultDao? = null
) {
    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val planListType = Types.newParameterizedType(List::class.java, PlanStepUi::class.java)
    private val planAdapter = moshi.adapter<List<PlanStepUi>>(planListType)
    private val taskRecordAdapter = moshi.adapter(UnfinishedTaskRecord::class.java)

    val recentTurnsFlow: Flow<List<MemoryTurnEntity>> = dao.observeRecentTurns(20)
    val factsFlow: Flow<List<MemoryFactEntity>> = dao.observeFacts()
    val latestSummaryFlow: Flow<MemorySummaryEntity?> = dao.observeLatestSummary()
    val logsFlow: Flow<List<ActionLogEntity>> = logDao.observeLogs(150)

    val lessonsFlow: Flow<List<AppLessonEntity>>? = vaultDao?.observeLessons()
    val appMapsFlow: Flow<List<AppMapEntity>>? = vaultDao?.observeAppMaps()
    val transcriptsFlow: Flow<List<TranscriptEntity>>? = vaultDao?.observeTranscripts(200)
    val researchFlow: Flow<List<ResearchEntity>>? = vaultDao?.observeResearch()
    val catalogFlow: Flow<List<CatalogItemEntity>>? = vaultDao?.observeCatalog()
    val messagesFlow: Flow<List<MessageDigestEntity>>? = vaultDao?.observeMessages(200)
    val unreadMessageCountFlow: Flow<Int>? = vaultDao?.observeUnreadMessageCount()
    val lifeLogsFlow: Flow<List<LifeLogEntity>>? = vaultDao?.observeLifeLogs(250)
    val actionHistoryFlow: Flow<List<ActionHistoryEntity>>? = vaultDao?.observeActionHistory(200)
    val remindersFlow: Flow<List<ReminderEntity>>? = vaultDao?.observeReminders()
    val skillsFlow: Flow<List<RecordedSkillEntity>>? = vaultDao?.observeSkills()
    val nicknamesFlow: Flow<List<NicknameEntity>>? = vaultDao?.observeNicknames()

    suspend fun recordTurn(
        command: String,
        actionTaken: String,
        result: String,
        succeeded: Boolean,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val dayKey = MemorySummariser.dayKeyFor(nowMs)
        dao.insertTurn(
            MemoryTurnEntity(
                dayKey = dayKey,
                timestampMs = nowMs,
                command = PiiSanitizer.sanitize(command).take(240),
                actionTaken = PiiSanitizer.sanitize(actionTaken).take(180),
                result = PiiSanitizer.sanitize(result).take(240),
                succeeded = succeeded
            )
        )
        maybeRollSummary(dayKey, nowMs)
    }

    private suspend fun maybeRollSummary(dayKey: String, nowMs: Long) {
        val turns = dao.getTurnsForDay(dayKey)
        val existing = dao.getSummary(dayKey)
        val covered = existing?.turnsCovered ?: 0
        if (!MemorySummariser.needsSummaryRefresh(turns.size, covered)) return

        val cutoff = (turns.size - MemorySummariser.RECENT_WINDOW_SIZE).coerceAtLeast(0)
        if (cutoff <= covered) return
        val slice = turns.subList(covered, cutoff).map {
            MemoryTurn(it.command, it.actionTaken, it.result, it.succeeded, it.timestampMs)
        }
        val compact = MemorySummariser.buildDeterministicSummary(
            existing?.summaryText.orEmpty(),
            slice
        )
        dao.upsertSummary(
            MemorySummaryEntity(
                dayKey = dayKey,
                summaryText = compact,
                turnsCovered = cutoff,
                updatedAtMs = nowMs
            )
        )
    }

    suspend fun updateSummaryWithModelText(dayKey: String, text: String, turnsCovered: Int) {
        if (text.isBlank()) return
        dao.upsertSummary(
            MemorySummaryEntity(
                dayKey = dayKey,
                summaryText = PiiSanitizer.sanitize(text.trim()).take(MemorySummariser.MAX_SUMMARY_CHARS),
                turnsCovered = turnsCovered,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getContextSnapshot(
        nowMs: Long = System.currentTimeMillis(),
        retentionDays: Int = 1
    ): MemoryContextSnapshot {
        val windowMs = retentionDays.coerceAtLeast(1) * MemorySummariser.DAY_WINDOW_MS
        val dayKey = MemorySummariser.dayKeyFor(nowMs)
        val summary = dao.getSummary(dayKey)?.summaryText.orEmpty()
        val facts = dao.getAllFacts().map { it.key to it.value }
        val turns = MemorySummariser.filterRollingWindow(
            dao.getTurnsForDay(dayKey).map {
                MemoryTurn(it.command, it.actionTaken, it.result, it.succeeded, it.timestampMs)
            },
            nowMs = nowMs,
            windowMs = windowMs
        ).takeLast(MemorySummariser.RECENT_WINDOW_SIZE)
        return MemoryContextSnapshot(summary, facts, turns)
    }

    // ---- Change 6: Persistent Assistant Memory (remember / recall / forget) ----

    suspend fun saveFact(key: String, value: String): Pair<Boolean, String> {
        val cleanKey = key.trim()
        val cleanValue = value.trim()
        if (cleanKey.isBlank() || cleanValue.isBlank()) {
            return false to "Key and value cannot be empty"
        }
        if (MemorySummariser.isForbiddenMemoryNote(cleanKey, cleanValue)) {
            return false to "Refused to save sensitive card, password, or OTP info"
        }
        val safeKey = PiiSanitizer.sanitize(cleanKey).take(120)
        // NO 200-character limit — permanent notes keep full content.
        val safeValue = PiiSanitizer.sanitize(cleanValue)
        // Replace existing note with same key (case-insensitive)
        dao.deleteFactByKey(safeKey)
        dao.upsertFact(
            MemoryFactEntity(
                key = safeKey,
                value = safeValue,
                updatedAtMs = System.currentTimeMillis()
            )
        )
        return true to "Saved note '$safeKey'"
    }

    suspend fun recallFacts(): List<MemoryFactEntity> = dao.getAllFacts()

    suspend fun forgetFactByKey(key: String): Boolean {
        val cleanKey = key.trim()
        if (cleanKey.isBlank()) return false
        return dao.deleteFactByKey(cleanKey) > 0
    }

    suspend fun removeFact(id: Long) = dao.deleteFact(id)

    suspend fun clearAllNotes() = dao.clearAllFacts()

    suspend fun formatNotesForPrompt(maxNotes: Int = 20): String {
        val facts = dao.getAllFacts().take(maxNotes)
        if (facts.isEmpty()) return ""
        return buildString {
            appendLine("Saved assistant notes:")
            facts.forEach { f ->
                appendLine("- ${PiiSanitizer.sanitize(f.key)}: ${PiiSanitizer.sanitize(f.value)}")
            }
        }.trim()
    }

    // ---- Change 7: Save every step & resume after model switch ----

    suspend fun saveTaskStepRecord(
        goal: String,
        planSteps: List<PlanStepUi>,
        currentStepNumber: Int,
        action: String,
        result: String,
        succeeded: Boolean,
        beforeSummary: String,
        afterSummary: String,
        modelUsed: String,
        liveKeyPoint: String? = null
    ) {
        val existing = loadUnfinishedTask()
        val now = System.currentTimeMillis()
        val safeGoal = PiiSanitizer.sanitize(goal).take(240)
        val safeAction = PiiSanitizer.sanitize(action).take(140)
        val safeResult = PiiSanitizer.sanitize(result).take(220)
        val safeBefore = PiiSanitizer.sanitize(beforeSummary).take(160)
        val safeAfter = PiiSanitizer.sanitize(afterSummary).take(160)

        val stepRec = TaskStepRecord(
            stepNumber = currentStepNumber,
            action = safeAction,
            result = safeResult,
            succeeded = succeeded,
            beforeSummary = safeBefore,
            afterSummary = safeAfter,
            modelUsed = modelUsed.take(80),
            timestampMs = now
        )

        val history = if (existing != null && existing.goal == safeGoal) {
            (existing.history + stepRec).takeLast(12)
        } else {
            listOf(stepRec)
        }

        val livePts = buildList {
            if (existing != null) addAll(existing.liveKeyPoints)
            if (!liveKeyPoint.isNullOrBlank()) add(PiiSanitizer.sanitize(liveKeyPoint).take(160))
        }.takeLast(8)

        val completed = planSteps.filter { it.status == com.example.core.PlanStepStatus.DONE }.map { "${it.number}. ${it.goal}" }
        val remaining = planSteps.filter {
            it.status == com.example.core.PlanStepStatus.PENDING ||
                it.status == com.example.core.PlanStepStatus.PLANNING ||
                it.status == com.example.core.PlanStepStatus.RUNNING
        }.map { "${it.number}. ${it.goal}" }

        val record = UnfinishedTaskRecord(
            goal = safeGoal,
            planSteps = planSteps.map { "${it.number}. ${it.goal}" },
            currentStepNumber = currentStepNumber,
            totalSteps = planSteps.size.coerceAtLeast(currentStepNumber),
            completedSteps = completed,
            remainingSteps = remaining,
            lastAction = safeAction,
            lastResult = safeResult,
            lastModelUsed = modelUsed.take(80),
            history = history,
            liveKeyPoints = livePts,
            updatedAtMs = now,
            finished = false
        )
        dao.savePlan(
            SavedPlanEntity(
                id = UNFINISHED_TASK_ID,
                command = safeGoal,
                stepsJson = taskRecordAdapter.toJson(record),
                currentStepIndex = currentStepNumber,
                updatedAtMs = now
            )
        )
    }

    suspend fun recordLiveKeyPoint(summary: String) {
        val clean = PiiSanitizer.sanitize(summary.trim()).take(160)
        if (clean.isBlank()) return
        val existing = loadUnfinishedTask()
        val now = System.currentTimeMillis()
        val updated = (existing ?: UnfinishedTaskRecord(goal = clean, updatedAtMs = now)).let { rec ->
            rec.copy(
                liveKeyPoints = (rec.liveKeyPoints + clean).takeLast(8),
                updatedAtMs = now,
                finished = false
            )
        }
        dao.savePlan(
            SavedPlanEntity(
                id = UNFINISHED_TASK_ID,
                command = updated.goal,
                stepsJson = taskRecordAdapter.toJson(updated),
                currentStepIndex = updated.currentStepNumber,
                updatedAtMs = now
            )
        )
    }

    suspend fun loadUnfinishedTask(): UnfinishedTaskRecord? {
        val saved = dao.getPlanById(UNFINISHED_TASK_ID) ?: return null
        val rec = runCatching { taskRecordAdapter.fromJson(saved.stepsJson) }.getOrNull() ?: return null
        return if (rec.finished) null else rec
    }

    suspend fun markTaskFinished() {
        dao.deletePlanById(UNFINISHED_TASK_ID)
    }

    suspend fun savePlanProgress(command: String, steps: List<PlanStepUi>, currentIndex: Int) {
        if (steps.isEmpty()) {
            dao.deletePlanById("active_plan")
            return
        }
        dao.savePlan(
            SavedPlanEntity(
                id = "active_plan",
                command = PiiSanitizer.sanitize(command),
                stepsJson = planAdapter.toJson(steps),
                currentStepIndex = currentIndex,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun loadActivePlan(): Triple<String, List<PlanStepUi>, Int>? {
        val saved = dao.getActivePlan() ?: return null
        val steps = runCatching { planAdapter.fromJson(saved.stepsJson) }.getOrNull() ?: return null
        return Triple(saved.command, steps, saved.currentStepIndex)
    }

    suspend fun clearActivePlan() = dao.deletePlanById("active_plan")

    /**
     * Permanent memory mode: NEVER auto-deletes turns, summaries, lessons, maps,
     * transcripts, research, catalog, messages, life logs, or history.
     * The 24h window is ONLY used to slice recent turns inside getContextSnapshot().
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun pruneExpired(retentionDays: Int, nowMs: Long = System.currentTimeMillis()) {
        // Intentionally no-op: manual delete only via MemoryManagerScreen.
    }

    /**
     * Manual full memory reset — called ONLY from MemoryManagerScreen with user confirmation.
     */
    suspend fun clearAllMemory() {
        dao.clearAllTurns()
        dao.clearAllSummaries()
        dao.clearPlans()
    }

    suspend fun clearEverythingManually() {
        dao.clearAllTurns()
        dao.clearAllSummaries()
        dao.clearPlans()
        dao.clearAllFacts()
        vaultDao?.apply {
            clearLessons()
            clearAppMaps()
            clearTranscripts()
            clearResearch()
            clearCatalog()
            clearMessages()
            clearLifeLogs()
            clearActionHistory()
            clearReminders()
            clearSkills()
            clearNicknames()
        }
    }

    // ---- Permanent App Lessons ----

    suspend fun saveAppLesson(
        packageName: String,
        lessonText: String,
        source: String = "manual"
    ): Pair<Boolean, String> {
        val v = vaultDao ?: return false to "Vault DB unavailable"
        val cleanPkg = packageName.trim().ifBlank { "*" }
        val cleanText = PiiSanitizer.sanitize(lessonText.trim())
        if (cleanText.isBlank()) return false to "Lesson cannot be empty"
        if (MemorySummariser.isForbiddenMemoryNote(cleanPkg, cleanText)) {
            return false to "Refused to save sensitive password/OTP/card lesson"
        }
        v.insertLesson(
            AppLessonEntity(
                packageName = cleanPkg,
                lessonText = cleanText,
                source = source,
                createdAtMs = System.currentTimeMillis()
            )
        )
        return true to "Saved lesson for $cleanPkg"
    }

    suspend fun getLessonsForPackage(packageName: String, limit: Int = 25): List<AppLessonEntity> {
        val v = vaultDao ?: return emptyList()
        return v.getLessonsForPackage(packageName.trim().ifBlank { "*" }, limit)
    }

    suspend fun formatLessonsForPrompt(packageName: String, maxLessons: Int = 20): String {
        val lessons = getLessonsForPackage(packageName, maxLessons)
        if (lessons.isEmpty()) return ""
        return buildString {
            appendLine("Saved app lessons for $packageName (CHECK THESE FIRST):")
            lessons.forEach { l ->
                appendLine("- [${l.source}] ${PiiSanitizer.sanitize(l.lessonText)}")
            }
        }.trim()
    }

    suspend fun deleteLesson(id: Long) {
        vaultDao?.deleteLesson(id)
    }

    // ---- Long-term Memory Search ----

    suspend fun searchMemory(query: String, limit: Int = 10): String {
        val q = query.trim()
        if (q.isBlank()) return ""
        val facts = dao.searchFacts(q, limit)
        val lessons = vaultDao?.searchLessons(q, limit).orEmpty()
        val transcripts = vaultDao?.searchTranscripts(q, 6).orEmpty()
        if (facts.isEmpty() && lessons.isEmpty() && transcripts.isEmpty()) return ""
        return buildString {
            if (facts.isNotEmpty()) {
                appendLine("Matching notes:")
                facts.forEach { appendLine("- ${it.key}: ${it.value}") }
            }
            if (lessons.isNotEmpty()) {
                appendLine("Matching app lessons:")
                lessons.forEach { appendLine("- [${it.packageName}] ${it.lessonText}") }
            }
            if (transcripts.isNotEmpty()) {
                appendLine("Matching past transcripts:")
                transcripts.forEach { appendLine("- (${it.speaker}) ${it.text.take(180)}") }
            }
        }.trim()
    }

    // ---- App Maps ----

    suspend fun saveAppMap(entity: AppMapEntity) {
        vaultDao?.insertAppMap(entity)
    }

    suspend fun getAllAppMaps(): List<AppMapEntity> = vaultDao?.getAllAppMaps().orEmpty()

    suspend fun getAppMapsForPackage(packageName: String): List<AppMapEntity> =
        vaultDao?.getAppMapsForPackage(packageName).orEmpty()

    suspend fun deleteAppMapsForPackage(packageName: String) {
        vaultDao?.deleteAppMapsForPackage(packageName)
    }

    suspend fun deleteAppMapById(id: Long) {
        vaultDao?.deleteAppMapById(id)
    }

    // ---- Transcripts (optional PII filter, DEFAULT OFF) ----

    suspend fun saveTranscript(
        speaker: String,
        rawText: String,
        applyPiiFilter: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val v = vaultDao ?: return
        val trimmed = rawText.trim()
        if (trimmed.isBlank()) return
        val stored = if (applyPiiFilter) {
            PiiSanitizer.sanitize(trimmed)
                .replace(Regex("\\b\\d{4,8}\\b"), "[OTP]")
                .replace(Regex("\\b(?:\\d[ -]*?){13,19}\\b"), "[CARD]")
        } else {
            trimmed
        }
        v.insertTranscript(
            TranscriptEntity(
                dayKey = MemorySummariser.dayKeyFor(nowMs),
                timestampMs = nowMs,
                speaker = speaker,
                text = stored
            )
        )
    }

    suspend fun getTranscriptsForDay(dayKey: String): List<TranscriptEntity> =
        vaultDao?.getTranscriptsForDay(dayKey).orEmpty()

    suspend fun deleteTranscript(id: Long) {
        vaultDao?.deleteTranscript(id)
    }

    // ---- Research & Catalog ----

    suspend fun saveResearch(
        query: String,
        summary: String,
        sourceUrl: String,
        thumbnailUrl: String = ""
    ): Long {
        val v = vaultDao ?: return -1L
        val now = System.currentTimeMillis()
        val id = v.insertResearch(
            ResearchEntity(
                query = PiiSanitizer.sanitize(query),
                summary = PiiSanitizer.sanitize(summary),
                sourceUrl = sourceUrl.trim(),
                thumbnailUrl = thumbnailUrl.trim(),
                createdAtMs = now
            )
        )
        v.insertCatalog(
            CatalogItemEntity(
                title = PiiSanitizer.sanitize(query).take(80),
                content = PiiSanitizer.sanitize(summary),
                source = "research",
                sourceUrl = sourceUrl.trim(),
                tag = "Vayu ne kiya",
                createdAtMs = now
            )
        )
        return id
    }

    suspend fun deleteResearch(id: Long) {
        vaultDao?.deleteResearch(id)
    }

    suspend fun saveCatalogItem(
        title: String,
        content: String,
        source: String,
        sourceUrl: String = "",
        tag: String = "Vayu ne kiya"
    ) {
        vaultDao?.insertCatalog(
            CatalogItemEntity(
                title = PiiSanitizer.sanitize(title).take(100),
                content = PiiSanitizer.sanitize(content),
                source = source,
                sourceUrl = sourceUrl,
                tag = tag,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteCatalogItem(id: Long) {
        vaultDao?.deleteCatalog(id)
    }

    // ---- Messages ----

    suspend fun saveMessageDigest(packageName: String, sender: String, body: String) {
        vaultDao?.insertMessage(
            MessageDigestEntity(
                packageName = packageName,
                sender = sender.take(80),
                body = body.take(1000),
                timestampMs = System.currentTimeMillis(),
                isRead = false
            )
        )
    }

    suspend fun getUnreadMessages(limit: Int = 20): List<MessageDigestEntity> =
        vaultDao?.getUnreadMessages(limit).orEmpty()

    suspend fun markAllMessagesRead() {
        vaultDao?.markAllMessagesRead()
    }

    suspend fun deleteMessage(id: Long) {
        vaultDao?.deleteMessage(id)
    }

    // ---- Life Logs ----

    suspend fun saveLifeLog(eventType: String, label: String, details: String) {
        vaultDao?.insertLifeLog(
            LifeLogEntity(
                timestampMs = System.currentTimeMillis(),
                eventType = eventType,
                label = label.take(120),
                details = details.take(600)
            )
        )
    }

    suspend fun deleteLifeLog(id: Long) {
        vaultDao?.deleteLifeLog(id)
    }

    // ---- Action History & Undo ----

    suspend fun recordActionHistory(
        packageName: String,
        actionName: String,
        targetLabel: String,
        result: String,
        undoHint: String = "",
        succeeded: Boolean
    ) {
        vaultDao?.insertActionHistory(
            ActionHistoryEntity(
                timestampMs = System.currentTimeMillis(),
                packageName = packageName,
                actionName = actionName,
                targetLabel = PiiSanitizer.sanitize(targetLabel).take(120),
                result = PiiSanitizer.sanitize(result).take(240),
                undoHint = undoHint.take(160),
                succeeded = succeeded
            )
        )
    }

    suspend fun getLatestActionHistory(): ActionHistoryEntity? = vaultDao?.getLatestActionHistory()

    suspend fun deleteActionHistory(id: Long) {
        vaultDao?.deleteActionHistory(id)
    }

    // ---- Reminders ----

    suspend fun saveReminder(title: String, triggerAtMs: Long): Long {
        val v = vaultDao ?: return -1L
        return v.insertReminderSafe(
            ReminderEntity(
                title = title.trim(),
                triggerAtMs = triggerAtMs,
                nudgeCount = 0,
                done = false,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    private suspend fun PermanentVaultDao.insertReminderSafe(entity: ReminderEntity): Long =
        upsertReminder(entity)

    suspend fun getPendingReminders(): List<ReminderEntity> =
        vaultDao?.getPendingReminders().orEmpty()

    suspend fun markReminderDone(id: Long) {
        vaultDao?.markReminderDone(id)
    }

    suspend fun incrementReminderNudge(id: Long) {
        vaultDao?.incrementReminderNudge(id)
    }

    suspend fun deleteReminder(id: Long) {
        vaultDao?.deleteReminder(id)
    }

    // ---- Recorded Skills ----

    suspend fun saveSkill(name: String, packageName: String, stepsJson: String): Long {
        val v = vaultDao ?: return -1L
        return v.insertSkill(
            RecordedSkillEntity(
                name = name.trim(),
                packageName = packageName.trim(),
                stepsJson = stepsJson,
                createdAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun deleteSkill(id: Long) {
        vaultDao?.deleteSkill(id)
    }

    // ---- Nicknames ----

    suspend fun saveNickname(alias: String, realName: String, contextHint: String = "") {
        val cleanAlias = alias.trim()
        val cleanReal = realName.trim()
        if (cleanAlias.isBlank() || cleanReal.isBlank()) return
        vaultDao?.upsertNickname(
            NicknameEntity(
                alias = cleanAlias,
                realName = cleanReal,
                contextHint = contextHint.trim(),
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun getAllNicknames(): List<NicknameEntity> = vaultDao?.getAllNicknames().orEmpty()

    suspend fun formatNicknamesForPrompt(): String {
        val list = getAllNicknames()
        if (list.isEmpty()) return ""
        return "Known nicknames: " + list.joinToString("; ") { "${it.alias}=${it.realName}" }
    }

    suspend fun deleteNickname(alias: String) {
        vaultDao?.deleteNickname(alias)
    }

    suspend fun getRecentActionHistory(limit: Int = 80): List<ActionHistoryEntity> =
        vaultDao?.getRecentActionHistory(limit).orEmpty()

    suspend fun getRecentLifeLogs(limit: Int = 100): List<LifeLogEntity> =
        vaultDao?.getRecentLifeLogs(limit).orEmpty()

    /**
     * Searches permanent transcripts & topic summaries so "X ne kya kaha" works accurately.
     */
    suspend fun searchTranscriptsAndSummaries(query: String, limit: Int = 20): List<String> {
        val clean = query.trim()
        if (clean.isBlank()) return emptyList()
        val matches = vaultDao?.searchTranscripts(clean, limit).orEmpty()
        val lifeMatches = vaultDao?.getRecentLifeLogs(120).orEmpty()
            .filter { it.eventType == "evening_summary" || it.eventType == "chunk_summary" }
            .filter { it.details.contains(clean, ignoreCase = true) || it.label.contains(clean, ignoreCase = true) }
            .take(5)
        return buildList {
            matches.forEach { add("[${it.dayKey} ${it.speaker}] ${it.text}") }
            lifeMatches.forEach { add("[Summary: ${it.label}] ${it.details}") }
        }.take(limit)
    }

    // ---- Encrypted Backup Export / Import Payload Builder ----

    suspend fun exportBackupJson(rlPolicyJson: String = ""): String {
        val payload = BackupPayload(
            schemaVersion = 3,
            exportedAtMs = System.currentTimeMillis(),
            facts = dao.getAllFacts(),
            lessons = vaultDao?.getAllLessons().orEmpty(),
            appMaps = vaultDao?.getAllAppMaps().orEmpty(),
            nicknames = vaultDao?.getAllNicknames().orEmpty(),
            reminders = vaultDao?.getPendingReminders().orEmpty(),
            rlPolicyJson = rlPolicyJson
        )
        return moshi.adapter(BackupPayload::class.java).toJson(payload)
    }

    suspend fun importBackupJson(
        json: String,
        onImportRlJson: (suspend (String) -> Boolean)? = null
    ): Pair<Boolean, String> {
        val payload = runCatching {
            moshi.adapter(BackupPayload::class.java).fromJson(json)
        }.getOrNull() ?: return false to "Invalid backup JSON"
        payload.facts.forEach { dao.upsertFact(it.copy(id = 0)) }
        vaultDao?.let { v ->
            payload.lessons.forEach { v.insertLesson(it.copy(id = 0)) }
            payload.appMaps.forEach { v.insertAppMap(it.copy(id = 0)) }
            payload.nicknames.forEach { v.upsertNickname(it) }
            payload.reminders.forEach { v.upsertReminder(it.copy(id = 0)) }
        }
        val rlImported = if (payload.rlPolicyJson.isNotBlank() && onImportRlJson != null) {
            runCatching { onImportRlJson(payload.rlPolicyJson) }.getOrDefault(false)
        } else false
        val rlNote = if (rlImported) " + RL policy merged" else ""
        return true to "Imported ${payload.facts.size} notes, ${payload.lessons.size} lessons, ${payload.appMaps.size} maps$rlNote"
    }

    suspend fun log(
        level: String,
        tag: String,
        message: String,
        modelLabel: String = "",
        enabled: Boolean = true
    ) {
        if (!enabled) return
        val sanitized = PiiSanitizer.sanitize(message)
        logDao.insert(
            ActionLogEntity(
                timestampMs = System.currentTimeMillis(),
                level = level,
                tag = tag,
                message = sanitized.take(500),
                modelLabel = PiiSanitizer.sanitize(modelLabel)
            )
        )
        logDao.prune()
    }

    suspend fun clearLogs() = logDao.clearAll()

    companion object {
        const val UNFINISHED_TASK_ID = "unfinished_task"
    }
}

data class BackupPayload(
    val schemaVersion: Int = 3,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val facts: List<MemoryFactEntity> = emptyList(),
    val lessons: List<AppLessonEntity> = emptyList(),
    val appMaps: List<AppMapEntity> = emptyList(),
    val nicknames: List<NicknameEntity> = emptyList(),
    val reminders: List<ReminderEntity> = emptyList(),
    val rlPolicyJson: String = ""
)
