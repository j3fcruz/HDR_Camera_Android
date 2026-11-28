package com.patronhubdevs.intelligenthdr.core.data

import android.content.Context
import com.patronhubdevs.intelligenthdr.settings.AlignChoice
import com.patronhubdevs.intelligenthdr.settings.CaptureRatio
import com.patronhubdevs.intelligenthdr.settings.HdrSettings
import com.patronhubdevs.intelligenthdr.settings.ResolutionPreset

/** SharedPreferences-backed settings. Anything unreadable falls back to the default, and every load passes through [HdrSettings.validated]. */
class SettingsStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("hdr_settings", Context.MODE_PRIVATE)

    fun load(): HdrSettings {
        val d = HdrSettings()
        return HdrSettings(
            bracketCount = prefs.getInt("bracketCount", d.bracketCount),
            bracketStepEv = prefs.getFloat("bracketStepEv", d.bracketStepEv),
            resolution = enumOr(prefs.getString("resolution", null), d.resolution),
            saveOriginal = prefs.getBoolean("saveOriginal", d.saveOriginal),
            includeLocation = prefs.getBoolean("includeLocation", d.includeLocation),
            jpegQuality = prefs.getInt("jpegQuality", d.jpegQuality),
            align = enumOr(prefs.getString("align", null), d.align),
            denoise = prefs.getBoolean("denoise", d.denoise),
            denoiseStrength = prefs.getFloat("denoiseStrength", d.denoiseStrength),
            sharpen = prefs.getBoolean("sharpen", d.sharpen),
            sharpenAmount = prefs.getFloat("sharpenAmount", d.sharpenAmount),
            toneDetail = prefs.getFloat("toneDetail", d.toneDetail),
            shadowLift = prefs.getFloat("shadowLift", d.shadowLift),
            highlightCompress = prefs.getFloat("highlightCompress", d.highlightCompress),
            saturation = prefs.getFloat("saturation", d.saturation),
            grayWorldWb = prefs.getBoolean("grayWorldWb", d.grayWorldWb),
            noiseA = prefs.getFloat("noiseA", d.noiseA),
            noiseB = prefs.getFloat("noiseB", d.noiseB),
            ratio = enumOr(prefs.getString("ratio", null), d.ratio),
        ).validated()
    }

    fun save(s: HdrSettings) {
        val v = s.validated()
        prefs.edit()
            .putInt("bracketCount", v.bracketCount).putFloat("bracketStepEv", v.bracketStepEv).putString("resolution", v.resolution.name)
            .putBoolean("saveOriginal", v.saveOriginal).putBoolean("includeLocation", v.includeLocation).putInt("jpegQuality", v.jpegQuality)
            .putString("align", v.align.name).putBoolean("denoise", v.denoise).putFloat("denoiseStrength", v.denoiseStrength)
            .putBoolean("sharpen", v.sharpen).putFloat("sharpenAmount", v.sharpenAmount).putFloat("toneDetail", v.toneDetail)
            .putFloat("shadowLift", v.shadowLift).putFloat("highlightCompress", v.highlightCompress).putFloat("saturation", v.saturation).putBoolean("grayWorldWb", v.grayWorldWb)
            .putFloat("noiseA", v.noiseA).putFloat("noiseB", v.noiseB).putString("ratio", v.ratio.name)
            .apply()
    }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E = enumValues<E>().firstOrNull { it.name == name } ?: default
}
