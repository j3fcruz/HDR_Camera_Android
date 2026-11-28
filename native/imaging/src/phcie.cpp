#include "phcie/phcie.h"

#include "blur_internal.h"

#include <algorithm>
#include <array>
#include <cmath>
#include <mutex>
#include <thread>

namespace phcie {

// ---------------------------------------------------------------- color
float srgb_to_linear(float v) {
  v = std::min(std::max(v, 0.f), 1.f);
  return v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
}
float linear_to_srgb(float v) {
  v = std::min(std::max(v, 0.f), 1.f);
  return v <= 0.0031308f ? v * 12.92f : 1.055f * std::pow(v, 1.f / 2.4f) - 0.055f;
}
float luma709(float r, float g, float b) { return 0.2126f * r + 0.7152f * g + 0.0722f * b; }
void to_linear(Image& img) { for (float& v : img.d) v = srgb_to_linear(v); }
void to_srgb(Image& img) { for (float& v : img.d) v = linear_to_srgb(v); }

namespace {
// 4096-entry interpolated LUT for the hot fusion loop (max abs deviation from srgb_to_linear is tested).
struct Lut {
  float t[4098];
  Lut() { for (int i = 0; i <= 4097; ++i) t[i] = srgb_to_linear(std::min(i / 4096.f, 1.f)); }
};
const Lut& lut() { static const Lut l; return l; }
inline float fastLin(float z) {
  z = std::min(std::max(z, 0.f), 1.f);
  const float f = z * 4096.f;
  const int i = static_cast<int>(f);
  const float a = f - static_cast<float>(i);
  const float* t = lut().t;
  return t[i] + (t[i + 1] - t[i]) * a;
}
}  // namespace

// ---------------------------------------------------------------- exposure
float ev_to_scale(float ev) { return std::exp2(ev); }
std::vector<float> plan_bracket_ev(int n, float step_ev) {
  std::vector<float> ev;
  if (n <= 0) return ev;
  for (int i = 0; i < n; ++i) ev.push_back((static_cast<float>(i) - (n - 1) * 0.5f) * step_ev);
  return ev;
}

// ---------------------------------------------------------------- blur helpers
using detail::blur2D;

// ---------------------------------------------------------------- alignment features
// The feature is the log-domain band-pass of linear luma: a log difference cancels the exposure scale exactly,
// the band-pass removes scene gradients, and pixels whose filter window touches clipped/black data are excluded.
namespace {

struct Feat { std::vector<float> v; std::vector<uint8_t> ok; int w = 0, h = 0; };

// s = integer box-downsample factor applied to the luma before filtering (s=1 -> full resolution).
Feat makeFeat(const ImageView& im, int s) {
  Feat f; f.w = im.w / s; f.h = im.h / s;
  const size_t N = static_cast<size_t>(f.w) * f.h;
  std::vector<float> lg(N), clip(N);
  const float inv = 1.f / static_cast<float>(s * s);
  for (int y = 0; y < f.h; ++y)
    for (int x = 0; x < f.w; ++x) {
      float l = 0.f;
      for (int j = 0; j < s; ++j)
        for (int i = 0; i < s; ++i) {
          const float* p = im.data + (static_cast<size_t>(y * s + j) * im.w + (x * s + i)) * im.c;
          l += im.c >= 3 ? luma709(p[0], p[1], p[2]) : p[0];
        }
      l *= inv;
      const size_t k = static_cast<size_t>(y) * f.w + x;
      clip[k] = (l > 0.05f && l < 0.97f) ? 0.f : 1.f;
      lg[k] = std::log(std::max(srgb_to_linear(l), 1e-4f));
    }
  std::vector<float> base(lg), cl(clip);
  const int r = std::max(2, std::min(f.w, f.h) / 40);
  blur2D(base, f.w, f.h, r, 1);
  blur2D(cl, f.w, f.h, r, 1);
  f.v.resize(N); f.ok.resize(N);
  for (size_t i = 0; i < N; ++i) { f.v[i] = lg[i] - base[i]; f.ok[i] = cl[i] < 1e-4f; }
  return f;
}

Feat down2(const Feat& s) {
  Feat d; d.w = s.w / 2; d.h = s.h / 2;
  d.v.assign(static_cast<size_t>(d.w) * d.h, 0.f); d.ok.assign(d.v.size(), 0);
  for (int y = 0; y < d.h; ++y)
    for (int x = 0; x < d.w; ++x) {
      const size_t i = static_cast<size_t>(2 * y) * s.w + 2 * x, o = static_cast<size_t>(y) * d.w + x;
      d.v[o] = 0.25f * (s.v[i] + s.v[i + 1] + s.v[i + s.w] + s.v[i + s.w + 1]);
      d.ok[o] = s.ok[i] && s.ok[i + 1] && s.ok[i + s.w] && s.ok[i + s.w + 1];
    }
  return d;
}

std::vector<Feat> pyramid(const ImageView& im, int s, int levels) {
  std::vector<Feat> p{makeFeat(im, s)};
  for (int l = 1; l < levels; ++l) {
    if (p.back().w / 2 < 16 || p.back().h / 2 < 16) break;
    p.push_back(down2(p.back()));
  }
  return p;
}

struct Bits { std::vector<uint8_t> bit, valid; };

Bits makeBits(const Feat& f) {
  Bits b; b.bit.resize(f.v.size()); b.valid.resize(f.v.size());
  for (size_t i = 0; i < f.v.size(); ++i) {
    b.bit[i] = f.v[i] > 0.f;
    b.valid[i] = f.ok[i] && std::fabs(f.v[i]) > 0.01f;
  }
  return b;
}

// Mismatch ratio for hypothesis img(x,y)=ref(x-dx,y-dy); normalized by counted pixels.
double mismatch(const Bits& r, const Bits& m, int w, int h, int dx, int dy) {
  long e = 0, n = 0;
  for (int y = 0; y < h; ++y) {
    const int ry = y - dy;
    if (ry < 0 || ry >= h) continue;
    for (int x = 0; x < w; ++x) {
      const int rx = x - dx;
      if (rx < 0 || rx >= w) continue;
      const size_t i = static_cast<size_t>(y) * w + x, j = static_cast<size_t>(ry) * w + rx;
      if (m.valid[i] && r.valid[j]) { ++n; e += (r.bit[j] != m.bit[i]); }
    }
  }
  return n > 0 ? static_cast<double>(e) / n : 1.0;
}

// Coarse-to-fine bitmap search that keeps SEVERAL near-tied hypotheses instead of committing at each level.
// Periodic content (tiles, blinds, fences, checkers) makes shifts that differ by a period (or a half period on a checkerboard)
// score identically; a single-path search resolves such ties by scan order and can lock onto a wrong, large shift. Here every
// candidate whose mismatch is within kTie of the best survives (up to kBeam of them, smallest absolute shift first), and the
// final answer is the smallest shift among the near-best at the FINEST level, where equivalent hypotheses differ in size.
// Real hand-held shifts are small, so the smallest consistent shift is the right resolution of an ambiguity.
Shift mtbShift(const std::vector<Feat>& pr, const std::vector<Feat>& pm) {
  constexpr double kTie = 0.02;
  constexpr size_t kBeam = 6;
  const int L = static_cast<int>(std::min(pr.size(), pm.size()));
  struct Cand { Shift s; double e; };
  std::vector<Shift> hyp{Shift{}};
  for (int l = L - 1; l >= 0; --l) {
    const Bits br = makeBits(pr[l]), bm = makeBits(pm[l]);
    const int rad = (l == L - 1) ? 2 : 1;  // coarsest level is tiny: search wider there
    std::vector<Cand> all;
    for (const Shift& h : hyp) {
      const Shift base{h.dx * 2, h.dy * 2};
      for (int j = -rad; j <= rad; ++j)
        for (int i = -rad; i <= rad; ++i) {
          const Shift c{base.dx + i, base.dy + j};
          bool seen = false;
          for (const Cand& k : all) if (k.s.dx == c.dx && k.s.dy == c.dy) { seen = true; break; }
          if (!seen) all.push_back(Cand{c, mismatch(br, bm, pr[l].w, pr[l].h, c.dx, c.dy)});
        }
    }
    double best = 1e9;
    for (const Cand& k : all) best = std::min(best, k.e);
    std::vector<Cand> keep;
    for (const Cand& k : all) if (k.e <= best + kTie) keep.push_back(k);
    std::sort(keep.begin(), keep.end(), [](const Cand& a, const Cand& b) {
      const int na = a.s.dx * a.s.dx + a.s.dy * a.s.dy, nb = b.s.dx * b.s.dx + b.s.dy * b.s.dy;
      if (na != nb) return na < nb;
      if (a.e != b.e) return a.e < b.e;
      return a.s.dx != b.s.dx ? a.s.dx < b.s.dx : a.s.dy < b.s.dy;   // fully deterministic
    });
    if (keep.size() > kBeam) keep.resize(kBeam);
    hyp.clear();
    for (const Cand& k : keep) hyp.push_back(k.s);
  }
  return hyp.front();
}

// ---- robust Gauss-Newton refinement of (dx, dy, theta) ----
struct P3 { double dx = 0, dy = 0, th = 0; };

bool bil(const Feat& f, double u, double v, double& out) {
  if (u < 0 || v < 0) return false;
  const int x0 = static_cast<int>(u), y0 = static_cast<int>(v);
  if (x0 >= f.w - 1 || y0 >= f.h - 1) return false;
  const size_t i = static_cast<size_t>(y0) * f.w + x0;
  if (!(f.ok[i] && f.ok[i + 1] && f.ok[i + f.w] && f.ok[i + f.w + 1])) return false;
  const double fx = u - x0, fy = v - y0;
  out = (1 - fy) * ((1 - fx) * f.v[i] + fx * f.v[i + 1]) + fy * ((1 - fx) * f.v[i + f.w] + fx * f.v[i + f.w + 1]);
  return true;
}

constexpr double kSigma = 0.1;  // robust scale in log-contrast units

double accumulate(const Feat& R, const Feat& I, const P3& p, double H[9], double b[3], long& cnt) {
  const double cx = (R.w - 1) * 0.5, cy = (R.h - 1) * 0.5, ct = std::cos(p.th), st = std::sin(p.th);
  double cost = 0; cnt = 0;
  for (int k = 0; k < 9; ++k) H[k] = 0;
  for (int k = 0; k < 3; ++k) b[k] = 0;
  for (int y = 0; y < R.h; ++y)
    for (int x = 0; x < R.w; ++x) {
      const size_t i = static_cast<size_t>(y) * R.w + x;
      if (!R.ok[i]) continue;
      const double ddx = x - cx, ddy = y - cy;
      const double u = ct * ddx - st * ddy + cx + p.dx, v = st * ddx + ct * ddy + cy + p.dy;
      double f, a, c2, d, e;
      if (!bil(I, u, v, f) || !bil(I, u + 0.5, v, a) || !bil(I, u - 0.5, v, c2) || !bil(I, u, v + 0.5, d) ||
          !bil(I, u, v - 0.5, e)) continue;
      const double gx = a - c2, gy = d - e;
      const double r = f - R.v[i], w = 1.0 / (1.0 + r * r / (kSigma * kSigma));
      const double mx = -st * ddx - ct * ddy, my = ct * ddx - st * ddy;
      const double J[3] = {gx, gy, gx * mx + gy * my};
      for (int m = 0; m < 3; ++m) {
        b[m] += w * J[m] * r;
        for (int n = 0; n < 3; ++n) H[m * 3 + n] += w * J[m] * J[n];
      }
      cost += kSigma * kSigma * std::log1p(r * r / (kSigma * kSigma));
      ++cnt;
    }
  return cost;
}

bool solve3(const double H[9], const double b[3], double x[3]) {
  double A[3][4];
  for (int i = 0; i < 3; ++i) { for (int j = 0; j < 3; ++j) A[i][j] = H[i * 3 + j]; A[i][i] += 1e-9; A[i][3] = b[i]; }
  for (int c = 0; c < 3; ++c) {
    int piv = c;
    for (int r = c + 1; r < 3; ++r) if (std::fabs(A[r][c]) > std::fabs(A[piv][c])) piv = r;
    if (std::fabs(A[piv][c]) < 1e-14) return false;
    std::swap_ranges(A[c], A[c] + 4, A[piv]);
    for (int r = c + 1; r < 3; ++r) { const double f = A[r][c] / A[c][c]; for (int k = c; k < 4; ++k) A[r][k] -= f * A[c][k]; }
  }
  for (int i = 2; i >= 0; --i) { double s = A[i][3]; for (int j = i + 1; j < 3; ++j) s -= A[i][j] * x[j]; x[i] = s / A[i][i]; }
  return true;
}

P3 refine(const std::vector<Feat>& pr, const std::vector<Feat>& pm, Shift init) {
  const int L = static_cast<int>(std::min(pr.size(), pm.size()));
  P3 p; p.dx = init.dx / static_cast<double>(1 << (L - 1)); p.dy = init.dy / static_cast<double>(1 << (L - 1));
  for (int l = L - 1; l >= 0; --l) {
    double H[9], b[3]; long cnt;
    double cost = accumulate(pr[l], pm[l], p, H, b, cnt);
    for (int it = 0; it < 20 && cnt >= 64; ++it) {
      double d[3];
      if (!solve3(H, b, d)) break;
      bool accepted = false;
      double step = 1.0;
      for (int bt = 0; bt < 5; ++bt, step *= 0.5) {
        P3 q{p.dx - step * d[0], p.dy - step * d[1], p.th - step * d[2]};
        double H2[9], b2[3]; long c2;
        const double cost2 = accumulate(pr[l], pm[l], q, H2, b2, c2);
        if (c2 >= 64 && cost2 <= cost) {
          const double mv = std::max({std::fabs(q.dx - p.dx), std::fabs(q.dy - p.dy), std::fabs(q.th - p.th) * pr[l].w * 0.5});
          p = q; cost = cost2; cnt = c2; std::copy(H2, H2 + 9, H); std::copy(b2, b2 + 3, b);
          accepted = true;
          if (mv < 2e-3) it = 1000;
          break;
        }
      }
      if (!accepted) break;
    }
    if (l > 0) { p.dx *= 2; p.dy *= 2; }
  }
  if (!(std::fabs(p.th) < 0.2)) p = P3{static_cast<double>(init.dx), static_cast<double>(init.dy), 0.0};
  return p;
}

int pickDownscale(int w, int h, int max_side) {
  const int m = std::max(w, h);
  return std::max(1, (m + std::max(max_side, 64) - 1) / std::max(max_side, 64));
}

Transform alignFrame(const std::vector<Feat>& pref, const ImageView& img, int s, int levels, AlignMode mode) {
  const std::vector<Feat> pm = pyramid(img, s, levels);
  const Feat& f0 = pref[0];
  Transform t;
  t.cx = (static_cast<float>(s) * f0.w - 1.f) * 0.5f; t.cy = (static_cast<float>(s) * f0.h - 1.f) * 0.5f;
  const Shift sh = mtbShift(pref, pm);
  P3 p{static_cast<double>(sh.dx), static_cast<double>(sh.dy), 0.0};
  if (mode == AlignMode::Similarity) p = refine(pref, pm, sh);
  // Validation: an estimate must be CLEARLY better than not moving at all (>= 2% lower mean robust cost at full feature
  // resolution). On repetitive content several transforms score the same; refusing a tie keeps frames that are already
  // aligned from being displaced by a spurious shift. Too little overlap to judge -> keep the estimate.
  double H[9], b[3]; long c0 = 0, c1 = 0;
  const double k0 = accumulate(pref[0], pm[0], P3{}, H, b, c0), k1 = accumulate(pref[0], pm[0], p, H, b, c1);
  if (c0 >= 64 && c1 >= 64 && !((k1 / static_cast<double>(c1)) < (k0 / static_cast<double>(c0)) / 1.02)) p = P3{};
  t.dx = static_cast<float>(p.dx * s); t.dy = static_cast<float>(p.dy * s); t.theta = static_cast<float>(p.th);
  return t;
}

}  // namespace

Shift estimate_shift_mtb(const Image& ref, const Image& img, int levels) {
  if (!ref.valid() || !img.valid() || ref.w != img.w || ref.h != img.h) return Shift{};
  return mtbShift(pyramid(view(ref), 1, levels), pyramid(view(img), 1, levels));
}

Transform estimate_similarity(const ImageView& ref, const ImageView& img, int levels, int max_side) {
  Transform t;
  if (!ref.valid() || !img.valid() || ref.w != img.w || ref.h != img.h) return t;
  const int s = pickDownscale(ref.w, ref.h, max_side);
  if (ref.w / s < 16 || ref.h / s < 16) return t;
  return alignFrame(pyramid(ref, s, levels), img, s, levels, AlignMode::Similarity);
}

Image translate(const Image& in, Shift s) {
  Image o(in.w, in.h, in.c);
  for (int y = 0; y < in.h; ++y) {
    const int sy = std::min(std::max(y - s.dy, 0), in.h - 1);
    for (int x = 0; x < in.w; ++x) {
      const int sx = std::min(std::max(x - s.dx, 0), in.w - 1);
      for (int c = 0; c < in.c; ++c) o.at(x, y, c) = in.at(sx, sy, c);
    }
  }
  return o;
}

// ---------------------------------------------------------------- fusion
namespace {
inline float hatWeight(float z, float lo, float hi) {
  if (z <= lo || z >= hi) return 0.f;
  const float t = 2.f * z - 1.f, t2 = t * t;
  return 1.f - t2 * t2 + 1e-3f;
}

// A pixel's footprint extends half a pixel beyond its centre, so a sample point up to 0.5 px outside the image is still
// inside the sensor area and is clamped to the border. (Rejecting it would, e.g., drop the only unclipped frame on the
// last column whenever alignment returns a harmless sub-pixel shift such as dx=0.002.) Farther outside is genuinely unseen.
inline bool sampleRGB(const ImageView& im, float u, float v, float out[3]) {
  constexpr float kTol = 0.5f;
  if (im.w < 2 || im.h < 2) return false;
  if (!(u >= -kTol && v >= -kTol && u <= im.w - 1 + kTol && v <= im.h - 1 + kTol)) return false;  // also rejects NaN
  u = std::min(std::max(u, 0.f), static_cast<float>(im.w - 1));
  v = std::min(std::max(v, 0.f), static_cast<float>(im.h - 1));
  const int x0 = std::min(static_cast<int>(u), im.w - 2), y0 = std::min(static_cast<int>(v), im.h - 2);
  const float fx = u - x0, fy = v - y0;
  const float* p00 = im.data + (static_cast<size_t>(y0) * im.w + x0) * 3;
  const float* p10 = p00 + 3;
  const float* p01 = p00 + static_cast<size_t>(im.w) * 3;
  const float* p11 = p01 + 3;
  for (int c = 0; c < 3; ++c)
    out[c] = (1 - fy) * ((1 - fx) * p00[c] + fx * p10[c]) + fy * ((1 - fx) * p01[c] + fx * p11[c]);
  return true;
}
}  // namespace

bool fuse_views(const std::vector<FrameView>& frames, const FusionParams& p, float* radiance_out, float* ghost_out,
                FusionInfo& info, std::string* err) {
  auto fail = [&](const char* m) { if (err) *err = m; return false; };
  const int n = static_cast<int>(frames.size());
  if (n < 1) return fail("no frames");
  if (!radiance_out) return fail("no output buffer");
  const int w = frames[0].srgb.w, h = frames[0].srgb.h;
  for (const FrameView& f : frames) {
    if (!f.srgb.valid() || f.srgb.c != 3) return fail("frames must be valid 3-channel images");
    if (f.srgb.w != w || f.srgb.h != h) return fail("frame size mismatch");
    if (!(f.exp.relative() > 0.f)) return fail("exposure must be > 0");
  }
  if (!(p.sat_lo >= 0.f && p.sat_lo < p.sat_hi && p.sat_hi <= 1.f)) return fail("bad saturation thresholds");
  auto cancelled = [&] { return p.cancel && p.cancel->load(std::memory_order_relaxed); };
  if (cancelled()) return fail("cancelled");

  // Reference = frame with most well-exposed pixels.
  int ref = 0; long bestCnt = -1;
  for (int i = 0; i < n; ++i) {
    long cnt = 0;
    const float* d = frames[i].srgb.data;
    for (size_t k = 0, N = static_cast<size_t>(w) * h; k < N; ++k) {
      const float l = luma709(d[3 * k], d[3 * k + 1], d[3 * k + 2]);
      cnt += (l >= 0.1f && l <= 0.9f);
    }
    if (cnt > bestCnt) { bestCnt = cnt; ref = i; }
  }

  // Alignment (transform per frame; reference and AlignMode::None are identity).
  const AlignMode mode = p.align ? p.align_mode : AlignMode::None;
  info.transforms.assign(n, Transform{});
  info.shifts.assign(n, Shift{});
  for (Transform& t : info.transforms) { t.cx = (w - 1) * 0.5f; t.cy = (h - 1) * 0.5f; }
  if (mode != AlignMode::None && n > 1) {
    const int s = pickDownscale(w, h, p.align_max_side);
    if (w / s >= 16 && h / s >= 16) {
      const std::vector<Feat> pref = pyramid(frames[ref].srgb, s, p.align_levels);
      for (int i = 0; i < n; ++i) {
        if (i == ref) continue;
        if (cancelled()) return fail("cancelled");
        info.transforms[i] = alignFrame(pref, frames[i].srgb, s, p.align_levels, mode);
        info.shifts[i] = Shift{static_cast<int>(std::lround(info.transforms[i].dx)), static_cast<int>(std::lround(info.transforms[i].dy))};
      }
    }
  }

  std::vector<float> rel(n), ct(n), st(n);
  for (int i = 0; i < n; ++i) { rel[i] = frames[i].exp.relative(); ct[i] = std::cos(info.transforms[i].theta); st[i] = std::sin(info.transforms[i].theta); }

  const int tile = std::max(1, p.tile_rows);
  const int bands = (h + tile - 1) / tile;
  int nt = p.threads > 0 ? p.threads : static_cast<int>(std::max(1u, std::thread::hardware_concurrency()));
  nt = std::max(1, std::min(nt, bands));

  std::atomic<int> nextBand{0}, doneBands{0};
  std::atomic<bool> abort{false};
  std::vector<size_t> ghostPerThread(nt, 0);

  auto worker = [&](int tid) {
    std::vector<std::array<float, 3>> zs(n);
    std::vector<char> inb(n);
    std::vector<float> g(n);
    size_t ghostPx = 0;
    for (;;) {
      const int band = nextBand.fetch_add(1);
      if (band >= bands || abort.load()) break;
      if (cancelled()) { abort = true; break; }
      const int y0 = band * tile, y1 = std::min(h, y0 + tile);
      for (int y = y0; y < y1; ++y)
        for (int x = 0; x < w; ++x) {
          const size_t pix = static_cast<size_t>(y) * w + x;
          const float* rp = frames[ref].srgb.data + pix * 3;
          float rr[3];
          for (int c = 0; c < 3; ++c) rr[c] = fastLin(rp[c]) / rel[ref];
          for (int i = 0; i < n; ++i) {
            if (i == ref) { zs[i] = {rp[0], rp[1], rp[2]}; inb[i] = 1; continue; }
            const Transform& t = info.transforms[i];
            const float dxp = x - t.cx, dyp = y - t.cy;
            const float u = ct[i] * dxp - st[i] * dyp + t.cx + t.dx, v = st[i] * dxp + ct[i] * dyp + t.cy + t.dy;
            inb[i] = sampleRGB(frames[i].srgb, u, v, zs[i].data());
          }
          int considered = 0, rejected = 0;
          for (int i = 0; i < n; ++i) {
            g[i] = 1.f;
            if (i == ref || !inb[i] || !p.reject_ghosts) continue;
            float d = 0.f; bool any = false;
            for (int c = 0; c < 3; ++c) {
              const float z = zs[i][c];
              if (hatWeight(z, p.sat_lo, p.sat_hi) <= 0.f || hatWeight(rp[c], p.sat_lo, p.sat_hi) <= 0.f) continue;
              const float ri = fastLin(z) / rel[i];
              d = std::max(d, std::fabs(ri - rr[c]) / (std::max(ri, rr[c]) + 1e-6f));
              any = true;
            }
            if (!any) continue;
            ++considered;
            g[i] = std::min(std::max((p.ghost_t2 - d) / (p.ghost_t2 - p.ghost_t1), 0.f), 1.f);
            if (g[i] < 0.5f) ++rejected;
          }
          const float m = considered ? static_cast<float>(rejected) / considered : 0.f;
          if (ghost_out) ghost_out[pix] = m;
          if (m > 0.5f) ++ghostPx;
          for (int c = 0; c < 3; ++c) {
            double sw = 0, sr = 0;
            for (int i = 0; i < n; ++i) {
              if (!inb[i]) continue;
              const float z = zs[i][c];
              const float wgt = hatWeight(z, p.sat_lo, p.sat_hi) * rel[i] * g[i];
              sw += wgt; sr += wgt * (fastLin(z) / rel[i]);
            }
            radiance_out[pix * 3 + c] = sw > 1e-9 ? static_cast<float>(sr / sw) : rr[c];
          }
        }
      const int d = doneBands.fetch_add(1) + 1;
      if (p.progress) p.progress(static_cast<float>(d) / static_cast<float>(bands));
    }
    ghostPerThread[tid] = ghostPx;
  };

  if (nt == 1) worker(0);
  else {
    std::vector<std::thread> pool;
    for (int t = 1; t < nt; ++t) pool.emplace_back(worker, t);
    worker(0);
    for (std::thread& th : pool) th.join();
  }
  if (abort.load()) return fail("cancelled");
  size_t ghostPx = 0; for (size_t g2 : ghostPerThread) ghostPx += g2;
  info.ref_index = ref;
  info.ghost_fraction = static_cast<float>(ghostPx) / (static_cast<float>(w) * h);
  return true;
}

bool fuse(const std::vector<Frame>& frames, const FusionParams& p, FusionResult& out, std::string* err) {
  std::vector<FrameView> views;
  views.reserve(frames.size());
  for (const Frame& f : frames) views.push_back(FrameView{view(f.srgb), f.exp});
  if (views.empty()) { if (err) *err = "no frames"; return false; }
  const int w = views[0].srgb.w, h = views[0].srgb.h;
  if (w <= 0 || h <= 0) { if (err) *err = "frames must be valid 3-channel images"; return false; }
  out.radiance = Image(w, h, 3);
  out.ghost_mask = Image(w, h, 1);
  FusionInfo info;
  if (!fuse_views(views, p, out.radiance.d.data(), out.ghost_mask.d.data(), info, err)) return false;
  out.ghost_fraction = info.ghost_fraction; out.ref_index = info.ref_index;
  out.shifts = info.shifts; out.transforms = info.transforms;
  return true;
}

// ---------------------------------------------------------------- tone mapping
namespace {
inline float shapeCurve(float l, float shadow, float highlight) {
  l = std::min(std::max(l, 0.f), 1.f);
  if (l <= 0.f) return 0.f;
  if (shadow > 0.f) l = std::pow(l, 1.f - 0.5f * shadow * (1.f - l));          // monotone for shadow in [0,1]
  if (highlight > 0.f) l = std::pow(l, 1.f + highlight * l);                   // monotone for highlight in [0,1]
  return l;
}
}  // namespace

// `out` may alias `rad` (each pixel is read before it is written).
bool tonemap_local_into(const float* rad, int w, int h, const ToneParams& p, float* out) {
  if (!rad || !out || w < 1 || h < 1) return false;
  const size_t N = static_cast<size_t>(w) * h;
  std::vector<float> logL(N);
  for (size_t i = 0; i < N; ++i) logL[i] = std::log(std::max(luma709(rad[3 * i], rad[3 * i + 1], rad[3 * i + 2]), 1e-6f));
  std::vector<float> base(logL);
  blur2D(base, w, h, std::max(2, std::min(w, h) / 32), 3);
  const float bmax = *std::max_element(base.begin(), base.end());
  const float bmin = *std::min_element(base.begin(), base.end());
  const float range = bmax - bmin, target = std::log(std::max(p.target_range, 1.01f));
  const float ref = p.white_level > 0.f ? std::log(p.white_level) : bmax;   // see ToneParams::white_level
  const float cf = range > target ? target / range : 1.f;
  const float sh = std::min(std::max(p.shadow_lift, 0.f), 1.f), hi = std::min(std::max(p.highlight_compress, 0.f), 1.f);
  const bool shaped = sh > 0.f || hi > 0.f;
  for (size_t i = 0; i < N; ++i) {
    const float lum = std::exp(logL[i]);
    float outLum = std::exp(base[i] * cf + (logL[i] - base[i]) * p.detail_gain - ref * cf);
    if (shaped) outLum = shapeCurve(outLum, sh, hi);
    for (int c = 0; c < 3; ++c) {
      const float ratio = std::pow(std::max(rad[3 * i + c], 0.f) / lum, p.saturation);
      out[3 * i + c] = linear_to_srgb(ratio * outLum);
    }
  }
  return true;
}

Image tonemap_local(const Image& rad, const ToneParams& p) {
  if (!rad.valid() || rad.c != 3) return Image();
  Image o(rad.w, rad.h, 3);
  if (!tonemap_local_into(rad.d.data(), rad.w, rad.h, p, o.d.data())) return Image();
  return o;
}

}  // namespace phcie
