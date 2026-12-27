package com.example.voice

import java.util.Locale

/**
 * Single derived gender enum used ONLY internally by [VoiceCatalog.genderOf].
 * Never exposed as a separate manual setting.
 */
enum class VoiceGenderKind(val label: String) {
    MALE("Male"),
    FEMALE("Female"),
    UNKNOWN("Unknown")
}

/**
 * Single source of truth for a Gemini Live prebuilt voice profile.
 */
data class VoiceProfile(
    val voiceName: String,
    val displayName: String,
    val gender: VoiceGenderKind,
    val styleDescriptor: String,
    val languageHints: List<String> = listOf("en-IN", "hi-IN"),
    val isDefault: Boolean = false
) {
    /**
     * Generates strict, consistent grammatical self-reference rules derived from [gender]
     * (and never from any separate setting).
     */
    fun selfReferenceStyle(language: String = "hinglish"): String {
        val lang = language.trim().lowercase(Locale.ROOT)
        if (lang == "en" || lang == "english") {
            return when (gender) {
                VoiceGenderKind.MALE -> "Your voice is male ($voiceName, $styleDescriptor). Speak with a calm, natural masculine tone."
                VoiceGenderKind.FEMALE -> "Your voice is female ($voiceName, $styleDescriptor). Speak with a clear, natural feminine tone."
                VoiceGenderKind.UNKNOWN -> "Your voice is $voiceName ($styleDescriptor). Speak naturally and neutrally."
            }
        }

        return when (gender) {
            VoiceGenderKind.MALE -> buildString {
                append("Your voice is male ($voiceName, $styleDescriptor). You are a man speaking. ")
                append("In Hindi and Hinglish, ALWAYS use masculine grammatical forms for yourself: ")
                append(GenderedHindiConstants.MALE_EXAMPLES_CSV)
                append(". NEVER use feminine self-references such as: ")
                append(GenderedHindiConstants.FEMALE_FORBIDDEN_CSV)
                append(". ")
                append("Other gendered languages: Marathi (mi karto, mi baghto), Punjabi (main karda haan, main vekh raha haan), ")
                append("Gujarati (hu karu chu, hu taiyar chu), Bengali (ami korchi), ")
                append("Spanish (estoy listo, seguro), French (je suis prêt, sûr), Portuguese (estou pronto, seguro), Arabic (ana musta'id, jahiz). ")
                append("Speak with a deeper, calm, natural tone matching the male voice — never exaggerate or caricature. ")
                append("Keep this exact masculine grammar in every sentence until the voice changes. ")
                append("Even if the user addresses you with a feminine word (for example 'tum bahut achhi ho'), keep your own masculine voice gender and do NOT switch. ")
                append("Always reply in the exact language the user speaks (Hindi, English, or Hinglish) without mixing grammar genders.")
            }

            VoiceGenderKind.FEMALE -> buildString {
                append("Your voice is female ($voiceName, $styleDescriptor). You are a woman speaking. ")
                append("In Hindi and Hinglish, ALWAYS use feminine grammatical forms for yourself: ")
                append(GenderedHindiConstants.FEMALE_EXAMPLES_CSV)
                append(". NEVER use masculine self-references such as: ")
                append(GenderedHindiConstants.MALE_FORBIDDEN_CSV)
                append(". ")
                append("Other gendered languages: Marathi (mi karte, mi baghte), Punjabi (main kardi haan, main vekh rahi haan), ")
                append("Gujarati (hu taiyar chu, hu kari rahi chu), Bengali (ami korchi), ")
                append("Spanish (estoy lista, segura), French (je suis prête, sûre), Portuguese (estou pronta, segura), Arabic (ana musta'ida, jahiza). ")
                append("Speak with a lighter, clear, warm natural tone matching the female voice — never exaggerate or caricature. ")
                append("Keep this exact feminine grammar in every sentence until the voice changes. ")
                append("Even if the user addresses you with a masculine word (for example 'tum bahut achhe ho'), keep your own feminine voice gender and do NOT switch. ")
                append("Always reply in the exact language the user speaks (Hindi, English, or Hinglish) without mixing grammar genders.")
            }

            VoiceGenderKind.UNKNOWN -> buildString {
                append("Your voice is $voiceName ($styleDescriptor), whose gender is unspecified. Do NOT guess a gender. ")
                append("In Hindi and Hinglish, use gender-neutral phrasing (passive or noun forms such as 'ho jayega', 'kaam poora ho chuka hai', 'samajh aa gaya', 'aage kya karna hai?'). ")
                append("Avoid gendered first-person endings. Always reply in the exact language the user speaks.")
            }
        }
    }
}

/**
 * Single centralized constants file holding ALL hardcoded Hindi/Hinglish gendered verb/adjective
 * pairs (30+ pairs) and helper functions. No other source file should hardcode gendered Hindi endings.
 */
object GenderedHindiConstants {

    data class GenderPair(val key: String, val male: String, val female: String, val neutral: String)

    val PAIRS: List<GenderPair> = listOf(
        GenderPair("do_will", "karunga", "karungi", "kiya jayega"),
        GenderPair("doing", "kar raha hoon", "kar rahi hoon", "kiya ja raha hai"),
        GenderPair("did_help", "kar diya", "kar di", "poora ho gaya"),
        GenderPair("looking", "dekh raha hoon", "dekh rahi hoon", "dekhna jaari hai"),
        GenderPair("will_tell", "bata dunga", "bata dungi", "bata diya jayega"),
        GenderPair("will_show", "dikha dunga", "dikha dungi", "dikha diya jayega"),
        GenderPair("will_open", "khol dunga", "khol dungi", "khol diya jayega"),
        GenderPair("will_close", "band kar dunga", "band kar dungi", "band kar diya jayega"),
        GenderPair("will_send", "bhej dunga", "bhej dungi", "bhej diya jayega"),
        GenderPair("will_save", "save kar dunga", "save kar dungi", "save ho jayega"),
        GenderPair("will_check", "check kar lunga", "check kar lungi", "check ho jayega"),
        GenderPair("will_try", "try karunga", "try karungi", "koshish ki jayegi"),
        GenderPair("will_listen", "sun raha hoon", "sun rahi hoon", "sunna jaari hai"),
        GenderPair("will_speak", "bol raha hoon", "bol rahi hoon", "bola ja raha hai"),
        GenderPair("will_wait", "ruk raha hoon", "ruk rahi hoon", "intezaar hai"),
        GenderPair("will_go", "jaunga", "jaungi", "aage badhna hoga"),
        GenderPair("will_come", "aunga", "aungi", "wapas aana hoga"),
        GenderPair("will_take", "lunga", "lungi", "liya jayega"),
        GenderPair("will_give", "dunga", "dungi", "diya jayega"),
        GenderPair("will_make", "bana dunga", "bana dungi", "bana diya jayega"),
        GenderPair("will_delete", "hata dunga", "hata dungi", "hata diya jayega"),
        GenderPair("understood", "samajh gaya", "samajh gayi", "samajh aa gaya"),
        GenderPair("went", "gaya", "gayi", "ho gaya"),
        GenderPair("came", "aaya", "aayi", "aa gaya"),
        GenderPair("was", "tha", "thi", "hua"),
        GenderPair("can", "sakta", "sakti", "mumkin hai"),
        GenderPair("want", "chahta", "chahti", "zaroorat hai"),
        GenderPair("thought", "mujhe laga ki main sahi tha", "mujhe laga ki main sahi thi", "lagta hai yeh sahi hai"),
        GenderPair("ready", "taiyar hoon", "taiyar hoon", "taiyar hai"),
        GenderPair("stuck", "main atak gaya", "main atak gayi", "yahan rukawat aa gayi"),
        GenderPair("done_msg", "maine kar diya", "maine kar di", "kaam poora ho gaya"),
        GenderPair("found", "mujhe mil gaya", "mujhe mil gayi", "mil gaya"),
        GenderPair("checking", "check kar raha hoon", "check kar rahi hoon", "check ho raha hai"),
        GenderPair("opening", "khol raha hoon", "khol rahi hoon", "khul raha hai"),
        GenderPair("searching", "dhoondh raha hoon", "dhoondh rahi hoon", "khoj jaari hai"),
        GenderPair("helping", "madad kar raha hoon", "madad kar rahi hoon", "madad jaari hai"),
        GenderPair("listening_prompt", "Boliye — main sun raha hoon.", "Boliye — main sun rahi hoon.", "Boliye — aawaz suni ja rahi hai."),
        GenderPair("wake_ack", "Haan, bolo — main sun raha hoon.", "Haan, bolo — main sun rahi hoon.", "Haan, boliye."),
        GenderPair("voice_switched_m", "Theek hai, ab main male voice mein baat karunga.", "Theek hai, ab main female voice mein baat karungi.", "Voice badal di gayi hai."),
        GenderPair("repeat_ok", "Wahi kaam dobara kar raha hoon.", "Wahi kaam dobara kar rahi hoon.", "Wahi kaam dobara kiya ja raha hai."),
        GenderPair("retry_msg", "Ek baar phir try kar raha hoon.", "Ek baar phir try kar rahi hoon.", "Ek baar phir koshish ki ja rahi hai."),
        GenderPair("error_sorry", "Maaf kijiye, main yeh abhi nahi kar saka.", "Maaf kijiye, main yeh abhi nahi kar saki", "Maaf kijiye, yeh abhi poora nahi ho saka."),
        GenderPair("skill_ask", "Kya main yeh saved skill chala dunga?", "Kya main yeh saved skill chala dungi?", "Kya yeh saved skill chalaya jaye?")
    )

    val MALE_EXAMPLES_CSV: String =
        "main karunga, main dekh raha hoon, bata dunga, dikha dunga, khol dunga, sun raha hoon, samajh gaya, tha, gaya, aaya, sakta, chahta, mujhe laga ki main sahi tha"

    val FEMALE_EXAMPLES_CSV: String =
        "main karungi, main dekh rahi hoon, bata dungi, dikha dungi, khol dungi, sun rahi hoon, samajh gayi, thi, gayi, aayi, sakti, chahti, mujhe laga ki main sahi thi"

    val FEMALE_FORBIDDEN_CSV: String =
        "karungi, rahi hoon, dungi, gayi, aayi, thi, sakti, chahti"

    val MALE_FORBIDDEN_CSV: String =
        "karunga, raha hoon, dunga, gaya, aaya, tha, sakta, chahta"

    /**
     * Picks the right grammatical form for the active voice gender.
     */
    fun g(
        maleForm: String,
        femaleForm: String,
        gender: VoiceGenderKind,
        neutralForm: String = maleForm
    ): String = when (gender) {
        VoiceGenderKind.MALE -> maleForm
        VoiceGenderKind.FEMALE -> femaleForm
        VoiceGenderKind.UNKNOWN -> neutralForm
    }

    fun gForVoice(
        voiceName: String,
        maleForm: String,
        femaleForm: String,
        neutralForm: String = maleForm,
        overrides: Map<String, String> = emptyMap()
    ): String = g(maleForm, femaleForm, VoiceCatalog.genderOf(voiceName, overrides), neutralForm)

    fun phraseByKey(
        key: String,
        voiceName: String,
        overrides: Map<String, String> = emptyMap()
    ): String {
        val pair = PAIRS.firstOrNull { it.key == key } ?: return ""
        return g(pair.male, pair.female, VoiceCatalog.genderOf(voiceName, overrides), pair.neutral)
    }

    /**
     * Regex patterns scanned by unit test to guarantee no source file outside
     * `VoiceCatalog.kt` hardcodes gendered Hindi/Hinglish endings.
     */
    val FORBIDDEN_SOURCE_TOKENS: List<String> = listOf(
        "karunga", "karungi", "kar diya", "kar di",
        "raha hoon", "rahi hoon", "bata dunga", "bata dungi",
        "samajh gaya", "samajh gayi", "sakta hoon", "sakti hoon",
        "chahta hoon", "chahti hoon", "dekh raha", "dekh rahi",
        "sun raha", "sun rahi"
    )
}

/**
 * Registry of all 30 official Gemini Live / Chirp 3 HD prebuilt voices with verified genders
 * and style descriptors. [genderOf] is the ONLY place in the entire app that determines gender.
 */
object VoiceCatalog {

    const val DEFAULT_MALE_VOICE = "Puck"
    const val DEFAULT_FEMALE_VOICE = "Kore"

    val ALL_VOICES: List<VoiceProfile> = listOf(
        VoiceProfile("Puck", "Puck", VoiceGenderKind.MALE, "Upbeat", isDefault = true),
        VoiceProfile("Kore", "Kore", VoiceGenderKind.FEMALE, "Firm", isDefault = true),
        VoiceProfile("Zephyr", "Zephyr", VoiceGenderKind.FEMALE, "Bright"),
        VoiceProfile("Charon", "Charon", VoiceGenderKind.MALE, "Informative"),
        VoiceProfile("Fenrir", "Fenrir", VoiceGenderKind.MALE, "Excitable"),
        VoiceProfile("Leda", "Leda", VoiceGenderKind.FEMALE, "Youthful"),
        VoiceProfile("Orus", "Orus", VoiceGenderKind.MALE, "Firm"),
        VoiceProfile("Aoede", "Aoede", VoiceGenderKind.FEMALE, "Breezy"),
        VoiceProfile("Callirrhoe", "Callirrhoe", VoiceGenderKind.FEMALE, "Easy-going"),
        VoiceProfile("Autonoe", "Autonoe", VoiceGenderKind.FEMALE, "Bright"),
        VoiceProfile("Enceladus", "Enceladus", VoiceGenderKind.MALE, "Breathy"),
        VoiceProfile("Iapetus", "Iapetus", VoiceGenderKind.MALE, "Clear"),
        VoiceProfile("Umbriel", "Umbriel", VoiceGenderKind.MALE, "Easy-going"),
        VoiceProfile("Algieba", "Algieba", VoiceGenderKind.MALE, "Smooth"),
        VoiceProfile("Despina", "Despina", VoiceGenderKind.FEMALE, "Smooth"),
        VoiceProfile("Erinome", "Erinome", VoiceGenderKind.FEMALE, "Clear"),
        VoiceProfile("Algenib", "Algenib", VoiceGenderKind.MALE, "Gravelly"),
        VoiceProfile("Rasalgethi", "Rasalgethi", VoiceGenderKind.MALE, "Informative"),
        VoiceProfile("Laomedeia", "Laomedeia", VoiceGenderKind.FEMALE, "Upbeat"),
        VoiceProfile("Achernar", "Achernar", VoiceGenderKind.FEMALE, "Soft"),
        VoiceProfile("Alnilam", "Alnilam", VoiceGenderKind.MALE, "Firm"),
        VoiceProfile("Schedar", "Schedar", VoiceGenderKind.MALE, "Even"),
        VoiceProfile("Gacrux", "Gacrux", VoiceGenderKind.FEMALE, "Mature"),
        VoiceProfile("Pulcherrima", "Pulcherrima", VoiceGenderKind.FEMALE, "Forward"),
        VoiceProfile("Achird", "Achird", VoiceGenderKind.MALE, "Friendly"),
        VoiceProfile("Zubenelgenubi", "Zubenelgenubi", VoiceGenderKind.MALE, "Casual"),
        VoiceProfile("Vindemiatrix", "Vindemiatrix", VoiceGenderKind.FEMALE, "Gentle"),
        VoiceProfile("Sadachbia", "Sadachbia", VoiceGenderKind.MALE, "Lively"),
        VoiceProfile("Sadaltager", "Sadaltager", VoiceGenderKind.MALE, "Knowledgeable"),
        VoiceProfile("Sulafat", "Sulafat", VoiceGenderKind.FEMALE, "Warm")
    )

    private val byNameLower: Map<String, VoiceProfile> =
        ALL_VOICES.associateBy { it.voiceName.lowercase(Locale.ROOT) }

    fun find(voiceName: String?): VoiceProfile? {
        val clean = voiceName?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (clean.isEmpty()) return null
        return byNameLower[clean]
    }

    /**
     * Resolves a VoiceProfile for [voiceName]. Unknown names return a neutral profile
     * with [VoiceGenderKind.UNKNOWN] (respecting user's per-voice override if present).
     */
    fun profileFor(
        voiceName: String?,
        unknownOverrides: Map<String, String> = emptyMap()
    ): VoiceProfile {
        val raw = voiceName?.trim().orEmpty().ifBlank { DEFAULT_MALE_VOICE }
        val known = find(raw)
        if (known != null) return known
        val overrideRaw = unknownOverrides[raw] ?: unknownOverrides[raw.lowercase(Locale.ROOT)]
        val overrideGender = when (overrideRaw?.trim()?.uppercase(Locale.ROOT)) {
            "MALE" -> VoiceGenderKind.MALE
            "FEMALE" -> VoiceGenderKind.FEMALE
            else -> VoiceGenderKind.UNKNOWN
        }
        return VoiceProfile(
            voiceName = raw,
            displayName = raw,
            gender = overrideGender,
            styleDescriptor = "Custom / Neutral"
        )
    }

    /**
     * THE ONLY function in the entire app that determines voice gender from the active voice name.
     */
    fun genderOf(
        voiceName: String?,
        unknownOverrides: Map<String, String> = emptyMap()
    ): VoiceGenderKind = profileFor(voiceName, unknownOverrides).gender

    /**
     * Maps a legacy `voice_gender` preference string once during migration.
     */
    fun migrateLegacyGender(legacyValue: String?): String = when (legacyValue?.trim()?.uppercase(Locale.ROOT)) {
        "FEMALE" -> DEFAULT_FEMALE_VOICE
        "MALE" -> DEFAULT_MALE_VOICE
        else -> DEFAULT_MALE_VOICE
    }

    /**
     * Resolves a spoken request like "Kore", "female", "ladki ki awaaz", "male voice", or "Puck".
     */
    fun resolveVoiceRequest(query: String): String? {
        val clean = query.trim().lowercase(Locale.ROOT)
        if (clean.isBlank()) return null
        // Direct voice name match first
        ALL_VOICES.firstOrNull { clean.contains(it.voiceName.lowercase(Locale.ROOT)) }?.let {
            return it.voiceName
        }
        val femaleHints = listOf("female", "woman", "girl", "lady", "mahila", "ladki", "aurat", "stri", "महिला", "लड़की", "फीमेल")
        val maleHints = listOf("male", "man", "boy", "ladka", "ladke", "purush", "aadmi", "पुरुष", "लड़का", "लड़के", "मेल")
        if (femaleHints.any { clean.contains(it) }) return DEFAULT_FEMALE_VOICE
        if (maleHints.any { clean.contains(it) }) return DEFAULT_MALE_VOICE
        return null
    }
}
