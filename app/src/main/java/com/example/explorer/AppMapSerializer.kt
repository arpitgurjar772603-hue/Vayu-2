package com.example.explorer

import com.example.core.PiiSanitizer
import com.example.data.AppMapEntity
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory

data class NormalizedElement(
    val label: String,
    val type: String,
    val cx: Float, // relative 0..1
    val cy: Float, // relative 0..1
    val w: Float,  // relative 0..1
    val h: Float,  // relative 0..1
    val clickable: Boolean = true
)

data class ExportedAppScreen(
    val screenName: String,
    val backMethod: String,
    val elements: List<NormalizedElement>
)

data class ExportedAppMap(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val versionCode: Long,
    val screens: List<ExportedAppScreen>
)

data class AppMapExportEnvelope(
    val schemaVersion: Int = 1,
    val exportedAtMs: Long = System.currentTimeMillis(),
    val apps: List<ExportedAppMap>
)

data class AppMapImportResult(
    val importedScreens: Int,
    val skippedVersionMismatchApps: List<String>,
    val error: String = ""
)

/**
 * Plain JSON exporter/importer for Explorer app maps.
 * - Uses relative 0..1 coordinates only (never raw pixels).
 * - Sanitizes all labels/names via PiiSanitizer before export.
 * - Checks installed app versionCode/versionName before reusing imported maps.
 */
object AppMapSerializer {

    private val moshi = Moshi.Builder().add(KotlinJsonAdapterFactory()).build()
    private val envelopeAdapter = moshi.adapter(AppMapExportEnvelope::class.java).indent("  ")
    private val screenElementsAdapter = moshi.adapter<List<NormalizedElement>>(
        com.squareup.moshi.Types.newParameterizedType(List::class.java, NormalizedElement::class.java)
    )

    fun encodeElements(elements: List<NormalizedElement>): String {
        val clean = elements.map { el ->
            el.copy(
                label = sanitizeLabel(el.label),
                cx = el.cx.coerceIn(0f, 1f),
                cy = el.cy.coerceIn(0f, 1f),
                w = el.w.coerceIn(0f, 1f),
                h = el.h.coerceIn(0f, 1f)
            )
        }
        return screenElementsAdapter.toJson(clean)
    }

    fun decodeElements(json: String): List<NormalizedElement> {
        return runCatching { screenElementsAdapter.fromJson(json).orEmpty() }.getOrDefault(emptyList())
    }

    fun exportToJson(maps: List<AppMapEntity>): String {
        val grouped = maps.groupBy { it.packageName }
        val apps = grouped.map { (pkg, entries) ->
            val first = entries.first()
            ExportedAppMap(
                packageName = pkg,
                appName = sanitizeLabel(first.appName),
                versionName = first.versionName,
                versionCode = first.versionCode,
                screens = entries.map { entry ->
                    ExportedAppScreen(
                        screenName = sanitizeLabel(entry.screenName),
                        backMethod = entry.backMethod.ifBlank { "system_back" },
                        elements = decodeElements(entry.elementsJson).map { el ->
                            el.copy(
                                label = sanitizeLabel(el.label),
                                cx = el.cx.coerceIn(0f, 1f),
                                cy = el.cy.coerceIn(0f, 1f),
                                w = el.w.coerceIn(0f, 1f),
                                h = el.h.coerceIn(0f, 1f)
                            )
                        }
                    )
                }
            )
        }
        return envelopeAdapter.toJson(AppMapExportEnvelope(schemaVersion = 1, apps = apps))
    }

    fun importFromJson(
        json: String,
        installedVersionLookup: (packageName: String) -> Pair<String, Long>?
    ): Pair<List<AppMapEntity>, AppMapImportResult> {
        val envelope = runCatching { envelopeAdapter.fromJson(json) }.getOrNull()
            ?: return emptyList<AppMapEntity>() to AppMapImportResult(0, emptyList(), "Invalid JSON format")
        if (envelope.schemaVersion < 1) {
            return emptyList<AppMapEntity>() to AppMapImportResult(0, emptyList(), "Unsupported schema version")
        }
        val accepted = mutableListOf<AppMapEntity>()
        val skipped = mutableListOf<String>()
        val now = System.currentTimeMillis()
        for (app in envelope.apps) {
            val installed = installedVersionLookup(app.packageName)
            val versionMatches = installed != null &&
                (installed.second == app.versionCode || (app.versionCode <= 0L && installed.first == app.versionName))
            if (!versionMatches) {
                skipped.add("${app.appName} (${app.packageName} v${app.versionName})")
                continue
            }
            for (scr in app.screens) {
                accepted.add(
                    AppMapEntity(
                        packageName = app.packageName,
                        appName = sanitizeLabel(app.appName),
                        versionName = app.versionName,
                        versionCode = app.versionCode,
                        screenName = sanitizeLabel(scr.screenName),
                        elementsJson = encodeElements(scr.elements),
                        backMethod = scr.backMethod.ifBlank { "system_back" },
                        updatedAtMs = now
                    )
                )
            }
        }
        return accepted to AppMapImportResult(
            importedScreens = accepted.size,
            skippedVersionMismatchApps = skipped
        )
    }

    fun sanitizeLabel(raw: String): String {
        var text = PiiSanitizer.sanitize(raw).trim()
        // Strip phone numbers and emails before exporting shared app maps
        text = text.replace(Regex("\\b\\+?\\d[\\d\\s-]{7,}\\d\\b"), "[NUMBER]")
        text = text.replace(Regex("[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}"), "[EMAIL]")
        return text.take(120)
    }
}
