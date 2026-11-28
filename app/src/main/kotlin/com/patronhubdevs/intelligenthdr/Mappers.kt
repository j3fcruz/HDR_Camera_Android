package com.patronhubdevs.intelligenthdr

import com.patronhubdevs.intelligenthdr.imaging.hdr.AlignMode
import com.patronhubdevs.intelligenthdr.imaging.hdr.FinishOptions
import com.patronhubdevs.intelligenthdr.settings.AlignChoice
import com.patronhubdevs.intelligenthdr.settings.HdrSettings

fun AlignChoice.toAlignMode(): AlignMode = when (this) {
    AlignChoice.NONE -> AlignMode.None
    AlignChoice.TRANSLATION -> AlignMode.Translation
    AlignChoice.SIMILARITY -> AlignMode.Similarity
}

/** Settings -> native finishing parameters (already validated by [HdrSettings.validated]; the engine validates again before touching pixels). */
fun HdrSettings.toFinishOptions(): FinishOptions = FinishOptions(
    whiteBalance = grayWorldWb,
    denoise = denoise, noiseA = noiseA, noiseB = noiseB, denoiseStrength = denoiseStrength,
    toneSaturation = saturation, toneDetailGain = toneDetail, toneShadowLift = shadowLift, toneHighlightCompress = highlightCompress,
    sharpen = sharpen, sharpenAmount = sharpenAmount,
)
