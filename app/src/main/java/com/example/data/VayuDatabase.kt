package com.example.data

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "memory_turns")
data class MemoryTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dayKey: String,
    val timestampMs: Long,
    val command: String,
    val actionTaken: String,
    val result: String,
    val succeeded: Boolean
)

@Entity(tableName = "memory_facts")
data class MemoryFactEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val key: String,
    val value: String,
    val updatedAtMs: Long
)

@Entity(tableName = "memory_summaries")
data class MemorySummaryEntity(
    @PrimaryKey val dayKey: String,
    val summaryText: String,
    val turnsCovered: Int,
    val updatedAtMs: Long
)

@Entity(tableName = "saved_plans")
data class SavedPlanEntity(
    @PrimaryKey val id: String = "active_plan",
    val command: String,
    val stepsJson: String,
    val currentStepIndex: Int,
    val updatedAtMs: Long
)

@Entity(tableName = "action_logs")
data class ActionLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val level: String,
    val tag: String,
    val message: String,
    val modelLabel: String = ""
)

// ---- Room v2 Permanent Tables (NEVER auto-deleted) ----

@Entity(tableName = "app_lessons")
data class AppLessonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val lessonText: String,
    val source: String, // "user_correction", "recovery", "explorer_no", "manual"
    val createdAtMs: Long
)

@Entity(tableName = "app_maps")
data class AppMapEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val screenName: String,
    val elementsJson: String, // relative 0-1 bounds + labels
    val backMethod: String,
    val updatedAtMs: Long
)

@Entity(tableName = "transcripts")
data class TranscriptEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val dayKey: String,
    val timestampMs: Long,
    val speaker: String, // "user", "vayu", "ambient"
    val text: String
)

@Entity(tableName = "research_items")
data class ResearchEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val query: String,
    val summary: String,
    val sourceUrl: String,
    val thumbnailUrl: String = "",
    val createdAtMs: Long
)

@Entity(tableName = "catalog_items")
data class CatalogItemEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val content: String,
    val source: String, // "research", "clipboard", "task"
    val sourceUrl: String = "",
    val tag: String = "Vayu ne kiya",
    val createdAtMs: Long
)

@Entity(tableName = "message_digests")
data class MessageDigestEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val sender: String,
    val body: String,
    val timestampMs: Long,
    val isRead: Boolean = false
)

@Entity(tableName = "life_logs")
data class LifeLogEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val eventType: String, // "location", "app_usage", "phone_alert", "evening_summary"
    val label: String,
    val details: String
)

@Entity(tableName = "action_history")
data class ActionHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val timestampMs: Long,
    val packageName: String,
    val actionName: String,
    val targetLabel: String,
    val result: String,
    val undoHint: String = "",
    val succeeded: Boolean
)

@Entity(tableName = "reminders")
data class ReminderEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val title: String,
    val triggerAtMs: Long,
    val nudgeCount: Int = 0,
    val done: Boolean = false,
    val createdAtMs: Long
)

@Entity(tableName = "recorded_skills")
data class RecordedSkillEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val packageName: String,
    val stepsJson: String,
    val createdAtMs: Long
)

@Entity(tableName = "nicknames")
data class NicknameEntity(
    @PrimaryKey val alias: String,
    val realName: String,
    val contextHint: String = "",
    val updatedAtMs: Long
)

@Dao
interface MemoryDao {
    @Query("SELECT * FROM memory_turns ORDER BY timestampMs DESC LIMIT :limit")
    fun observeRecentTurns(limit: Int = 20): Flow<List<MemoryTurnEntity>>

    @Query("SELECT * FROM memory_turns ORDER BY timestampMs DESC")
    suspend fun getAllTurns(): List<MemoryTurnEntity>

    @Query("SELECT * FROM memory_turns WHERE dayKey = :dayKey ORDER BY timestampMs ASC")
    suspend fun getTurnsForDay(dayKey: String): List<MemoryTurnEntity>

    @Insert
    suspend fun insertTurn(turn: MemoryTurnEntity): Long

    @Query("DELETE FROM memory_turns WHERE timestampMs < :cutoffMs")
    suspend fun deleteTurnsBefore(cutoffMs: Long)

    @Query("DELETE FROM memory_turns WHERE id = :id")
    suspend fun deleteTurnById(id: Long)

    @Query("DELETE FROM memory_turns")
    suspend fun clearAllTurns()

    @Query("SELECT * FROM memory_facts ORDER BY updatedAtMs DESC")
    fun observeFacts(): Flow<List<MemoryFactEntity>>

    @Query("SELECT * FROM memory_facts ORDER BY updatedAtMs DESC")
    suspend fun getAllFacts(): List<MemoryFactEntity>

    @Query("SELECT * FROM memory_facts WHERE LOWER(`key`) LIKE '%' || LOWER(:query) || '%' OR LOWER(value) LIKE '%' || LOWER(:query) || '%' ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun searchFacts(query: String, limit: Int = 20): List<MemoryFactEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertFact(fact: MemoryFactEntity)

    @Query("DELETE FROM memory_facts WHERE id = :id")
    suspend fun deleteFact(id: Long)

    @Query("DELETE FROM memory_facts WHERE LOWER(`key`) = LOWER(:key)")
    suspend fun deleteFactByKey(key: String): Int

    @Query("DELETE FROM memory_facts")
    suspend fun clearAllFacts()

    @Query("SELECT * FROM memory_summaries WHERE dayKey = :dayKey")
    suspend fun getSummary(dayKey: String): MemorySummaryEntity?

    @Query("SELECT * FROM memory_summaries ORDER BY updatedAtMs DESC LIMIT 1")
    fun observeLatestSummary(): Flow<MemorySummaryEntity?>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSummary(summary: MemorySummaryEntity)

    @Query("DELETE FROM memory_summaries WHERE updatedAtMs < :cutoffMs")
    suspend fun deleteSummariesBefore(cutoffMs: Long)

    @Query("DELETE FROM memory_summaries")
    suspend fun clearAllSummaries()

    @Query("SELECT * FROM saved_plans WHERE id = 'active_plan'")
    suspend fun getActivePlan(): SavedPlanEntity?

    @Query("SELECT * FROM saved_plans WHERE id = :id")
    suspend fun getPlanById(id: String): SavedPlanEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun savePlan(plan: SavedPlanEntity)

    @Query("DELETE FROM saved_plans WHERE id = :id")
    suspend fun deletePlanById(id: String)

    @Query("DELETE FROM saved_plans")
    suspend fun clearPlans()
}

@Dao
interface ActionLogDao {
    @Query("SELECT * FROM action_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeLogs(limit: Int = 150): Flow<List<ActionLogEntity>>

    @Insert
    suspend fun insert(log: ActionLogEntity)

    @Query("DELETE FROM action_logs WHERE id NOT IN (SELECT id FROM action_logs ORDER BY timestampMs DESC LIMIT 300)")
    suspend fun prune()

    @Query("DELETE FROM action_logs")
    suspend fun clearAll()
}

@Dao
interface PermanentVaultDao {
    // App Lessons
    @Query("SELECT * FROM app_lessons ORDER BY createdAtMs DESC")
    fun observeLessons(): Flow<List<AppLessonEntity>>

    @Query("SELECT * FROM app_lessons ORDER BY createdAtMs DESC")
    suspend fun getAllLessons(): List<AppLessonEntity>

    @Query("SELECT * FROM app_lessons WHERE LOWER(packageName) = LOWER(:pkg) OR packageName = '*' ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getLessonsForPackage(pkg: String, limit: Int = 30): List<AppLessonEntity>

    @Query("SELECT * FROM app_lessons WHERE LOWER(lessonText) LIKE '%' || LOWER(:query) || '%' OR LOWER(packageName) LIKE '%' || LOWER(:query) || '%' ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun searchLessons(query: String, limit: Int = 20): List<AppLessonEntity>

    @Insert
    suspend fun insertLesson(lesson: AppLessonEntity): Long

    @Query("DELETE FROM app_lessons WHERE id = :id")
    suspend fun deleteLesson(id: Long)

    @Query("DELETE FROM app_lessons")
    suspend fun clearLessons()

    // App Maps
    @Query("SELECT * FROM app_maps ORDER BY updatedAtMs DESC")
    fun observeAppMaps(): Flow<List<AppMapEntity>>

    @Query("SELECT * FROM app_maps ORDER BY updatedAtMs DESC")
    suspend fun getAllAppMaps(): List<AppMapEntity>

    @Query("SELECT * FROM app_maps WHERE packageName = :pkg ORDER BY updatedAtMs DESC")
    suspend fun getAppMapsForPackage(pkg: String): List<AppMapEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAppMap(map: AppMapEntity): Long

    @Query("DELETE FROM app_maps WHERE packageName = :pkg")
    suspend fun deleteAppMapsForPackage(pkg: String)

    @Query("DELETE FROM app_maps WHERE id = :id")
    suspend fun deleteAppMapById(id: Long)

    @Query("DELETE FROM app_maps")
    suspend fun clearAppMaps()

    // Transcripts
    @Query("SELECT * FROM transcripts ORDER BY timestampMs DESC LIMIT :limit")
    fun observeTranscripts(limit: Int = 200): Flow<List<TranscriptEntity>>

    @Query("SELECT * FROM transcripts WHERE dayKey = :dayKey ORDER BY timestampMs ASC")
    suspend fun getTranscriptsForDay(dayKey: String): List<TranscriptEntity>

    @Query("SELECT * FROM transcripts WHERE LOWER(text) LIKE '%' || LOWER(:query) || '%' ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun searchTranscripts(query: String, limit: Int = 30): List<TranscriptEntity>

    @Insert
    suspend fun insertTranscript(entity: TranscriptEntity): Long

    @Query("DELETE FROM transcripts WHERE id = :id")
    suspend fun deleteTranscript(id: Long)

    @Query("DELETE FROM transcripts")
    suspend fun clearTranscripts()

    // Research
    @Query("SELECT * FROM research_items ORDER BY createdAtMs DESC")
    fun observeResearch(): Flow<List<ResearchEntity>>

    @Insert
    suspend fun insertResearch(item: ResearchEntity): Long

    @Query("DELETE FROM research_items WHERE id = :id")
    suspend fun deleteResearch(id: Long)

    @Query("DELETE FROM research_items")
    suspend fun clearResearch()

    // Catalog
    @Query("SELECT * FROM catalog_items ORDER BY createdAtMs DESC")
    fun observeCatalog(): Flow<List<CatalogItemEntity>>

    @Insert
    suspend fun insertCatalog(item: CatalogItemEntity): Long

    @Query("DELETE FROM catalog_items WHERE id = :id")
    suspend fun deleteCatalog(id: Long)

    @Query("DELETE FROM catalog_items")
    suspend fun clearCatalog()

    // Messages
    @Query("SELECT * FROM message_digests ORDER BY timestampMs DESC LIMIT :limit")
    fun observeMessages(limit: Int = 200): Flow<List<MessageDigestEntity>>

    @Query("SELECT COUNT(*) FROM message_digests WHERE isRead = 0")
    fun observeUnreadMessageCount(): Flow<Int>

    @Query("SELECT * FROM message_digests WHERE isRead = 0 ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getUnreadMessages(limit: Int = 20): List<MessageDigestEntity>

    @Insert
    suspend fun insertMessage(msg: MessageDigestEntity): Long

    @Query("UPDATE message_digests SET isRead = 1")
    suspend fun markAllMessagesRead()

    @Query("DELETE FROM message_digests WHERE id = :id")
    suspend fun deleteMessage(id: Long)

    @Query("DELETE FROM message_digests")
    suspend fun clearMessages()

    // Life Logs
    @Query("SELECT * FROM life_logs ORDER BY timestampMs DESC LIMIT :limit")
    fun observeLifeLogs(limit: Int = 250): Flow<List<LifeLogEntity>>

    @Query("SELECT * FROM life_logs ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentLifeLogs(limit: Int = 100): List<LifeLogEntity>

    @Insert
    suspend fun insertLifeLog(log: LifeLogEntity): Long

    @Query("DELETE FROM life_logs WHERE id = :id")
    suspend fun deleteLifeLog(id: Long)

    @Query("DELETE FROM life_logs")
    suspend fun clearLifeLogs()

    // Action History
    @Query("SELECT * FROM action_history ORDER BY timestampMs DESC LIMIT :limit")
    fun observeActionHistory(limit: Int = 200): Flow<List<ActionHistoryEntity>>

    @Query("SELECT * FROM action_history ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentActionHistory(limit: Int = 80): List<ActionHistoryEntity>

    @Query("SELECT * FROM action_history ORDER BY timestampMs DESC LIMIT 1")
    suspend fun getLatestActionHistory(): ActionHistoryEntity?

    @Insert
    suspend fun insertActionHistory(item: ActionHistoryEntity): Long

    @Query("DELETE FROM action_history WHERE id = :id")
    suspend fun deleteActionHistory(id: Long)

    @Query("DELETE FROM action_history")
    suspend fun clearActionHistory()

    // Reminders
    @Query("SELECT * FROM reminders ORDER BY done ASC, triggerAtMs ASC")
    fun observeReminders(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE done = 0 ORDER BY triggerAtMs ASC")
    suspend fun getPendingReminders(): List<ReminderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReminder(reminder: ReminderEntity): Long

    @Query("UPDATE reminders SET done = 1 WHERE id = :id")
    suspend fun markReminderDone(id: Long)

    @Query("UPDATE reminders SET nudgeCount = nudgeCount + 1 WHERE id = :id")
    suspend fun incrementReminderNudge(id: Long)

    @Query("DELETE FROM reminders WHERE id = :id")
    suspend fun deleteReminder(id: Long)

    @Query("DELETE FROM reminders")
    suspend fun clearReminders()

    // Skills
    @Query("SELECT * FROM recorded_skills ORDER BY createdAtMs DESC")
    fun observeSkills(): Flow<List<RecordedSkillEntity>>

    @Insert
    suspend fun insertSkill(skill: RecordedSkillEntity): Long

    @Query("DELETE FROM recorded_skills WHERE id = :id")
    suspend fun deleteSkill(id: Long)

    @Query("DELETE FROM recorded_skills")
    suspend fun clearSkills()

    // Nicknames
    @Query("SELECT * FROM nicknames ORDER BY updatedAtMs DESC")
    fun observeNicknames(): Flow<List<NicknameEntity>>

    @Query("SELECT * FROM nicknames")
    suspend fun getAllNicknames(): List<NicknameEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNickname(nickname: NicknameEntity)

    @Query("DELETE FROM nicknames WHERE alias = :alias")
    suspend fun deleteNickname(alias: String)

    @Query("DELETE FROM nicknames")
    suspend fun clearNicknames()
}

// ---- Room v4 Reinforcement Learning Tables (NEVER auto-deleted; manual reset only) ----

@Entity(tableName = "rl_q_table", primaryKeys = ["stateKey", "actionKey"])
data class RlQEntryEntity(
    val stateKey: String,
    val actionKey: String,
    val packageName: String,
    val qValue: Double,
    val visitCount: Int,
    val successCount: Int,
    val lastReward: Double,
    val updatedAtMs: Long,
    val qValueB: Double = 0.0,
    val appVersion: String = "",
    val lastDecayedAtMs: Long = 0L,
    val isWeakPrior: Boolean = false
)

@Entity(tableName = "rl_bandit_arms", primaryKeys = ["contextKey", "armKey"])
data class RlBanditArmEntity(
    val contextKey: String,
    val armKey: String,
    val pullCount: Int,
    val totalReward: Double,
    val updatedAtMs: Long
)

@Entity(tableName = "rl_episodes")
data class RlEpisodeEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val packageName: String,
    val goalIntent: String,
    val steps: Int,
    val totalReward: Double,
    val discountedReturn: Double,
    val avgStepReward: Double,
    val succeeded: Boolean,
    val durationMs: Long,
    val createdAtMs: Long
)

@Entity(
    tableName = "rl_replay",
    indices = [Index(value = ["episodeId", "stepIndex"], unique = true)]
)
data class RlReplayEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val episodeId: String,
    val stepIndex: Int,
    val stateKey: String,
    val packageName: String,
    val screenType: String,
    val actionKey: String,
    val reward: Double,
    val nextStateKey: String,
    val terminal: Boolean,
    val tdError: Double,
    val appVersion: String,
    val goalTemplate: String,
    val subGoal: String,
    val timestampMs: Long
)

@Entity(tableName = "rl_routines", primaryKeys = ["packageName", "goalTemplate"])
data class RlRoutineEntity(
    val packageName: String,
    val goalTemplate: String,
    val stepsJson: String,
    val successCount: Int,
    val failCount: Int,
    val updatedAtMs: Long
)

@Entity(tableName = "rl_snapshots")
data class RlSnapshotEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val label: String,
    val payloadJson: String,
    val createdAtMs: Long,
    val payloadSizeBytes: Int = 0,
    val isCompressed: Boolean = false
)

@Entity(tableName = "rl_world_edges", primaryKeys = ["packageName", "fromScreenType", "actionKey", "toScreenType"])
data class RlWorldEdgeEntity(
    val packageName: String,
    val fromScreenType: String,
    val actionKey: String,
    val toScreenType: String,
    val count: Int,
    val totalReward: Double,
    val updatedAtMs: Long
)

@Entity(tableName = "rl_aggregates", primaryKeys = ["packageName", "dayKey"])
data class RlAggregateEntity(
    val packageName: String,
    val dayKey: String,
    val episodes: Int,
    val successes: Int,
    val totalSteps: Int,
    val totalReturn: Double,
    val updatedAtMs: Long
)

@Entity(tableName = "rl_kv_state")
data class RlKvStateEntity(
    @PrimaryKey val key: String,
    val jsonValue: String,
    val updatedAtMs: Long
)

@Dao
interface RlDao {
    @Query("SELECT * FROM rl_q_table ORDER BY qValue DESC")
    fun observeQEntries(): Flow<List<RlQEntryEntity>>

    @Query("SELECT * FROM rl_q_table")
    suspend fun getAllQEntries(): List<RlQEntryEntity>

    @Query("SELECT * FROM rl_q_table ORDER BY updatedAtMs DESC LIMIT :limit")
    suspend fun getRecentQEntries(limit: Int = 4000): List<RlQEntryEntity>

    @Query("SELECT * FROM rl_q_table ORDER BY visitCount DESC LIMIT :limit")
    suspend fun getTopQEntries(limit: Int = 2000): List<RlQEntryEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQEntry(entry: RlQEntryEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertQEntries(entries: List<RlQEntryEntity>)

    @Query("DELETE FROM rl_q_table WHERE stateKey = :stateKey AND actionKey = :actionKey")
    suspend fun deleteQEntry(stateKey: String, actionKey: String)

    @Query("DELETE FROM rl_q_table WHERE packageName = :pkg")
    suspend fun deleteQEntriesForPackage(pkg: String)

    @Query("SELECT * FROM rl_bandit_arms ORDER BY updatedAtMs DESC")
    fun observeBanditArms(): Flow<List<RlBanditArmEntity>>

    @Query("SELECT * FROM rl_bandit_arms")
    suspend fun getAllBanditArms(): List<RlBanditArmEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBanditArm(arm: RlBanditArmEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertBanditArms(arms: List<RlBanditArmEntity>)

    @Query("DELETE FROM rl_bandit_arms WHERE contextKey LIKE :pkgPrefix || '%'")
    suspend fun deleteBanditArmsForPackage(pkgPrefix: String)

    @Query("SELECT * FROM rl_episodes ORDER BY createdAtMs DESC LIMIT :limit")
    fun observeRecentEpisodes(limit: Int = 50): Flow<List<RlEpisodeEntity>>

    @Query("SELECT * FROM rl_episodes ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getRecentEpisodes(limit: Int = 200): List<RlEpisodeEntity>

    @Query("SELECT * FROM rl_episodes WHERE packageName = :pkg ORDER BY createdAtMs DESC LIMIT :limit")
    suspend fun getEpisodesForPackage(pkg: String, limit: Int = 100): List<RlEpisodeEntity>

    @Insert
    suspend fun insertEpisode(episode: RlEpisodeEntity): Long

    @Query("DELETE FROM rl_episodes WHERE packageName = :pkg")
    suspend fun deleteEpisodesForPackage(pkg: String)

    @Query("SELECT COUNT(*) FROM rl_episodes")
    suspend fun getEpisodeCount(): Int

    @Query("SELECT COUNT(*) FROM rl_episodes WHERE succeeded = 1")
    suspend fun getSuccessfulEpisodeCount(): Int

    @Query("SELECT SUM(steps) FROM rl_episodes WHERE succeeded = 1")
    suspend fun getTotalSuccessfulSteps(): Long?

    @Query("SELECT SUM(discountedReturn) FROM rl_episodes")
    suspend fun getTotalDiscountedReturn(): Double?

    @Query("SELECT * FROM rl_replay ORDER BY timestampMs DESC LIMIT :limit")
    suspend fun getRecentReplay(limit: Int = 800): List<RlReplayEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertReplayBatch(items: List<RlReplayEntity>)

    @Query("DELETE FROM rl_replay WHERE packageName = :pkg")
    suspend fun deleteReplayForPackage(pkg: String)

    @Query("DELETE FROM rl_replay")
    suspend fun clearReplay()

    @Query("SELECT * FROM rl_routines ORDER BY updatedAtMs DESC")
    suspend fun getAllRoutines(): List<RlRoutineEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoutine(entity: RlRoutineEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertRoutines(entities: List<RlRoutineEntity>)

    @Query("DELETE FROM rl_routines WHERE packageName = :pkg")
    suspend fun deleteRoutinesForPackage(pkg: String)

    @Query("DELETE FROM rl_routines")
    suspend fun clearRoutines()

    @Query("SELECT * FROM rl_snapshots ORDER BY createdAtMs DESC")
    suspend fun getAllSnapshots(): List<RlSnapshotEntity>

    @Query("SELECT * FROM rl_snapshots ORDER BY createdAtMs DESC")
    fun observeSnapshots(): Flow<List<RlSnapshotEntity>>

    @Insert
    suspend fun insertSnapshot(snapshot: RlSnapshotEntity): Long

    @Query("DELETE FROM rl_snapshots WHERE id NOT IN (SELECT id FROM rl_snapshots ORDER BY createdAtMs DESC LIMIT :keep)")
    suspend fun pruneSnapshotsKeepLast(keep: Int = 5)

    @Query("DELETE FROM rl_snapshots")
    suspend fun clearSnapshots()

    @Query("SELECT * FROM rl_world_edges")
    suspend fun getAllWorldEdges(): List<RlWorldEdgeEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertWorldEdges(edges: List<RlWorldEdgeEntity>)

    @Query("DELETE FROM rl_world_edges WHERE packageName = :pkg")
    suspend fun deleteWorldEdgesForPackage(pkg: String)

    @Query("DELETE FROM rl_world_edges")
    suspend fun clearWorldEdges()

    @Query("SELECT * FROM rl_aggregates ORDER BY dayKey DESC")
    suspend fun getAllAggregates(): List<RlAggregateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAggregate(agg: RlAggregateEntity)

    @Query("DELETE FROM rl_aggregates WHERE packageName = :pkg")
    suspend fun deleteAggregatesForPackage(pkg: String)

    @Query("DELETE FROM rl_aggregates")
    suspend fun clearAggregates()

    @Query("SELECT * FROM rl_kv_state WHERE `key` = :key")
    suspend fun getKvState(key: String): RlKvStateEntity?

    @Query("SELECT * FROM rl_kv_state")
    suspend fun getAllKvStates(): List<RlKvStateEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertKvState(entity: RlKvStateEntity)

    @Query("DELETE FROM rl_kv_state")
    suspend fun clearKvState()

    @Query("DELETE FROM rl_q_table")
    suspend fun clearQTable()

    @Query("DELETE FROM rl_bandit_arms")
    suspend fun clearBanditArms()

    @Query("DELETE FROM rl_episodes")
    suspend fun clearEpisodes()

    @Transaction
    suspend fun clearPackageRlData(pkg: String) {
        deleteQEntriesForPackage(pkg)
        deleteBanditArmsForPackage("$pkg|")
        deleteEpisodesForPackage(pkg)
        deleteReplayForPackage(pkg)
        deleteRoutinesForPackage(pkg)
        deleteWorldEdgesForPackage(pkg)
        deleteAggregatesForPackage(pkg)
    }

    @Transaction
    suspend fun clearAllRlData() {
        clearQTable()
        clearBanditArms()
        clearEpisodes()
        clearReplay()
        clearRoutines()
        clearWorldEdges()
        clearAggregates()
        clearKvState()
        clearSnapshots()
    }

    /**
     * R7: Atomically replaces Q-table, bandit arms, routines, and world edges from a snapshot.
     */
    @Transaction
    suspend fun replacePolicyTables(
        qEntries: List<RlQEntryEntity>,
        banditArms: List<RlBanditArmEntity>,
        routines: List<RlRoutineEntity>,
        worldEdges: List<RlWorldEdgeEntity>
    ) {
        clearQTable()
        clearBanditArms()
        clearRoutines()
        clearWorldEdges()
        if (qEntries.isNotEmpty()) upsertQEntries(qEntries)
        if (banditArms.isNotEmpty()) upsertBanditArms(banditArms)
        if (routines.isNotEmpty()) upsertRoutines(routines)
        if (worldEdges.isNotEmpty()) upsertWorldEdges(worldEdges)
    }
}

@Database(
    entities = [
        MemoryTurnEntity::class,
        MemoryFactEntity::class,
        MemorySummaryEntity::class,
        SavedPlanEntity::class,
        ActionLogEntity::class,
        AppLessonEntity::class,
        AppMapEntity::class,
        TranscriptEntity::class,
        ResearchEntity::class,
        CatalogItemEntity::class,
        MessageDigestEntity::class,
        LifeLogEntity::class,
        ActionHistoryEntity::class,
        ReminderEntity::class,
        RecordedSkillEntity::class,
        NicknameEntity::class,
        RlQEntryEntity::class,
        RlBanditArmEntity::class,
        RlEpisodeEntity::class,
        RlReplayEntity::class,
        RlRoutineEntity::class,
        RlSnapshotEntity::class,
        RlWorldEdgeEntity::class,
        RlAggregateEntity::class,
        RlKvStateEntity::class
    ],
    version = 6,
    exportSchema = false
)
abstract class VayuDatabase : RoomDatabase() {
    abstract fun memoryDao(): MemoryDao
    abstract fun actionLogDao(): ActionLogDao
    abstract fun permanentVaultDao(): PermanentVaultDao
    abstract fun rlDao(): RlDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `app_lessons` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `lessonText` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `app_maps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `appName` TEXT NOT NULL,
                        `versionName` TEXT NOT NULL,
                        `versionCode` INTEGER NOT NULL,
                        `screenName` TEXT NOT NULL,
                        `elementsJson` TEXT NOT NULL,
                        `backMethod` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `transcripts` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `dayKey` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `speaker` TEXT NOT NULL,
                        `text` TEXT NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `research_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `query` TEXT NOT NULL,
                        `summary` TEXT NOT NULL,
                        `sourceUrl` TEXT NOT NULL,
                        `thumbnailUrl` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `catalog_items` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `source` TEXT NOT NULL,
                        `sourceUrl` TEXT NOT NULL,
                        `tag` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `message_digests` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `sender` TEXT NOT NULL,
                        `body` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `isRead` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `life_logs` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `eventType` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        `details` TEXT NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `action_history` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `timestampMs` INTEGER NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `actionName` TEXT NOT NULL,
                        `targetLabel` TEXT NOT NULL,
                        `result` TEXT NOT NULL,
                        `undoHint` TEXT NOT NULL,
                        `succeeded` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `reminders` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `title` TEXT NOT NULL,
                        `triggerAtMs` INTEGER NOT NULL,
                        `nudgeCount` INTEGER NOT NULL,
                        `done` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `recorded_skills` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `name` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `stepsJson` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `nicknames` (
                        `alias` TEXT NOT NULL,
                        `realName` TEXT NOT NULL,
                        `contextHint` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`alias`)
                    )"""
                )
            }
        }

        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_q_table` (
                        `stateKey` TEXT NOT NULL,
                        `actionKey` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `qValue` REAL NOT NULL,
                        `visitCount` INTEGER NOT NULL,
                        `successCount` INTEGER NOT NULL,
                        `lastReward` REAL NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`stateKey`, `actionKey`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_bandit_arms` (
                        `contextKey` TEXT NOT NULL,
                        `armKey` TEXT NOT NULL,
                        `pullCount` INTEGER NOT NULL,
                        `totalReward` REAL NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`contextKey`, `armKey`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_episodes` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `goalIntent` TEXT NOT NULL,
                        `steps` INTEGER NOT NULL,
                        `totalReward` REAL NOT NULL,
                        `discountedReturn` REAL NOT NULL,
                        `avgStepReward` REAL NOT NULL,
                        `succeeded` INTEGER NOT NULL,
                        `durationMs` INTEGER NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
            }
        }

        val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `rl_q_table` ADD COLUMN `qValueB` REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE `rl_q_table` ADD COLUMN `appVersion` TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE `rl_q_table` ADD COLUMN `lastDecayedAtMs` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `rl_q_table` ADD COLUMN `isWeakPrior` INTEGER NOT NULL DEFAULT 0")
                // Initialize qValueB to existing qValue so Double Q preserves prior learned values.
                db.execSQL("UPDATE `rl_q_table` SET `qValueB` = `qValue`")

                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_replay` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `episodeId` TEXT NOT NULL,
                        `stepIndex` INTEGER NOT NULL,
                        `stateKey` TEXT NOT NULL,
                        `packageName` TEXT NOT NULL,
                        `screenType` TEXT NOT NULL,
                        `actionKey` TEXT NOT NULL,
                        `reward` REAL NOT NULL,
                        `nextStateKey` TEXT NOT NULL,
                        `terminal` INTEGER NOT NULL,
                        `tdError` REAL NOT NULL,
                        `appVersion` TEXT NOT NULL,
                        `goalTemplate` TEXT NOT NULL,
                        `subGoal` TEXT NOT NULL,
                        `timestampMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_routines` (
                        `packageName` TEXT NOT NULL,
                        `goalTemplate` TEXT NOT NULL,
                        `stepsJson` TEXT NOT NULL,
                        `successCount` INTEGER NOT NULL,
                        `failCount` INTEGER NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`, `goalTemplate`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_snapshots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `label` TEXT NOT NULL,
                        `payloadJson` TEXT NOT NULL,
                        `createdAtMs` INTEGER NOT NULL
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_world_edges` (
                        `packageName` TEXT NOT NULL,
                        `fromScreenType` TEXT NOT NULL,
                        `actionKey` TEXT NOT NULL,
                        `toScreenType` TEXT NOT NULL,
                        `count` INTEGER NOT NULL,
                        `totalReward` REAL NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`, `fromScreenType`, `actionKey`, `toScreenType`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_aggregates` (
                        `packageName` TEXT NOT NULL,
                        `dayKey` TEXT NOT NULL,
                        `episodes` INTEGER NOT NULL,
                        `successes` INTEGER NOT NULL,
                        `totalSteps` INTEGER NOT NULL,
                        `totalReturn` REAL NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`packageName`, `dayKey`)
                    )"""
                )
                db.execSQL(
                    """CREATE TABLE IF NOT EXISTS `rl_kv_state` (
                        `key` TEXT NOT NULL,
                        `jsonValue` TEXT NOT NULL,
                        `updatedAtMs` INTEGER NOT NULL,
                        PRIMARY KEY(`key`)
                    )"""
                )
            }
        }

        val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Remove duplicate (episodeId, stepIndex) replay rows before creating unique index (keeps newest row).
                db.execSQL(
                    """DELETE FROM `rl_replay` WHERE `id` NOT IN (
                        SELECT MAX(`id`) FROM `rl_replay` GROUP BY `episodeId`, `stepIndex`
                    )"""
                )
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_rl_replay_episodeId_stepIndex` ON `rl_replay` (`episodeId`, `stepIndex`)"
                )
            }
        }

        val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `rl_snapshots` ADD COLUMN `payloadSizeBytes` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE `rl_snapshots` ADD COLUMN `isCompressed` INTEGER NOT NULL DEFAULT 0")
            }
        }
    }
}
