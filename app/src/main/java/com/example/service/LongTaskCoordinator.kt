package com.example.service

import android.content.Context
import com.example.terminal.TermuxExecutor
import com.example.tools.LoopAndDuplicateDetector
import com.example.tools.PlanStepRecord
import com.example.tools.PlanStepStatus
import com.example.tools.ScreenAwakeWatchdog
import com.example.tools.TaskCheckpoint
import java.io.File
import java.util.UUID

/**
 * Coordinates long-task checkpoint persistence (surviving crashes/restarts/stops),
 * unified loop/duplicate detection, keep-screen-awake WakeLock watchdog, and
 * cancelling in-flight shell/build-loop jobs on Stop.
 */
class LongTaskCoordinator(private val context: Context) {
    private val checkpointFile = File(context.filesDir, "vayu_task_checkpoint.json")
    val loopDetector = LoopAndDuplicateDetector()
    val awakeWatchdog = ScreenAwakeWatchdog(context)

    @Volatile var activeCheckpoint: TaskCheckpoint? = null
        private set

    @Volatile var cancelRequested: Boolean = false
        private set

    fun startNewTask(goal: String, steps: List<PlanStepRecord>): TaskCheckpoint {
        cancelRequested = false
        loopDetector.clear()
        val cp = TaskCheckpoint(
            taskId = UUID.randomUUID().toString().take(8),
            goal = goal,
            currentStepIndex = 0,
            steps = steps
        )
        saveCheckpoint(cp)
        awakeWatchdog.acquire(10 * 60_000L)
        return cp
    }

    fun updateStep(index: Int, status: PlanStepStatus, incrementRetry: Boolean = false): TaskCheckpoint? {
        val cur = activeCheckpoint ?: loadCheckpoint() ?: return null
        val updatedSteps = cur.steps.map { s ->
            if (s.index == index) {
                s.copy(
                    status = status,
                    retries = if (incrementRetry) s.retries + 1 else s.retries
                )
            } else s
        }
        val nextIdx = if (status == PlanStepStatus.VERIFIED || status == PlanStepStatus.SKIPPED) {
            (index + 1).coerceAtMost(updatedSteps.lastIndex.coerceAtLeast(0))
        } else {
            index.coerceIn(0, updatedSteps.lastIndex.coerceAtLeast(0))
        }
        val next = cur.copy(
            currentStepIndex = nextIdx,
            steps = updatedSteps,
            updatedAtMs = System.currentTimeMillis()
        )
        saveCheckpoint(next)
        return next
    }

    fun saveCheckpoint(cp: TaskCheckpoint) {
        activeCheckpoint = cp
        runCatching {
            checkpointFile.parentFile?.mkdirs()
            checkpointFile.writeText(cp.toJson(), Charsets.UTF_8)
        }
    }

    fun loadCheckpoint(): TaskCheckpoint? {
        val inMem = activeCheckpoint
        if (inMem != null) return inMem
        if (!checkpointFile.exists()) return null
        return runCatching {
            TaskCheckpoint.fromJson(checkpointFile.readText(Charsets.UTF_8))
        }.getOrNull()?.also { activeCheckpoint = it }
    }

    fun hasUnfinishedCheckpoint(): Boolean {
        val cp = loadCheckpoint() ?: return false
        return cp.steps.any { it.status == PlanStepStatus.PENDING || it.status == PlanStepStatus.RUNNING }
    }

    fun clearCheckpoint() {
        activeCheckpoint = null
        runCatching { checkpointFile.delete() }
        awakeWatchdog.release()
    }

    fun finishTask() {
        awakeWatchdog.release()
        loopDetector.clear()
        val cp = activeCheckpoint
        if (cp != null && cp.steps.all { it.status == PlanStepStatus.VERIFIED || it.status == PlanStepStatus.SKIPPED }) {
            clearCheckpoint()
        }
    }

    fun requestStopAll() {
        cancelRequested = true
        TermuxExecutor.cancelAllPending("Stopped by user")
        awakeWatchdog.release()
    }

    fun resetStopFlag() {
        cancelRequested = false
    }

    fun statusSummary(): String {
        val cp = loadCheckpoint() ?: return "No saved task checkpoint."
        val done = cp.steps.count { it.status == PlanStepStatus.VERIFIED }
        return "Checkpoint ${cp.taskId}: '${cp.goal}' ($done/${cp.steps.size} verified, step=${cp.currentStepIndex + 1})"
    }
}
