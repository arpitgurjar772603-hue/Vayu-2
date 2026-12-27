package com.example.features

import android.content.Context
import com.example.core.PiiSanitizer
import com.example.data.MemoryStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.URLEncoder

data class ResearchResult(
    val query: String,
    val summary: String,
    val sourceUrl: String,
    val thumbnailUrl: String = "",
    val localPhotoPath: String = ""
)

/**
 * Lightweight background research engine that fetches factual snippets from Wikipedia REST /
 * DuckDuckGo Instant Answer JSON, optionally saves thumbnail photo locally to app-private storage,
 * and saves everything permanently into Research & Catalog ("Vayu ne kiya").
 */
class ResearchEngine(
    private val httpClient: OkHttpClient,
    private val memoryStore: MemoryStore,
    private val context: Context? = null,
    private val agentBrowserProvider: (() -> com.example.browser.AgentBrowser?) = { null }
) {
    private val liveKeywords = Regex(
        "\\b(today|tomorrow|now|live|weather|moon|moonrise|moonset|sunrise|sunset|price|stock|score|match|news|rate|aaj|kal|mausam|chand|bhaav|taaza)\\b",
        RegexOption.IGNORE_CASE
    )

    suspend fun runResearch(query: String, savePhotoLocally: Boolean = false): ResearchResult = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val encoded = URLEncoder.encode(cleanQuery, "UTF-8")
        val needsLive = liveKeywords.containsMatchIn(cleanQuery)

        // 1) Try Wikipedia summary API for encyclopedic topics
        val wikiUrl = "https://en.wikipedia.org/api/rest_v1/page/summary/${encoded.replace("+", "%20")}"
        val wikiRes = if (!needsLive) {
            runCatching {
                val req = Request.Builder().url(wikiUrl).header("User-Agent", "VayuAgent/3.0").build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@use null
                    val body = resp.body?.string().orEmpty()
                    val extract = extractJsonField(body, "extract")
                    val pageUrl = extractJsonNested(body, "desktop", "page").ifBlank { wikiUrl }
                    val thumb = extractJsonNested(body, "thumbnail", "source")
                    if (extract.isNotBlank()) {
                        ResearchResult(cleanQuery, extract.take(900), pageUrl, thumb)
                    } else null
                }
            }.getOrNull()
        } else null

        // 2) Fall back to hidden in-app AgentBrowser search + readPage when Wikipedia fails or live data is needed
        val browserRes = if (wikiRes == null) {
            runCatching {
                val browser = agentBrowserProvider() ?: return@runCatching null
                val hits = browser.search(cleanQuery)
                val first = hits.firstOrNull() ?: return@runCatching null
                val nav = browser.navigate(first.url, timeoutMs = 15_000L).getOrNull()
                val text = buildString {
                    if (first.snippet.isNotBlank()) appendLine(first.snippet)
                    if (nav != null && nav.text.isNotBlank()) append(nav.text.take(750))
                }.trim().ifBlank { first.title }
                ResearchResult(
                    query = cleanQuery,
                    summary = text.take(1000),
                    sourceUrl = first.url,
                    thumbnailUrl = ""
                )
            }.getOrNull()
        } else null

        var result = wikiRes ?: browserRes ?: ResearchResult(
            query = cleanQuery,
            summary = "Saved search link for '$cleanQuery' — tap to open in browser.",
            sourceUrl = "https://duckduckgo.com/?q=$encoded",
            thumbnailUrl = ""
        )

        if (savePhotoLocally && result.thumbnailUrl.startsWith("http") && context != null) {
            val savedPath = downloadThumbnailSafe(context, cleanQuery, result.thumbnailUrl)
            if (savedPath.isNotBlank()) {
                result = result.copy(localPhotoPath = savedPath)
            }
        }

        memoryStore.saveResearch(
            query = PiiSanitizer.sanitize(result.query),
            summary = PiiSanitizer.sanitize(result.summary),
            sourceUrl = result.sourceUrl,
            thumbnailUrl = result.localPhotoPath.ifBlank { result.thumbnailUrl }
        )
        result
    }

    private fun downloadThumbnailSafe(ctx: Context, query: String, url: String): String {
        return runCatching {
            val dir = File(ctx.filesDir, "research_photos").apply { mkdirs() }
            val safeName = query.lowercase().replace(Regex("[^a-z0-9]+"), "_").take(32).ifBlank { "img" }
            val outFile = File(dir, "${safeName}_${System.currentTimeMillis()}.jpg")
            val req = Request.Builder().url(url).header("User-Agent", "VayuAgent/3.0").build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                val bytes = resp.body?.bytes() ?: return ""
                if (bytes.isEmpty() || bytes.size > 4 * 1024 * 1024) return ""
                outFile.writeBytes(bytes)
                outFile.absolutePath
            }
        }.getOrDefault("")
    }

    private fun extractJsonField(json: String, field: String): String {
        val regex = Regex("\"$field\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"")
        val raw = regex.find(json)?.groupValues?.getOrNull(1).orEmpty()
        return raw.replace("\\\"", "\"").replace("\\n", " ").replace("\\/", "/")
    }

    private fun extractJsonNested(json: String, parent: String, child: String): String {
        val pIdx = json.indexOf("\"$parent\"")
        if (pIdx < 0) return ""
        val sub = json.substring(pIdx, (pIdx + 600).coerceAtMost(json.length))
        return extractJsonField(sub, child)
    }
}
