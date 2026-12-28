package com.example.camerax86.settings

import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.camerax86.logging.AppLog
import com.example.camerax86.logging.LogLevel
import com.example.camerax86.processing.Look
import com.example.camerax86.processing.LookProperty
import com.example.camerax86.processing.ProcessingProfile
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

private const val KEY = "presets"
const val PRESET_NAME_LIMIT = 24

/** The looks that the user saved, as JSON: `[{"id": …, "name": …, "look": {"exposure": 0.15, …}, "lite": true}]`. */
class PresetStore(
    private val prefs: SharedPreferences,
    /** Told about every preset that can't be read. */
    private val report: (Throwable) -> Unit = {
        AppLog.write(LogLevel.ERROR, "Presets", "Couldn't read a saved preset: $it")
    }
) {
    /** In the order they were saved. */
    fun load(): List<ProcessingProfile> {
        val saved = prefs.getString(KEY, null) ?: return emptyList()
        return try {
            val list = JSONArray(saved)
            // One that can't be read shouldn't take the others with it.
            (0 until list.length()).mapNotNull { i ->
                runCatching { read(list.getJSONObject(i)) }.onFailure(report).getOrNull()
            }.distinctBy { it.id }
        } catch (e: Exception) {
            report(e)
            emptyList()
        }
    }

    /** The id is new and never changes, so renaming doesn't lose the selection. */
    fun add(name: String, look: Look): ProcessingProfile {
        val preset = ProcessingProfile("preset_${UUID.randomUUID()}", name.trim(), look)
        save(load() + preset)
        return preset
    }

    /** Does nothing if [id] isn't a preset, so the built-in profiles are safe. */
    fun rename(id: String, name: String) =
        save(load().map { if (it.id == id) ProcessingProfile(id, name.trim(), it.look) else it })

    fun delete(id: String) = save(load().filter { it.id != id })

    private fun save(presets: List<ProcessingProfile>) {
        val list = JSONArray()
        for (preset in presets) {
            val look = JSONObject()
            LookProperty.entries.forEach { property ->
                val value = preset.look?.get(property) ?: property.neutral
                if (value != property.neutral) look.put(property.key, value.toDouble())
            }
            list.put(
                JSONObject().put("id", preset.id).put("name", preset.label).put("look", look)
                    .put("lite", preset.look?.lite == true)
            )
        }
        prefs.edit { putString(KEY, list.toString()) }
    }

    private fun read(preset: JSONObject): ProcessingProfile {
        val values = preset.getJSONObject("look")
        val look = LookProperty.entries.filter { values.has(it.key) }
            .map { it to values.getDouble(it.key).toFloat() }
        // Older versions had no lite looks.
        val lite = preset.has("lite") && preset.getBoolean("lite")
        return ProcessingProfile(
            preset.getString("id"), preset.getString("name"), Look(*look.toTypedArray()).lite(lite)
        )
    }
}

/**
 * What is wrong with a preset's [name], or null if it can be used.
 *
 * @param others the profiles it has to differ from
 */
fun presetNameProblem(name: String, others: List<ProcessingProfile>): String? = when {
    name.isBlank() -> "Enter a name"
    name.trim().length > PRESET_NAME_LIMIT -> "Too long, $PRESET_NAME_LIMIT characters at most"
    others.any { it.label.equals(name.trim(), ignoreCase = true) } -> "That name is taken"
    else -> null
}
