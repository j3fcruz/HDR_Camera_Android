// Tests for the PH-CIE finishing pipeline. Exit code != 0 on any failure.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "phcie/finish.h"
#include "phcie/phcie_c.h"
#include "phcie/phcie.h"

using namespace phcie;
static int g_fail = 0, g_run = 0;
#define CHECK(cond, ...) do { ++g_run; if (!(cond)) { ++g_fail; std::printf("  FAIL %s:%d  %s  ", __FILE__, __LINE__, #cond); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

static uint32_t hash32(uint32_t a, uint32_t b, uint32_t c) {
  uint32_t h = a * 374761393u + b * 668265263u + c * 2246822519u;
  h = (h ^ (h >> 13)) * 1274126177u; return h ^ (h >> 16);
}
static float uni(uint32_t a, uint32_t b, uint32_t c) { return (static_cast<float>(hash32(a, b, c) & 0xffffffu) + 0.5f) / 16777216.f; }
static float gauss(uint32_t x, uint32_t y, uint32_t c) {  // deterministic standard normal (Box-Muller)
  const float u1 = uni(x, y, c * 2 + 1), u2 = uni(x, y, c * 2 + 2);
  return std::sqrt(-2.f * std::log(u1)) * std::cos(6.2831853f * u2);
}
static double rmse(const Image& a, const Image& b, int x0 = 0, int x1 = -1) {
  if (x1 < 0) x1 = a.w;
  double s = 0; size_t n = 0;
  for (int y = 0; y < a.h; ++y) for (int x = x0; x < x1; ++x) for (int c = 0; c < 3; ++c) { const double d = a.at(x, y, c) - b.at(x, y, c); s += d * d; ++n; }
  return std::sqrt(s / n);
}

static void test_white_balance() {
  std::printf("[white balance]\n");
  const int w = 96, h = 64; const float cast[3] = {1.3f, 1.0f, 0.7f};
  Image im(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) { const float L = 0.02f * std::pow(10.f, 2.f * x / w) * (0.8f + 0.4f * uni(x / 4, y / 4, 7)); for (int c = 0; c < 3; ++c) im.at(x, y, c) = L * cast[c]; }
  const Gains g = estimate_white_balance(im);
  std::printf("  gains (%.4f, %.4f, %.4f), expected (%.4f, 1, %.4f)\n", g.r, g.g, g.b, 1 / 1.3f, 1 / 0.7f);
  CHECK(std::fabs(g.r - 1.f / 1.3f) < 0.01f && std::fabs(g.b - 1.f / 0.7f) < 0.015f && g.g == 1.f, "gains");
  Image bright = im; for (float& v : bright.d) v *= 50.f;
  const Gains g2 = estimate_white_balance(bright);
  CHECK(std::fabs(g2.r - g.r) < 1e-4f && std::fabs(g2.b - g.b) < 1e-4f, "exposure-independent");
  Image fixed = im; apply_gains(fixed, g);
  double worst = 0; for (size_t i = 0; i < fixed.d.size(); i += 3) worst = std::max<double>(worst, std::fabs(fixed.d[i] / fixed.d[i + 1] - 1.0) + std::fabs(fixed.d[i + 2] / fixed.d[i + 1] - 1.0));
  CHECK(worst < 0.03, "neutralised, worst channel-ratio error %g", worst);
  const Gains z = estimate_white_balance(Image(8, 8, 3, 0.f));
  CHECK(z.r == 1.f && z.b == 1.f, "black image -> identity gains");
  const Gains inv = estimate_white_balance(Image());
  CHECK(inv.r == 1.f && inv.g == 1.f && inv.b == 1.f, "invalid image -> identity");
}

static void test_matrix_neon() {
  std::printf("[color matrix + NEON]\n");
  std::printf("  neon_enabled=%d\n", neon_enabled() ? 1 : 0);
  const float id[9] = {1, 0, 0, 0, 1, 0, 0, 0, 1};
  const float M[9] = {1.5f, -0.3f, -0.2f, -0.2f, 1.4f, -0.2f, 0.0f, -0.4f, 1.4f};  // rows sum to 1 -> neutral preserved
  // inverse of M by cofactors
  const float det = M[0] * (M[4] * M[8] - M[5] * M[7]) - M[1] * (M[3] * M[8] - M[5] * M[6]) + M[2] * (M[3] * M[7] - M[4] * M[6]);
  const float Mi[9] = {(M[4] * M[8] - M[5] * M[7]) / det, (M[2] * M[7] - M[1] * M[8]) / det, (M[1] * M[5] - M[2] * M[4]) / det,
                       (M[5] * M[6] - M[3] * M[8]) / det, (M[0] * M[8] - M[2] * M[6]) / det, (M[2] * M[3] - M[0] * M[5]) / det,
                       (M[3] * M[7] - M[4] * M[6]) / det, (M[1] * M[6] - M[0] * M[7]) / det, (M[0] * M[4] - M[1] * M[3]) / det};
  for (size_t n : {size_t(1), size_t(2), size_t(3), size_t(4), size_t(5), size_t(7), size_t(8), size_t(9), size_t(13), size_t(10001)}) {
    std::vector<float> a(n * 3); for (size_t i = 0; i < a.size(); ++i) a[i] = uni(static_cast<uint32_t>(i), 3, 9) * 4.f;
    std::vector<float> s = a, v = a;
    apply_matrix3_scalar(s.data(), n, M); apply_matrix3(v.data(), n, M);
    double worst = 0; for (size_t i = 0; i < a.size(); ++i) worst = std::max<double>(worst, std::fabs(s[i] - v[i]) / (1.0 + std::fabs(s[i])));
    CHECK(worst < 1e-6, "dispatch vs scalar, n=%zu worst=%g", n, worst);
    std::vector<float> idt = a; apply_matrix3(idt.data(), n, id);
    double wi = 0; for (size_t i = 0; i < a.size(); ++i) wi = std::max<double>(wi, std::fabs(idt[i] - a[i]));
    CHECK(wi < 1e-6, "identity n=%zu", n);
    std::vector<float> rt = a; apply_matrix3(rt.data(), n, M); apply_matrix3(rt.data(), n, Mi);
    double wr = 0; for (size_t i = 0; i < a.size(); ++i) wr = std::max<double>(wr, std::fabs(rt[i] - a[i]) / (1.0 + a[i]));
    CHECK(wr < 2e-5, "M then M^-1 roundtrip n=%zu worst=%g", n, wr);
  }
  float gray[12]; for (int i = 0; i < 4; ++i) gray[3 * i] = gray[3 * i + 1] = gray[3 * i + 2] = 0.1f * (i + 1);
  apply_matrix3(gray, 4, M);
  bool neutral = true; for (int i = 0; i < 4; ++i) neutral &= std::fabs(gray[3 * i] - 0.1f * (i + 1)) < 1e-6f && std::fabs(gray[3 * i + 2] - 0.1f * (i + 1)) < 1e-6f;
  CHECK(neutral, "row-sum-1 matrix keeps neutrals neutral");
}

static void test_denoise() {
  std::printf("[adaptive denoise]\n");
  const int w = 128, h = 96; const NoiseModel nm{0.004f, 1e-5f};
  Image clean(w, h, 3), noisy(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) {
    const float L = (x < w / 2 ? 0.05f : 0.5f) * (1.f + 0.2f * y / h);
    clean.at(x, y, c) = L;
    noisy.at(x, y, c) = L + std::sqrt(nm.a * L + nm.b) * gauss(x, y, c);
  }
  const Image den = denoise_adaptive(noisy, nm);
  const double before = rmse(noisy, clean), after = rmse(den, clean);
  const double fb = rmse(noisy, clean, 8, w / 2 - 8), fa = rmse(den, clean, 8, w / 2 - 8);
  std::printf("  RMSE overall %.4f -> %.4f (%.2fx); dark flat region %.4f -> %.4f (%.2fx)\n", before, after, before / after, fb, fa, fb / fa);
  CHECK(before / after > 1.8, "overall improvement %g", before / after);
  CHECK(fb / fa > 1.8, "flat-region improvement %g", fb / fa);
  // The 10x step edge must survive: compare the means just either side of the edge.
  double l = 0, r = 0; int n = 0;
  for (int y = 0; y < h; ++y) { l += den.at(w / 2 - 2, y, 1) / (1.f + 0.2f * y / h); r += den.at(w / 2 + 1, y, 1) / (1.f + 0.2f * y / h); ++n; }
  l /= n; r /= n;
  std::printf("  edge levels %.4f / %.4f (truth 0.05 / 0.50)\n", l, r);
  CHECK(r - l > 0.9 * 0.45, "edge contrast preserved: %g", r - l);
  CHECK(std::fabs(l - 0.05) < 0.02 && std::fabs(r - 0.5) < 0.04, "no bleeding across edge");
  CHECK(denoise_adaptive(noisy, nm, 0.f).d == noisy.d, "strength 0 is identity");
  const Image d1 = denoise_adaptive(noisy, nm, 1.f, 2, 1), d3 = denoise_adaptive(noisy, nm, 1.f, 2, 3);
  CHECK(d1.d == d3.d, "thread-count independent");
  CHECK(!denoise_adaptive(Image(), nm).valid() && !denoise_adaptive(noisy, nm, 1.f, 0).valid() && !denoise_adaptive(noisy, nm, 1.f, 99).valid(), "invalid arguments rejected");
  Image clean2 = clean; const Image dc = denoise_adaptive(clean2, nm);
  CHECK(rmse(dc, clean) < 0.01, "noise-free input barely changed: %g", rmse(dc, clean));
}

static void test_sharpen() {
  std::printf("[edge-aware sharpening]\n");
  const int w = 96, h = 48;
  Image soft(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
    const float t = std::min(std::max((x - (w / 2 - 3)) / 6.f, 0.f), 1.f), s = t * t * (3.f - 2.f * t);
    const float Y = 0.2f + 0.6f * s;
    soft.at(x, y, 0) = Y; soft.at(x, y, 1) = Y * 0.9f; soft.at(x, y, 2) = Y * 0.8f;
  }
  const SharpenParams sp; const Image sh = sharpen_edge_aware(soft, sp);
  float inLo = 1, inHi = 0;  // true input luma range (colour tint makes it 0.914*Y, not Y)
  for (int x = 0; x < w; ++x) { const float Y = luma709(soft.at(x, 20, 0), soft.at(x, 20, 1), soft.at(x, 20, 2)); inLo = std::min(inLo, Y); inHi = std::max(inHi, Y); }
  auto maxGrad = [&](const Image& im) { float g = 0; for (int x = 1; x < w; ++x) g = std::max(g, std::fabs(im.at(x, 20, 1) - im.at(x - 1, 20, 1))); return g; };
  float lo = 1, hi = 0; for (int x = 0; x < w; ++x) { const float Y = luma709(sh.at(x, 20, 0), sh.at(x, 20, 1), sh.at(x, 20, 2)); lo = std::min(lo, Y); hi = std::max(hi, Y); }
  std::printf("  max edge gradient %.4f -> %.4f (%.2fx); luma range %.4f..%.4f (input %.4f..%.4f)\n", maxGrad(soft), maxGrad(sh), maxGrad(sh) / maxGrad(soft), lo, hi, inLo, inHi);
  // Unsharp-mask theory: gradient gain = 1 + a*(1 - gradBlur/gradImage) (~1.17 here for a=0.6). Require a clear
  // gain at the default and strictly monotonic growth with `amount`; halo bound must hold at high amount too.
  CHECK(maxGrad(sh) > 1.1f * maxGrad(soft), "edge sharpened at default");
  {
    float prev = maxGrad(soft);
    for (float a : {0.3f, 0.6f, 1.2f}) {
      SharpenParams q = sp; q.amount = a; const Image o = sharpen_edge_aware(soft, q);
      CHECK(maxGrad(o) > prev, "gain monotonic in amount (a=%.1f: %g <= %g)", a, maxGrad(o), prev);
      prev = maxGrad(o);
      float l2 = 1, h2 = 0; for (int x = 0; x < w; ++x) { const float Y = luma709(o.at(x, 20, 0), o.at(x, 20, 1), o.at(x, 20, 2)); l2 = std::min(l2, Y); h2 = std::max(h2, Y); }
      CHECK(h2 <= inHi + q.max_overshoot + 1e-4f && l2 >= inLo - q.max_overshoot - 1e-4f, "halo bound at amount %.1f", a);
    }
  }
  CHECK(hi <= inHi + sp.max_overshoot + 1e-4f && lo >= inLo - sp.max_overshoot - 1e-4f, "halo bounded by max_overshoot");
  double worst = 0; for (int x = 0; x < w; ++x) { const float r = sh.at(x, 20, 0), g = sh.at(x, 20, 1); if (r < 0.999f && g > 0.01f) worst = std::max<double>(worst, std::fabs(r / g - 1.f / 0.9f)); }
  CHECK(worst < 2e-3, "hue preserved, worst ratio error %g", worst);
  CHECK(sharpen_edge_aware(soft, SharpenParams{0.f, 2, 0.02f, 0.06f}).d == soft.d, "amount 0 identity");
  Image flat(w, h, 3), noisy(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) { flat.at(x, y, c) = 0.5f; noisy.at(x, y, c) = 0.5f + 0.004f * gauss(x, y, c); }
  const Image sn = sharpen_edge_aware(noisy, sp);
  auto sd = [&](const Image& im) { double m = 0, v = 0; size_t n = 0; for (int y = 4; y < h - 4; ++y) for (int x = 4; x < w - 4; ++x) { m += im.at(x, y, 1); ++n; } m /= n; for (int y = 4; y < h - 4; ++y) for (int x = 4; x < w - 4; ++x) { const double d = im.at(x, y, 1) - m; v += d * d; } return std::sqrt(v / n); };
  std::printf("  noise-only region std %.5f -> %.5f\n", sd(noisy), sd(sn));
  CHECK(sd(sn) < 1.08 * sd(noisy), "noise not amplified");
  CHECK(!sharpen_edge_aware(Image(), sp).valid() && !sharpen_edge_aware(soft, SharpenParams{0.5f, 0, 0.02f, 0.06f}).valid(), "invalid arguments rejected");
  CHECK(sharpen_edge_aware(soft, sp, 1).d == sharpen_edge_aware(soft, sp, 4).d, "thread-count independent");
}

static void test_tonemap_controls() {
  std::printf("[tone mapping controls]\n");
  const int w = 96, h = 96;
  Image tex(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) tex.at(x, y, c) = 0.1f * (((x / 4 + y / 4) & 1) ? 1.2f : 0.8f);
  auto contrast = [&](const Image& im) { double m = 0, v = 0; size_t n = 0; for (size_t i = 1; i < im.d.size(); i += 3) { m += im.d[i]; ++n; } m /= n; for (size_t i = 1; i < im.d.size(); i += 3) v += (im.d[i] - m) * (im.d[i] - m); return std::sqrt(v / n); };
  ToneParams base, boost; boost.detail_gain = 2.f;
  const double c1 = contrast(tonemap_local(tex, base)), c2 = contrast(tonemap_local(tex, boost));
  std::printf("  local contrast (std of output): gain 1 -> %.4f, gain 2 -> %.4f\n", c1, c2);
  CHECK(c2 > 1.5 * c1, "detail_gain raises local contrast");
  const int rw = 160; Image ramp(rw, 8, 3);
  for (int y = 0; y < 8; ++y) for (int x = 0; x < rw; ++x) for (int c = 0; c < 3; ++c) ramp.at(x, y, c) = 0.01f * std::pow(10.f, 3.f * x / (rw - 1));
  const Image r0 = tonemap_local(ramp);
  bool allMono = true; double darkLift = 0, brightDrop = 0;
  for (float s : {0.f, 0.5f, 1.f}) for (float hh : {0.f, 0.5f, 1.f}) {
    ToneParams p; p.shadow_lift = s; p.highlight_compress = hh; const Image o = tonemap_local(ramp, p);
    for (int x = 1; x < rw; ++x) allMono &= o.at(x, 4, 1) >= o.at(x - 1, 4, 1) - 1e-5f;
    if (s == 1.f && hh == 0.f) darkLift = o.at(20, 4, 1) - r0.at(20, 4, 1);
    if (s == 0.f && hh == 1.f) brightDrop = r0.at(rw - 40, 4, 1) - o.at(rw - 40, 4, 1);
  }
  std::printf("  shadow_lift=1 raises dark px by %.4f; highlight_compress=1 lowers bright px by %.4f\n", darkLift, brightDrop);
  CHECK(allMono, "monotone for all shadow/highlight combinations");
  CHECK(darkLift > 0.02, "shadows lifted");
  CHECK(brightDrop > 0.01, "highlights compressed");
  std::vector<float> out(ramp.d.size());
  CHECK(tonemap_local_into(ramp.d.data(), rw, 8, ToneParams(), out.data()) && out == r0.d, "tonemap_local_into == tonemap_local");
  CHECK(!tonemap_local_into(nullptr, 4, 4, ToneParams(), out.data()) && !tonemap_local_into(ramp.d.data(), 0, 4, ToneParams(), out.data()), "invalid args");
}

static void test_pipeline() {
  std::printf("[finish pipeline]\n");
  const int w = 120, h = 80; const float cast[3] = {1.3f, 1.0f, 0.7f}; const NoiseModel nm{0.003f, 1e-6f};
  Image rad(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) { const float L = 0.02f * std::pow(10.f, 2.f * x / w) * (0.8f + 0.4f * uni(x / 5, y / 5, 3)); for (int c = 0; c < 3; ++c) { const float t = L * cast[c]; rad.at(x, y, c) = t + std::sqrt(nm.a * t + nm.b) * gauss(x, y, c); } }
  FinishParams p; p.noise = nm; std::string err;
  const Image o = finish(rad, p, &err);
  CHECK(o.valid() && o.w == w && o.h == h, "finish: %s", err.c_str());
  bool ok = true; for (float v : o.d) ok &= std::isfinite(v) && v >= 0.f && v <= 1.f;
  CHECK(ok, "finite and in [0,1]");
  double mr = 0, mg = 0, mb = 0; for (size_t i = 0; i < o.d.size(); i += 3) { mr += o.d[i]; mg += o.d[i + 1]; mb += o.d[i + 2]; }
  std::printf("  mean output channel ratios r/g=%.4f b/g=%.4f (cast removed if ~1)\n", mr / mg, mb / mg);
  CHECK(std::fabs(mr / mg - 1.0) < 0.03 && std::fabs(mb / mg - 1.0) < 0.03, "white balance neutralises the cast");
  FinishParams off = p; off.white_balance = false; const Image raw = finish(rad, off, &err);
  double rr = 0, gg = 0; for (size_t i = 0; i < raw.d.size(); i += 3) { rr += raw.d[i]; gg += raw.d[i + 1]; }
  CHECK(rr / gg > 1.1, "without WB the cast remains (%g)", rr / gg);
  FinishParams t1 = p, t4 = p; t1.threads = 1; t4.threads = 4;
  CHECK(finish(rad, t1).d == finish(rad, t4).d, "thread-count independent");
  FinishParams man = p; man.use_manual_gains = true; man.manual_gains = Gains{1.f / 1.3f, 1.f, 1.f / 0.7f};
  const Image om = finish(rad, man);
  double mr2 = 0, mg2 = 0; for (size_t i = 0; i < om.d.size(); i += 3) { mr2 += om.d[i]; mg2 += om.d[i + 1]; }
  CHECK(std::fabs(mr2 / mg2 - 1.0) < 0.03, "manual gains path");
  CHECK(!finish(Image(), p, &err).valid() && !err.empty(), "invalid input rejected with message");
  FinishParams ccm = p; ccm.use_ccm = true; const float M[9] = {1.2f, -0.1f, -0.1f, -0.1f, 1.2f, -0.1f, -0.1f, -0.1f, 1.2f}; std::copy(M, M + 9, ccm.ccm);
  const Image oc = finish(rad, ccm, &err); bool okc = oc.valid(); if (okc) for (float v : oc.d) okc &= std::isfinite(v) && v >= 0.f && v <= 1.f;
  CHECK(okc, "CCM path finite and in range");
}

// ---- verbatim copies of the ORIGINAL out-of-place algorithms, used as the bit-exact reference ----
static Image refDenoise(const Image& in, const NoiseModel& nm, float strength, int R) {
  const int w = in.w, h = in.h, K = 2 * R + 1; Image out(w, h, 3); std::vector<float> Y(static_cast<size_t>(w) * h);
  for (size_t i = 0; i < Y.size(); ++i) Y[i] = luma709(in.d[3 * i], in.d[3 * i + 1], in.d[3 * i + 2]);
  std::vector<float> sw(static_cast<size_t>(K) * K); const float ss = 0.8f * R;
  for (int j = -R; j <= R; ++j) for (int i = -R; i <= R; ++i) sw[static_cast<size_t>(j + R) * K + (i + R)] = std::exp(-(i * i + j * j) / (2.f * ss * ss));
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) {
    const size_t p = static_cast<size_t>(y) * w + x;
    const float sig = std::sqrt(std::max(nm.a * std::max(Y[p], 0.f) + nm.b, 1e-12f)) * strength;
    const float inv = 1.f / (2.f * (2.f * sig) * (2.f * sig)); float acc[3] = {0, 0, 0}, wsum = 0;
    for (int j = -R; j <= R; ++j) { const int yy = std::min(std::max(y + j, 0), h - 1);
      for (int i = -R; i <= R; ++i) { const int xx = std::min(std::max(x + i, 0), w - 1); const size_t q = static_cast<size_t>(yy) * w + xx;
        const float d = Y[q] - Y[p]; const float wt = sw[static_cast<size_t>(j + R) * K + (i + R)] * std::exp(-d * d * inv);
        acc[0] += wt * in.d[3 * q]; acc[1] += wt * in.d[3 * q + 1]; acc[2] += wt * in.d[3 * q + 2]; wsum += wt; } }
    for (int c = 0; c < 3; ++c) out.d[3 * p + c] = acc[c] / wsum; }
  return out;
}

static void test_inplace_equivalence() {
  std::printf("[in-place == original out-of-place, bit-exact]\n");
  const NoiseModel nm{0.004f, 1e-5f};
  const int sizes[][2] = {{70, 200}, {33, 129}, {128, 64}, {17, 65}, {5, 300}};  // several bands, odd sizes, band edges at 64/128
  for (const auto& sz : sizes) for (int R : {1, 2, 4}) {
    const int w = sz[0], h = sz[1]; Image im(w, h, 3);
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) { const float L = (x < w / 2 ? 0.05f : 0.5f) * (1.f + 0.2f * y / h); im.at(x, y, c) = L + std::sqrt(nm.a * L + nm.b) * gauss(x, y, c); }
    const Image ref = refDenoise(im, nm, 1.f, R);
    for (int th : {1, 2, 5}) { Image ip = im; CHECK(denoise_inplace(ip.d.data(), w, h, nm, 1.f, R, th) && ip.d == ref.d, "denoise %dx%d R=%d threads=%d differs from reference", w, h, R, th); }
  }
  // sharpen in place must equal the public Image API (which copies) for several shapes
  for (const auto& sz : sizes) { const int w = sz[0], h = sz[1]; Image im(w, h, 3);
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) im.at(x, y, c) = 0.5f + 0.3f * std::sin(0.4f * x) * std::cos(0.3f * y) + 0.004f * gauss(x, y, c);
    const Image a = sharpen_edge_aware(im, SharpenParams(), 1); Image b = im; CHECK(sharpen_inplace(b.d.data(), w, h, SharpenParams(), 3) && a.d == b.d, "sharpen %dx%d in-place vs copy", w, h); }
  // fully in-place finish (out == radiance) equals out-of-place
  const int w = 90, h = 150; Image rad(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) rad.at(x, y, c) = 0.02f * std::pow(10.f, 2.f * x / w) * (c == 0 ? 1.3f : c == 2 ? 0.7f : 1.f) * (0.8f + 0.4f * uni(x / 5, y / 5, 3)) + 0.003f * gauss(x, y, c) * 0.1f;
  phcie_finish_params p; phcie_finish_params_default(&p); p.noise_a = 0.003f; p.threads = 3;
  std::vector<float> outOf(rad.d.size()), alias = rad.d;
  CHECK(phcie_finish(rad.d.data(), w, h, &p, outOf.data()) == PHCIE_OK && phcie_finish(alias.data(), w, h, &p, alias.data()) == PHCIE_OK, "finish calls");
  CHECK(outOf == alias, "phcie_finish with out == radiance equals out-of-place");
}

static void test_failure_leaves_buffers_untouched() {
  std::printf("[invalid parameters never modify the caller's buffers]\n");
  const int w = 40, h = 30; Image rad(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) rad.at(x, y, c) = 0.05f + 0.01f * x + 0.1f * c + 0.002f * y;
  const std::vector<float> before = rad.d;
  std::vector<FinishParams> bad(6);
  bad[0].sharpen_params.radius = 0; bad[1].sharpen_params.amount = -1.f; bad[2].denoise_strength = -0.5f;
  bad[3].use_manual_gains = true; bad[3].manual_gains = Gains{1.f, 0.f, 1.f};
  bad[4].use_ccm = true; bad[4].ccm[4] = std::nanf("");
  bad[5].tone.detail_gain = -2.f;
  for (size_t i = 0; i < bad.size(); ++i) {
    std::string err; Image copy = rad;
    CHECK(!finish_inplace(copy.d.data(), w, h, bad[i], &err) && !err.empty(), "case %zu rejected with message", i);
    CHECK(copy.d == before, "case %zu: in-place buffer untouched after rejection", i);
    CHECK(!finish(rad, bad[i]).valid(), "case %zu: finish() rejects", i);
    phcie_finish_params cp; phcie_finish_params_default(&cp);
    cp.sharpen_radius = bad[i].sharpen_params.radius; cp.sharpen_amount = bad[i].sharpen_params.amount; cp.denoise_strength = bad[i].denoise_strength;
    cp.use_manual_gains = bad[i].use_manual_gains; cp.gain_g = bad[i].manual_gains.g; cp.use_ccm = bad[i].use_ccm; cp.ccm[4] = bad[i].ccm[4]; cp.tone_detail_gain = bad[i].tone.detail_gain;
    std::vector<float> sentinel(rad.d.size(), 123.f), alias = rad.d;
    CHECK(phcie_finish(rad.d.data(), w, h, &cp, sentinel.data()) == PHCIE_ERR_PROCESS, "case %zu: C ABI error code", i);
    bool allSentinel = true; for (float v : sentinel) allSentinel &= (v == 123.f);
    CHECK(allSentinel, "case %zu: C ABI output buffer untouched (not even the copy)", i);
    CHECK(phcie_finish(alias.data(), w, h, &cp, alias.data()) == PHCIE_ERR_PROCESS && alias == before, "case %zu: aliased C ABI call leaves radiance intact", i);
  }
  FinishParams good; std::string err; CHECK(validate_finish_params(good, &err), "defaults are valid: %s", err.c_str());
}

static void test_c_abi_finish() {
  std::printf("[C ABI finish]\n");
  const int w = 64, h = 48; const NoiseModel nm{0.003f, 1e-6f};
  Image rad(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) { const float L = 0.02f * std::pow(10.f, 2.f * x / w) * (0.8f + 0.4f * uni(x / 5, y / 5, 3)); for (int c = 0; c < 3; ++c) rad.at(x, y, c) = L * (c == 0 ? 1.3f : c == 2 ? 0.7f : 1.f) + 0.01f * std::sqrt(L) * gauss(x, y, c); }
  FinishParams fp; fp.noise = nm; fp.threads = 2; const Image ref = finish(rad, fp);
  phcie_finish_params p; phcie_finish_params_default(&p); p.noise_a = nm.a; p.noise_b = nm.b; p.threads = 2;
  std::vector<float> out(rad.d.size());
  CHECK(phcie_finish(rad.d.data(), w, h, &p, out.data()) == PHCIE_OK, "ok");
  CHECK(out == ref.d, "C ABI result identical to C++ finish()");
  CHECK(phcie_finish(nullptr, w, h, &p, out.data()) == PHCIE_ERR_ARG && phcie_finish(rad.d.data(), 0, h, &p, out.data()) == PHCIE_ERR_ARG &&
        phcie_finish(rad.d.data(), w, h, nullptr, out.data()) == PHCIE_ERR_ARG, "argument validation");
  p.sharpen_radius = 0;  // invalid sharpen radius -> processing error, not a crash
  CHECK(phcie_finish(rad.d.data(), w, h, &p, out.data()) == PHCIE_ERR_PROCESS, "invalid parameter surfaces as PROCESS error");
  CHECK((phcie_neon_enabled() != 0) == neon_enabled(), "neon flag consistent");
}

static void test_white_level() {
  std::printf("[tone white level]\n");
  const int w = 96, h = 64;
  // an already finished photo in linear light: values up to ~0.8, strong local contrast
  Image rad(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) rad.at(x, y, c) = std::min(0.8f, 0.01f + 0.79f * (x / float(w)) * (0.7f + 0.3f * uni(x / 3, y / 3, c)) + (y > 40 ? 0.f : 0.1f));
  ToneParams tp; tp.saturation = 1.f; tp.detail_gain = 1.f; tp.target_range = 1.0e6f;
  const Image autoWhite = tonemap_local(rad, tp);
  tp.white_level = 1.f; const Image fixedWhite = tonemap_local(rad, tp);
  double maxd = 0, meanShift = 0;
  for (size_t i = 0; i < rad.d.size(); ++i) { maxd = std::max(maxd, double(std::fabs(fixedWhite.d[i] - linear_to_srgb(rad.d[i])))); meanShift += autoWhite.d[i] - fixedWhite.d[i]; }
  meanShift /= rad.d.size();
  std::printf("  fixed white=1: max |out - srgb(in)| = %.2e; auto white brightens by mean %.3f\n", maxd, meanShift);
  CHECK(maxd < 2e-4, "white_level=1 with neutral controls reproduces the input (max diff %.2e)", maxd);
  CHECK(meanShift > 0.02, "default (auto) still re-normalises to the brightest area (unchanged behaviour), shift %.3f", meanShift);
  FinishParams fp; fp.tone.white_level = -1.f; std::string err; CHECK(!validate_finish_params(fp, &err), "negative white level rejected");
  fp.tone.white_level = std::nanf(""); CHECK(!validate_finish_params(fp, &err), "NaN white level rejected");
  phcie_finish_params cp; phcie_finish_params_default(&cp); CHECK(cp.tone_white_level == 0.f, "C ABI default is auto (0)");
}

int main() {
  test_white_level();
  test_failure_leaves_buffers_untouched();
  test_inplace_equivalence();
  test_c_abi_finish();
  test_white_balance(); test_matrix_neon(); test_denoise(); test_sharpen(); test_tonemap_controls(); test_pipeline();
  std::printf("\n%d checks, %d failed\n", g_run, g_fail);
  return g_fail ? 1 : 0;
}
