#include "phcie/finish.h"

#include "blur_internal.h"

#include <algorithm>
#include <atomic>
#include <cmath>
#include <thread>

#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace phcie {

namespace {
// Row-band parallel loop. Bands are independent, so results do not depend on thread count.
template <class F>
void parallelBands(int rows, int band, int threads, F fn) {
  const int bands = (rows + band - 1) / band;
  int nt = threads > 0 ? threads : static_cast<int>(std::max(1u, std::thread::hardware_concurrency()));
  nt = std::max(1, std::min(nt, bands));
  std::atomic<int> next{0};
  auto work = [&] { for (;;) { const int b = next.fetch_add(1); if (b >= bands) break; fn(b * band, std::min(rows, (b + 1) * band)); } };
  if (nt == 1) { work(); return; }
  std::vector<std::thread> pool;
  for (int t = 1; t < nt; ++t) pool.emplace_back(work);
  work();
  for (std::thread& th : pool) th.join();
}
}  // namespace

// ---------------------------------------------------------------- white balance / color matrix
Gains estimate_white_balance(const Image& im) {
  Gains g;
  if (!im.valid() || im.c != 3) return g;
  double cr = 0, cg = 0, cb = 0; size_t n = 0;
  for (size_t i = 0, N = static_cast<size_t>(im.w) * im.h; i < N; ++i) {
    const double r = im.d[3 * i], gg = im.d[3 * i + 1], b = im.d[3 * i + 2], s = r + gg + b;
    if (s < 1e-9) continue;
    cr += r / s; cg += gg / s; cb += b / s; ++n;
  }
  if (n == 0 || cr <= 0 || cb <= 0 || cg <= 0) return g;
  g.r = static_cast<float>(cg / cr); g.b = static_cast<float>(cg / cb);
  return g;
}

void apply_matrix3_scalar(float* rgb, size_t n, const float m[9]) {
  for (size_t i = 0; i < n; ++i) {
    const float r = rgb[3 * i], g = rgb[3 * i + 1], b = rgb[3 * i + 2];
    rgb[3 * i] = m[0] * r + m[1] * g + m[2] * b;
    rgb[3 * i + 1] = m[3] * r + m[4] * g + m[5] * b;
    rgb[3 * i + 2] = m[6] * r + m[7] * g + m[8] * b;
  }
}

#if defined(__ARM_NEON)
void apply_matrix3(float* rgb, size_t n, const float m[9]) {
  size_t i = 0;
  for (; i + 4 <= n; i += 4) {
    const float32x4x3_t v = vld3q_f32(rgb + 3 * i);  // de-interleave 4 RGB pixels
    float32x4x3_t o;
    o.val[0] = vmlaq_n_f32(vmlaq_n_f32(vmulq_n_f32(v.val[0], m[0]), v.val[1], m[1]), v.val[2], m[2]);
    o.val[1] = vmlaq_n_f32(vmlaq_n_f32(vmulq_n_f32(v.val[0], m[3]), v.val[1], m[4]), v.val[2], m[5]);
    o.val[2] = vmlaq_n_f32(vmlaq_n_f32(vmulq_n_f32(v.val[0], m[6]), v.val[1], m[7]), v.val[2], m[8]);
    vst3q_f32(rgb + 3 * i, o);
  }
  if (i < n) apply_matrix3_scalar(rgb + 3 * i, n - i, m);
}
bool neon_enabled() { return true; }
#else
void apply_matrix3(float* rgb, size_t n, const float m[9]) { apply_matrix3_scalar(rgb, n, m); }
bool neon_enabled() { return false; }
#endif

void apply_gains(Image& im, const Gains& g) {
  if (!im.valid() || im.c != 3) return;
  const float m[9] = {g.r, 0, 0, 0, g.g, 0, 0, 0, g.b};
  apply_matrix3(im.d.data(), static_cast<size_t>(im.w) * im.h, m);
}

// ---------------------------------------------------------------- adaptive denoise (in place)
bool denoise_inplace(float* rgb, int w, int h, const NoiseModel& nm, float strength, int radius, int threads) {
  if (!rgb || w < 1 || h < 1 || radius < 1 || radius > 8 || !(strength >= 0.f)) return false;
  if (strength == 0.f) return true;
  const int R = radius, K = 2 * R + 1, BH = 64;
  const size_t N = static_cast<size_t>(w) * h;
  std::vector<float> Y(N);
  for (size_t i = 0; i < N; ++i) Y[i] = luma709(rgb[3 * i], rgb[3 * i + 1], rgb[3 * i + 2]);
  std::vector<float> sw(static_cast<size_t>(K) * K);
  const float ss = 0.8f * R;
  for (int j = -R; j <= R; ++j) for (int i = -R; i <= R; ++i) sw[static_cast<size_t>(j + R) * K + (i + R)] = std::exp(-(i * i + j * j) / (2.f * ss * ss));

  // Output depends only on ORIGINAL pixels, so before any band is overwritten we snapshot the R rows above and
  // below every band. Bands then write only their own rows, which makes the result independent of band/thread order.
  struct Halo { int topStart = 0, botStart = 0; std::vector<float> top, bot; };
  const int bands = (h + BH - 1) / BH;
  std::vector<Halo> halos(static_cast<size_t>(bands));
  for (int b = 0; b < bands; ++b) {
    const int y0 = b * BH, y1 = std::min(h, y0 + BH);
    Halo& hl = halos[static_cast<size_t>(b)];
    hl.topStart = std::max(0, y0 - R);
    hl.top.assign(rgb + static_cast<size_t>(hl.topStart) * w * 3, rgb + static_cast<size_t>(y0) * w * 3);
    hl.botStart = y1;
    const int botEnd = std::min(h, y1 + R);
    hl.bot.assign(rgb + static_cast<size_t>(y1) * w * 3, rgb + static_cast<size_t>(botEnd) * w * 3);
  }

  parallelBands(h, BH, threads, [&](int y0, int y1) {
    const Halo& hl = halos[static_cast<size_t>(y0 / BH)];
    std::vector<float> loc(static_cast<size_t>(y1 - y0) * w * 3);
    auto rowPtr = [&](int yy) -> const float* {
      if (yy >= y0 && yy < y1) return rgb + static_cast<size_t>(yy) * w * 3;
      if (yy < y0) return hl.top.data() + static_cast<size_t>(yy - hl.topStart) * w * 3;
      return hl.bot.data() + static_cast<size_t>(yy - hl.botStart) * w * 3;
    };
    const float* rp[17]; int yyv[17];
    for (int y = y0; y < y1; ++y) {
      for (int j = -R; j <= R; ++j) { const int yy = std::min(std::max(y + j, 0), h - 1); yyv[j + R] = yy; rp[j + R] = rowPtr(yy); }
      for (int x = 0; x < w; ++x) {
        const size_t p = static_cast<size_t>(y) * w + x;
        const float sig = std::sqrt(std::max(nm.a * std::max(Y[p], 0.f) + nm.b, 1e-12f)) * strength;
        const float inv = 1.f / (2.f * (2.f * sig) * (2.f * sig));
        float acc[3] = {0, 0, 0}, wsum = 0;
        for (int j = -R; j <= R; ++j)
          for (int i = -R; i <= R; ++i) {
            const int xx = std::min(std::max(x + i, 0), w - 1);
            const float d = Y[static_cast<size_t>(yyv[j + R]) * w + xx] - Y[p];
            const float wt = sw[static_cast<size_t>(j + R) * K + (i + R)] * std::exp(-d * d * inv);
            const float* q = rp[j + R] + 3 * static_cast<size_t>(xx);
            acc[0] += wt * q[0]; acc[1] += wt * q[1]; acc[2] += wt * q[2]; wsum += wt;
          }
        float* o = &loc[static_cast<size_t>(y - y0) * w * 3 + 3 * static_cast<size_t>(x)];
        for (int c = 0; c < 3; ++c) o[c] = acc[c] / wsum;
      }
    }
    std::copy(loc.begin(), loc.end(), rgb + static_cast<size_t>(y0) * w * 3);
  });
  return true;
}

Image denoise_adaptive(const Image& in, const NoiseModel& nm, float strength, int radius, int threads) {
  if (!in.valid() || in.c != 3) return Image();
  Image out = in;
  if (!denoise_inplace(out.d.data(), out.w, out.h, nm, strength, radius, threads)) return Image();
  return out;
}

// ---------------------------------------------------------------- sharpening (in place)
namespace {
inline float smooth01(float e0, float e1, float x) { const float t = std::min(std::max((x - e0) / (e1 - e0), 0.f), 1.f); return t * t * (3.f - 2.f * t); }
}  // namespace

bool sharpen_inplace(float* rgb, int w, int h, const SharpenParams& p, int threads) {
  if (!rgb || w < 1 || h < 1 || p.radius < 1 || p.amount < 0.f || p.threshold <= 0.f) return false;
  if (p.amount == 0.f) return true;
  const size_t N = static_cast<size_t>(w) * h;
  std::vector<float> Y(N), B;
  for (size_t i = 0; i < N; ++i) Y[i] = luma709(rgb[3 * i], rgb[3 * i + 1], rgb[3 * i + 2]);
  B = Y; detail::blur2D(B, w, h, p.radius, 2);
  // Each output pixel reads only its own RGB (plus the untouched Y/B planes), so in-place is safe and order-free.
  parallelBands(h, 16, threads, [&](int y0, int y1) {
    for (int y = y0; y < y1; ++y)
      for (int x = 0; x < w; ++x) {
        const size_t i = static_cast<size_t>(y) * w + x;
        const float d = Y[i] - B[i];
        const float mask = smooth01(p.threshold, 3.f * p.threshold, std::fabs(d));  // noise-level detail is left alone
        float lo = 1e9f, hi = -1e9f;
        for (int j = -1; j <= 1; ++j)
          for (int k = -1; k <= 1; ++k) {
            const float v = Y[static_cast<size_t>(std::min(std::max(y + j, 0), h - 1)) * w + std::min(std::max(x + k, 0), w - 1)];
            lo = std::min(lo, v); hi = std::max(hi, v);
          }
        const float ny = std::min(std::max(Y[i] + p.amount * mask * d, lo - p.max_overshoot), hi + p.max_overshoot);
        const float ratio = Y[i] > 1e-4f ? ny / Y[i] : 1.f;
        for (int c = 0; c < 3; ++c) rgb[3 * i + c] = std::min(std::max(rgb[3 * i + c] * ratio, 0.f), 1.f);
      }
  });
  return true;
}

Image sharpen_edge_aware(const Image& in, const SharpenParams& p, int threads) {
  if (!in.valid() || in.c != 3) return Image();
  Image out = in;
  if (!sharpen_inplace(out.d.data(), out.w, out.h, p, threads)) return Image();
  return out;
}

// ---------------------------------------------------------------- pipeline
bool validate_finish_params(const FinishParams& p, std::string* err) {
  auto fail = [&](const char* m) { if (err) *err = m; return false; };
  auto ok = [](float v) { return std::isfinite(v); };
  if (p.threads < 0) return fail("threads must be >= 0");
  if (p.use_manual_gains && !(ok(p.manual_gains.r) && ok(p.manual_gains.g) && ok(p.manual_gains.b) && p.manual_gains.r > 0 && p.manual_gains.g > 0 && p.manual_gains.b > 0)) return fail("manual gains must be finite and > 0");
  if (p.use_ccm) for (float v : p.ccm) if (!ok(v)) return fail("ccm must be finite");
  if (p.denoise && !(ok(p.denoise_strength) && p.denoise_strength >= 0.f && ok(p.noise.a) && ok(p.noise.b) && p.noise.a >= 0.f && p.noise.b >= 0.f)) return fail("invalid denoise parameters");
  if (!(ok(p.tone.target_range) && ok(p.tone.saturation) && p.tone.saturation >= 0.f && ok(p.tone.detail_gain) && p.tone.detail_gain >= 0.f && ok(p.tone.shadow_lift) && ok(p.tone.highlight_compress) && ok(p.tone.white_level) && p.tone.white_level >= 0.f)) return fail("invalid tone parameters");
  if (p.sharpen && !(p.sharpen_params.radius >= 1 && p.sharpen_params.radius <= 64 && ok(p.sharpen_params.amount) && p.sharpen_params.amount >= 0.f &&
                     ok(p.sharpen_params.threshold) && p.sharpen_params.threshold > 0.f && ok(p.sharpen_params.max_overshoot) && p.sharpen_params.max_overshoot >= 0.f)) return fail("invalid sharpen parameters");
  return true;
}

bool finish_inplace(float* rgb, int w, int h, const FinishParams& p, std::string* err) {
  auto fail = [&](const char* m) { if (err) *err = m; return false; };
  if (!rgb || w < 1 || h < 1) return fail("radiance must be a valid 3-channel image");
  if (!validate_finish_params(p, err)) return false;  // nothing has been modified yet
  const size_t N = static_cast<size_t>(w) * h;
  if (p.use_manual_gains) {
    const float m[9] = {p.manual_gains.r, 0, 0, 0, p.manual_gains.g, 0, 0, 0, p.manual_gains.b};
    apply_matrix3(rgb, N, m);
  } else if (p.white_balance) {
    double cr = 0, cg = 0, cb = 0; size_t n = 0;
    for (size_t i = 0; i < N; ++i) {
      const double r = rgb[3 * i], g = rgb[3 * i + 1], b = rgb[3 * i + 2], s = r + g + b;
      if (s < 1e-9) continue;
      cr += r / s; cg += g / s; cb += b / s; ++n;
    }
    if (n > 0 && cr > 0 && cg > 0 && cb > 0) {
      const float m[9] = {static_cast<float>(cg / cr), 0, 0, 0, 1.f, 0, 0, 0, static_cast<float>(cg / cb)};
      apply_matrix3(rgb, N, m);
    }
  }
  if (p.use_ccm) apply_matrix3(rgb, N, p.ccm);
  for (size_t i = 0; i < N * 3; ++i) rgb[i] = std::max(rgb[i], 0.f);  // matrices can produce small negatives
  if (p.denoise && !denoise_inplace(rgb, w, h, p.noise, p.denoise_strength, 2, p.threads)) return fail("denoise failed");
  if (!tonemap_local_into(rgb, w, h, p.tone, rgb)) return fail("tonemap failed");
  if (p.sharpen && !sharpen_inplace(rgb, w, h, p.sharpen_params, p.threads)) return fail("sharpen failed");
  return true;
}

Image finish(const Image& radiance, const FinishParams& p, std::string* err) {
  if (!radiance.valid() || radiance.c != 3) { if (err) *err = "radiance must be a valid 3-channel image"; return Image(); }
  Image cur = radiance;
  if (!finish_inplace(cur.d.data(), cur.w, cur.h, p, err)) return Image();
  return cur;
}

}  // namespace phcie
