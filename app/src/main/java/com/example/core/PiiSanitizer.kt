package com.example.core

/**
 * Redacts sensitive PII and secrets before persisting logs, turn records,
 * or building prompt contexts sent to external AI providers.
 */
object PiiSanitizer {

    private val googleApiKeyRegex = Regex("AIza[0-9A-Za-z_\\-]{20,}")
    private val openAiKeyRegex = Regex("(?:sk-or-v1-|sk-|gsk_)[0-9A-Za-z_\\-]{16,}")
    private val githubTokenRegex = Regex("(?:ghp|gho|ghu|ghs|ghr)_[0-9A-Za-z]{20,}|github_pat_[0-9A-Za-z_]{20,}")
    private val bearerRegex = Regex("Bearer\\s+[0-9A-Za-z._\\-]{12,}", RegexOption.IGNORE_CASE)
    private val queryKeyRegex = Regex("([?&](?:key|api_key|apikey|token|access_token)=)[^&\\s\"')]+", RegexOption.IGNORE_CASE)
    private val emailRegex = Regex("[A-Za-z0-9._%+\\-]+@[A-Za-z0-9.\\-]+\\.[A-Za-z]{2,}")
    private val cardNumberRegex = Regex("\\b(?:\\d[ -]*?){13,19}\\b")
    private val phoneRegex = Regex("(?<!\\w)(?:\\+?\\d{1,3}[\\s\\-]?)?(?:\\(?\\d{3,5}\\)?[\\s\\-]?){1,2}\\d{4,6}(?!\\w)")
    private val otpPinRegex = Regex("(?i)\\b(otp|pin|mpin|cvv|cvc|passcode|password|secret|api_key|token)\\b\\s*[:=\\-]?\\s*['\"]?[A-Za-z0-9._\\-]{3,64}['\"]?")

    fun passesLuhn(digits: String): Boolean {
        val clean = digits.filter { it.isDigit() }
        if (clean.length !in 13..19) return false
        var sum = 0
        var doubleNext = false
        for (i in clean.length - 1 downTo 0) {
            var d = clean[i] - '0'
            if (doubleNext) {
                d *= 2
                if (d > 9) d -= 9
            }
            sum += d
            doubleNext = !doubleNext
        }
        return sum % 10 == 0
    }

    private fun redactSecretsAndCards(input: String): String {
        var out = input
        out = queryKeyRegex.replace(out) { m -> "${m.groupValues[1]}[REDACTED_KEY]" }
        out = googleApiKeyRegex.replace(out, "[REDACTED_KEY]")
        out = openAiKeyRegex.replace(out, "[REDACTED_KEY]")
        out = githubTokenRegex.replace(out, "[REDACTED_GH_TOKEN]")
        out = bearerRegex.replace(out, "Bearer [REDACTED]")
        out = otpPinRegex.replace(out) { m -> "${m.groupValues[1]}: [REDACTED]" }
        out = cardNumberRegex.replace(out) { m ->
            val digits = m.value.filter { it.isDigit() }
            if (digits.length in 13..19 && passesLuhn(digits)) "[REDACTED_CARD]" else m.value
        }
        return out
    }

    /**
     * Strict redaction for logs, memory, lessons, and screen history.
     * Redacts API keys, tokens, OTP/PIN/CVV/passwords, Luhn-valid cards, emails, and phone numbers.
     */
    fun sanitize(input: String): String {
        if (input.isBlank()) return input
        var out = redactSecretsAndCards(input)
        out = emailRegex.replace(out, "[REDACTED_EMAIL]")
        out = phoneRegex.replace(out) { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits in 10..13) "[REDACTED_PHONE]" else m.value
        }
        return out
    }

    /**
     * Current-step live prompt redaction. Keeps phone numbers and email addresses readable
     * so the assistant can interact with them, while ALWAYS redacting Luhn-valid card numbers,
     * OTP, PIN, MPIN, CVV, passwords, API keys, Bearer tokens, and query tokens.
     */
    fun sanitizeForLivePrompt(input: String): String {
        if (input.isBlank()) return input
        return redactSecretsAndCards(input)
    }
}
