// PH-CIE finishing pipeline: white balance, color correction, adaptive denoise, tone mapping, sharpening.
#pragma once
#include <string>

#include "phcie/phcie.h"

namespace phcie {

struct Gains { float r = 1.f, g = 1.f, b = 1.f; };

// Exposure-independent gray-world on chromaticity (mean of c/(r+g+b)); gains normalised to green = 1.
// Valid only when the scene averages to neutral. Pass user/camera gains instead when known.
Gains estimate_white_balance(const Image& linear_rgb);
void apply_gains(Image& linear_rgb, const Gains& g);

// out = M * rgb per pixel (row-major 3x3). NEON on AArch64, scalar elsewhere; results agree to float rounding.
void apply_matrix3_scalar(float* rgb, size_t n_pixels, const float m[9]);
void apply_matrix3(float* rgb, size_t n_pixels, const float m[9]);
bool neon_enabled();  // true when this build contains the NEON kernels

// Signal-dependent noise: variance(L) = a*L + b, in the radiance units of the image.
struct NoiseModel { float a = 0.f; float b = 1e-6f; };
// Edge-preserving, noise-adaptive denoise (luma-guided bilateral; range sigma follows the noise model).
Image denoise_adaptive(const Image& linear_rgb, const NoiseModel& nm, float strength = 1.f, int radius = 2, int threads = 0);

struct SharpenParams {
  float amount = 0.6f;
  int radius = 2;               // box-blur radius (2 passes) defining the detail scale
  float threshold = 0.02f;      // detail below this (display-referred luma) is treated as noise and not amplified
  float max_overshoot = 0.06f;  // allowed excursion beyond the local min/max (halo control)
};
// Operates on display-referred (sRGB) RGB in [0,1]; hue/chroma preserved by scaling RGB with the luma ratio.
Image sharpen_edge_aware(const Image& srgb, const SharpenParams& p, int threads = 0);

struct FinishParams {
  bool white_balance = true;
  bool use_manual_gains = false;
  Gains manual_gains;
  bool use_ccm = false;
  float ccm[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
  bool denoise = true;
  NoiseModel noise;
  float denoise_strength = 1.f;
  ToneParams tone;
  bool sharpen = true;
  SharpenParams sharpen_params;
  int threads = 0;
};
// radiance (linear, 3ch) -> display-referred sRGB. Returns empty Image and sets *err on failure.
Image finish(const Image& radiance, const FinishParams& p, std::string* err = nullptr);

// Checks every stage's parameters. finish()/finish_inplace()/phcie_finish call this BEFORE touching any pixel, so an
// invalid parameter can never leave a partially processed (or destroyed) buffer behind.
bool validate_finish_params(const FinishParams& p, std::string* err = nullptr);

// ---- memory-efficient in-place variants: the buffer holds radiance on entry and the result on exit ----
// Extra working memory is ~2 floats/pixel (tonemap/sharpen) or ~1 float/pixel + small halos (denoise), not whole frames.
bool denoise_inplace(float* rgb, int w, int h, const NoiseModel& nm, float strength, int radius, int threads);
bool sharpen_inplace(float* rgb, int w, int h, const SharpenParams& p, int threads);
bool finish_inplace(float* rgb, int w, int h, const FinishParams& p, std::string* err = nullptr);

}  // namespace phcie
