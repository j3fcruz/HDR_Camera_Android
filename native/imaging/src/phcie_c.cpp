#include "phcie/phcie_c.h"

#include <atomic>
#include <cstring>
#include <exception>
#include <string>

#include "phcie/finish.h"
#include "phcie/phcie.h"

namespace {
int runFuse(const float* const* frames, const float* times_s, const float* isos, int n, int w, int h,
            const phcie::FusionParams& params, float* out_radiance, float* out_ghost_mask, float* out_ghost_fraction) {
  if (!frames || !times_s || !isos || !out_radiance || n < 1 || w < 1 || h < 1) return PHCIE_ERR_ARG;
  std::vector<phcie::FrameView> views(static_cast<size_t>(n));
  for (int i = 0; i < n; ++i) {
    if (!frames[i]) return PHCIE_ERR_ARG;
    views[i].srgb = phcie::ImageView{frames[i], w, h, 3};  // zero-copy: no pixel data is duplicated
    views[i].exp.time_s = times_s[i];
    views[i].exp.iso = isos[i];
  }
  phcie::FusionInfo info; std::string err;
  if (!phcie::fuse_views(views, params, out_radiance, out_ghost_mask, info, &err))
    return err == "cancelled" ? PHCIE_ERR_CANCELLED : PHCIE_ERR_PROCESS;
  if (out_ghost_fraction) *out_ghost_fraction = info.ghost_fraction;
  return PHCIE_OK;
}
}  // namespace

extern "C" {

int phcie_fuse(const float* const* frames, const float* times_s, const float* isos, int n, int w, int h,
               float* out_radiance, float* out_ghost_fraction) {
  try {
    return runFuse(frames, times_s, isos, n, w, h, phcie::FusionParams(), out_radiance, nullptr, out_ghost_fraction);
  } catch (...) { return PHCIE_ERR_INTERNAL; }
}

int phcie_fuse_ex(const float* const* frames, const float* times_s, const float* isos, int n, int w, int h,
                  int align_mode, int threads, int tile_rows, void* cancel_token, phcie_progress_fn progress,
                  void* progress_user, float* out_radiance, float* out_ghost_mask, float* out_ghost_fraction) {
  if (align_mode < 0 || align_mode > 2 || threads < 0 || tile_rows < 0) return PHCIE_ERR_ARG;
  try {
    phcie::FusionParams p;
    p.align_mode = static_cast<phcie::AlignMode>(align_mode);
    p.threads = threads;
    if (tile_rows > 0) p.tile_rows = tile_rows;
    p.cancel = static_cast<const std::atomic<bool>*>(cancel_token);
    if (progress) p.progress = [progress, progress_user](float f) { progress(f, progress_user); };
    return runFuse(frames, times_s, isos, n, w, h, p, out_radiance, out_ghost_mask, out_ghost_fraction);
  } catch (...) { return PHCIE_ERR_INTERNAL; }
}

void* phcie_cancel_create(void) { try { return new std::atomic<bool>(false); } catch (...) { return nullptr; } }
void phcie_cancel_set(void* t) { if (t) static_cast<std::atomic<bool>*>(t)->store(true); }
void phcie_cancel_destroy(void* t) { delete static_cast<std::atomic<bool>*>(t); }

void phcie_finish_params_default(phcie_finish_params* p) {
  if (!p) return;
  const phcie::FinishParams d;
  std::memset(p, 0, sizeof(*p));
  p->white_balance = d.white_balance; p->gain_r = p->gain_g = p->gain_b = 1.f;
  for (int i = 0; i < 9; ++i) p->ccm[i] = d.ccm[i];
  p->denoise = d.denoise; p->noise_a = d.noise.a; p->noise_b = d.noise.b; p->denoise_strength = d.denoise_strength;
  p->tone_target_range = d.tone.target_range; p->tone_saturation = d.tone.saturation; p->tone_detail_gain = d.tone.detail_gain;
  p->tone_shadow_lift = d.tone.shadow_lift; p->tone_highlight_compress = d.tone.highlight_compress; p->tone_white_level = d.tone.white_level;
  p->sharpen = d.sharpen; p->sharpen_amount = d.sharpen_params.amount; p->sharpen_radius = d.sharpen_params.radius;
  p->sharpen_threshold = d.sharpen_params.threshold; p->sharpen_max_overshoot = d.sharpen_params.max_overshoot;
}

int phcie_neon_enabled(void) { return phcie::neon_enabled() ? 1 : 0; }

int phcie_finish(const float* radiance, int w, int h, const phcie_finish_params* p, float* out_srgb) {
  if (!radiance || !p || !out_srgb || w < 1 || h < 1 || p->threads < 0) return PHCIE_ERR_ARG;
  try {
    phcie::FinishParams f;
    f.white_balance = p->white_balance != 0;
    f.use_manual_gains = p->use_manual_gains != 0; f.manual_gains = phcie::Gains{p->gain_r, p->gain_g, p->gain_b};
    f.use_ccm = p->use_ccm != 0; for (int i = 0; i < 9; ++i) f.ccm[i] = p->ccm[i];
    f.denoise = p->denoise != 0; f.noise = phcie::NoiseModel{p->noise_a, p->noise_b}; f.denoise_strength = p->denoise_strength;
    f.tone.target_range = p->tone_target_range; f.tone.saturation = p->tone_saturation; f.tone.detail_gain = p->tone_detail_gain;
    f.tone.shadow_lift = p->tone_shadow_lift; f.tone.highlight_compress = p->tone_highlight_compress; f.tone.white_level = p->tone_white_level;
    f.sharpen = p->sharpen != 0;
    f.sharpen_params = phcie::SharpenParams{p->sharpen_amount, p->sharpen_radius, p->sharpen_threshold, p->sharpen_max_overshoot};
    f.threads = p->threads;
    std::string verr;
    if (!phcie::validate_finish_params(f, &verr)) return PHCIE_ERR_PROCESS;  // before ANY write to out_srgb
    // In-place pipeline: copy only if the caller gave distinct buffers; out_srgb == radiance is allowed and uses no extra frame.
    if (out_srgb != radiance) std::memcpy(out_srgb, radiance, static_cast<size_t>(w) * h * 3 * sizeof(float));
    std::string err;
    if (!phcie::finish_inplace(out_srgb, w, h, f, &err)) return PHCIE_ERR_PROCESS;
    return PHCIE_OK;
  } catch (...) { return PHCIE_ERR_INTERNAL; }
}

int phcie_tonemap(const float* radiance, int w, int h, float* out_srgb) {
  if (!radiance || !out_srgb || w < 1 || h < 1) return PHCIE_ERR_ARG;
  try {
    phcie::Image in(w, h, 3);
    std::memcpy(in.d.data(), radiance, in.d.size() * sizeof(float));
    const phcie::Image o = phcie::tonemap_local(in);
    if (!o.valid()) return PHCIE_ERR_PROCESS;
    std::memcpy(out_srgb, o.d.data(), o.d.size() * sizeof(float));
    return PHCIE_OK;
  } catch (...) { return PHCIE_ERR_INTERNAL; }
}

}  // extern "C"
