// Flat C ABI over PH-CIE: the stable JNI boundary (no C++ types, no exceptions cross it).
#pragma once
#ifdef __cplusplus
extern "C" {
#endif
enum { PHCIE_OK = 0, PHCIE_ERR_ARG = 1, PHCIE_ERR_PROCESS = 2, PHCIE_ERR_INTERNAL = 3, PHCIE_ERR_CANCELLED = 4 };
// frames: n pointers to interleaved RGB float sRGB [0,1], size w*h*3 each.
// Output buffers are caller-owned: out_radiance w*h*3 floats. out_ghost_fraction may be NULL.
int phcie_fuse(const float* const* frames, const float* times_s, const float* isos, int n,
               int w, int h, float* out_radiance, float* out_ghost_fraction);
// Extended, zero-copy variant: reads frames in place, writes straight into caller buffers.
// align_mode: 0 none, 1 translation, 2 similarity (translation+rotation, sub-pixel). threads: 0 = auto.
// cancel_token: NULL or a token from phcie_cancel_create(). out_ghost_mask: NULL or w*h floats.
// progress: NULL or callback(fraction, user) invoked from worker threads (must be thread-safe).
typedef void (*phcie_progress_fn)(float fraction, void* user);
int phcie_fuse_ex(const float* const* frames, const float* times_s, const float* isos, int n, int w, int h,
                  int align_mode, int threads, int tile_rows, void* cancel_token, phcie_progress_fn progress,
                  void* progress_user, float* out_radiance, float* out_ghost_mask, float* out_ghost_fraction);
// Returns PHCIE_ERR_CANCELLED when the token was set during processing.
void* phcie_cancel_create(void);
void phcie_cancel_set(void* token);
void phcie_cancel_destroy(void* token);
// ---- finishing pipeline: radiance -> display sRGB (WB, CCM, denoise, tone map, sharpen) ----
typedef struct phcie_finish_params {
  int white_balance;                 // gray-world auto WB (ignored if use_manual_gains)
  int use_manual_gains; float gain_r, gain_g, gain_b;
  int use_ccm; float ccm[9];         // row-major 3x3
  int denoise; float noise_a, noise_b, denoise_strength;   // variance(L) = a*L + b
  float tone_target_range, tone_saturation, tone_detail_gain, tone_shadow_lift, tone_highlight_compress;
  int sharpen; float sharpen_amount; int sharpen_radius; float sharpen_threshold, sharpen_max_overshoot;
  int threads;                       // 0 = auto
  float tone_white_level;            // appended field: 0 = auto (normalise to the image's brightest base layer); > 0 = fixed linear white (finished photos)
} phcie_finish_params;
void phcie_finish_params_default(phcie_finish_params* p);
// out_srgb MAY equal radiance (fully in place: working memory is ~2 floats/pixel instead of whole frames).
int phcie_finish(const float* radiance, int w, int h, const phcie_finish_params* p, float* out_srgb);
int phcie_neon_enabled(void);  // 1 if the NEON kernels are compiled in
// radiance w*h*3 -> out_srgb w*h*3 in [0,1].
int phcie_tonemap(const float* radiance, int w, int h, float* out_srgb);
#ifdef __cplusplus
}
#endif
