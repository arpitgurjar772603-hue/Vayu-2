package com.example.terminal

import android.content.Context
import java.io.File

data class FileToolResult(
    val ok: Boolean,
    val content: String = "",
    val error: String = ""
)

/**
 * Sandboxed project file tools (`read_file`, `write_file`, `list_dir`, `delete_file`).
 * Strictly enforces [ShellSafetyPolicy.resolveSafeFile] so the agent can NEVER escape
 * the allowlisted project directory.
 */
class ProjectFileTools(val allowedRoot: File) {

    init {
        if (!allowedRoot.exists()) allowedRoot.mkdirs()
    }

    fun listDir(relativePath: String = "."): FileToolResult {
        val target = if (relativePath.isBlank() || relativePath == ".") {
            allowedRoot.canonicalFile
        } else {
            ShellSafetyPolicy.resolveSafeFile(allowedRoot, relativePath)
                ?: return FileToolResult(false, error = "Path blocked: outside allowlisted project folder")
        }
        if (!target.exists()) return FileToolResult(false, error = "Directory not found: $relativePath")
        if (!target.isDirectory) return FileToolResult(false, error = "Not a directory: $relativePath")
        val listing = target.listFiles().orEmpty()
            .sortedWith(compareBy({ !it.isDirectory }, { it.name.lowercase() }))
            .joinToString("\n") { f ->
                val kind = if (f.isDirectory) "[DIR]" else "[FILE ${f.length()}B]"
                "$kind ${f.name}"
            }
        return FileToolResult(true, content = listing.ifBlank { "(empty directory)" })
    }

    fun readFile(relativePath: String, maxChars: Int = 20_000): FileToolResult {
        val target = ShellSafetyPolicy.resolveSafeFile(allowedRoot, relativePath)
            ?: return FileToolResult(false, error = "Path blocked: outside allowlisted project folder")
        if (!target.exists() || !target.isFile) return FileToolResult(false, error = "File not found: $relativePath")
        return runCatching {
            val text = target.readText(Charsets.UTF_8)
            val truncated = if (text.length > maxChars) "${text.take(maxChars)}\n...[truncated]" else text
            FileToolResult(true, content = truncated)
        }.getOrElse { FileToolResult(false, error = "Read failed: ${it.message}") }
    }

    fun writeFile(relativePath: String, content: String, append: Boolean = false): FileToolResult {
        val target = ShellSafetyPolicy.resolveSafeFile(allowedRoot, relativePath)
            ?: return FileToolResult(false, error = "Path blocked: outside allowlisted project folder")
        return runCatching {
            target.parentFile?.mkdirs()
            if (append && target.exists()) target.appendText(content, Charsets.UTF_8)
            else target.writeText(content, Charsets.UTF_8)
            FileToolResult(true, content = "Wrote ${content.length} chars to ${target.relativeTo(allowedRoot.canonicalFile).path}")
        }.getOrElse { FileToolResult(false, error = "Write failed: ${it.message}") }
    }

    fun deleteFile(relativePath: String): FileToolResult {
        val target = ShellSafetyPolicy.resolveSafeFile(allowedRoot, relativePath)
            ?: return FileToolResult(false, error = "Path blocked: outside allowlisted project folder")
        if (target.canonicalPath == allowedRoot.canonicalPath) {
            return FileToolResult(false, error = "Cannot delete project root")
        }
        if (!target.exists()) return FileToolResult(false, error = "File not found: $relativePath")
        val ok = if (target.isDirectory) target.deleteRecursively() else target.delete()
        return if (ok) FileToolResult(true, content = "Deleted $relativePath")
        else FileToolResult(false, error = "Delete failed: $relativePath")
    }

    companion object {
        fun defaultFor(context: Context, customPath: String = ""): ProjectFileTools {
            val dir = if (customPath.isNotBlank()) {
                File(customPath)
            } else {
                File(context.filesDir, "vayu_projects")
            }
            return ProjectFileTools(dir)
        }
    }
}
