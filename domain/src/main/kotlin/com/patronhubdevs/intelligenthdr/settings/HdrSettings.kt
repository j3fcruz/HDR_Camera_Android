package com.patronhubdevs.intelligenthdr.settings

enum class ResolutionPreset(val label: String, val width: Int, val height: Int) {
    FAST("Fast (~2 MP)", 1600, 1200),
    BALANCED("Balanced (~3 MP)", 2048, 1536),
    HIGH("High (~6 MP)", 2880, 2160);
    val megapixels: Double get() = width.toDouble() * height / 1_000_000.0
}

enum class AlignChoice { NONE, TRANSLATION, SIMILARITY }

/** All user-tunable HDR options. [validated] clamps every field so corrupt stored values can never reach the native engine. */
data class HdrSettings(
    val bracketCount: Int = 3,
    val bracketStepEv: Float = 2f,
    val resolution: ResolutionPreset = ResolutionPreset.BALANCED,
    val saveOriginal: Boolean = true,
    val includeLocation: Boolean = false,      // privacy: GPS is never copied unless the user opts in
    val jpegQuality: Int = 95,
    val align: AlignChoice = AlignChoice.SIMILARITY,
    val denoise: Boolean = true,
    val denoiseStrength: Float = 1f,
    val sharpen: Boolean = true,
    val sharpenAmount: Float = 0.6f,
    val toneDetail: Float = 1f,
    val shadowLift: Float = 0.15f,
    val highlightCompress: Float = 0f,
    val saturation: Float = 0.9f,
    val grayWorldWb: Boolean = false,          // camera JPEGs are already white-balanced by the ISP; extra gray-world correction is opt-in
    val noiseA: Float = 1.5e-4f,               // uncalibrated defaults: variance(L) = a*L + b in median-exposure units
    val noiseB: Float = 1e-6f,
    val ratio: CaptureRatio = CaptureRatio.R4_3,   // photo shape; R4_3 = full sensor, others crop the preview and the photo identically
) {
    fun validated(): HdrSettings = copy(
        bracketCount = bracketCount.coerceIn(1, 7),
        bracketStepEv = bracketStepEv.coerceIn(0.5f, 3f),
        jpegQuality = jpegQuality.coerceIn(60, 100),
        denoiseStrength = denoiseStrength.coerceIn(0f, 3f),
        sharpenAmount = sharpenAmount.coerceIn(0f, 2f),
        toneDetail = toneDetail.coerceIn(0.5f, 3f),
        shadowLift = shadowLift.coerceIn(0f, 1f),
        highlightCompress = highlightCompress.coerceIn(0f, 1f),
        saturation = saturation.coerceIn(0f, 1.5f),
        noiseA = noiseA.coerceIn(0f, 0.05f),
        noiseB = noiseB.coerceIn(1e-9f, 0.01f),
    )
}

/** Memory budgeting. Native memory per HDR job is (frames + 2) float-RGB buffers of w*h*3*4 bytes. */
object DeviceBudget {
    fun defaultResolution(totalRamMb: Int, lowRamDevice: Boolean): ResolutionPreset = when {
        lowRamDevice || totalRamMb < 3_000 -> ResolutionPreset.FAST
        else -> ResolutionPreset.BALANCED
    }
    fun maxFrames(totalRamMb: Int, lowRamDevice: Boolean): Int = when {
        lowRamDevice || totalRamMb < 2_000 -> 3
        totalRamMb < 4_000 -> 5
        else -> 7
    }
    fun nativeBytes(res: ResolutionPreset, frames: Int): Long = (frames + 2L) * res.width * res.height * 3 * 4
    /** True when the job needs at most a third of the memory the system reports as currently available. */
    fun fits(res: ResolutionPreset, frames: Int, availableMb: Long): Boolean = nativeBytes(res, frames) * 3 <= availableMb * 1_048_576L
    /** Same test for actual frame dimensions (the camera may deliver a size other than the preset). */
    fun fitsPixels(width: Int, height: Int, frames: Int, availableMb: Long): Boolean = (frames + 2L) * width * height * 12L * 3 <= availableMb * 1_048_576L
    /** Largest preset (not above [wanted]) that fits, or null if even FAST does not. */
    fun fit(wanted: ResolutionPreset, frames: Int, availableMb: Long): ResolutionPreset? =
        ResolutionPreset.entries.filter { it.ordinal <= wanted.ordinal }.sortedByDescending { it.ordinal }.firstOrNull { fits(it, frames, availableMb) }
}

/**
 * Starting point for editing an ALREADY finished photo in the HDR Studio. The photo has been white-balanced, denoised, tone-mapped and
 * sharpened once, so every stage starts neutral (off / 1.0) and the preview equals the photo until the user moves a control.
 */
fun HdrSettings.forImportedPhoto(): HdrSettings = copy(
    grayWorldWb = false, denoise = false, sharpen = false, toneDetail = 1f, shadowLift = 0f, highlightCompress = 0f, saturation = 1f,
).validated()
