# HDR_ALGORITHMS — PH-CIE as implemented (verified against native/imaging/src/phcie.cpp)

1. **Linearization**: IEC 61966-2-1 sRGB EOTF/OETF. Radiance estimate per frame = linear value / relative exposure (`time_s * iso / 100`).
2. **Reference selection**: frame with the most pixels whose luma lies in [0.1, 0.9].
3. **Alignment**: features = log-domain band-pass of linear luma (exposure-invariant, gradient-free), excluding pixels whose filter window touches clipped/black data; computed at <= `align_max_side` px. Stage A (`estimate_shift_mtb`): median-threshold-bitmap search on the feature sign, coarse-to-fine (±2 px coarsest, ±1 finer) -> integer shift. Stage B (`estimate_similarity`): robust (Cauchy-weighted) Gauss-Newton refinement of (dx, dy, theta) per pyramid level with backtracking -> sub-pixel translation + rotation. Result is a `Transform` in full-resolution pixels; frames are bilinearly resampled on the fly during fusion (out-of-bounds samples are dropped, not clamped).
4. **Ghost rejection**: for each non-reference frame and pixel, relative radiance disagreement `|ri - rr| / max(ri, rr)` vs the reference over channels valid in both; weight falls linearly from 1 at 0.15 to 0 at 0.40. Frames with no overlapping valid channel are not judged.
5. **Fusion** (tiled, multi-threaded, zero-copy; per-pixel independent so results are bit-identical for any tile/thread configuration): per channel, weighted mean of per-frame radiance, weight = `(1 - (2z-1)^4 + 1e-3) * exposure * ghostFactor`, zero outside z in (0.05, 0.98); fallback to the reference radiance when all weights vanish. A single frame is a valid input (single-frame fallback).
6. **Local tone mapping**: log-luminance split into base (3-pass box blur) and detail; base range compressed to a target ratio (default 50:1), detail preserved, chroma kept via ratio^0.9, sRGB encode.

Linearization in the hot loop uses a 4096-entry interpolated LUT (worst relative deviation vs `pow` measured at 1.4e-6).

## Finishing pipeline (`finish.h`, order as executed)
7. **White balance**: exposure-independent gray-world on chromaticity (mean of c/(r+g+b)), gains normalised to green; or caller-supplied gains.
8. **Color correction**: row-major 3x3 matrix per pixel; NEON `vld3q_f32`/`vst3q_f32` path on AArch64, scalar elsewhere (tail handled scalar).
9. **Adaptive denoise**: luma-guided bilateral; range kernel width = 2·sigma(L) with sigma = sqrt(a·L + b)·strength from the noise model, so shadows are smoothed more than highlights and edges taller than a few sigma are kept.
10. **Tone mapping**: base/detail in log luminance; base range compressed to target; `detail_gain` scales the detail layer; monotone shadow-lift (`l^(1 - 0.5·s·(1-l))`) and highlight-compress (`l^(1 + h·l)`) curves; memory-efficient `tonemap_local_into` (3 floats/pixel working set).
11. **Sharpening**: display-referred luma unsharp mask; detail below `threshold` is gated out (smoothstep) so noise is not amplified; result clamped to the 3x3 local min/max ± `max_overshoot` to bound halos; RGB scaled by the luma ratio so hue is preserved.

Resampling at frame borders: a sample point up to 0.5 px outside the image is clamped to the border and still used (a pixel's footprint extends half a pixel beyond its centre); beyond that the frame does not contribute. This removed a defect where a ~0.002 px sub-pixel shift dropped the only unclipped frame on the last column (92% error).

Radiance units: the engine returns radiance per (seconds × ISO/100). The capture workflow normalises exposures to the plan's median so radiance is in units of the middle frame, which keeps the denoise noise model (variance = a·L + b) comparable across captures.

Memory behaviour: `finish_inplace` processes the caller's buffer in place; denoise snapshots only the R rows above/below each 64-row band (so results are independent of band/thread order), sharpen and tone mapping use 1–2 float planes. `validate_finish_params` runs before any pixel is touched.

Not implemented: perspective/homography alignment, optical flow, RAW/DNG linear path, demosaic, NEON for the heavy loops, tiled finishing pipeline.
