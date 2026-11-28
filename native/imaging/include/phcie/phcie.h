// PatronHubDevs Computational Imaging Engine (PH-CIE) - core API.
// Pure C++17, no Android/JNI dependency: host-testable and NDK-portable.
#pragma once
#include <cstddef>
#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <vector>

namespace phcie {

struct Image {
  int w = 0, h = 0, c = 0;
  std::vector<float> d;  // interleaved, row-major
  Image() = default;
  Image(int w_, int h_, int c_, float v = 0.f)
      : w(w_), h(h_), c(c_), d(static_cast<size_t>(w_) * h_ * c_, v) {}
  float& at(int x, int y, int ch) { return d[(static_cast<size_t>(y) * w + x) * c + ch]; }
  float at(int x, int y, int ch) const { return d[(static_cast<size_t>(y) * w + x) * c + ch]; }
  bool valid() const { return w > 0 && h > 0 && c > 0 && d.size() == static_cast<size_t>(w) * h * c; }
};

// Non-owning read-only view of interleaved float pixels (zero-copy input from JNI direct buffers).
struct ImageView {
  const float* data = nullptr;
  int w = 0, h = 0, c = 0;
  bool valid() const { return data && w > 0 && h > 0 && c > 0; }
};
inline ImageView view(const Image& im) { return ImageView{im.d.data(), im.w, im.h, im.c}; }

// --- color / linear light ---
float srgb_to_linear(float v);  // clamps input to [0,1]
float linear_to_srgb(float v);  // clamps input to [0,1]
float luma709(float r, float g, float b);
void to_linear(Image& img);
void to_srgb(Image& img);

// --- exposure ---
struct Exposure {
  float time_s = 0.f;
  float iso = 100.f;
  float relative() const { return time_s * iso / 100.f; }  // linear exposure scale
};
float ev_to_scale(float ev);
// Symmetric EV offsets about 0, e.g. n=3 step=2 -> {-2,0,2}; n=4 step=1 -> {-1.5,-.5,.5,1.5}.
std::vector<float> plan_bracket_ev(int n, float step_ev);

// --- alignment (Ward median-threshold-bitmap, exposure invariant) ---
struct Shift { int dx = 0, dy = 0; };
// Returns (dx,dy) such that img(x,y) ~= ref(x-dx, y-dy). Inputs are display-referred (sRGB) frames.
// Search range with L pyramid levels is +/-(3*2^(L-1)-1) px (e.g. 160x120 -> 3 levels -> +/-11); larger shifts
// are not recovered. Levels stop once a side would fall below 16 px.
Shift estimate_shift_mtb(const Image& ref, const Image& img, int levels = 5);
// out(x,y) = in(x-dx, y-dy) with edge clamping.
Image translate(const Image& in, Shift s);

// Similarity (translation + rotation) with sub-pixel precision. Sampling convention: the ref pixel (x,y)
// corresponds to the img location
//   u = cos(theta)*(x-cx) - sin(theta)*(y-cy) + cx + dx
//   v = sin(theta)*(x-cx) + cos(theta)*(y-cy) + cy + dy
struct Transform {
  float dx = 0.f, dy = 0.f, theta = 0.f;  // theta in radians
  float cx = 0.f, cy = 0.f;               // rotation centre in full-resolution pixel coordinates
};
// MTB integer initialisation followed by robust Gauss-Newton refinement on exposure-invariant features.
// Features are computed on a box-downsampled copy so that the longest side is <= max_side (cost control);
// the result is expressed in full-resolution pixels.
Transform estimate_similarity(const ImageView& ref, const ImageView& img, int levels = 5, int max_side = 1024);

// --- fusion with ghost rejection ---
struct Frame {
  Image srgb;     // 3-channel display-referred frame in [0,1]
  Exposure exp;
};
struct FrameView {
  ImageView srgb;
  Exposure exp;
};
enum class AlignMode { None = 0, Translation = 1, Similarity = 2 };
struct FusionParams {
  float sat_lo = 0.05f;   // below: unreliable (quantization/noise)
  float sat_hi = 0.98f;   // above: clipped
  float ghost_t1 = 0.15f; // relative disagreement where rejection starts
  float ghost_t2 = 0.40f; // ...and where it is complete
  bool reject_ghosts = true;
  bool align = true;                          // false forces AlignMode::None
  AlignMode align_mode = AlignMode::Similarity;
  int align_levels = 5;
  int align_max_side = 1024;                  // alignment features are computed at <= this size
  int threads = 0;                            // 0 = hardware concurrency
  int tile_rows = 32;                         // rows per work unit
  const std::atomic<bool>* cancel = nullptr;  // polled between tiles
  std::function<void(float)> progress;        // fraction in [0,1]; called from worker threads (must be thread-safe)
};
struct FusionResult {
  Image radiance;               // linear scene radiance (relative units), 3 channels
  Image ghost_mask;             // 1 channel: fraction of candidate frames rejected per pixel
  float ghost_fraction = 0.f;   // share of pixels with mask > 0.5
  int ref_index = 0;
  std::vector<Shift> shifts;    // per frame, relative to reference (rounded translation)
  std::vector<Transform> transforms;  // per frame; identity for the reference
};
bool fuse(const std::vector<Frame>& frames, const FusionParams& p, FusionResult& out, std::string* err);

struct FusionInfo {
  float ghost_fraction = 0.f;
  int ref_index = 0;
  std::vector<Shift> shifts;
  std::vector<Transform> transforms;
};
// Zero-copy core: inputs are views, outputs are caller-owned buffers.
// radiance_out: w*h*3 floats (required). ghost_out: w*h floats or nullptr.
// Returns false with *err = "cancelled" when params.cancel is set.
bool fuse_views(const std::vector<FrameView>& frames, const FusionParams& p, float* radiance_out, float* ghost_out,
                FusionInfo& info, std::string* err);

// --- local tone mapping (Durand-style base/detail, log domain) ---
struct ToneParams {
  float target_range = 50.f;  // output base-layer dynamic range (ratio)
  float saturation = 0.9f;    // chroma exponent
  float detail_gain = 1.f;    // >1 boosts local detail (detail layer multiplier)
  float shadow_lift = 0.f;    // 0..1, monotone curve raising shadows (1 = maximum)
  float highlight_compress = 0.f;  // 0..1, monotone curve darkening highlights (1 fixed point at 1)
  // 0 (default) = scale so the image's own brightest base layer becomes display white (fresh HDR radiance).
  // > 0 = map this linear luminance to display white instead: an already finished photo opened in the Studio uses 1.0 so that
  // neutral settings leave it unchanged rather than re-normalising it.
  float white_level = 0.f;
};
Image tonemap_local(const Image& radiance, const ToneParams& p = ToneParams());
// Memory-efficient variant: reads/writes caller buffers (w*h*3 floats each); working set = 3 floats per pixel.
bool tonemap_local_into(const float* radiance, int w, int h, const ToneParams& p, float* out_srgb);

}  // namespace phcie
