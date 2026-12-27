package com.example.core

import android.Manifest
import android.annotation.SuppressLint
import android.content.ContentProviderOperation
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.CallLog
import android.provider.ContactsContract
import android.telecom.PhoneAccountHandle
import android.telecom.TelecomManager
import androidx.core.content.ContextCompat
import java.util.Locale
import kotlin.math.min

data class ResolvedContact(
    val contactId: String,
    val name: String,
    val number: String,
    val normalizedNumber: String,
    val typeLabel: String,
    val starred: Boolean = false,
    val timesContacted: Int = 0
)

sealed class ContactMatchResult {
    data class Exact(val contact: ResolvedContact) : ContactMatchResult()
    data class Ambiguous(val candidates: List<ResolvedContact>) : ContactMatchResult()
    data class NotFound(val query: String) : ContactMatchResult()
}

data class CallLogEntry(
    val id: Long,
    val name: String,
    val number: String,
    val type: Int, // CallLog.Calls.INCOMING_TYPE / OUTGOING_TYPE / MISSED_TYPE
    val dateMs: Long,
    val durationSec: Long
) {
    val typeLabel: String
        get() = when (type) {
            CallLog.Calls.INCOMING_TYPE -> "Incoming"
            CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
            CallLog.Calls.MISSED_TYPE -> "Missed"
            CallLog.Calls.REJECTED_TYPE -> "Rejected"
            else -> "Call"
        }
}

data class SimSlotInfo(
    val slotIndex: Int,
    val label: String,
    val handle: PhoneAccountHandle?
)

/**
 * Pure Kotlin contact matching, Devanagari↔Roman transliteration, normalization,
 * deduplication, emergency & international detection for clean JVM unit testing.
 */
object ContactMatcher {

    val EMERGENCY_NUMBERS = setOf("112", "100", "101", "102", "108", "1091", "1098")

    private val relationAliases: Map<String, Set<String>> = mapOf(
        "mummy" to setOf("mummy", "mom", "maa", "mata", "ammi", "mother", "मम्मी", "माँ", "मां", "मदर"),
        "papa" to setOf("papa", "dad", "baba", "abbu", "pitaji", "father", "पापा", "डैड", "पिता", "अब्बू"),
        "bhai" to setOf("bhai", "bhaiya", "brother", "bro", "भाई", "भैया"),
        "didi" to setOf("didi", "di", "sister", "sis", "aapa", "दीदी", "बहन"),
        "wife" to setOf("wife", "biwi", "wifey", "पत्नी", "बीवी"),
        "husband" to setOf("husband", "pati", "hubby", "पति"),
        "dost" to setOf("dost", "friend", "yaar", "दोस्त"),
        "boss" to setOf("boss", "sir", "manager", "बॉस", "सर")
    )

    private val hindiWordDigits: Map<String, String> = mapOf(
        "zero" to "0", "oh" to "0", "shunya" to "0", "शून्य" to "0", "जीरो" to "0",
        "one" to "1", "ek" to "1", "एक" to "1",
        "two" to "2", "do" to "2", "दो" to "2",
        "three" to "3", "teen" to "3", "तीन" to "3",
        "four" to "4", "char" to "4", "chaar" to "4", "चार" to "4",
        "five" to "5", "paanch" to "5", "panch" to "5", "पांच" to "5", "पाँच" to "5",
        "six" to "6", "chhe" to "6", "che" to "6", "छह" to "6", "छे" to "6",
        "seven" to "7", "saat" to "7", "sat" to "7", "सात" to "7",
        "eight" to "8", "aath" to "8", "ath" to "8", "आठ" to "8",
        "nine" to "9", "nau" to "9", "no" to "9", "नौ" to "9",
        "plus" to "+", "pause" to ","
    )

    private val devanagariMap: Map<Char, String> = mapOf(
        'अ' to "a", 'आ' to "a", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u",
        'ए' to "e", 'ऐ' to "ai", 'ओ' to "o", 'औ' to "au", 'ऋ' to "ri",
        'क' to "k", 'ख' to "kh", 'ग' to "g", 'घ' to "gh", 'ङ' to "n",
        'च' to "ch", 'छ' to "chh", 'ज' to "j", 'झ' to "jh", 'ञ' to "n",
        'ट' to "t", 'ठ' to "th", 'ड' to "d", 'ढ' to "dh", 'ण' to "n",
        'त' to "t", 'थ' to "th", 'द' to "d", 'ध' to "dh", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "bh", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'व' to "v",
        'श' to "sh", 'ष' to "sh", 'स' to "s", 'ह' to "h",
        'ा' to "a", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u",
        'े' to "e", 'ै' to "ai", 'ो' to "o", 'ौ' to "au",
        'ं' to "n", 'ँ' to "n", '्' to "", '़' to "", 'ळ' to "l"
    )

    fun isEmergencyNumber(raw: String): Boolean {
        val d = raw.filter { it.isDigit() }
        return d in EMERGENCY_NUMBERS
    }

    fun isInternationalOrPremium(raw: String): Boolean {
        val cleaned = raw.replace(Regex("[\\s\\-()]"), "")
        if (isEmergencyNumber(cleaned)) return false
        if (cleaned.startsWith("+") && !cleaned.startsWith("+91")) return true
        if (cleaned.startsWith("00") && !cleaned.startsWith("0091")) return true
        val digits = cleaned.filter { it.isDigit() }
        if (digits.startsWith("190") || digits.startsWith("900") || digits.startsWith("1860")) return true
        return false
    }

    fun parseSpokenPhoneNumber(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val directDigits = trimmed.filter { it.isDigit() || it == '+' || it == ',' || it == ';' }
        if (directDigits.count { it.isDigit() } >= 3 && trimmed.all { it.isDigit() || it in " +-(),;*" }) {
            return directDigits
        }
        val tokens = trimmed.lowercase(Locale.ROOT).split(Regex("\\s+"))
        val sb = StringBuilder()
        var digitHits = 0
        for (tok in tokens) {
            when {
                tok.all { it.isDigit() } -> {
                    sb.append(tok)
                    digitHits += tok.length
                }
                hindiWordDigits.containsKey(tok) -> {
                    val v = hindiWordDigits[tok]!!
                    sb.append(v)
                    if (v != "+" && v != ",") digitHits++
                }
                else -> if (digitHits == 0) return null
            }
        }
        return if (digitHits >= 3) sb.toString() else null
    }

    fun normalizeNumber(raw: String): String {
        val trimmed = raw.trim()
        val hasPlus = trimmed.startsWith("+")
        val digits = trimmed.filter { it.isDigit() || it == ',' || it == ';' }
        val mainPart = digits.substringBefore(',').substringBefore(';')
        val suffix = digits.removePrefix(mainPart)
        val normMain = when {
            isEmergencyNumber(mainPart) -> mainPart
            mainPart.startsWith("91") && mainPart.length == 12 -> mainPart.substring(2)
            mainPart.startsWith("0") && mainPart.length == 11 -> mainPart.substring(1)
            hasPlus -> "+$mainPart"
            else -> mainPart
        }
        return normMain + suffix
    }

    fun transliterateToRoman(input: String): String {
        val sb = StringBuilder()
        var prevConsonant = false
        val normalizedInput = input.lowercase(Locale.ROOT).replace("ज्ञ", "gy")
        for (ch in normalizedInput) {
            if (ch in '\u0900'..'\u097F') {
                val mapped = devanagariMap[ch]
                val isMatra = ch in setOf('ा', 'ि', 'ी', 'ु', 'ू', 'े', 'ै', 'ो', 'ौ', '्', 'ं', 'ँ')
                if (mapped != null) {
                    if (!isMatra && prevConsonant) {
                        // implicit schwa between Devanagari consonants
                        sb.append('a')
                    }
                    sb.append(mapped)
                    prevConsonant = !isMatra && ch !in setOf('अ', 'आ', 'इ', 'ई', 'उ', 'ऊ', 'ए', 'ऐ', 'ओ', 'औ', 'ऋ')
                }
            } else {
                prevConsonant = false
                if (ch.isLetterOrDigit() || ch.isWhitespace()) sb.append(ch)
                else sb.append(' ')
            }
        }
        return sb.toString()
            .replace("aa", "a")
            .replace("ee", "i")
            .replace("oo", "u")
            .replace("w", "v")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun expandRelationKey(token: String): String {
        val t = transliterateToRoman(token)
        for ((canon, aliases) in relationAliases) {
            if (token.lowercase(Locale.ROOT) in aliases || t in aliases.map { transliterateToRoman(it) }) {
                return canon
            }
        }
        return t
    }

    fun deduplicate(contacts: List<ResolvedContact>): List<ResolvedContact> {
        val seen = LinkedHashMap<String, ResolvedContact>()
        for (c in contacts) {
            val norm = normalizeNumber(c.number)
            val key = "${c.name.trim().lowercase(Locale.ROOT)}|$norm"
            val existing = seen[key]
            if (existing == null) {
                seen[key] = c.copy(normalizedNumber = norm)
            } else if (c.starred && !existing.starred || c.timesContacted > existing.timesContacted) {
                seen[key] = c.copy(normalizedNumber = norm)
            }
        }
        return seen.values.toList()
    }

    fun match(query: String, contacts: List<ResolvedContact>, preferredType: String? = null): ContactMatchResult {
        val qClean = query.trim()
        if (qClean.isBlank()) return ContactMatchResult.NotFound(query)

        val deduped = deduplicate(contacts)
        val qNorm = transliterateToRoman(qClean)
        val qTokens = qClean.split(Regex("\\s+")).map { expandRelationKey(it) }.filter { it.isNotBlank() }

        data class ScoredContact(val contact: ResolvedContact, val baseScore: Int, val rankScore: Int)

        val scored = deduped.mapNotNull { c ->
            val nameRoman = transliterateToRoman(c.name)
            val nameTokens = c.name.split(Regex("\\s+")).map { expandRelationKey(it) }.filter { it.isNotBlank() }
            var baseScore = 0

            when {
                c.name.equals(qClean, ignoreCase = true) -> baseScore = 100
                nameRoman == qNorm && qNorm.isNotBlank() -> baseScore = 95
                nameTokens.isNotEmpty() && qTokens.isNotEmpty() && qTokens.all { qt -> nameTokens.contains(qt) } -> baseScore = 88
                nameRoman.contains(qNorm) && qNorm.length >= 2 -> baseScore = 78
                qNorm.contains(nameRoman) && nameRoman.length >= 3 -> baseScore = 72
                else -> {
                    // Word-level partial & fuzzy Levenshtein match
                    var tokenMatches = 0
                    for (qt in qTokens) {
                        val hit = nameTokens.any { nt ->
                            nt.startsWith(qt) || nt.contains(qt) ||
                                (qt.length >= 3 && nt.length >= 3 && levenshtein(qt, nt) <= if (qt.length <= 5) 1 else 2)
                        }
                        if (hit) tokenMatches++
                    }
                    if (tokenMatches > 0) {
                        baseScore = (50 + (tokenMatches * 25) / qTokens.size.coerceAtLeast(1))
                    } else if (qNorm.length >= 4 && levenshtein(qNorm, nameRoman) <= 2) {
                        baseScore = 62
                    }
                }
            }

            if (baseScore <= 0) return@mapNotNull null

            var rankScore = baseScore
            if (!preferredType.isNullOrBlank() && c.typeLabel.equals(preferredType, ignoreCase = true)) {
                rankScore += 12
            }
            if (c.starred) rankScore += 8
            rankScore += c.timesContacted.coerceAtMost(10)
            ScoredContact(c, baseScore, rankScore)
        }.sortedWith(compareByDescending<ScoredContact> { it.baseScore }.thenByDescending { it.rankScore })

        if (scored.isEmpty()) return ContactMatchResult.NotFound(query)
        val topBase = scored.first().baseScore
        val topGroup = scored
            .filter { it.baseScore >= topBase - 6 && it.baseScore >= 60 }
            .sortedByDescending { it.rankScore }
        val topCandidates = topGroup.map { it.contact }

        val distinctNums = topCandidates.map { it.normalizedNumber }.distinct()
        if (distinctNums.size == 1) {
            return ContactMatchResult.Exact(topCandidates.first())
        }
        // Only auto-pick when the user explicitly asked for a phone type (mobile/home/work) that uniquely matches
        if (!preferredType.isNullOrBlank()) {
            val typeMatched = topCandidates.filter { it.typeLabel.equals(preferredType, ignoreCase = true) }
            if (typeMatched.map { it.normalizedNumber }.distinct().size == 1) {
                return ContactMatchResult.Exact(typeMatched.first())
            }
        }
        return if (scored.size == 1 || (topGroup.size == 1 && topBase - scored[1].baseScore >= 12)) {
            ContactMatchResult.Exact(scored.first().contact)
        } else {
            ContactMatchResult.Ambiguous(topCandidates.take(5))
        }
    }

    fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val prev = IntArray(b.length + 1) { it }
        val curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            curr.copyInto(prev)
        }
        return prev[b.length]
    }
}

object ContactResolver {

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    fun hasCallLogPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALL_LOG) == PackageManager.PERMISSION_GRANTED

    fun hasPhoneStatePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED

    fun loadAllContacts(context: Context): List<ResolvedContact> {
        if (!hasContactsPermission(context)) return emptyList()
        return runCatching {
            val out = mutableListOf<ResolvedContact>()
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.TYPE,
                ContactsContract.CommonDataKinds.Phone.LABEL,
                ContactsContract.CommonDataKinds.Phone.STARRED,
                ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED
            )
            context.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                projection,
                null,
                null,
                "${ContactsContract.CommonDataKinds.Phone.STARRED} DESC, ${ContactsContract.CommonDataKinds.Phone.TIMES_CONTACTED} DESC, ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0).orEmpty()
                    val name = c.getString(1).orEmpty().trim()
                    val num = c.getString(2).orEmpty().trim()
                    val typeInt = c.getInt(3)
                    val customLabel = c.getString(4).orEmpty()
                    val starred = c.getInt(5) == 1
                    val times = c.getInt(6)
                    if (name.isBlank() || num.isBlank()) continue
                    val typeLabel = ContactsContract.CommonDataKinds.Phone.getTypeLabel(
                        context.resources,
                        typeInt,
                        customLabel
                    ).toString().ifBlank { "Mobile" }
                    out.add(
                        ResolvedContact(
                            contactId = id,
                            name = name,
                            number = num,
                            normalizedNumber = ContactMatcher.normalizeNumber(num),
                            typeLabel = typeLabel,
                            starred = starred,
                            timesContacted = times
                        )
                    )
                }
            }
            ContactMatcher.deduplicate(out)
        }.getOrDefault(emptyList())
    }

    fun resolve(context: Context, query: String, preferredType: String? = null): ContactMatchResult {
        val all = loadAllContacts(context)
        return ContactMatcher.match(query, all, preferredType)
    }

    fun searchContacts(context: Context, query: String, limit: Int = 25): List<ResolvedContact> {
        val all = loadAllContacts(context)
        if (query.isBlank()) return all.take(limit)
        val qNorm = ContactMatcher.transliterateToRoman(query)
        return all.filter { c ->
            c.name.contains(query, ignoreCase = true) ||
                c.normalizedNumber.contains(query.filter { it.isDigit() }.ifBlank { "___" }) ||
                ContactMatcher.transliterateToRoman(c.name).contains(qNorm)
        }.take(limit)
    }

    fun listFavorites(context: Context, limit: Int = 20): List<ResolvedContact> {
        return loadAllContacts(context).filter { it.starred }.take(limit)
    }

    fun readCallLog(context: Context, limit: Int = 25, filter: String? = null): List<CallLogEntry> {
        if (!hasCallLogPermission(context)) return emptyList()
        val fType = when (filter?.lowercase()?.trim()) {
            "missed" -> CallLog.Calls.MISSED_TYPE
            "incoming" -> CallLog.Calls.INCOMING_TYPE
            "outgoing" -> CallLog.Calls.OUTGOING_TYPE
            "rejected" -> CallLog.Calls.REJECTED_TYPE
            else -> null
        }
        val sel = fType?.let { "${CallLog.Calls.TYPE} = ?" }
        val args = fType?.let { arrayOf(it.toString()) }
        return runCatching {
            val out = mutableListOf<CallLogEntry>()
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                arrayOf(
                    CallLog.Calls._ID,
                    CallLog.Calls.CACHED_NAME,
                    CallLog.Calls.NUMBER,
                    CallLog.Calls.TYPE,
                    CallLog.Calls.DATE,
                    CallLog.Calls.DURATION
                ),
                sel,
                args,
                "${CallLog.Calls.DATE} DESC"
            )?.use { c ->
                while (c.moveToNext() && out.size < limit) {
                    out.add(
                        CallLogEntry(
                            id = c.getLong(0),
                            name = c.getString(1).orEmpty(),
                            number = c.getString(2).orEmpty(),
                            type = c.getInt(3),
                            dateMs = c.getLong(4),
                            durationSec = c.getLong(5)
                        )
                    )
                }
            }
            out
        }.getOrDefault(emptyList())
    }

    fun deleteCallLogEntry(context: Context, id: Long): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALL_LOG) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return runCatching {
            context.contentResolver.delete(
                CallLog.Calls.CONTENT_URI,
                "${CallLog.Calls._ID} = ?",
                arrayOf(id.toString())
            ) > 0
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun listSimSlots(context: Context): List<SimSlotInfo> {
        if (!hasPhoneStatePermission(context)) return emptyList()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return emptyList()
        return runCatching {
            val tm = context.getSystemService(Context.TELECOM_SERVICE) as? TelecomManager ?: return emptyList()
            tm.callCapablePhoneAccounts.mapIndexed { idx, handle ->
                val acc = runCatching { tm.getPhoneAccount(handle) }.getOrNull()
                val label = acc?.label?.toString()?.ifBlank { "SIM ${idx + 1}" } ?: "SIM ${idx + 1}"
                SimSlotInfo(idx, label, handle)
            }
        }.getOrDefault(emptyList())
    }

    fun pickSimHandle(context: Context, simHint: String?): PhoneAccountHandle? {
        val slots = listSimSlots(context)
        if (slots.isEmpty()) return null
        val h = simHint?.trim()?.lowercase().orEmpty()
        if (h.isBlank()) return null
        return when {
            h.contains("1") -> slots.getOrNull(0)?.handle
            h.contains("2") -> slots.getOrNull(1)?.handle
            else -> slots.firstOrNull { it.label.lowercase().contains(h) }?.handle
        }
    }

    fun addContact(context: Context, name: String, number: String): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return runCatching {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.RawContacts.CONTENT_URI)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_TYPE, null)
                    .withValue(ContactsContract.RawContacts.ACCOUNT_NAME, null)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.StructuredName.DISPLAY_NAME, name.trim())
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(ContactsContract.Data.CONTENT_URI)
                    .withValueBackReference(ContactsContract.Data.RAW_CONTACT_ID, 0)
                    .withValue(ContactsContract.Data.MIMETYPE, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, number.trim())
                    .withValue(ContactsContract.CommonDataKinds.Phone.TYPE, ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE)
                    .build()
            )
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        }.getOrDefault(false)
    }

    fun updateContactNumber(context: Context, contactId: String, newNumber: String): Boolean {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) != PackageManager.PERMISSION_GRANTED) {
            return false
        }
        return runCatching {
            val ops = ArrayList<ContentProviderOperation>()
            ops.add(
                ContentProviderOperation.newUpdate(ContactsContract.Data.CONTENT_URI)
                    .withSelection(
                        "${ContactsContract.Data.CONTACT_ID} = ? AND ${ContactsContract.Data.MIMETYPE} = ?",
                        arrayOf(contactId, ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE)
                    )
                    .withValue(ContactsContract.CommonDataKinds.Phone.NUMBER, newNumber.trim())
                    .build()
            )
            context.contentResolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        }.getOrDefault(false)
    }

    fun contactLookupUri(contactId: String): Uri =
        Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_URI, contactId)

    /**
     * Hook stub for an optional future CallScreeningService role (intentionally not implemented now).
     */
    fun isCallScreeningRoleAvailable(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
}
