package com.example.keys

import java.util.Calendar
import java.util.TimeZone

enum class ProviderType(val label: String, val defaultBaseUrl: String) {
    GEMINI("Gemini", "https://generativelanguage.googleapis.com"),
    OPENAI_COMPATIBLE("OpenAI-Compatible", "https://openrouter.ai/api/v1"),
    OLLAMA("Ollama (Local)", "http://127.0.0.1:11434")
}

enum class ModelTier {
    FAST,
    STRONG,
    LIVE
}

enum class KeyRole(val label: String) {
    AUTO("Auto"),
    VOICE("Voice"),
    VISION("Vision"),
    RESEARCH("Research")
}

enum class KeyHealth(val label: String) {
    HEALTHY("Healthy"),
    COOLING_RPM("Cooldown (1m)"),
    COOLING_DAILY("Out for today"),
    MODEL_UNAVAILABLE("Model unavailable"),
    ERROR("Auth/Error"),
    UNTESTED("Untested")
}

data class ModelQueueItem(
    val modelId: String,
    val isVision: Boolean = true,
    val tier: ModelTier = ModelTier.FAST,
    val dailyLimitEstimate: Int = 500
)

data class ApiKeyEntry(
    val id: String,
    val provider: ProviderType,
    val apiKey: String,
    val projectLabel: String,
    val baseUrl: String = provider.defaultBaseUrl,
    val priority: Int = 0,
    val models: List<ModelQueueItem> = defaultModelsFor(provider),
    val enabled: Boolean = true,
    val lastTestOk: Boolean? = null,
    val lastTestMessage: String = "",
    val lastDiscoveredModelsMs: Long = 0L,
    val liveApiVersion: String = "v1beta",
    val role: KeyRole = KeyRole.AUTO
) {
    fun maskedKey(): String {
        if (provider == ProviderType.OLLAMA && apiKey.isBlank()) return "local"
        if (apiKey.length <= 8) return "••••"
        return "${apiKey.take(4)}••••${apiKey.takeLast(4)}"
    }

    companion object {
        fun isBlockedGemini20(modelId: String): Boolean {
            val l = modelId.lowercase().trim()
            return l.contains("gemini-2.0") ||
                l.contains("gemini2.0") ||
                l.contains("2.0-flash") ||
                l.contains("2.0-pro") ||
                l.contains("2.0-live")
        }

        fun isGemini3OrModernLive(modelId: String): Boolean {
            val l = modelId.lowercase().trim()
            return l.contains("gemini-3") ||
                l.contains("3.0") ||
                l.contains("3.1") ||
                l.startsWith("gemini-live-") ||
                l.startsWith("gemini-4")
        }

        fun defaultModelsFor(provider: ProviderType): List<ModelQueueItem> = when (provider) {
            ProviderType.GEMINI -> listOf(
                ModelQueueItem("gemini-3-flash-preview", isVision = true, tier = ModelTier.FAST, dailyLimitEstimate = 1000),
                ModelQueueItem("gemini-3.1-pro-preview", isVision = true, tier = ModelTier.STRONG, dailyLimitEstimate = 250),
                ModelQueueItem("gemini-live-duplex-1", isVision = true, tier = ModelTier.LIVE, dailyLimitEstimate = 100),
                ModelQueueItem("gemini-live-1", isVision = true, tier = ModelTier.LIVE, dailyLimitEstimate = 100)
            )
            ProviderType.OPENAI_COMPATIBLE -> listOf(
                ModelQueueItem("google/gemini-3-flash-preview", isVision = true, tier = ModelTier.FAST, dailyLimitEstimate = 200),
                ModelQueueItem("meta-llama/llama-3.2-11b-vision-instruct:free", isVision = true, tier = ModelTier.STRONG, dailyLimitEstimate = 100)
            )
            ProviderType.OLLAMA -> listOf(
                ModelQueueItem("llava:7b", isVision = true, tier = ModelTier.FAST, dailyLimitEstimate = 10000),
                ModelQueueItem("qwen2.5:7b", isVision = false, tier = ModelTier.STRONG, dailyLimitEstimate = 10000)
            )
        }
    }
}

data class KeyModelUsage(
    val usedToday: Int = 0,
    val dayBucketPacific: String = "",
    val cooldownUntilMs: Long = 0L,
    val isDailyExhausted: Boolean = false,
    val isModelUnavailable: Boolean = false,
    val failureCount: Int = 0,
    val lastError: String = "",
    val lastHealthCheckMs: Long = 0L
)

data class KeyCandidate(
    val entry: ApiKeyEntry,
    val model: ModelQueueItem
) {
    val quotaScopeKey: String
        get() = "${entry.provider.name}|${entry.projectLabel.ifBlank { entry.id }.lowercase()}|${entry.role.name}|${model.modelId}"
}

data class KeyUsageSnapshot(
    val entryId: String,
    val modelId: String,
    val usedToday: Int,
    val remainingEstimate: Int,
    val health: KeyHealth,
    val cooldownSecondsLeft: Int,
    val lastError: String,
    val isNearLimit: Boolean = false,
    val resetTimeFormatted: String = ""
)

data class KeyAddResult(
    val added: Int,
    val skippedDuplicates: Int,
    val saveError: String? = null
)

data class RolePoolSummary(
    val voiceReady: Int,
    val visionReady: Int,
    val researchReady: Int,
    val autoReady: Int,
    val warnings: List<String> = emptyList()
)

data class WarmStandbyCandidate(
    val role: KeyRole,
    val candidate: KeyCandidate,
    val checkedAtMs: Long
)

data class ParsedBulkKey(
    val provider: ProviderType,
    val projectLabel: String,
    val apiKey: String,
    val baseUrl: String,
    val customModel: String = ""
)

object PacificTimeUtil {
    private val pacificZone: TimeZone = TimeZone.getTimeZone("America/Los_Angeles")

    fun todayBucket(nowMs: Long = System.currentTimeMillis()): String {
        val cal = Calendar.getInstance(pacificZone)
        cal.timeInMillis = nowMs
        val y = cal.get(Calendar.YEAR)
        val m = cal.get(Calendar.MONTH) + 1
        val d = cal.get(Calendar.DAY_OF_MONTH)
        return "%04d-%02d-%02d".format(y, m, d)
    }

    fun nextMidnightPacificMs(nowMs: Long = System.currentTimeMillis()): Long {
        val cal = Calendar.getInstance(pacificZone)
        cal.timeInMillis = nowMs
        cal.add(Calendar.DAY_OF_MONTH, 1)
        cal.set(Calendar.HOUR_OF_DAY, 0)
        cal.set(Calendar.MINUTE, 1)
        cal.set(Calendar.SECOND, 0)
        cal.set(Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }
}

object KeyParser {

    fun detectProvider(keyOrUrl: String): ProviderType {
        val s = keyOrUrl.trim()
        return when {
            s.startsWith("http://", ignoreCase = true) ||
                s.startsWith("https://", ignoreCase = true) -> ProviderType.OLLAMA
            s.startsWith("AIza") -> ProviderType.GEMINI
            s.startsWith("sk-or-") || s.startsWith("sk-") || s.startsWith("gsk_") -> ProviderType.OPENAI_COMPATIBLE
            else -> ProviderType.GEMINI
        }
    }

    /**
     * Parses lines formatted as:
     *   - key
     *   - provider, key
     *   - provider, project label, key
     *   - provider, project label, key, model
     * Supports comma or pipe separators and ignores comments/blank lines.
     */
    fun parseBulkText(rawText: String, defaultProjectPrefix: String = "proj"): List<ParsedBulkKey> {
        val results = mutableListOf<ParsedBulkKey>()
        var autoIndex = 1
        rawText.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .forEach { line ->
                val parts = line.split(Regex("[,|]")).map { it.trim() }.filter { it.isNotEmpty() }
                when (parts.size) {
                    1 -> {
                        val token = parts[0]
                        val provider = detectProvider(token)
                        val isUrl = provider == ProviderType.OLLAMA
                        results.add(
                            ParsedBulkKey(
                                provider = provider,
                                projectLabel = "${defaultProjectPrefix}-${autoIndex++}",
                                apiKey = if (isUrl) "" else token,
                                baseUrl = if (isUrl) token.trimEnd('/') else provider.defaultBaseUrl
                            )
                        )
                    }
                    2 -> {
                        val provider = parseProviderName(parts[0]) ?: detectProvider(parts[1])
                        val token = parts[1]
                        val isUrl = provider == ProviderType.OLLAMA && token.startsWith("http", ignoreCase = true)
                        val project = if (parseProviderName(parts[0]) == null) parts[0] else "${defaultProjectPrefix}-${autoIndex++}"
                        results.add(
                            ParsedBulkKey(
                                provider = provider,
                                projectLabel = project,
                                apiKey = if (isUrl) "" else token,
                                baseUrl = if (isUrl) token.trimEnd('/') else provider.defaultBaseUrl
                            )
                        )
                    }
                    else -> {
                        val provider = parseProviderName(parts[0]) ?: detectProvider(parts[2])
                        val project = parts[1].ifBlank { "${defaultProjectPrefix}-${autoIndex++}" }
                        val token = parts[2]
                        val model = parts.getOrNull(3).orEmpty()
                        val isUrl = provider == ProviderType.OLLAMA && token.startsWith("http", ignoreCase = true)
                        results.add(
                            ParsedBulkKey(
                                provider = provider,
                                projectLabel = project,
                                apiKey = if (isUrl) "" else token,
                                baseUrl = if (isUrl) token.trimEnd('/') else provider.defaultBaseUrl,
                                customModel = model
                            )
                        )
                    }
                }
            }
        return results
    }

    private fun parseProviderName(raw: String): ProviderType? {
        val lower = raw.lowercase()
        return when {
            lower.contains("gemini") || lower.contains("google") -> ProviderType.GEMINI
            lower.contains("ollama") || lower.contains("local") -> ProviderType.OLLAMA
            lower.contains("openrouter") || lower.contains("openai") || lower.contains("groq") ||
                lower.contains("compat") -> ProviderType.OPENAI_COMPATIBLE
            else -> null
        }
    }
}
