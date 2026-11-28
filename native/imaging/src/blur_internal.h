// Internal helpers (not part of the public API). In-place separable box blur with O(row + 16 columns) scratch.
#pragma once
#include <algorithm>
#include <vector>

namespace phcie { namespace detail {

inline void boxBlur1D(const float* in, float* out, int len, int stride, int r) {
  auto at = [&](int i) { return in[static_cast<size_t>(std::min(std::max(i, 0), len - 1)) * stride]; };
  double sum = 0;
  for (int k = -r; k <= r; ++k) sum += at(k);
  const double inv = 1.0 / (2 * r + 1);
  for (int i = 0; i < len; ++i) {
    out[static_cast<size_t>(i) * stride] = static_cast<float>(sum * inv);
    sum += at(i + r + 1) - at(i - r);
  }
}

// Same arithmetic as the previous out-of-place version (bit-identical), but no N-float temporary:
// rows go through a one-row buffer, columns through strips of 16 contiguous column buffers (cache friendly).
inline void blur2D(std::vector<float>& a, int w, int h, int r, int iters) {
  constexpr int S = 16;
  std::vector<float> rowIn(static_cast<size_t>(w));
  std::vector<float> colIn(static_cast<size_t>(S) * h), colOut(static_cast<size_t>(S) * h);
  for (int it = 0; it < iters; ++it) {
    for (int y = 0; y < h; ++y) {
      float* row = &a[static_cast<size_t>(y) * w];
      std::copy(row, row + w, rowIn.begin());
      boxBlur1D(rowIn.data(), row, w, 1, r);
    }
    for (int x0 = 0; x0 < w; x0 += S) {
      const int sw = std::min(S, w - x0);
      for (int y = 0; y < h; ++y)
        for (int k = 0; k < sw; ++k) colIn[static_cast<size_t>(k) * h + y] = a[static_cast<size_t>(y) * w + x0 + k];
      for (int k = 0; k < sw; ++k) boxBlur1D(&colIn[static_cast<size_t>(k) * h], &colOut[static_cast<size_t>(k) * h], h, 1, r);
      for (int y = 0; y < h; ++y)
        for (int k = 0; k < sw; ++k) a[static_cast<size_t>(y) * w + x0 + k] = colOut[static_cast<size_t>(k) * h + y];
    }
  }
}

}}  // namespace phcie::detail
