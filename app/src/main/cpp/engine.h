// Anora 2D compositing engine: core buffers, filters, colour, blend, masks, lens, scopes.
// Working space: linear-light, premultiplied float RGBA.  Everything is CPU, multithreaded,
// and built from O(1)-per-pixel primitives (running-sum box filters, LUTs, separable passes).
#pragma once
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <condition_variable>
#include <cstring>
#include <deque>
#include <functional>
#include <mutex>
#include <thread>
#include <vector>

namespace an {

inline int g_threads = 4;

struct Buf {
  int w = 0, h = 0, c = 4;
  std::vector<float> d;
  Buf() {}
  Buf(int w_, int h_, int c_ = 4) : w(w_), h(h_), c(c_), d((size_t)w_ * h_ * c_, 0.f) {}
  size_t n() const { return (size_t)w * h; }
  float* px(int x, int y) { return &d[((size_t)y * w + x) * c]; }
  const float* px(int x, int y) const { return &d[((size_t)y * w + x) * c]; }
};

// Persistent worker pool.  The previous implementation created and joined std::threads on every call (hundreds of times per
// frame); thread start-up cost dominated small passes.  Workers live for the whole process; callers run chunk 0 themselves
// and wait on a per-call latch, so several threads (render, tracker, roto) can submit work at the same time.  A call made from
// inside a worker runs serially, so nesting can never deadlock.
struct Pool {
  std::mutex m;
  std::condition_variable cv;
  std::deque<std::function<void()>> q;
  int workers = 0;
  Pool() {
    int hc = (int)std::thread::hardware_concurrency();
    workers = std::max(1, std::min(hc, 8) - 1);
    for (int i = 0; i < workers; i++) std::thread([this] { loop(); }).detach();
  }
  static bool& inWorker() { static thread_local bool v = false; return v; }
  void loop() {
    inWorker() = true;
    for (;;) {
      std::function<void()> job;
      {
        std::unique_lock<std::mutex> lk(m);
        cv.wait(lk, [&] { return !q.empty(); });
        job = std::move(q.front());
        q.pop_front();
      }
      job();
    }
  }
};
inline Pool& pool() { static Pool* p = new Pool();  // intentionally leaked: workers are detached
  return *p; }

inline void parallel_run(int n, int t, const std::function<void(int, int)>& f) {
  if (t <= 1 || Pool::inWorker() || n <= 1) { f(0, n); return; }
  Pool& p = pool();
  t = std::min(t, p.workers + 1);
  if (t <= 1) { f(0, n); return; }
  int chunk = (n + t - 1) / t;
  struct Latch { std::mutex m; std::condition_variable cv; int left = 0; } latch;
  for (int i = 1; i < t; i++) if (i * chunk < n) latch.left++;
  {
    std::lock_guard<std::mutex> lk(p.m);
    for (int i = 1; i < t; i++) {
      int a = i * chunk, b = std::min(n, a + chunk);
      if (a >= b) continue;
      p.q.push_back([&f, &latch, a, b] {
        f(a, b);
        std::lock_guard<std::mutex> l2(latch.m);
        if (--latch.left == 0) latch.cv.notify_all();
      });
    }
  }
  p.cv.notify_all();
  f(0, std::min(n, chunk));
  std::unique_lock<std::mutex> lk(latch.m);
  latch.cv.wait(lk, [&] { return latch.left == 0; });
}
inline void parallel_for(int n, const std::function<void(int, int)>& f) {
  parallel_run(n, std::min(g_threads, std::max(1, n / 4)), f);
}
// Run fn(i) for i in [0,n) with every index concurrent (a few big independent jobs, e.g. tracked points).
inline void parallel_each(int n, const std::function<void(int)>& fn) {
  parallel_run(n, std::min(n, std::max(1, g_threads)), [&](int a, int b) { for (int i = a; i < b; i++) fn(i); });
}

inline float clamp01(float v) { return v < 0 ? 0 : (v > 1 ? 1 : v); }
inline float smooth(float a, float b, float x) {
  float t = clamp01((x - a) / (b - a));
  return t * t * (3 - 2 * t);
}

// ---------------------------------------------------------------- colour transfer
struct Luts {
  std::vector<float> enc, dec;
  Luts() : enc(4098), dec(4098) {
    for (int i = 0; i <= 4097; i++) {
      float v = std::min(1.f, i / 4096.f);
      enc[i] = v <= 0.0031308f ? v * 12.92f : 1.055f * std::pow(v, 1 / 2.4f) - 0.055f;
      dec[i] = v <= 0.04045f ? v / 12.92f : std::pow((v + 0.055f) / 1.055f, 2.4f);
    }
  }
};
inline const Luts& luts() { static Luts l; return l; }
inline float lutAt(const std::vector<float>& t, float v) {
  float f = v * 4096.f;
  int i = (int)f;
  if (i >= 4096) return t[4096];
  float a = f - i;
  return t[i] + (t[i + 1] - t[i]) * a;
}
// linear -> encoded.  Values above 1 (HDR) are extended linearly so grading stays monotonic.
inline float enc(float v) {
  if (v <= 0) return 0;
  if (v >= 1) return 1 + (v - 1) * 0.45f;
  return lutAt(luts().enc, v);
}
inline float dec(float e) {
  if (e <= 0) return 0;
  if (e >= 1) return 1 + (e - 1) / 0.45f;
  return lutAt(luts().dec, e);
}

// ---------------------------------------------------------------- box / gaussian filters
inline void boxH(const float* s, float* d, int w, int h, int c, int r) {
  parallel_for(h, [&](int y0, int y1) {
    std::vector<float> acc(c);
    for (int y = y0; y < y1; y++) {
      const float* row = s + (size_t)y * w * c;
      float* o = d + (size_t)y * w * c;
      for (int k = 0; k < c; k++) acc[k] = 0;
      for (int x = -r; x <= r; x++) {
        int xx = std::min(std::max(x, 0), w - 1);
        for (int k = 0; k < c; k++) acc[k] += row[xx * c + k];
      }
      float inv = 1.f / (2 * r + 1);
      for (int x = 0; x < w; x++) {
        for (int k = 0; k < c; k++) o[x * c + k] = acc[k] * inv;
        int a = std::min(x + r + 1, w - 1), b = std::max(x - r, 0);
        for (int k = 0; k < c; k++) acc[k] += row[a * c + k] - row[b * c + k];
      }
    }
  });
}
inline void boxV(const float* s, float* d, int w, int h, int c, int r) {
  const int strip = 64;
  int ns = (w + strip - 1) / strip;
  parallel_for(ns, [&](int a0, int a1) {
    for (int si = a0; si < a1; si++) {
      int x0 = si * strip, x1 = std::min(w, x0 + strip);
      int n = (x1 - x0) * c;
      std::vector<float> acc(n, 0.f);
      for (int y = -r; y <= r; y++) {
        int yy = std::min(std::max(y, 0), h - 1);
        const float* row = s + ((size_t)yy * w + x0) * c;
        for (int i = 0; i < n; i++) acc[i] += row[i];
      }
      float inv = 1.f / (2 * r + 1);
      for (int y = 0; y < h; y++) {
        float* o = d + ((size_t)y * w + x0) * c;
        for (int i = 0; i < n; i++) o[i] = acc[i] * inv;
        int a = std::min(y + r + 1, h - 1), b = std::max(y - r, 0);
        const float* ra = s + ((size_t)a * w + x0) * c;
        const float* rb = s + ((size_t)b * w + x0) * c;
        for (int i = 0; i < n; i++) acc[i] += ra[i] - rb[i];
      }
    }
  });
}
inline void boxBlur(float* d, int w, int h, int c, int r) {
  if (r <= 0) return;
  std::vector<float> tmp((size_t)w * h * c);
  boxH(d, tmp.data(), w, h, c, r);
  boxV(tmp.data(), d, w, h, c, r);
}
inline void boxesForGauss(float sigma, int n, int* sizes) {
  float wi = std::sqrt(12.f * sigma * sigma / n + 1);
  int wl = (int)std::floor(wi);
  if (wl % 2 == 0) wl--;
  int wu = wl + 2;
  float mi = (12.f * sigma * sigma - n * wl * wl - 4.f * n * wl - 3.f * n) / (-4.f * wl - 4);
  int m = (int)std::lround(mi);
  for (int i = 0; i < n; i++) sizes[i] = i < m ? wl : wu;
}
// Near-exact gaussian in O(1) per pixel regardless of radius (3 box passes).
inline void gaussian(float* d, int w, int h, int c, float sigma) {
  if (sigma < 0.45f) return;
  int sz[3];
  boxesForGauss(sigma, 3, sz);
  std::vector<float> tmp((size_t)w * h * c);
  for (int i = 0; i < 3; i++) {
    int r = (sz[i] - 1) / 2;
    if (r <= 0) continue;
    boxH(d, tmp.data(), w, h, c, r);
    boxV(tmp.data(), d, w, h, c, r);
  }
}
inline std::vector<float> boxed(const std::vector<float>& v, int w, int h, int r) {
  std::vector<float> o = v;
  boxBlur(o.data(), w, h, 1, r);
  return o;
}

// Guided filter (He et al.), grey guide, single channel input.  O(1) per pixel.
inline std::vector<float> guided(const std::vector<float>& I, const std::vector<float>& p, int w, int h, int r, float eps) {
  size_t n = (size_t)w * h;
  std::vector<float> Ip(n), II(n);
  for (size_t i = 0; i < n; i++) { Ip[i] = I[i] * p[i]; II[i] = I[i] * I[i]; }
  auto mI = boxed(I, w, h, r), mp = boxed(p, w, h, r), mIp = boxed(Ip, w, h, r), mII = boxed(II, w, h, r);
  std::vector<float> a(n), b(n);
  for (size_t i = 0; i < n; i++) {
    float var = mII[i] - mI[i] * mI[i];
    float cov = mIp[i] - mI[i] * mp[i];
    a[i] = cov / (var + eps);
    b[i] = mp[i] - a[i] * mI[i];
  }
  auto ma = boxed(a, w, h, r), mb = boxed(b, w, h, r);
  std::vector<float> o(n);
  for (size_t i = 0; i < n; i++) o[i] = ma[i] * I[i] + mb[i];
  return o;
}

inline Buf down2(const Buf& s) {
  int w = std::max(1, s.w / 2), h = std::max(1, s.h / 2);
  Buf o(w, h, s.c);
  parallel_for(h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < w; x++) {
        int x1 = std::min(2 * x + 1, s.w - 1), y1b = std::min(2 * y + 1, s.h - 1);
        const float *a = s.px(2 * x, 2 * y), *b = s.px(x1, 2 * y), *c = s.px(2 * x, y1b), *d = s.px(x1, y1b);
        float* q = o.px(x, y);
        for (int k = 0; k < s.c; k++) q[k] = (a[k] + b[k] + c[k] + d[k]) * 0.25f;
      }
  });
  return o;
}

inline std::vector<float> resizePlane(const std::vector<float>& s, int sw, int sh, int dw, int dh) {
  std::vector<float> o((size_t)dw * dh);
  parallel_for(dh, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      float fy = (y + 0.5f) * sh / dh - 0.5f;
      int iy = (int)std::floor(fy);
      float ty = fy - iy;
      int ya = std::min(std::max(iy, 0), sh - 1), yb = std::min(std::max(iy + 1, 0), sh - 1);
      for (int x = 0; x < dw; x++) {
        float fx = (x + 0.5f) * sw / dw - 0.5f;
        int ix = (int)std::floor(fx);
        float tx = fx - ix;
        int xa = std::min(std::max(ix, 0), sw - 1), xb = std::min(std::max(ix + 1, 0), sw - 1);
        float a = s[(size_t)ya * sw + xa] * (1 - tx) + s[(size_t)ya * sw + xb] * tx;
        float b = s[(size_t)yb * sw + xa] * (1 - tx) + s[(size_t)yb * sw + xb] * tx;
        o[(size_t)y * dw + x] = a * (1 - ty) + b * ty;
      }
    }
  });
  return o;
}

// ---------------------------------------------------------------- sampling
inline void sampleClamp(const Buf& b, float x, float y, float* o) {  // pixel centres at integers
  x = std::min(std::max(x, 0.f), (float)(b.w - 1));
  y = std::min(std::max(y, 0.f), (float)(b.h - 1));
  int x0 = (int)x, y0 = (int)y;
  int x1 = std::min(x0 + 1, b.w - 1), y1 = std::min(y0 + 1, b.h - 1);
  float fx = x - x0, fy = y - y0;
  const float *a = b.px(x0, y0), *bb = b.px(x1, y0), *c = b.px(x0, y1), *d = b.px(x1, y1);
  for (int k = 0; k < b.c; k++)
    o[k] = (a[k] * (1 - fx) + bb[k] * fx) * (1 - fy) + (c[k] * (1 - fx) + d[k] * fx) * fy;
}
inline void sampleZero(const Buf& b, float u, float v, float* o) {  // u,v continuous: pixel i spans [i,i+1)
  float x = u - 0.5f, y = v - 0.5f;
  int x0 = (int)std::floor(x), y0 = (int)std::floor(y);
  float fx = x - x0, fy = y - y0;
  float acc[4] = {0, 0, 0, 0};
  for (int j = 0; j < 2; j++)
    for (int i = 0; i < 2; i++) {
      int xx = x0 + i, yy = y0 + j;
      if (xx < 0 || yy < 0 || xx >= b.w || yy >= b.h) continue;
      float wgt = (i ? fx : 1 - fx) * (j ? fy : 1 - fy);
      const float* p = b.px(xx, yy);
      for (int k = 0; k < 4; k++) acc[k] += p[k] * wgt;
    }
  std::memcpy(o, acc, sizeof(acc));
}

// ---------------------------------------------------------------- blending / transform
inline float blendFn(int m, float cb, float cs) {
  float b = std::min(cb, 1.f), s = std::min(cs, 1.f);
  switch (m) {
    case 2: return cb * cs;
    case 3: return cb + cs - cb * cs;
    case 4: return b <= 0.5f ? 2 * b * s : 1 - 2 * (1 - b) * (1 - s);
    case 5: {
      float dd = b <= 0.25f ? ((16 * b - 12) * b + 4) * b : std::sqrt(b);
      return s <= 0.5f ? b - (1 - 2 * s) * b * (1 - b) : b + (2 * s - 1) * (dd - b);
    }
    case 6: return std::fabs(cb - cs);
    case 7: return std::min(cb, cs);
    case 8: return std::max(cb, cs);
    default: return cs;
  }
}

// inv: row-major 3x3 mapping destination pixel centre -> source continuous coords.
// Sources minified by more than 2x are box pre-filtered (mip chain) to avoid aliasing.
inline void blendLayer(Buf& dst, const Buf& srcIn, const float* inv, float opacity, int mode, const Buf* mask) {
  float m[9];
  std::memcpy(m, inv, sizeof(m));
  const Buf* src = &srcIn;
  Buf hold;
  float mn = std::max(std::hypot(m[0], m[3]), std::hypot(m[1], m[4]));
  int lv = 0;
  while (mn >= 2.f && lv < 6 && src->w > 2 && src->h > 2) {
    Buf nx = down2(*src);
    hold = std::move(nx);
    src = &hold;
    mn *= 0.5f;
    lv++;
  }
  if (lv) {
    float f = 1.f / (float)(1 << lv);
    for (int i = 0; i < 6; i++) m[i] *= f;
  }
  const Buf& S = *src;
  int W = dst.w, H = dst.h;
  parallel_for(H, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      float yc = y + 0.5f;
      for (int x = 0; x < W; x++) {
        float xc = x + 0.5f;
        float wq = m[6] * xc + m[7] * yc + m[8];
        if (std::fabs(wq) < 1e-8f) continue;
        float u = m[0] * xc + m[1] * yc + m[2], v = m[3] * xc + m[4] * yc + m[5];
        if (wq != 1.f) { u /= wq; v /= wq; }
        if (u < -1 || v < -1 || u > S.w + 1 || v > S.h + 1) continue;
        float s[4];
        sampleZero(S, u, v, s);
        float k = opacity;
        if (mask) k *= mask->d[(size_t)y * W + x];
        if (k <= 0) continue;
        for (int i = 0; i < 4; i++) s[i] *= k;
        float sa = s[3];
        float* d = dst.px(x, y);
        if (mode == 0) {
          float ia = 1 - sa;
          for (int i = 0; i < 4; i++) d[i] = s[i] + d[i] * ia;
        } else if (mode == 1) {
          for (int i = 0; i < 4; i++) d[i] += s[i];
        } else if (sa > 1e-6f) {
          float ba = d[3], isa = 1.f / sa, iba = ba > 1e-6f ? 1.f / ba : 0.f;
          for (int i = 0; i < 3; i++) {
            float cs = s[i] * isa, cb = d[i] * iba;
            d[i] = (1 - sa) * d[i] + (1 - ba) * s[i] + ba * sa * blendFn(mode, cb, cs);
          }
          d[3] = sa + ba - sa * ba;
        }
      }
    }
  });
}

// ---------------------------------------------------------------- masks
// Even-odd polygon fill with 4 sub-scanlines and exact horizontal coverage, then gaussian feather.
inline void rasterPoly(Buf& m, const float* pts, int n, float feather, bool invert, int mode) {
  int w = m.w, h = m.h;
  std::vector<float> cov((size_t)w * h, 0.f);
  const int SS = 4;
  if (n >= 3) {
    parallel_for(h, [&](int y0, int y1) {
      std::vector<float> xs;
      for (int y = y0; y < y1; y++)
        for (int s = 0; s < SS; s++) {
          float yy = y + (s + 0.5f) / SS;
          xs.clear();
          for (int i = 0; i < n; i++) {
            int j = (i + 1) % n;
            float xa = pts[2 * i], ya = pts[2 * i + 1], xb = pts[2 * j], yb = pts[2 * j + 1];
            if ((ya <= yy && yb > yy) || (yb <= yy && ya > yy)) xs.push_back(xa + (yy - ya) * (xb - xa) / (yb - ya));
          }
          std::sort(xs.begin(), xs.end());
          for (size_t k = 0; k + 1 < xs.size(); k += 2) {
            float a = std::min(std::max(xs[k], 0.f), (float)w), b = std::min(std::max(xs[k + 1], 0.f), (float)w);
            if (b <= a) continue;
            int ia = (int)a, ib = (int)b;
            float* row = &cov[(size_t)y * w];
            if (ia == ib) { if (ia < w) row[ia] += (b - a) / SS; continue; }
            row[ia] += (ia + 1 - a) / SS;
            for (int x = ia + 1; x < ib; x++) row[x] += 1.f / SS;
            if (ib < w) row[ib] += (b - ib) / SS;
          }
        }
    });
  }
  if (feather > 0.5f) gaussian(cov.data(), w, h, 1, feather * 0.5f);
  for (auto& v : cov) { v = clamp01(v); if (invert) v = 1 - v; }
  for (size_t i = 0; i < cov.size(); i++) {
    float& o = m.d[i];
    if (mode == 0) o = o + cov[i] - o * cov[i];
    else if (mode == 1) o = o * (1 - cov[i]);
    else o = o * cov[i];
  }
}

// ---------------------------------------------------------------- colour grade
// P: [0]ev [1]temp [2]tint [3]contrast(1=none) [4]saturation(1=none) [5..7]lift(offset) [8..10]gamma
//    [11..13]gain [14]mix  [16..1039] curves: master,r,g,b (4 x 256)
inline float curveAt(const float* t, float e) {
  if (e <= 0) return t[0] + e;
  if (e >= 1) return t[255] + (e - 1);
  float f = e * 255.f;
  int i = (int)f;
  float a = f - i;
  return t[i] + (t[std::min(i + 1, 255)] - t[i]) * a;
}
inline void colorGrade(Buf& b, const float* P) {
  float ev = std::exp2(P[0]), temp = P[1], tint = P[2], con = P[3], sat = P[4], mixa = P[14];
  float wr = 1 + 0.25f * temp, wb = 1 - 0.25f * temp, wg = 1 - 0.12f * tint;
  const float *lift = P + 5, *gam = P + 8, *gain = P + 11, *cur = P + 16;
  bool needGamma = gam[0] != 1 || gam[1] != 1 || gam[2] != 1;
  parallel_for(b.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < b.w; x++) {
        float* p = b.px(x, y);
        float al = p[3];
        if (al <= 1e-6f) continue;
        float ia = 1.f / al, o[3], c[3] = {p[0] * ia * ev * wr, p[1] * ia * ev * wg, p[2] * ia * ev * wb};
        for (int k = 0; k < 3; k++) {
          float e = enc(c[k]);
          e = (e - 0.5f) * con + 0.5f;
          e = e * gain[k] + lift[k];
          if (e < 0) e = 0;
          if (needGamma && gam[k] > 0) e = std::pow(e, 1.f / gam[k]);
          o[k] = e;
        }
        float l = 0.2126f * o[0] + 0.7152f * o[1] + 0.0722f * o[2];
        for (int k = 0; k < 3; k++) {
          float e = l + (o[k] - l) * sat;
          e = curveAt(cur, e);
          e = curveAt(cur + 256 * (1 + k), e);
          float g = dec(e);
          float orig = p[k] * ia;
          p[k] = (orig + (g - orig) * mixa) * al;
        }
      }
  });
}

// ---------------------------------------------------------------- lens distortion (Brown-Conrady)
// P: [0]k1 [1]k2 [2]k3 [3]p1 [4]p2 [5]cx [6]cy (0..1) [7]zoom [8]chromatic [9]mode(0 undistort,1 distort)
inline void distortPt(float x, float y, const float* P, float& xd, float& yd) {
  float r2 = x * x + y * y, rad = 1 + P[0] * r2 + P[1] * r2 * r2 + P[2] * r2 * r2 * r2;
  xd = x * rad + 2 * P[3] * x * y + P[4] * (r2 + 2 * x * x);
  yd = y * rad + P[3] * (r2 + 2 * y * y) + 2 * P[4] * x * y;
}
inline Buf lensDistort(const Buf& s, const float* P) {
  Buf o(s.w, s.h, 4);
  float norm = 0.5f * std::max(s.w, s.h), cx = P[5] * s.w, cy = P[6] * s.h;
  float zoom = P[7] > 0.01f ? P[7] : 1.f, ca = P[8];
  bool inverse = P[9] > 0.5f;
  parallel_for(s.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < s.w; x++) {
        float nx = (x + 0.5f - cx) / norm / zoom, ny = (y + 0.5f - cy) / norm / zoom, sx, sy;
        if (!inverse) distortPt(nx, ny, P, sx, sy);
        else {  // fixed-point inverse
          sx = nx; sy = ny;
          for (int it = 0; it < 8; it++) {
            float dx, dy;
            distortPt(sx, sy, P, dx, dy);
            sx += nx - dx; sy += ny - dy;
          }
        }
        float* q = o.px(x, y);
        float g[4], r[4], bl[4];
        sampleClamp(s, sx * norm + cx - 0.5f, sy * norm + cy - 0.5f, g);
        if (ca != 0) {
          sampleClamp(s, sx * (1 + ca) * norm + cx - 0.5f, sy * (1 + ca) * norm + cy - 0.5f, r);
          sampleClamp(s, sx * (1 - ca) * norm + cx - 0.5f, sy * (1 - ca) * norm + cy - 0.5f, bl);
          q[0] = r[0]; q[1] = g[1]; q[2] = bl[2]; q[3] = g[3];
        } else std::memcpy(q, g, 16);
        float u = sx * norm + cx, v = sy * norm + cy;
        if (u < 0 || v < 0 || u > s.w || v > s.h) q[0] = q[1] = q[2] = q[3] = 0;  // outside the frame
      }
  });
  return o;
}

// ---------------------------------------------------------------- scopes
// kind 0 histogram, 1 luma waveform, 2 RGB parade, 3 vectorscope.  out = ARGB ints (W*H).
inline void scope(const Buf& b, int kind, uint32_t* out, int W, int H) {
  std::vector<float> acc((size_t)W * H * 3, 0.f);
  int step = std::max(1, (int)std::sqrt((double)b.n() / 120000.0));
  auto put = [&](int x, int y, int ch, float v) {
    if (x < 0 || y < 0 || x >= W || y >= H) return;
    acc[((size_t)y * W + x) * 3 + ch] += v;
  };
  if (kind == 0) {
    std::vector<float> hist(256 * 3, 0.f);
    for (int y = 0; y < b.h; y += step)
      for (int x = 0; x < b.w; x += step) {
        const float* p = b.px(x, y);
        if (p[3] <= 1e-5f) continue;
        for (int k = 0; k < 3; k++) {
          int i = (int)(clamp01(enc(p[k] / p[3])) * 255.f + 0.5f);
          hist[k * 256 + i] += 1;
        }
      }
    float mx = 1;
    for (int k = 0; k < 3; k++) for (int i = 2; i < 254; i++) mx = std::max(mx, hist[k * 256 + i]);
    for (int x = 0; x < W; x++)
      for (int k = 0; k < 3; k++) {
        float v = std::min(1.f, hist[k * 256 + x * 255 / std::max(1, W - 1)] / mx);
        int top = H - 1 - (int)(v * (H - 1));
        for (int y = top; y < H; y++) put(x, y, k, 1.f);
      }
  } else if (kind == 1 || kind == 2) {
    for (int y = 0; y < b.h; y += step)
      for (int x = 0; x < b.w; x += step) {
        const float* p = b.px(x, y);
        if (p[3] <= 1e-5f) continue;
        float c[3] = {clamp01(enc(p[0] / p[3])), clamp01(enc(p[1] / p[3])), clamp01(enc(p[2] / p[3]))};
        if (kind == 1) {
          float l = 0.2126f * c[0] + 0.7152f * c[1] + 0.0722f * c[2];
          int cx = x * W / b.w, cy = H - 1 - (int)(l * (H - 1));
          put(cx, cy, 0, 1); put(cx, cy, 1, 1); put(cx, cy, 2, 1);
        } else {
          for (int k = 0; k < 3; k++) put(x * (W / 3) / b.w + k * (W / 3), H - 1 - (int)(c[k] * (H - 1)), k, 1);
        }
      }
  } else {
    for (int y = 0; y < b.h; y += step)
      for (int x = 0; x < b.w; x += step) {
        const float* p = b.px(x, y);
        if (p[3] <= 1e-5f) continue;
        float r = clamp01(enc(p[0] / p[3])), g = clamp01(enc(p[1] / p[3])), bl = clamp01(enc(p[2] / p[3]));
        float cb = -0.1146f * r - 0.3854f * g + 0.5f * bl, cr = 0.5f * r - 0.4542f * g - 0.0458f * bl;
        int sx = (int)((cb + 0.5f) * (W - 1)), sy = (int)((0.5f - cr) * (H - 1));
        put(sx, sy, 0, r); put(sx, sy, 1, g); put(sx, sy, 2, bl);
      }
  }
  float mx = 0;
  for (size_t i = 0; i < acc.size(); i += 3) mx = std::max(mx, std::max(acc[i], std::max(acc[i + 1], acc[i + 2])));
  float gain = kind == 0 ? 0.85f : 6.f / std::max(1.f, mx);
  for (size_t i = 0; i < (size_t)W * H; i++) {
    float r, g, bl;
    if (kind == 0) { r = acc[i * 3]; g = acc[i * 3 + 1]; bl = acc[i * 3 + 2]; }
    else if (kind == 3) { r = 1 - std::exp(-acc[i * 3] * gain); g = 1 - std::exp(-acc[i * 3 + 1] * gain); bl = 1 - std::exp(-acc[i * 3 + 2] * gain); }
    else {
      float a = 1 - std::exp(-std::max(acc[i * 3], std::max(acc[i * 3 + 1], acc[i * 3 + 2])) * gain);
      if (kind == 1) { r = 0.3f * a; g = a; bl = 0.3f * a; }
      else { r = acc[i * 3] > 0 ? a : 0; g = acc[i * 3 + 1] > 0 ? a : 0; bl = acc[i * 3 + 2] > 0 ? a : 0; }
    }
    r = clamp01(r); g = clamp01(g); bl = clamp01(bl);
    out[i] = 0xFF000000u | ((uint32_t)(r * 255) << 16) | ((uint32_t)(g * 255) << 8) | (uint32_t)(bl * 255);
    if (kind == 0) out[i] = (r + g + bl) > 0 ? out[i] : 0xFF101010u;
  }
}

}  // namespace an
