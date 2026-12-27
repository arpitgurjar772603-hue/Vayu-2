package com.example.ai

import android.util.Base64
import com.example.core.PiiSanitizer
import com.example.keys.ApiKeyEntry
import com.example.keys.ErrorKind
import com.example.keys.KeyCandidate
import com.example.keys.KeyManager
import com.example.keys.ModelQueueItem
import com.example.keys.ModelTier
import com.example.keys.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

data class ModelRequestPayload(
    val systemPrompt: String,
    val userPrompt: String,
    val imagesJpeg: List<ByteArray> = emptyList(),
    val maxOutputTokens: Int = 320,
    val jsonMode: Boolean = true
)

sealed class ModelCallResult {
    data class Success(
        val text: String,
        val candidate: KeyCandidate,
        val latencyMs: Long,
        val tokensUsed: Int = 0
    ) : ModelCallResult()
    data class Error(
        val kind: ErrorKind,
        val code: Int,
        val message: String,
        val modelId: String,
        val throwable: Throwable? = null
    ) : ModelCallResult()
}

data class DiscoveryResult(
    val ok: Boolean,
    val models: List<ModelQueueItem> = emptyList(),
    val liveApiVersion: String = "v1beta",
    val httpCode: Int = 200,
    val message: String = ""
)

class ModelClient(
    private val keyManager: KeyManager
) {
    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectionPool(ConnectionPool(6, 5, TimeUnit.MINUTES))
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(28, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    suspend fun generate(
        candidate: KeyCandidate,
        payload: ModelRequestPayload
    ): ModelCallResult = withContext(Dispatchers.IO) {
        val start = System.currentTimeMillis()
        keyManager.recordRequestAttempt(candidate)
        try {
            val result = when (candidate.entry.provider) {
                ProviderType.GEMINI -> callGemini(candidate, payload, start)
                ProviderType.OPENAI_COMPATIBLE -> callOpenAiCompatible(candidate, payload, start)
                ProviderType.OLLAMA -> callOllama(candidate, payload, start)
            }
            when (result) {
                is ModelCallResult.Success -> keyManager.recordSuccess(candidate)
                is ModelCallResult.Error -> {
                    keyManager.applyErrorCooldown(candidate, result.kind, result.message)
                }
            }
            result
        } catch (e: IOException) {
            val kind = keyManager.classifyError(throwable = e)
            val err = ModelCallResult.Error(
                kind = kind,
                code = -1,
                message = sanitizeError(e.message ?: "Network error"),
                modelId = candidate.model.modelId,
                throwable = e
            )
            keyManager.applyErrorCooldown(candidate, kind, err.message)
            err
        } catch (e: Exception) {
            val kind = keyManager.classifyError(throwable = e)
            val err = ModelCallResult.Error(
                kind = kind,
                code = -2,
                message = sanitizeError(e.message ?: "Unexpected error"),
                modelId = candidate.model.modelId,
                throwable = e
            )
            keyManager.applyErrorCooldown(candidate, kind, err.message)
            err
        }
    }

    /**
     * Streams text chunks from Gemini `:streamGenerateContent?alt=sse` (or falls back to
     * non-streaming `generate()` for OpenAI-compatible/Ollama providers). Calls [onChunk]
     * incrementally as text arrives so the planner can emit step lines concurrently.
     */
    suspend fun generateStream(
        candidate: KeyCandidate,
        payload: ModelRequestPayload,
        onChunk: suspend (String) -> Unit
    ): ModelCallResult = withContext(Dispatchers.IO) {
        if (candidate.entry.provider != ProviderType.GEMINI) {
            val res = generate(candidate, payload)
            if (res is ModelCallResult.Success) onChunk(res.text)
            return@withContext res
        }

        val start = System.currentTimeMillis()
        keyManager.recordRequestAttempt(candidate)
        val base = candidate.entry.baseUrl.trimEnd('/')
        val modelPath = candidate.model.modelId.removePrefix("models/")
        val url = "$base/v1beta/models/$modelPath:streamGenerateContent?alt=sse"

        val parts = JSONArray().put(JSONObject().put("text", payload.userPrompt))
        if (candidate.model.isVision) {
            payload.imagesJpeg.forEach { jpeg ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject().put("mimeType", "image/jpeg").put("data", b64)
                    )
                )
            }
        }
        val genConfig = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", payload.maxOutputTokens)
        if (payload.jsonMode) {
            genConfig.put("responseMimeType", "application/json")
        }
        val bodyJson = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", payload.systemPrompt)))
            )
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", genConfig)

        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", candidate.entry.apiKey)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        try {
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    val raw = resp.body?.string().orEmpty()
                    val safeMsg = extractErrorMessage(raw)
                    val kind = keyManager.classifyError(httpCode = resp.code, body = raw)
                    val err = ModelCallResult.Error(kind, resp.code, safeMsg, candidate.model.modelId)
                    keyManager.applyErrorCooldown(candidate, kind, err.message)
                    return@withContext err
                }
                val source = resp.body?.source()
                    ?: return@withContext ModelCallResult.Error(
                        ErrorKind.ServerOverloaded, resp.code, "Empty stream body", candidate.model.modelId
                    )
                val accumulated = StringBuilder()
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    if (!line.startsWith("data:")) continue
                    val data = line.removePrefix("data:").trim()
                    if (data.isBlank() || data == "[DONE]") continue
                    val chunkText = runCatching {
                        JSONObject(data)
                            .optJSONArray("candidates")
                            ?.optJSONObject(0)
                            ?.optJSONObject("content")
                            ?.optJSONArray("parts")
                            ?.optJSONObject(0)
                            ?.optString("text")
                            .orEmpty()
                    }.getOrDefault("")
                    if (chunkText.isNotEmpty()) {
                        accumulated.append(chunkText)
                        onChunk(chunkText)
                    }
                }
                val full = accumulated.toString()
                if (full.isBlank()) {
                    val err = ModelCallResult.Error(
                        ErrorKind.ServerOverloaded, resp.code, "Empty streamed reply", candidate.model.modelId
                    )
                    keyManager.applyErrorCooldown(candidate, err.kind, err.message)
                    return@withContext err
                }
                keyManager.recordSuccess(candidate)
                ModelCallResult.Success(full, candidate, System.currentTimeMillis() - start)
            }
        } catch (e: IOException) {
            val kind = keyManager.classifyError(throwable = e)
            val err = ModelCallResult.Error(kind, -1, sanitizeError(e.message ?: "Stream network error"), candidate.model.modelId, e)
            keyManager.applyErrorCooldown(candidate, kind, err.message)
            err
        } catch (e: Exception) {
            val kind = keyManager.classifyError(throwable = e)
            val err = ModelCallResult.Error(kind, -2, sanitizeError(e.message ?: "Stream error"), candidate.model.modelId, e)
            keyManager.applyErrorCooldown(candidate, kind, err.message)
            err
        }
    }

    /**
     * Calls Gemini image generation/editing endpoint (Nano Banana: gemini-2.5-flash-image)
     * with the captured screenshot JPEG bytes and returns edited image bytes if supported.
     */
    suspend fun editScreenshotWithImageModel(
        entry: ApiKeyEntry,
        imageJpeg: ByteArray,
        prompt: String = "Cleanly enhance clarity, boost readability, and softly highlight main interactive buttons."
    ): Pair<ByteArray?, String> = withContext(Dispatchers.IO) {
        if (entry.provider != ProviderType.GEMINI || entry.apiKey.isBlank()) {
            return@withContext null to "A Gemini API key is required for image editing"
        }
        val base = entry.baseUrl.trimEnd('/')
        val url = "$base/v1beta/models/gemini-2.5-flash-image:generateContent"
        val b64 = Base64.encodeToString(imageJpeg, Base64.NO_WRAP)
        val parts = JSONArray()
            .put(JSONObject().put("text", prompt))
            .put(
                JSONObject().put(
                    "inlineData",
                    JSONObject().put("mimeType", "image/jpeg").put("data", b64)
                )
            )
        val bodyJson = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseModalities", JSONArray().put("IMAGE").put("TEXT")))

        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", entry.apiKey)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@withContext null to "Image edit HTTP ${resp.code}: ${extractErrorMessage(raw).take(100)}"
                }
                val respParts = JSONObject(raw)
                    .optJSONArray("candidates")
                    ?.optJSONObject(0)
                    ?.optJSONObject("content")
                    ?.optJSONArray("parts")
                if (respParts != null) {
                    for (i in 0 until respParts.length()) {
                        val inline = respParts.optJSONObject(i)?.optJSONObject("inlineData") ?: continue
                        val imgB64 = inline.optString("data", "")
                        if (imgB64.isNotBlank()) {
                            return@withContext Base64.decode(imgB64, Base64.DEFAULT) to "Edited screenshot with gemini-2.5-flash-image"
                        }
                    }
                }
                null to "Image model did not return an edited image"
            }
        }.getOrElse { e ->
            null to "Image edit failed: ${sanitizeError(e.message ?: "network error")}"
        }
    }

    /**
     * Queries the Gemini models list endpoint using the x-goog-api-key header
     * (never appending the key to logged URLs) and extracts available
     * generateContent and bidiGenerateContent (Live) models.
     */
    suspend fun discoverGeminiModels(entry: ApiKeyEntry): DiscoveryResult = withContext(Dispatchers.IO) {
        val base = entry.baseUrl.trimEnd('/')
        if (entry.apiKey.isBlank()) {
            return@withContext DiscoveryResult(false, httpCode = 400, message = "API key is empty")
        }
        val versions = listOf("v1beta", "v1alpha")
        val mergedById = linkedMapOf<String, ModelQueueItem>()
        var bestLiveVersion = "v1beta"
        var lastErrorCode = 0
        var lastErrorMsg = ""
        var anyOk = false

        for (version in versions) {
            val url = "$base/$version/models?pageSize=200"
            val request = Request.Builder()
                .url(url)
                .header("x-goog-api-key", entry.apiKey)
                .get()
                .build()
            try {
                httpClient.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        lastErrorCode = resp.code
                        lastErrorMsg = extractErrorMessage(raw).ifBlank { "HTTP ${resp.code}" }
                        if (resp.code == 401 || resp.code == 403) {
                            return@withContext DiscoveryResult(
                                ok = false,
                                httpCode = resp.code,
                                message = lastErrorMsg
                            )
                        }
                        return@use
                    }
                    anyOk = true
                    val parsed = parseGeminiModelsJson(raw)
                    val hasLive = parsed.any { it.tier == ModelTier.LIVE }
                    if (hasLive && bestLiveVersion == "v1beta" && version == "v1alpha") {
                        val v1betaHasLive = mergedById.values.any { it.tier == ModelTier.LIVE }
                        if (!v1betaHasLive) bestLiveVersion = "v1alpha"
                    }
                    parsed.forEach { item ->
                        mergedById.putIfAbsent(item.modelId, item)
                    }
                }
            } catch (e: IOException) {
                lastErrorCode = -1
                lastErrorMsg = sanitizeError(e.message ?: "Network error")
            } catch (e: Exception) {
                lastErrorCode = -2
                lastErrorMsg = sanitizeError(e.message ?: "Discovery parse error")
            }
            val hasFast = mergedById.values.any { it.tier == ModelTier.FAST }
            val hasLive = mergedById.values.any { it.tier == ModelTier.LIVE }
            if (anyOk && hasFast && hasLive) break
        }

        if (!anyOk) {
            return@withContext DiscoveryResult(
                ok = false,
                httpCode = lastErrorCode,
                message = lastErrorMsg.ifBlank { "Model discovery failed" }
            )
        }

        val ordered = orderDiscoveredGeminiModels(mergedById.values.toList())
        DiscoveryResult(
            ok = true,
            models = ordered,
            liveApiVersion = bestLiveVersion,
            httpCode = 200,
            message = "Found ${ordered.size} models (${ordered.count { it.tier == ModelTier.LIVE }} Live)"
        )
    }

    suspend fun testKey(entry: ApiKeyEntry): Pair<Boolean, String> = withContext(Dispatchers.IO) {
        var effectiveEntry = entry
        var discoverySummary = ""

        if (entry.provider == ProviderType.GEMINI) {
            val discovery = discoverGeminiModels(entry)
            if (!discovery.ok) {
                return@withContext false to "HTTP ${discovery.httpCode}: ${discovery.message.take(90)}"
            }
            if (discovery.models.isNotEmpty()) {
                keyManager.updateDiscoveredModels(entry.id, discovery.models, discovery.liveApiVersion)
                effectiveEntry = entry.copy(
                    models = discovery.models,
                    liveApiVersion = discovery.liveApiVersion
                )
                discoverySummary = "${discovery.models.size} models"
            }
        }

        val controlModels = effectiveEntry.models
            .filter { it.modelId.isNotBlank() && it.tier != ModelTier.LIVE }
            .ifEmpty { effectiveEntry.models.filter { it.modelId.isNotBlank() } }
        if (controlModels.isEmpty()) {
            return@withContext false to "No supported model available for this key"
        }

        val payload = ModelRequestPayload(
            systemPrompt = "Reply with OK.",
            userPrompt = "Ping",
            imagesJpeg = emptyList(),
            maxOutputTokens = 16,
            jsonMode = false
        )

        var lastUnavailable = ""
        for (model in controlModels.take(4)) {
            val candidate = KeyCandidate(effectiveEntry, model)
            when (val res = generate(candidate, payload)) {
                is ModelCallResult.Success -> {
                    val info = if (discoverySummary.isNotBlank()) {
                        "OK · ${model.modelId} · $discoverySummary (${res.latencyMs}ms)"
                    } else {
                        "OK · ${model.modelId} (${res.latencyMs}ms)"
                    }
                    return@withContext true to info
                }
                is ModelCallResult.Error -> {
                    when (res.kind) {
                        ErrorKind.ModelNotFound, ErrorKind.BadRequest -> {
                            lastUnavailable = "${model.modelId} unavailable (${res.code})"
                            continue
                        }
                        is ErrorKind.RateLimitPerMinute, ErrorKind.DailyQuota -> {
                            return@withContext true to "Key valid, ${res.kind.label}"
                        }
                        else -> {
                            return@withContext false to "HTTP ${res.code}: ${res.message.take(90)}"
                        }
                    }
                }
            }
        }

        false to (lastUnavailable.ifBlank { "No responding model found" })
    }

    private fun callGemini(
        candidate: KeyCandidate,
        payload: ModelRequestPayload,
        startMs: Long
    ): ModelCallResult {
        val base = candidate.entry.baseUrl.trimEnd('/')
        val modelPath = candidate.model.modelId.removePrefix("models/")
        val url = "$base/v1beta/models/$modelPath:generateContent"

        val parts = JSONArray()
        parts.put(JSONObject().put("text", payload.userPrompt))
        if (candidate.model.isVision) {
            payload.imagesJpeg.forEach { jpeg ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                parts.put(
                    JSONObject().put(
                        "inlineData",
                        JSONObject()
                            .put("mimeType", "image/jpeg")
                            .put("data", b64)
                    )
                )
            }
        }

        val genConfig = JSONObject()
            .put("temperature", 0.2)
            .put("maxOutputTokens", payload.maxOutputTokens)
        if (payload.jsonMode) {
            genConfig.put("responseMimeType", "application/json")
        }

        val bodyJson = JSONObject()
            .put(
                "systemInstruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", payload.systemPrompt)))
            )
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", parts)))
            .put("generationConfig", genConfig)

        val request = Request.Builder()
            .url(url)
            .header("x-goog-api-key", candidate.entry.apiKey)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val safeMsg = extractErrorMessage(raw)
                val kind = keyManager.classifyError(httpCode = resp.code, body = raw)
                return ModelCallResult.Error(kind, resp.code, safeMsg, candidate.model.modelId)
            }
            val root = runCatching { JSONObject(raw) }.getOrNull()
                ?: return ModelCallResult.Error(
                    ErrorKind.ServerOverloaded,
                    resp.code,
                    "Unparseable response JSON",
                    candidate.model.modelId
                )

            val blockReason = root.optJSONObject("promptFeedback")?.optString("blockReason", "").orEmpty()
            if (blockReason.isNotBlank()) {
                return ModelCallResult.Error(
                    ErrorKind.ContentBlocked,
                    resp.code,
                    "Content blocked ($blockReason)",
                    candidate.model.modelId
                )
            }

            val firstCandidate = root.optJSONArray("candidates")?.optJSONObject(0)
            val finishReason = firstCandidate?.optString("finishReason", "").orEmpty()
            if (finishReason.equals("SAFETY", ignoreCase = true) ||
                finishReason.equals("RECITATION", ignoreCase = true)
            ) {
                return ModelCallResult.Error(
                    ErrorKind.ContentBlocked,
                    resp.code,
                    "Content blocked ($finishReason)",
                    candidate.model.modelId
                )
            }

            val parsed = firstCandidate
                ?.optJSONObject("content")
                ?.optJSONArray("parts")
                ?.optJSONObject(0)
                ?.optString("text")
                .orEmpty()

            if (parsed.isBlank()) {
                return ModelCallResult.Error(
                    ErrorKind.ServerOverloaded,
                    resp.code,
                    "Empty response from model",
                    candidate.model.modelId
                )
            }
            val totalTokens = root.optJSONObject("usageMetadata")?.optInt("totalTokenCount", 0) ?: 0
            return ModelCallResult.Success(parsed, candidate, System.currentTimeMillis() - startMs, totalTokens)
        }
    }

    private fun callOpenAiCompatible(
        candidate: KeyCandidate,
        payload: ModelRequestPayload,
        startMs: Long
    ): ModelCallResult {
        val base = candidate.entry.baseUrl.trimEnd('/')
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"

        val userContent = if (candidate.model.isVision && payload.imagesJpeg.isNotEmpty()) {
            val arr = JSONArray()
            arr.put(JSONObject().put("type", "text").put("text", payload.userPrompt))
            payload.imagesJpeg.forEach { jpeg ->
                val b64 = Base64.encodeToString(jpeg, Base64.NO_WRAP)
                arr.put(
                    JSONObject()
                        .put("type", "image_url")
                        .put("image_url", JSONObject().put("url", "data:image/jpeg;base64,$b64"))
                )
            }
            arr
        } else {
            payload.userPrompt
        }

        val messages = JSONArray()
            .put(JSONObject().put("role", "system").put("content", payload.systemPrompt))
            .put(JSONObject().put("role", "user").put("content", userContent))

        val bodyJson = JSONObject()
            .put("model", candidate.model.modelId)
            .put("messages", messages)
            .put("max_tokens", payload.maxOutputTokens)
            .put("temperature", 0.2)

        val builder = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
        if (candidate.entry.apiKey.isNotBlank()) {
            builder.header("Authorization", "Bearer ${candidate.entry.apiKey}")
        }

        httpClient.newCall(builder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val safeMsg = extractErrorMessage(raw)
                val kind = keyManager.classifyError(httpCode = resp.code, body = raw)
                return ModelCallResult.Error(kind, resp.code, safeMsg, candidate.model.modelId)
            }
            val text = runCatching {
                JSONObject(raw)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
            }.getOrDefault("")
            if (text.isBlank()) {
                return ModelCallResult.Error(
                    ErrorKind.ServerOverloaded,
                    resp.code,
                    "Empty or unparseable model reply",
                    candidate.model.modelId
                )
            }
            val totalTokens = runCatching {
                JSONObject(raw).optJSONObject("usage")?.optInt("total_tokens", 0) ?: 0
            }.getOrDefault(0)
            return ModelCallResult.Success(text, candidate, System.currentTimeMillis() - startMs, totalTokens)
        }
    }

    private fun callOllama(
        candidate: KeyCandidate,
        payload: ModelRequestPayload,
        startMs: Long
    ): ModelCallResult {
        val base = candidate.entry.baseUrl.trimEnd('/')
        val url = "$base/api/chat"

        val userMsg = JSONObject()
            .put("role", "user")
            .put("content", payload.userPrompt)
        if (candidate.model.isVision && payload.imagesJpeg.isNotEmpty()) {
            val imgs = JSONArray()
            payload.imagesJpeg.forEach { jpeg ->
                imgs.put(Base64.encodeToString(jpeg, Base64.NO_WRAP))
            }
            userMsg.put("images", imgs)
        }

        val bodyJson = JSONObject()
            .put("model", candidate.model.modelId)
            .put("stream", false)
            .put(
                "messages",
                JSONArray()
                    .put(JSONObject().put("role", "system").put("content", payload.systemPrompt))
                    .put(userMsg)
            )
        if (payload.jsonMode) {
            bodyJson.put("format", "json")
        }

        val request = Request.Builder()
            .url(url)
            .post(bodyJson.toString().toRequestBody(jsonMediaType))
            .build()

        httpClient.newCall(request).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val safeMsg = extractErrorMessage(raw)
                val kind = keyManager.classifyError(httpCode = resp.code, body = raw)
                return ModelCallResult.Error(kind, resp.code, safeMsg, candidate.model.modelId)
            }
            val text = runCatching {
                JSONObject(raw)
                    .optJSONObject("message")
                    ?.optString("content")
                    .orEmpty()
            }.getOrDefault("")
            if (text.isBlank()) {
                return ModelCallResult.Error(
                    ErrorKind.ServerOverloaded,
                    resp.code,
                    "Empty or unparseable model reply",
                    candidate.model.modelId
                )
            }
            val totalTokens = runCatching {
                val obj = JSONObject(raw)
                obj.optInt("prompt_eval_count", 0) + obj.optInt("eval_count", 0)
            }.getOrDefault(0)
            return ModelCallResult.Success(text, candidate, System.currentTimeMillis() - startMs, totalTokens)
        }
    }

    companion object {
        fun sanitizeError(raw: String): String = PiiSanitizer.sanitize(raw).take(180)

        fun extractErrorMessage(raw: String): String {
            if (raw.isBlank()) return ""
            val extracted = runCatching {
                val obj = JSONObject(raw)
                val err = obj.optJSONObject("error")
                err?.optString("message")?.takeIf { it.isNotBlank() }
                    ?: obj.optString("message").takeIf { it.isNotBlank() }
                    ?: raw
            }.getOrDefault(raw)
            return sanitizeError(extracted)
        }

        /**
         * Parses Gemini `GET /v1beta/models` response JSON into prioritized ModelQueueItems.
         * Separates `generateContent` models (FAST / STRONG) and `bidiGenerateContent` models (LIVE).
         */
        fun parseGeminiModelsJson(raw: String): List<ModelQueueItem> {
            val result = mutableListOf<ModelQueueItem>()
            val arr = runCatching { JSONObject(raw).optJSONArray("models") }.getOrNull() ?: return emptyList()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val fullName = obj.optString("name")
                val id = fullName.removePrefix("models/").trim()
                if (id.isBlank()) continue
                if (ApiKeyEntry.isBlockedGemini20(id)) continue
                val lower = id.lowercase()
                if (lower.contains("embedding") ||
                    lower.contains("imagen") ||
                    lower.contains("veo") ||
                    lower.contains("aqa") ||
                    lower.contains("-tts")
                ) {
                    continue
                }

                val methodsArr = obj.optJSONArray("supportedGenerationMethods") ?: continue
                val methods = mutableSetOf<String>()
                for (m in 0 until methodsArr.length()) {
                    methods.add(methodsArr.optString(m))
                }

                if ("bidiGenerateContent" in methods) {
                    result.add(
                        ModelQueueItem(
                            modelId = id,
                            isVision = true,
                            tier = ModelTier.LIVE,
                            dailyLimitEstimate = 100
                        )
                    )
                }
                if ("generateContent" in methods) {
                    val isFast = lower.contains("flash-lite") ||
                        lower.contains("flash_lite") ||
                        (lower.contains("flash") && !lower.contains("thinking") && !lower.contains("native-audio"))
                    val isStrong = lower.contains("pro") || (lower.contains("flash") && !lower.contains("lite"))
                    val isLiveAudioOnly = lower.contains("native-audio") && !lower.contains("flash-lite")
                    if (!isLiveAudioOnly) {
                        result.add(
                            ModelQueueItem(
                                modelId = id,
                                isVision = true,
                                tier = if (isFast) ModelTier.FAST else if (isStrong) ModelTier.STRONG else ModelTier.FAST,
                                dailyLimitEstimate = if (isFast) 1000 else 250
                            )
                        )
                    }
                }
            }
            return orderDiscoveredGeminiModels(result)
        }

        private fun orderDiscoveredGeminiModels(items: List<ModelQueueItem>): List<ModelQueueItem> {
            return items
                .distinctBy { "${it.tier.name}|${it.modelId}" }
                .sortedWith(
                    compareBy<ModelQueueItem>(
                        {
                            when (it.tier) {
                                ModelTier.FAST -> 0
                                ModelTier.STRONG -> 1
                                ModelTier.LIVE -> 2
                            }
                        },
                        { modelPreferenceScore(it.modelId, it.tier) },
                        { it.modelId }
                    )
                )
        }

        private fun modelPreferenceScore(id: String, tier: ModelTier): Int {
            val l = id.lowercase()
            return when (tier) {
                ModelTier.FAST -> when {
                    l.contains("3") && l.contains("flash-lite") -> 0
                    l.contains("3") && l.contains("flash") -> 1
                    l.contains("3.1") -> 2
                    l.contains("gemini-3") -> 3
                    l.contains("2.5-flash-lite") && !l.contains("preview") -> 10
                    l.contains("2.5-flash-lite") -> 11
                    l.contains("2.5-flash") -> 12
                    else -> 20
                }
                ModelTier.STRONG -> when {
                    l.contains("3.1-pro") -> 0
                    l.contains("3") && l.contains("pro") -> 1
                    l.contains("3") && l.contains("flash") -> 2
                    l.contains("gemini-3") -> 3
                    l.contains("2.5-pro") -> 10
                    l.contains("2.5-flash") -> 11
                    else -> 20
                }
                ModelTier.LIVE -> when {
                    l.startsWith("gemini-live-duplex-1") -> 0
                    l.startsWith("gemini-live-1") -> 1
                    l.contains("3") && l.contains("live") -> 2
                    l.contains("3") && l.contains("native-audio") -> 3
                    l.contains("gemini-live-") -> 4
                    l.contains("2.5-flash-native-audio") -> 10
                    l.contains("live") && l.contains("2.5") -> 11
                    else -> 20
                }
            }
        }
    }
}
