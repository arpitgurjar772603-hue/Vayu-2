package com.example.terminal

import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File

data class GitHubRunInfo(
    val id: Long,
    val status: String,
    val conclusion: String,
    val htmlUrl: String
)

data class GitHubArtifactInfo(
    val id: Long,
    val name: String,
    val sizeInBytes: Long,
    val archiveDownloadUrl: String
)

/**
 * GitHub REST API client powering the Build Loop:
 * push file -> trigger Actions workflow -> poll latest run -> fetch APK artifact.
 * Uses a user-provided token stored securely in encrypted settings / BuildConfig (never hardcoded).
 */
class GitHubBuildClient(
    private val httpClient: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = "https://api.github.com"
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun authHeaders(req: Request.Builder, token: String): Request.Builder =
        req.header("Accept", "application/vnd.github+json")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .apply { if (token.isNotBlank()) header("Authorization", "Bearer $token") }

    suspend fun pushFile(
        token: String,
        owner: String,
        repo: String,
        path: String,
        contentUtf8: String,
        commitMessage: String,
        branch: String = "main"
    ): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPath = path.trimStart('/')
            val url = "$baseUrl/repos/$owner/$repo/contents/$cleanPath"
            // Fetch existing SHA if file already exists
            val existingSha = runCatching {
                val getReq = authHeaders(Request.Builder().url("$url?ref=$branch").get(), token).build()
                httpClient.newCall(getReq).execute().use { resp ->
                    if (resp.isSuccessful) JSONObject(resp.body?.string().orEmpty()).optString("sha").ifBlank { null }
                    else null
                }
            }.getOrNull()

            val encoded = Base64.encodeToString(contentUtf8.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            val body = JSONObject().apply {
                put("message", commitMessage.ifBlank { "Update $cleanPath via Vayu" })
                put("content", encoded)
                put("branch", branch)
                if (existingSha != null) put("sha", existingSha)
            }
            val putReq = authHeaders(Request.Builder().url(url).put(body.toString().toRequestBody(jsonMedia)), token).build()
            httpClient.newCall(putReq).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("GitHub push HTTP ${resp.code}: ${txt.take(200)}")
                JSONObject(txt).optJSONObject("commit")?.optString("sha").orEmpty().ifBlank { "pushed" }
            }
        }
    }

    suspend fun triggerWorkflow(
        token: String,
        owner: String,
        repo: String,
        workflowFile: String,
        ref: String = "main"
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$baseUrl/repos/$owner/$repo/actions/workflows/$workflowFile/dispatches"
            val body = JSONObject().put("ref", ref)
            val req = authHeaders(Request.Builder().url(url).post(body.toString().toRequestBody(jsonMedia)), token).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Workflow dispatch HTTP ${resp.code}: ${resp.body?.string().orEmpty().take(200)}")
            }
        }
    }

    suspend fun getLatestRun(
        token: String,
        owner: String,
        repo: String
    ): Result<GitHubRunInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$baseUrl/repos/$owner/$repo/actions/runs?per_page=1"
            val req = authHeaders(Request.Builder().url(url).get(), token).build()
            httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Runs HTTP ${resp.code}: ${txt.take(200)}")
                val arr = JSONObject(txt).optJSONArray("workflow_runs") ?: return@runCatching null
                if (arr.length() == 0) return@runCatching null
                val o = arr.getJSONObject(0)
                GitHubRunInfo(
                    id = o.optLong("id"),
                    status = o.optString("status"),
                    conclusion = o.optString("conclusion"),
                    htmlUrl = o.optString("html_url")
                )
            }
        }
    }

    suspend fun listArtifacts(
        token: String,
        owner: String,
        repo: String,
        runId: Long
    ): Result<List<GitHubArtifactInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "$baseUrl/repos/$owner/$repo/actions/runs/$runId/artifacts"
            val req = authHeaders(Request.Builder().url(url).get(), token).build()
            httpClient.newCall(req).execute().use { resp ->
                val txt = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Artifacts HTTP ${resp.code}: ${txt.take(200)}")
                val arr = JSONObject(txt).optJSONArray("artifacts") ?: return@runCatching emptyList()
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    GitHubArtifactInfo(
                        id = o.optLong("id"),
                        name = o.optString("name"),
                        sizeInBytes = o.optLong("size_in_bytes"),
                        archiveDownloadUrl = o.optString("archive_download_url")
                    )
                }
            }
        }
    }

    suspend fun downloadArtifactZip(
        token: String,
        downloadUrl: String,
        outFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val req = authHeaders(Request.Builder().url(downloadUrl).get(), token).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Artifact download HTTP ${resp.code}")
                val bytes = resp.body?.bytes() ?: error("Empty artifact response")
                outFile.parentFile?.mkdirs()
                outFile.writeBytes(bytes)
                outFile
            }
        }
    }
}
