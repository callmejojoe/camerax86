package com.example.camerax86.video

import android.os.Build
import android.util.Size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.camerax86.capabilities.VideoCaps
import com.example.camerax86.capabilities.bitratesFor
import com.example.camerax86.capabilities.optionsFor
import com.example.camerax86.settings.VideoSettingsStore

/**
 * Decides how to record something and what to fall back to, and remembers which ways worked and
 * which didn't on this phone.
 *
 * @param caps of the current lens
 * @param bitrateFor what the user wants for a size and codec
 */
class VideoPlanner(
    private val store: VideoSettingsStore,
    private val caps: () -> VideoCaps?,
    private val bitrateFor: (VideoOption, VideoCodec) -> Int
) {
    /** Without what older versions tried, which means nothing any more. */
    private var failedPaths by mutableStateOf(
        store.failedPaths.filterTo(mutableSetOf()) { key -> RecordPath.entries.any { " ${it.name} " in key } }.toSet()
    )
    private var goodPaths = store.goodPaths

    val failedCount get() = failedPaths.size
    val summary get() = "Failed earlier: ${failedPaths.ifEmpty { "nothing" }}, worked: ${goodPaths.ifEmpty { "nothing" }}"

    /** Has the firmware in it, because an update may fix or break things. */
    private fun pathKey(option: VideoOption, codec: VideoCodec, path: RecordPath) =
        "${caps()?.lens?.cameraId} ${option.key} ${codec.name} ${path.name} ${Build.FINGERPRINT}"

    private fun keyOf(plan: RecordPlan) = pathKey(plan.option, plan.codec, plan.path)

    private val cameraSizes get() = caps()?.previewSizes.orEmpty().map { it.width to it.height }

    private fun allPaths(option: VideoOption): List<RecordPath> {
        val sizes = cameraSizes
        return pathsFor(option, option.width to option.height in sizes, largerSize(sizes, option) != null)
    }

    /** What to ask the camera for. */
    fun inputSize(option: VideoOption, path: RecordPath): Size {
        val larger = if (path == RecordPath.LARGER) largerSize(cameraSizes, option) else null
        return Size(larger?.first ?: option.width, larger?.second ?: option.height)
    }

    /** The one to try first, so the viewfinder can run on it before recording. */
    fun pathFor(option: VideoOption, codec: VideoCodec) = pathsToTry(option, codec).first()

    /** The one that worked before, then those that haven't failed. All of them if none is left. */
    private fun pathsToTry(option: VideoOption, codec: VideoCodec): List<RecordPath> {
        val all = allPaths(option)
        val good = all.filter { pathKey(option, codec, it) in goodPaths }
        return (good + all.filter { pathKey(option, codec, it) !in failedPaths }).distinct().ifEmpty { all }
    }

    private fun planFor(option: VideoOption, codec: VideoCodec, sound: Boolean) =
        RecordPlan(option, codec, bitrateFor(option, codec), sound, pathFor(option, codec))

    private fun RecordPlan.withDefaultBitrate() =
        copy(bitrate = defaultBitrate(option, codec, caps().bitratesFor(codec)))

    /**
     * Everything to try, in order: what was asked for in every way there is, then with the default
     * bitrate, then the last size that worked, then without sound.
     */
    fun plansFor(option: VideoOption, codec: VideoCodec, sound: Boolean): List<RecordPlan> {
        // Picked again after every way failed: give all of them another chance.
        val all = allPaths(option).map { pathKey(option, codec, it) }
        if (failedPaths.containsAll(all)) saveFailed(failedPaths - all.toSet())
        val asked = planFor(option, codec, sound)
        val revert = revertPlan(asked)
        return (pathsToTry(option, codec).map { asked.copy(path = it) } +
            listOfNotNull(asked.withDefaultBitrate(), revert, revert?.withDefaultBitrate()) +
            listOfNotNull(asked, revert).map { it.copy(sound = false) }).distinct()
    }

    /** What to go back to if [plan] fails: the last size that worked, or else another safe one. */
    fun revertPlan(plan: RecordPlan): RecordPlan? {
        val caps = caps() ?: return null
        val last = store.lastWorking(caps.lens.facing)?.let { (key, codec) ->
            caps.optionsFor(codec).find { it.key == key }?.let { planFor(it, codec, plan.sound) }
        }
        if (last != null && !last.sameSizeAs(plan)) return last
        val codec = VideoCodec.H264.takeIf { it in caps.codecs } ?: caps.codecs.firstOrNull() ?: return null
        return caps.optionsFor(codec).filter { it.group == VideoGroup.SAFE }
            .map { planFor(it, codec, plan.sound) }.firstOrNull { !it.sameSizeAs(plan) }
    }

    fun hasWorked(plan: RecordPlan) = keyOf(plan) in goodPaths

    /** Remembers a correct file. Returns what failed before it, if this is the first one. */
    fun rememberSuccess(plan: RecordPlan): Set<RecordPath> {
        val failed = failedPathsOf(plan) - plan.path
        caps()?.let { store.saveWorking(it.lens.facing, plan.option.key, plan.codec) }
        val key = keyOf(plan)
        if (key in goodPaths) return emptySet()
        saveFailed(failedPaths - key)
        goodPaths = goodPaths + key
        store.goodPaths = goodPaths
        return failed
    }

    fun rememberFailure(plan: RecordPlan) = saveFailed(failedPaths + keyOf(plan))

    fun failedPathsOf(plan: RecordPlan) = allPaths(plan.option)
        .filter { pathKey(plan.option, plan.codec, it) in failedPaths }.toSet()

    fun pathsLeft(plan: RecordPlan) = allPaths(plan.option) - failedPathsOf(plan)

    /** Every size starts with the simplest way again. Returns what was forgotten. */
    fun forgetFailures(): Set<String> = failedPaths.also { saveFailed(emptySet()) }

    private fun saveFailed(paths: Set<String>) {
        failedPaths = paths
        store.failedPaths = paths
    }
}
