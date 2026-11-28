// Self-contained test harness (no external framework). Exit code != 0 on any failure.
#include <algorithm>
#include <atomic>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <string>
#include <vector>

#include "phcie/phcie.h"
#include "phcie/phcie_c.h"

using namespace phcie;

static int g_fail = 0, g_run = 0;
#define CHECK(cond, ...) do { ++g_run; if (!(cond)) { ++g_fail; std::printf("  FAIL %s:%d  %s  ", __FILE__, __LINE__, #cond); std::printf(__VA_ARGS__); std::printf("\n"); } } while (0)

// ---- synthetic HDR scene: 3 decades of luminance + texture, with optional moving square ----
// Deterministic, NON-periodic value noise (periodic textures alias in coarse pyramid levels and make shift ambiguous).
static float hash01(int x, int y) {
  uint32_t h = static_cast<uint32_t>(x) * 374761393u + static_cast<uint32_t>(y) * 668265263u;
  h = (h ^ (h >> 13)) * 1274126177u; h ^= h >> 16;
  return static_cast<float>(h & 0xffffu) / 65535.f;
}
static float valueNoise(float x, float y) {
  const int ix = static_cast<int>(std::floor(x)), iy = static_cast<int>(std::floor(y));
  const float fx = x - ix, fy = y - iy, sx = fx * fx * (3 - 2 * fx), sy = fy * fy * (3 - 2 * fy);
  const float a = hash01(ix, iy), b = hash01(ix + 1, iy), c = hash01(ix, iy + 1), d = hash01(ix + 1, iy + 1);
  return (a + (b - a) * sx) + ((c + (d - c) * sx) - (a + (b - a) * sx)) * sy;
}
static float sceneRadF(float x, float y, int w, int c) {
  const float col[3] = {1.0f, 0.8f, 0.6f};
  const float base = 0.01f * std::pow(10.f, 3.0f * x / static_cast<float>(w - 1));
  const float tex = 1.f + 0.35f * (valueNoise(x / 6.f, y / 6.f) * 2.f - 1.f) + 0.15f * (valueNoise(x / 2.5f, y / 2.5f) * 2.f - 1.f);
  return base * tex * col[c];
}
static float sceneRad(int x, int y, int w, int c) { return sceneRadF(static_cast<float>(x), static_cast<float>(y), w, c); }
static Image scene(int w, int h, int sqx = -1, int sqy = -1, float sqRad = 0.3f) {
  Image r(w, h, 3);
  for (int y = 0; y < h; ++y)
    for (int x = 0; x < w; ++x)
      for (int c = 0; c < 3; ++c) {
        float v = sceneRad(x, y, w, c);
        if (sqx >= 0 && x >= sqx && x < sqx + 16 && y >= sqy && y < sqy + 16) v = sqRad;
        r.at(x, y, c) = v;
      }
  return r;
}
// Simulated 8-bit capture of radiance at linear exposure scale e.
static Image capture(const Image& rad, float e) {
  Image o(rad.w, rad.h, 3);
  for (size_t i = 0; i < rad.d.size(); ++i)
    o.d[i] = std::round(255.f * linear_to_srgb(std::min(rad.d[i] * e, 1.f))) / 255.f;
  return o;
}
static Frame mk(const Image& rad, float e) { Frame f; f.srgb = capture(rad, e); f.exp.time_s = e; f.exp.iso = 100.f; return f; }

static void test_color() {
  std::printf("[color]\n");
  float worst = 0;
  for (int i = 0; i <= 1000; ++i) { const float v = i / 1000.f; worst = std::max(worst, std::fabs(linear_to_srgb(srgb_to_linear(v)) - v)); }
  CHECK(worst < 1e-5f, "roundtrip worst=%g", worst);
  CHECK(std::fabs(srgb_to_linear(0.5f) - 0.21404f) < 1e-4f, "mid-gray %g", srgb_to_linear(0.5f));
  CHECK(srgb_to_linear(-1.f) == 0.f && std::fabs(srgb_to_linear(2.f) - 1.f) < 1e-6f, "clamping");
}

static void test_exposure() {
  std::printf("[exposure]\n");
  auto a = plan_bracket_ev(3, 2.f);
  CHECK(a.size() == 3 && a[0] == -2.f && a[1] == 0.f && a[2] == 2.f, "3x2");
  auto b = plan_bracket_ev(4, 1.f);
  CHECK(b.size() == 4 && std::fabs(b[0] + 1.5f) < 1e-6f && std::fabs(b[3] - 1.5f) < 1e-6f, "4x1");
  CHECK(plan_bracket_ev(0, 1.f).empty(), "n=0");
  CHECK(std::fabs(ev_to_scale(3.f) - 8.f) < 1e-6f && std::fabs(ev_to_scale(-1.f) - 0.5f) < 1e-6f, "ev scale");
  Exposure e; e.time_s = 0.01f; e.iso = 400.f;
  CHECK(std::fabs(e.relative() - 0.04f) < 1e-7f, "relative exposure");
}

static void test_alignment() {
  std::printf("[alignment]\n");
  const int w = 160, h = 120;
  const Image rad = scene(w, h);
  const Image ref = capture(rad, 1.f);
  // Search range for 160x120 with 3 pyramid levels is +/-11 px (documented limit).
  const Shift truths[] = {{3, -2}, {-5, 4}, {0, 0}, {7, -7}, {-6, 5}, {1, 1}, {10, 9}, {-11, 0}};
  for (const Shift t : truths) {
    const Image moved = translate(capture(rad, 0.25f), t);  // different exposure AND shifted
    const Shift s = estimate_shift_mtb(ref, moved);
    CHECK(s.dx == t.dx && s.dy == t.dy, "truth(%d,%d) got(%d,%d)", t.dx, t.dy, s.dx, s.dy);
  }
  CHECK(estimate_shift_mtb(Image(), ref).dx == 0, "invalid input -> zero shift");
  { // Documented limit: shifts beyond the pyramid range cannot be recovered exactly; must stay bounded, not crash.
    const Shift s = estimate_shift_mtb(ref, translate(capture(rad, 0.25f), {20, 15}));
    CHECK(std::abs(s.dx) <= 11 && std::abs(s.dy) <= 11, "out-of-range shift stays within search range (%d,%d)", s.dx, s.dy);
  }
  const Image rt = translate(translate(ref, {4, 3}), {-4, -3});
  float worst = 0; for (int y = 8; y < h - 8; ++y) for (int x = 8; x < w - 8; ++x) worst = std::max(worst, std::fabs(rt.at(x, y, 0) - ref.at(x, y, 0)));
  CHECK(worst == 0.f, "translate roundtrip interior worst=%g", worst);
}

static void radianceError(const Image& got, const Image& truth, int margin, double& med, double& p95) {
  std::vector<double> e;
  for (int y = margin; y < got.h - margin; ++y)
    for (int x = margin; x < got.w - margin; ++x)
      for (int c = 0; c < 3; ++c) e.push_back(std::fabs(got.at(x, y, c) - truth.at(x, y, c)) / truth.at(x, y, c));
  std::sort(e.begin(), e.end());
  med = e[e.size() / 2]; p95 = e[static_cast<size_t>(e.size() * 0.95)];
}

static void test_fusion() {
  std::printf("[fusion]\n");
  const int w = 160, h = 120;
  const Image rad = scene(w, h);
  std::vector<Frame> fr{mk(rad, 8.f), mk(rad, 1.f), mk(rad, 0.05f)};
  FusionResult r; std::string err;
  CHECK(fuse(fr, FusionParams(), r, &err), "fuse failed: %s", err.c_str());
  double med, p95; radianceError(r.radiance, rad, 0, med, p95);
  std::printf("  3-frame HDR recovery: median rel err %.4f, p95 %.4f (scene spans ~%.0f:1)\n", med, p95, 1500.0);
  CHECK(med < 0.02, "median error %g", med);
  CHECK(p95 < 0.10, "p95 error %g", p95);
  CHECK(r.ghost_fraction < 0.01f, "static scene ghost fraction %g", r.ghost_fraction);
  // Single exposure cannot cover the range: fusion must beat the best single frame.
  std::vector<Frame> one{mk(rad, 1.f)}; FusionResult r1; CHECK(fuse(one, FusionParams(), r1, &err), "single");
  double m1, p1; radianceError(r1.radiance, rad, 0, m1, p1);
  std::printf("  single-frame fallback: median %.4f p95 %.4f\n", m1, p1);
  CHECK(p95 < p1, "fusion p95 %g should beat single-frame p95 %g", p95, p1);
  CHECK(r1.ghost_fraction == 0.f, "single frame has no ghosts");

  // Misaligned input frame is recovered.
  std::vector<Frame> sh{mk(rad, 8.f), mk(rad, 1.f), mk(rad, 0.05f)};
  sh[2].srgb = translate(sh[2].srgb, {2, -1});
  FusionResult rs; CHECK(fuse(sh, FusionParams(), rs, &err), "shifted fuse");
  CHECK(rs.shifts[2].dx == 2 && rs.shifts[2].dy == -1, "shift est (%d,%d)", rs.shifts[2].dx, rs.shifts[2].dy);
  double ms, ps; radianceError(rs.radiance, rad, 8, ms, ps);
  std::printf("  misaligned frame, interior: median %.4f p95 %.4f\n", ms, ps);
  CHECK(ms < 0.03, "aligned fusion median %g", ms);

  // Validation.
  std::vector<Frame> bad{mk(rad, 1.f), mk(scene(80, 60), 1.f)};
  CHECK(!fuse(bad, FusionParams(), r, &err) && !err.empty(), "size mismatch rejected");
  CHECK(!fuse({}, FusionParams(), r, &err), "empty rejected");
  std::vector<Frame> zero{mk(rad, 1.f)}; zero[0].exp.time_s = 0.f;
  CHECK(!fuse(zero, FusionParams(), r, &err), "zero exposure rejected");
}

static void test_ghost() {
  std::printf("[ghost rejection]\n");
  const int w = 160, h = 120, sy = 50;
  const int sx[3] = {8, 56, 104};
  const float ev[3] = {8.f, 1.f, 0.05f};
  std::vector<Frame> fr;
  for (int i = 0; i < 3; ++i) fr.push_back(mk(scene(w, h, sx[i], sy), ev[i]));
  FusionParams on, off; off.reject_ghosts = false;
  FusionResult ron, roff; std::string err;
  CHECK(fuse(fr, on, ron, &err) && fuse(fr, off, roff, &err), "fuse: %s", err.c_str());
  const int rx = sx[ron.ref_index];
  auto sqErr = [&](const Image& im) {
    double s = 0; int n = 0;
    for (int y = sy + 3; y < sy + 13; ++y) for (int x = rx + 3; x < rx + 13; ++x) for (int c = 0; c < 3; ++c) { s += std::fabs(im.at(x, y, c) - 0.3f) / 0.3f; ++n; }
    return s / n;
  };
  const double eOn = sqErr(ron.radiance), eOff = sqErr(roff.radiance);
  std::printf("  ref frame=%d square error: with rejection %.4f, without %.4f; ghost px fraction %.4f\n", ron.ref_index, eOn, eOff, ron.ghost_fraction);
  CHECK(eOn < 0.08, "rejection error %g", eOn);
  CHECK(eOff > 2.0 * eOn, "no-rejection %g should be >2x rejection %g", eOff, eOn);
  CHECK(ron.ghost_fraction > 0.f && ron.ghost_fraction < 0.2f, "ghost fraction %g", ron.ghost_fraction);
  CHECK(ron.ghost_mask.at(rx + 8, sy + 8, 0) > 0.5f, "mask set inside moving object");
  CHECK(ron.ghost_mask.at(w / 2, 5, 0) < 0.5f, "mask clear in static background");
  for (int i = 0; i < 3; ++i) CHECK(std::abs(ron.shifts[i].dx) <= 1 && std::abs(ron.shifts[i].dy) <= 1, "alignment not corrupted by moving object frame %d (%d,%d)", i, ron.shifts[i].dx, ron.shifts[i].dy);
}

static void test_tonemap() {
  std::printf("[tonemap]\n");
  const int w = 160, h = 64;
  Image ramp(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) ramp.at(x, y, c) = 0.01f * std::pow(10.f, 3.f * x / (w - 1));  // 1000:1
  const Image o = tonemap_local(ramp);
  CHECK(o.valid() && o.w == w && o.h == h, "shape");
  bool finite = true, inRange = true; for (float v : o.d) { finite &= std::isfinite(v); inRange &= (v >= 0.f && v <= 1.f); }
  CHECK(finite && inRange, "finite and in [0,1]");
  bool mono = true; for (int x = 1; x < w; ++x) mono &= (o.at(x, 32, 1) >= o.at(x - 1, 32, 1) - 1e-5f);
  CHECK(mono, "monotone on ramp");
  const float lo = srgb_to_linear(o.at(0, 32, 1)), hi = srgb_to_linear(o.at(w - 1, 32, 1));
  std::printf("  output linear range %.1f:1 (input 1000:1)\n", hi / std::max(lo, 1e-9f));
  CHECK(hi / std::max(lo, 1e-9f) < 500.f, "dynamic range compressed");
  Image gray(w, h, 3, 0.5f); const Image og = tonemap_local(gray);
  CHECK(og.valid() && std::fabs(og.at(10, 10, 0) - og.at(10, 10, 2)) < 1e-4f, "neutral stays neutral");
  CHECK(!tonemap_local(Image(4, 4, 1)).valid(), "non-RGB rejected");
}

static void test_c_abi() {
  std::printf("[C ABI]\n");
  const int w = 64, h = 48;
  const Image rad = scene(w, h);
  Image f0 = capture(rad, 8.f), f1 = capture(rad, 1.f), f2 = capture(rad, 0.05f);
  const float* fp[3] = {f0.d.data(), f1.d.data(), f2.d.data()};
  const float t[3] = {8.f, 1.f, 0.05f}, iso[3] = {100.f, 100.f, 100.f};
  std::vector<float> out(w * h * 3), tm(w * h * 3); float gf = -1.f;
  CHECK(phcie_fuse(fp, t, iso, 3, w, h, out.data(), &gf) == PHCIE_OK && gf >= 0.f, "fuse ok");
  Image got(w, h, 3); got.d = out; double med, p95; radianceError(got, rad, 0, med, p95);
  CHECK(med < 0.03, "C ABI median %g", med);
  CHECK(phcie_tonemap(out.data(), w, h, tm.data()) == PHCIE_OK, "tonemap ok");
  CHECK(phcie_fuse(nullptr, t, iso, 3, w, h, out.data(), nullptr) == PHCIE_ERR_ARG, "null frames");
  CHECK(phcie_fuse(fp, t, iso, 0, w, h, out.data(), nullptr) == PHCIE_ERR_ARG, "n=0");
  const float badT[3] = {8.f, 0.f, 0.05f};
  CHECK(phcie_fuse(fp, badT, iso, 3, w, h, out.data(), nullptr) == PHCIE_ERR_PROCESS, "bad exposure -> PROCESS");
  CHECK(phcie_tonemap(nullptr, w, h, tm.data()) == PHCIE_ERR_ARG, "null radiance");
}

// ---- known similarity transform rendering: img(x,y) = scene(M(x,y)), M defined exactly as phcie::Transform ----
struct TM { float dx, dy, deg; };
static Image renderRad(int w, int h, TM m) {
  Image r(w, h, 3);
  const float th = m.deg * 3.14159265358979f / 180.f, ct = std::cos(th), st = std::sin(th);
  const float cx = (w - 1) * 0.5f, cy = (h - 1) * 0.5f;
  for (int y = 0; y < h; ++y)
    for (int x = 0; x < w; ++x) {
      const float u = ct * (x - cx) - st * (y - cy) + cx + m.dx, v = st * (x - cx) + ct * (y - cy) + cy + m.dy;
      for (int c = 0; c < 3; ++c) r.at(x, y, c) = sceneRadF(u, v, w, c);
    }
  return r;
}

// If img(x,y) = scene(M(x,y)) then the transform that maps a REFERENCE pixel to its img location is M^-1.
static TM inverseOf(TM m) {
  const float th = m.deg * 3.14159265358979f / 180.f, ct = std::cos(th), st = std::sin(th);
  return TM{-(ct * m.dx + st * m.dy), -(-st * m.dx + ct * m.dy), -m.deg};
}

static void test_similarity() {
  std::printf("[similarity alignment: rotation + sub-pixel]\n");
  const int w = 160, h = 120;
  const Image ref = capture(renderRad(w, h, {0, 0, 0}), 1.f);
  const TM cases[] = {{1.5f, -0.7f, 1.0f}, {-2.3f, 3.1f, -0.8f}, {0.4f, 0.2f, 0.3f}, {0.f, 0.f, 0.f}, {3.f, 2.f, 1.5f}};
  double worstT = 0, worstR = 0;
  for (const TM m0 : cases) {
    const TM m = inverseOf(m0);  // expected sampling transform (ref pixel -> img location)
    const Image img = capture(renderRad(w, h, m0), 0.25f);  // different exposure too
    const Transform t = estimate_similarity(view(ref), view(img));
    const double et = std::max<double>(std::fabs(t.dx - m.dx), std::fabs(t.dy - m.dy));
    const double er = std::fabs(t.theta - m.deg * 3.14159265f / 180.f);
    worstT = std::max(worstT, et); worstR = std::max(worstR, er);
    std::printf("  truth(%.2f,%.2f,%.2fdeg) est(%.3f,%.3f,%.3fdeg) trans err %.3f px, rot err %.4f deg\n", m.dx, m.dy, m.deg, t.dx, t.dy, t.theta * 57.29578f, et, er * 57.29578);
    CHECK(et < 0.15, "translation error %g px", et);
    CHECK(er < 0.003, "rotation error %g rad", er);
    CHECK(std::fabs(t.cx - (w - 1) * 0.5f) < 1e-4f, "centre cx");
  }
  // Downscaled-feature path (s=2): result must still be expressed in full-resolution pixels.
  const int W = 640, H = 480; const TM m0{3.2f, -1.4f, 0.7f}; const TM m = inverseOf(m0);
  const Image bigRef = capture(renderRad(W, H, {0, 0, 0}), 1.f), bigImg = capture(renderRad(W, H, m0), 0.25f);
  const Transform t = estimate_similarity(view(bigRef), view(bigImg), 5, 320);
  const double et = std::max<double>(std::fabs(t.dx - m.dx), std::fabs(t.dy - m.dy)), er = std::fabs(t.theta - m.deg * 3.14159265f / 180.f);
  std::printf("  640x480 via 320px features: trans err %.3f px, rot err %.4f deg\n", et, er * 57.29578);
  CHECK(et < 0.35, "downscaled translation error %g", et);
  CHECK(er < 0.003, "downscaled rotation error %g", er);
  CHECK(!estimate_similarity(ImageView(), view(ref)).dx && estimate_similarity(ImageView(), view(ref)).theta == 0.f, "invalid input -> identity");
}

static void test_fusion_rotated() {
  std::printf("[fusion with rotated + sub-pixel misaligned frames]\n");
  const int w = 160, h = 120;
  const TM m[3] = {{0, 0, 0}, {1.2f, -0.8f, 0.5f}, {-1.7f, 0.9f, -0.6f}};
  const float ev[3] = {8.f, 1.f, 0.05f};
  std::vector<Frame> fr; for (int i = 0; i < 3; ++i) fr.push_back(mk(renderRad(w, h, m[i]), ev[i]));
  FusionParams sim, trn; trn.align_mode = AlignMode::Translation;
  FusionResult rs, rt; std::string err;
  CHECK(fuse(fr, sim, rs, &err) && fuse(fr, trn, rt, &err), "fuse %s", err.c_str());
  const Image truth = renderRad(w, h, m[rs.ref_index]);  // output lives in the reference frame
  double ms, ps, mt, pt; radianceError(rs.radiance, truth, 14, ms, ps); radianceError(rt.radiance, truth, 14, mt, pt);
  std::printf("  ref=%d similarity: median %.4f p95 %.4f | translation-only: median %.4f p95 %.4f\n", rs.ref_index, ms, ps, mt, pt);
  CHECK(ms < 0.03, "similarity median %g", ms);
  CHECK(ms < 0.5 * mt, "similarity (%g) must clearly beat translation-only (%g)", ms, mt);
  CHECK(rs.ghost_fraction < 0.03f, "false ghost fraction %g", rs.ghost_fraction);
}

// Regression: a harmless sub-pixel transform must never cost border pixels their only unclipped frame.
static void test_border_integrity() {
  std::printf("[border integrity with sub-pixel transforms]\n");
  const int w = 160, h = 120;
  struct Case { const char* name; TM m1; TM m2; bool noOverhang; };
  const Case cases[] = {{"static scene (aligner returns ~0.003 px)", {0, 0, 0}, {0, 0, 0}, true}, {"+0.3 px sub-pixel shift on the darkest frame", {0, 0, 0}, {0.3f, -0.2f, 0}, false},
                        {"-0.4 px shift on the darkest frame", {0, 0, 0}, {-0.4f, 0.4f, 0}, false}};
  for (const Case& cs : cases) {
    std::vector<Frame> fr{mk(renderRad(w, h, {0, 0, 0}), 8.f), mk(renderRad(w, h, cs.m1), 1.f), mk(renderRad(w, h, cs.m2), 0.05f)};
    FusionResult r; std::string err; CHECK(fuse(fr, FusionParams(), r, &err), "fuse %s", err.c_str());
    const Image truth = renderRad(w, h, r.ref_index == 0 ? TM{0, 0, 0} : (r.ref_index == 1 ? cs.m1 : cs.m2));
    double worstEdge = 0, worstInterior = 0;
    for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) {
      const double e = std::fabs(r.radiance.at(x, y, c) - truth.at(x, y, c)) / truth.at(x, y, c);
      if (x >= w - 3 || x < 3 || y < 3 || y >= h - 3) worstEdge = std::max(worstEdge, e); else worstInterior = std::max(worstInterior, e);
    }
    std::printf("  %-46s worst rel err: border %.4f, interior %.4f\n", cs.name, worstEdge, worstInterior);
    // Original bug: border 0.90 vs interior 0.02 (the only unclipped frame was dropped at the border).
    // Without overhang borders must match the interior. With up to 0.5 px overhang the border is extrapolated by clamping,
    // which legitimately costs up to about one pixel's worth of signal change (~0.1 here), far below the 0.9 failure.
    if (cs.noOverhang) CHECK(worstEdge <= 1.25 * worstInterior + 0.01, "%s: border (%g) much worse than interior (%g)", cs.name, worstEdge, worstInterior);
    CHECK(worstEdge < 0.15, "%s: border worst error %g (>=0.15 means edge pixels lost their only valid frame)", cs.name, worstEdge);
    CHECK(worstInterior < 0.15, "%s: interior worst error %g", cs.name, worstInterior);
  }
}

// Regression for a bug found on a real phone: periodic content made "shift 0" and "shift by one period" score identically and the
// search resolved the tie toward the first candidate scanned (-8 px), displacing frames that were already aligned (7% error, 12% ghosts).
// Scene radiance at integer coordinates, defined for ALL (x, y) (floor-based period) so a shifted view shows genuinely new content at
// the border, like a real camera, instead of the smeared edge strips that translate() produces.
static float floorDiv(int a, int b) { return static_cast<float>(a >= 0 ? a / b : -((-a + b - 1) / b)); }
static Image periodicScene(int w, int h, int square, int dx = 0, int dy = 0) {  // view whose content is moved by (dx,dy)
  Image r(w, h, 3);
  for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) for (int c = 0; c < 3; ++c) {
    const int sx = x - dx, sy = y - dy;
    const int parity = (static_cast<int>(floorDiv(sx, square)) + static_cast<int>(floorDiv(sy, square))) & 1;
    r.at(x, y, c) = 0.02f + 0.5f * sx / static_cast<float>(w - 1) + 0.05f * parity;
  }
  return r;
}
static void test_periodic_content() {
  std::printf("[repetitive / periodic content]\n");
  const int w = 96, h = 64;
  for (int square : {2, 3, 4, 6, 8}) {   // periods 4, 6, 8, 12, 16 px
    const Image rad = periodicScene(w, h, square);
    std::vector<Frame> fr{mk(rad, 4.f), mk(rad, 1.f), mk(rad, 0.25f)};
    for (AlignMode m : {AlignMode::Similarity, AlignMode::Translation}) {
      FusionParams p; p.align_mode = m; FusionResult r; std::string err;
      CHECK(fuse(fr, p, r, &err), "fuse %s", err.c_str());
      float maxShift = 0; for (const Transform& t : r.transforms) maxShift = std::max(maxShift, std::max(std::fabs(t.dx), std::fabs(t.dy)));
      double worst = 0; for (int y = 0; y < h; ++y) for (int x = 0; x < w; ++x) worst = std::max<double>(worst, std::fabs(r.radiance.at(x, y, 1) - rad.at(x, y, 1)) / rad.at(x, y, 1));
      if (m == AlignMode::Similarity) std::printf("  checker %2d px: max |shift| %.3f px, worst fused error %.4f, ghost %.4f\n", square * 2, maxShift, worst, r.ghost_fraction);
      CHECK(maxShift < 0.5f, "period %d (%s): aligned frames were displaced by %g px", square * 2, m == AlignMode::Similarity ? "similarity" : "translation", maxShift);
      CHECK(worst < 0.05, "period %d: worst fused error %g", square * 2, worst);
      CHECK(r.ghost_fraction < 0.01f, "period %d: false ghost fraction %g", square * 2, r.ghost_fraction);
    }
  }
  // A REAL shift on periodic content must still be found: either exactly, or as an EQUIVALENT explanation. A checkerboard with
  // period P is invariant under shifts of a full period in either axis and under a half-period shift in BOTH axes, so images
  // alone cannot tell those apart; anything else (e.g. the 8 px displacement of the original bug) is wrong.
  auto equivalent = [](double ex, double ey, int period) {
    const double h = period / 2.0; const double ax = ex / period, ay = ey / period;
    const bool full = std::fabs(ax - std::round(ax)) < 0.03 && std::fabs(ay - std::round(ay)) < 0.03;
    const double hx = ex / h, hy = ey / h;
    const bool half = std::fabs(hx - std::round(hx)) < 0.05 && std::fabs(hy - std::round(hy)) < 0.05 && (static_cast<long>(std::lround(hx)) + static_cast<long>(std::lround(hy))) % 2 == 0;
    return full || half;
  };
  for (auto sh : {std::pair<int, int>{3, 0}, {0, -2}, {-3, 2}, {4, 1}}) {
    const Image rad = periodicScene(w, h, 6);  // 12 px period
    const Image ref = capture(rad, 1.f), moved = capture(periodicScene(w, h, 6, sh.first, sh.second), 0.25f);  // realistic shifted view, different exposure
    const Transform t = estimate_similarity(view(ref), view(moved));
    const double ex = t.dx - sh.first, ey = t.dy - sh.second;
    const bool exact = std::fabs(ex) < 0.3 && std::fabs(ey) < 0.3;
    std::printf("  true shift (%d,%d) on a 12 px period -> estimated (%.3f, %.3f)%s\n", sh.first, sh.second, t.dx, t.dy, exact ? "" : "  [equivalent checkerboard symmetry]");
    CHECK(exact || equivalent(ex, ey, 12), "shift (%d,%d): estimate (%g,%g) is neither correct nor a symmetry-equivalent explanation", sh.first, sh.second, t.dx, t.dy);
  }
  // Identical frames must come back as the identity transform whatever the texture period.
  for (int square : {1, 2, 5, 7}) { const Image a = capture(periodicScene(w, h, square), 1.f);
    const Transform t = estimate_similarity(view(a), view(a)); CHECK(std::fabs(t.dx) < 0.05f && std::fabs(t.dy) < 0.05f && std::fabs(t.theta) < 1e-3f, "identical frames, square %d: got (%g,%g,%g)", square, t.dx, t.dy, t.theta); }
}

static void test_tiling_threading() {
  std::printf("[tiling / threading determinism]\n");
  const int w = 160, h = 120;
  const TM m[3] = {{0, 0, 0}, {1.2f, -0.8f, 0.5f}, {-1.7f, 0.9f, -0.6f}};
  const float ev[3] = {8.f, 1.f, 0.05f};
  std::vector<Frame> fr; for (int i = 0; i < 3; ++i) fr.push_back(mk(renderRad(w, h, m[i]), ev[i]));
  FusionParams a, b, c; a.threads = 1; a.tile_rows = 100000; b.threads = 4; b.tile_rows = 7; c.threads = 3; c.tile_rows = 1;
  FusionResult ra, rb, rc; std::string err;
  CHECK(fuse(fr, a, ra, &err) && fuse(fr, b, rb, &err) && fuse(fr, c, rc, &err), "fuse %s", err.c_str());
  CHECK(ra.radiance.d == rb.radiance.d && ra.radiance.d == rc.radiance.d, "radiance bit-identical across tile/thread configs");
  CHECK(ra.ghost_mask.d == rb.ghost_mask.d && ra.ghost_fraction == rb.ghost_fraction, "ghost mask identical");
  // Closed-form check of the LUT: a lone unaligned frame must equal srgb_to_linear(z)/e.
  std::vector<Frame> one{mk(renderRad(w, h, {0, 0, 0}), 1.f)}; FusionResult r1; FusionParams np; np.align = false;
  CHECK(fuse(one, np, r1, &err), "single");
  double worst = 0;
  for (size_t i = 0; i < r1.radiance.d.size(); ++i) {
    const float z = one[0].srgb.d[i];
    if (z <= np.sat_lo || z >= np.sat_hi) continue;
    worst = std::max<double>(worst, std::fabs(r1.radiance.d[i] - srgb_to_linear(z)) / srgb_to_linear(z));
  }
  std::printf("  LUT vs pow() worst relative deviation: %.2e\n", worst);
  CHECK(worst < 2e-6, "LUT deviation %g", worst);
  // Inputs must never be modified.
  std::vector<Frame> copy = fr; FusionResult rr; fuse(fr, FusionParams(), rr, &err);
  bool same = true; for (int i = 0; i < 3; ++i) same &= (copy[i].srgb.d == fr[i].srgb.d);
  CHECK(same, "inputs unchanged");
}

static void test_cancel_progress() {
  std::printf("[cancellation / progress]\n");
  const int w = 160, h = 120;
  std::vector<Frame> fr{mk(scene(w, h), 8.f), mk(scene(w, h), 1.f), mk(scene(w, h), 0.05f)};
  std::string err; FusionResult r;
  { std::atomic<bool> c(true); FusionParams p; p.cancel = &c; CHECK(!fuse(fr, p, r, &err) && err == "cancelled", "pre-cancelled: %s", err.c_str()); }
  { std::atomic<bool> c(false); std::atomic<int> calls(0); FusionParams p; p.cancel = &c; p.threads = 1; p.tile_rows = 4;
    p.progress = [&](float) { if (++calls == 3) c = true; };
    CHECK(!fuse(fr, p, r, &err) && err == "cancelled", "mid-flight cancel: %s", err.c_str());
    CHECK(calls.load() < 30, "stopped early (%d of 30 bands)", calls.load()); }
  { std::atomic<int> calls(0); std::atomic<int> maxScaled(0); FusionParams p; p.threads = 2; p.tile_rows = 10;
    p.progress = [&](float f) { ++calls; int v = static_cast<int>(f * 1000); int cur = maxScaled.load(); while (v > cur && !maxScaled.compare_exchange_weak(cur, v)) {} };
    CHECK(fuse(fr, p, r, &err), "fuse %s", err.c_str());
    CHECK(calls.load() == 12 && maxScaled.load() == 1000, "progress calls %d, max %d/1000", calls.load(), maxScaled.load()); }
}

static void test_c_abi_ex() {
  std::printf("[C ABI extended]\n");
  const int w = 96, h = 64;
  const TM m[3] = {{0, 0, 0}, {1.2f, -0.8f, 0.5f}, {-1.7f, 0.9f, -0.6f}};
  const float ev[3] = {8.f, 1.f, 0.05f};
  std::vector<Frame> fr; for (int i = 0; i < 3; ++i) fr.push_back(mk(renderRad(w, h, m[i]), ev[i]));
  const float* fp[3] = {fr[0].srgb.d.data(), fr[1].srgb.d.data(), fr[2].srgb.d.data()};
  const float t[3] = {8.f, 1.f, 0.05f}, iso[3] = {100.f, 100.f, 100.f};
  std::vector<float> out(w * h * 3), mask(w * h); float gf = -1.f;
  CHECK(phcie_fuse_ex(fp, t, iso, 3, w, h, 2, 2, 16, nullptr, nullptr, nullptr, out.data(), mask.data(), &gf) == PHCIE_OK, "fuse_ex ok");
  FusionParams p; p.threads = 2; p.tile_rows = 16; FusionResult ref; std::string err; fuse(fr, p, ref, &err);
  CHECK(out == ref.radiance.d && mask == ref.ghost_mask.d && gf == ref.ghost_fraction, "C ABI matches C++ API exactly");
  void* tok = phcie_cancel_create(); CHECK(tok != nullptr, "token");
  phcie_cancel_set(tok);
  CHECK(phcie_fuse_ex(fp, t, iso, 3, w, h, 2, 1, 8, tok, nullptr, nullptr, out.data(), nullptr, nullptr) == PHCIE_ERR_CANCELLED, "cancelled code");
  phcie_cancel_destroy(tok); phcie_cancel_destroy(nullptr);
  CHECK(phcie_fuse_ex(fp, t, iso, 3, w, h, 9, 0, 0, nullptr, nullptr, nullptr, out.data(), nullptr, nullptr) == PHCIE_ERR_ARG, "bad align mode");
  CHECK(phcie_fuse_ex(fp, t, iso, 3, w, h, 2, -1, 0, nullptr, nullptr, nullptr, out.data(), nullptr, nullptr) == PHCIE_ERR_ARG, "bad threads");
  const float* nullFrames[3] = {fp[0], nullptr, fp[2]};
  CHECK(phcie_fuse_ex(nullFrames, t, iso, 3, w, h, 2, 0, 0, nullptr, nullptr, nullptr, out.data(), nullptr, nullptr) == PHCIE_ERR_ARG, "null frame");
}

int main() {
  test_color(); test_exposure(); test_alignment(); test_fusion(); test_ghost(); test_tonemap(); test_c_abi();
  test_similarity(); test_fusion_rotated(); test_border_integrity(); test_periodic_content(); test_tiling_threading(); test_cancel_progress(); test_c_abi_ex();
  std::printf("\n%d checks, %d failed\n", g_run, g_fail);
  return g_fail ? 1 : 0;
}
