package com.example.terminal

import java.io.File

data class ShellSafetyDecision(
    val requiresApproval: Boolean,
    val blocked: Boolean = false,
    val reason: String = "",
    val normalizedCommands: List<String> = emptyList()
)

/**
 * Allowlist + parser-based safety gate for Termux shell, Shizuku elevated commands,
 * Termux:API calls, custom tools, and sandboxed project file operations.
 *
 * Design:
 * - Splits compound commands on `;`, `&&`, `||`, `|`, newlines, backticks, `$(...)`, and `<(...)`/`>(...)`.
 * - Strips quotes and backslash escapes so obfuscated names like `r""m` or `r\m` resolve to `rm`.
 * - Hard-blocks catastrophic system-wipe commands.
 * - Requires explicit user approval for anything outside the strict safe allowlist,
 *   and ALWAYS gates SMS, calls, system settings, package changes, redirects, deletes,
 *   and banking/payment package references.
 */
object ShellSafetyPolicy {

    private val HARD_BLOCK_PATTERNS = listOf(
        Regex("""rm\s+-[a-z]*r[a-z]*f?\s+/(?:\s|$|\*)"""),
        Regex("""rm\s+--recursive\s+/(?:\s|$|\*)"""),
        Regex("""\bmkfs(?:\.[a-z0-9]+)?\b"""),
        Regex("""\bdd\b.*\bof=/dev/"""),
        Regex(""":\(\)\s*\{\s*:\s*\|\s*:\s*&\s*\}\s*;"""),
        Regex(""">\s*/dev/sd[a-z]"""),
        Regex("""\bchmod\s+(-r\s+)?0?000\s+/"""),
        Regex("""\bkill\s+-9\s+-1\b""")
    )

    private val BANKING_PACKAGE_HINTS = listOf(
        "phonepe", "gpay", "tez", "paytm", "bhim", "upi", "sbi", "hdfc", "icici", "axis", "kotak",
        "cred", "mobikwik", "freecharge", "amazonpay", "yono", "imobile", "netbanking", "bank"
    )

    private val ALWAYS_APPROVAL_COMMANDS = mapOf(
        "rm" to "Deletes files (rm)",
        "rmdir" to "Deletes directory (rmdir)",
        "unlink" to "Deletes file (unlink)",
        "shred" to "Permanently shreds file",
        "truncate" to "Truncates/empties files",
        "chmod" to "Changes file permissions",
        "chown" to "Changes file ownership",
        "kill" to "Terminates processes",
        "pkill" to "Terminates processes by name",
        "killall" to "Terminates processes by name",
        "reboot" to "Reboots device",
        "shutdown" to "Shuts down device",
        "poweroff" to "Powers off device",
        "uninstall" to "Uninstalls a package/app",
        "termux-sms-send" to "Sends an SMS via Termux:API",
        "termux-telephony-call" to "Places a phone call via Termux:API",
        "termux-contact-list" to "Reads contacts via Termux:API",
        "termux-clipboard-set" to "Modifies device clipboard"
    )

    private val SAFE_SIMPLE_COMMANDS = setOf(
        "ls", "pwd", "cat", "head", "tail", "wc", "grep", "egrep", "fgrep", "rg",
        "which", "whoami", "id", "uname", "date", "cal", "basename", "dirname",
        "stat", "file", "du", "df", "free", "echo", "printf", "true", "false",
        "sort", "uniq", "cut", "tr", "diff", "readlink", "realpath", "test",
        "termux-battery-status", "termux-wifi-connectioninfo", "termux-sensor",
        "termux-clipboard-get", "termux-location", "termux-torch"
    )

    private val SAFE_GIT_SUBCOMMANDS = setOf(
        "status", "diff", "log", "branch", "show", "tag", "remote", "rev-parse",
        "ls-files", "add", "commit", "checkout", "switch", "fetch", "pull"
    )

    private val WRAPPER_COMMANDS = setOf(
        "sudo", "su", "env", "command", "exec", "nohup", "time", "busybox", "nice", "timeout"
    )

    private val DANGEROUS_INLINE_CODE = listOf(
        Regex("""shutil\.rmtree|os\.remove|os\.unlink|os\.rmdir|pathlib.*unlink|unlink\(""", RegexOption.IGNORE_CASE),
        Regex("""fs\.rm|fs\.rmdir|fs\.unlink|rmSync|rmdirSync|unlinkSync|rimraf""", RegexOption.IGNORE_CASE),
        Regex("""subprocess\.(run|popen|call)|os\.system|child_process|execSync""", RegexOption.IGNORE_CASE)
    )

    private val SHELL_SPLIT_REGEX = Regex("""(?:\|\||&&|;|\||\n)""")

    /**
     * Strips quotes and backslash escapes so `r""m`, `'r'm`, and `r\m` normalize to `rm`.
     */
    fun normalizeToken(raw: String): String {
        val sb = StringBuilder(raw.length)
        var i = 0
        while (i < raw.length) {
            val ch = raw[i]
            when (ch) {
                '\\', '"', '\'' -> i++
                else -> {
                    sb.append(ch)
                    i++
                }
            }
        }
        return sb.toString()
    }

    /**
     * Splits a command string into individual sub-commands, also surfacing backtick and `$(...)`
     * command substitutions as separate commands to inspect.
     */
    fun parseSubCommands(command: String): List<String> {
        val results = mutableListOf<String>()
        // Extract $(...) bodies
        Regex("""\$\(([^)]+)\)""").findAll(command).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.isNotBlank()) results.add(inner)
        }
        // Extract backtick `...` bodies
        Regex("""`([^`]+)`""").findAll(command).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.isNotBlank()) results.add(inner)
        }
        // Extract process substitution <(...) or >(...)
        Regex("""[<>]\(([^)]+)\)""").findAll(command).forEach { m ->
            val inner = m.groupValues[1].trim()
            if (inner.isNotBlank()) results.add(inner)
        }
        // Main top-level pipeline segments
        SHELL_SPLIT_REGEX.split(command).forEach { part ->
            val clean = part.trim()
            if (clean.isNotBlank()) results.add(clean)
        }
        return results
    }

    private fun tokenize(segment: String): List<String> {
        val tokens = mutableListOf<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var escaped = false
        for (ch in segment) {
            if (escaped) {
                cur.append(ch)
                escaped = false
                continue
            }
            when {
                ch == '\\' && !inSingle -> escaped = true
                ch == '\'' && !inDouble -> inSingle = !inSingle
                ch == '"' && !inSingle -> inDouble = !inDouble
                ch.isWhitespace() && !inSingle && !inDouble -> {
                    if (cur.isNotEmpty()) {
                        tokens.add(cur.toString())
                        cur.setLength(0)
                    }
                }
                else -> cur.append(ch)
            }
        }
        if (cur.isNotEmpty()) tokens.add(cur.toString())
        return tokens
    }

    private fun resolveCommandHead(tokens: List<String>): Pair<String, List<String>> {
        var idx = 0
        while (idx < tokens.size) {
            val tok = normalizeToken(tokens[idx]).trim()
            if (tok.isBlank()) {
                idx++
                continue
            }
            // Skip VAR=value environment assignments
            if (Regex("""^[A-Za-z_][A-Za-z0-9_]*=.*""").matches(tok)) {
                idx++
                continue
            }
            val base = tok.substringAfterLast('/').lowercase()
            if (base in WRAPPER_COMMANDS) {
                idx++
                // Skip wrapper flags like `timeout 10`
                while (idx < tokens.size && tokens[idx].startsWith("-")) idx++
                if (base == "timeout" && idx < tokens.size && tokens[idx].all { it.isDigit() || it == 's' || it == 'm' }) {
                    idx++
                }
                continue
            }
            return base to tokens.drop(idx + 1).map { normalizeToken(it) }
        }
        return "" to emptyList()
    }

    fun evaluateCommand(command: String): ShellSafetyDecision {
        val trimmed = command.trim()
        if (trimmed.isBlank()) {
            return ShellSafetyDecision(requiresApproval = false, blocked = true, reason = "Empty command")
        }
        val normalizedFull = normalizeToken(trimmed).lowercase()
        for (pat in HARD_BLOCK_PATTERNS) {
            if (pat.containsMatchIn(normalizedFull)) {
                return ShellSafetyDecision(
                    requiresApproval = true,
                    blocked = true,
                    reason = "Blocked catastrophic system-wipe command"
                )
            }
        }

        // Process substitution / pipe-to-shell checks on normalized text
        if (Regex("""[<>]\(\s*(curl|wget|fetch)""").containsMatchIn(normalizedFull)) {
            return ShellSafetyDecision(requiresApproval = true, blocked = false, reason = "Process substitution downloads remote script")
        }
        val hasPipeToShell = Regex("""\|\s*(sh|bash|zsh|dash|ash|python|python3|node)\b""").containsMatchIn(normalizedFull)
        if (hasPipeToShell && (normalizedFull.contains("curl") || normalizedFull.contains("wget"))) {
            return ShellSafetyDecision(requiresApproval = true, blocked = false, reason = "Downloads and executes remote script")
        }

        // Banking / payment keyword protection anywhere in command
        if (BANKING_PACKAGE_HINTS.any { hint -> Regex("""\b${Regex.escape(hint)}\b""").containsMatchIn(normalizedFull) }) {
            return ShellSafetyDecision(
                requiresApproval = true,
                blocked = false,
                reason = "References a banking/payment app or keyword"
            )
        }

        // Output redirection (truncating/overwriting files) requires approval
        val unquotedNoRedirectErr = trimmed
            .replace(Regex("""2>\s*/dev/null"""), "")
            .replace(Regex("""2>&1"""), "")
        if (Regex("""(?<![0-9<>])>{1,2}""").containsMatchIn(unquotedNoRedirectErr)) {
            return ShellSafetyDecision(
                requiresApproval = true,
                blocked = false,
                reason = "Redirects or truncates file output"
            )
        }

        // Chained download-then-execute (`curl -o x.sh && sh x.sh`)
        val segments = parseSubCommands(trimmed)
        val heads = mutableListOf<String>()
        var sawDownload = false

        for (seg in segments) {
            val tokens = tokenize(seg)
            val (head, args) = resolveCommandHead(tokens)
            if (head.isBlank()) continue
            heads.add(head)
            val segLower = args.joinToString(" ").lowercase()

            if (head in setOf("curl", "wget")) {
                sawDownload = true
                return ShellSafetyDecision(true, false, "Network download ($head) requires approval", heads)
            }
            if (sawDownload && head in setOf("sh", "bash", "python", "python3", "node")) {
                return ShellSafetyDecision(true, false, "Runs script after download", heads)
            }

            // Explicit destructive commands
            ALWAYS_APPROVAL_COMMANDS[head]?.let { reason ->
                return ShellSafetyDecision(true, false, reason, heads)
            }

            // Check dangerous subcommand patterns
            when (head) {
                "find" -> {
                    if (args.any { it == "-delete" || it == "-exec" || it == "-execdir" || it == "-ok" }) {
                        return ShellSafetyDecision(true, false, "find with delete/exec modifies files", heads)
                    }
                    // Safe read-only find
                }
                "pm" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub in setOf("list", "path", "dump")) {
                        // Safe read-only pm query
                    } else {
                        return ShellSafetyDecision(true, false, "Package manager modification (pm $sub)", heads)
                    }
                }
                "am" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub == "force-stop" || sub == "kill" || sub == "kill-all") {
                        return ShellSafetyDecision(true, false, "Stops Android app (am $sub)", heads)
                    }
                    return ShellSafetyDecision(true, false, "Activity manager command (am $sub)", heads)
                }
                "settings" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub in setOf("get", "list")) {
                        // Read-only settings query
                    } else {
                        return ShellSafetyDecision(true, false, "Modifies system settings (settings $sub)", heads)
                    }
                }
                "svc" -> {
                    return ShellSafetyDecision(true, false, "Changes device radio/power state (svc)", heads)
                }
                "git" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub == "push") {
                        val force = args.any { it == "--force" || it == "-f" || it.startsWith("--force-with-lease") || it.startsWith("+") }
                        if (force) {
                            return ShellSafetyDecision(true, false, "Force-pushes git branch", heads)
                        }
                        return ShellSafetyDecision(true, false, "Pushes git commits to remote", heads)
                    }
                    if (sub !in SAFE_GIT_SUBCOMMANDS) {
                        return ShellSafetyDecision(true, false, "Git command requires approval (git $sub)", heads)
                    }
                }
                "python", "python3", "node" -> {
                    if (args.contains("-c") || args.contains("-e")) {
                        if (DANGEROUS_INLINE_CODE.any { it.containsMatchIn(segLower) }) {
                            return ShellSafetyDecision(true, false, "Inline script deletes files or spawns processes", heads)
                        }
                        return ShellSafetyDecision(true, false, "Inline code execution ($head -c/-e) requires approval", heads)
                    }
                    val first = args.firstOrNull()?.lowercase().orEmpty()
                    val isVersion = first in setOf("--version", "-v", "-V")
                    if (!isVersion) {
                        return ShellSafetyDecision(true, false, "Running script with $head requires approval", heads)
                    }
                }
                "pip", "pip3" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub !in setOf("list", "show", "freeze", "--version", "install")) {
                        return ShellSafetyDecision(true, false, "pip $sub requires approval", heads)
                    }
                }
                "npm" -> {
                    val sub = args.firstOrNull()?.lowercase().orEmpty()
                    if (sub !in setOf("list", "ls", "view", "--version", "-v", "install", "test", "run")) {
                        return ShellSafetyDecision(true, false, "npm $sub requires approval", heads)
                    }
                }
                "gradle", "gradlew" -> {
                    val safeTasks = args.all { a ->
                        a.startsWith("-") || a.lowercase().let {
                            it.contains("assemble") || it.contains("test") || it.contains("check") ||
                                it.contains("lint") || it.contains("tasks") || it.contains("compile")
                        }
                    }
                    if (!safeTasks) {
                        return ShellSafetyDecision(true, false, "Gradle task requires approval", heads)
                    }
                }
                "mv", "cp" -> {
                    if (segLower.contains("/dev/null") || segLower.contains("..")) {
                        return ShellSafetyDecision(true, false, "Moves/copies to unsafe target", heads)
                    }
                    return ShellSafetyDecision(true, false, "Modifies files ($head) requires approval", heads)
                }
                else -> {
                    if (head !in SAFE_SIMPLE_COMMANDS) {
                        return ShellSafetyDecision(
                            requiresApproval = true,
                            blocked = false,
                            reason = "Command '$head' is not in the safe allowlist",
                            normalizedCommands = heads
                        )
                    }
                }
            }
        }

        // Also block `..` traversal in shell arguments targeting system dirs
        if (Regex("""(?:/system|/data/app|/etc|/proc|/sys)\b""").containsMatchIn(normalizedFull)) {
            return ShellSafetyDecision(true, false, "Accesses protected system path", heads)
        }

        return ShellSafetyDecision(requiresApproval = false, blocked = false, normalizedCommands = heads)
    }

    /**
     * Canonical path sandbox guard: guarantees [target] resolves inside [allowedRoot].
     */
    fun isInsideAllowedRoot(allowedRoot: File, target: File): Boolean {
        return runCatching {
            val rootPath = allowedRoot.canonicalFile.toPath()
            val targetPath = target.canonicalFile.toPath()
            targetPath.startsWith(rootPath)
        }.getOrDefault(false)
    }

    fun resolveSafeFile(allowedRoot: File, relativePath: String): File? {
        val clean = relativePath.trim().replace('\\', '/')
        if (clean.isBlank() || clean.contains('\u0000')) return null
        // Explicitly reject dot-dot traversal segments
        if (clean.split('/').any { it == ".." }) return null
        if (clean.startsWith("/")) {
            val abs = File(clean)
            return if (isInsideAllowedRoot(allowedRoot, abs)) abs.canonicalFile else null
        }
        val candidate = File(allowedRoot, clean)
        return if (isInsideAllowedRoot(allowedRoot, candidate)) candidate.canonicalFile else null
    }
}
