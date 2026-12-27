// Keying, depth, blur, optical flow, tracking and roto algorithms.
#pragma once
#include "engine.h"
#include <numeric>

namespace an {

// =================================================================== helpers
struct Gray { int w = 0, h = 0; std::vector<float> d; };
inline Gray toGray(const Buf& b) {  // encoded luma, un-premultiplied
  Gray g; g.w = b.w; g.h = b.h; g.d.resize(b.n());
  parallel_for(b.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < b.w; x++) {
        const float* p = b.px(x, y);
        float a = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
        g.d[(size_t)y * b.w + x] = enc((0.2126f * p[0] + 0.7152f * p[1] + 0.0722f * p[2]) * a);
      }
  });
  return g;
}
inline Gray half(const Gray& s) {
  Gray g; g.w = std::max(1, s.w / 2); g.h = std::max(1, s.h / 2); g.d.resize((size_t)g.w * g.h);
  for (int y = 0; y < g.h; y++)
    for (int x = 0; x < g.w; x++) {
      int x1 = std::min(2 * x + 1, s.w - 1), y1 = std::min(2 * y + 1, s.h - 1);
      g.d[(size_t)y * g.w + x] = 0.25f * (s.d[(size_t)2 * y * s.w + 2 * x] + s.d[(size_t)2 * y * s.w + x1] +
                                          s.d[(size_t)y1 * s.w + 2 * x] + s.d[(size_t)y1 * s.w + x1]);
    }
  return g;
}
inline float bil(const Gray& g, float x, float y) {
  x = std::min(std::max(x, 0.f), (float)(g.w - 1));
  y = std::min(std::max(y, 0.f), (float)(g.h - 1));
  int x0 = (int)x, y0 = (int)y, x1 = std::min(x0 + 1, g.w - 1), y1 = std::min(y0 + 1, g.h - 1);
  float fx = x - x0, fy = y - y0;
  const float* d = g.d.data();
  return (d[(size_t)y0 * g.w + x0] * (1 - fx) + d[(size_t)y0 * g.w + x1] * fx) * (1 - fy) +
         (d[(size_t)y1 * g.w + x0] * (1 - fx) + d[(size_t)y1 * g.w + x1] * fx) * fy;
}
inline void normalizePct(std::vector<float>& v, float lo, float hi) {
  if (v.empty()) return;
  std::vector<float> s = v;
  size_t a = (size_t)(lo * (s.size() - 1)), b = (size_t)(hi * (s.size() - 1));
  std::nth_element(s.begin(), s.begin() + a, s.end());
  float l = s[a];
  std::nth_element(s.begin(), s.begin() + b, s.end());
  float h = s[b];
  float inv = 1.f / std::max(1e-6f, h - l);
  for (auto& x : v) x = clamp01((x - l) * inv);
}

// =================================================================== keyer
// Corridor-Key-style matting without a neural net.  Physical model per pixel:   I = a*F + (1-a)*B
//   B = locally estimated backdrop colour (screen), F = true (un-multiplied) foreground colour.
// Stages (all classical, offline, no model files):
//  1. backdrop: screen colour from the footage / roto hint / eyedropper; a smooth local B(x) absorbs uneven
//     lighting (normalised convolution, 2 passes: the 2nd keeps only pixels that really look like screen).
//     Plain non-green backdrops are detected automatically and sampled from the frame border (auto subject).
//  2. seed alpha: exposure-invariant chroma projection onto the screen axis (or colour distance for plain backdrops).
//  3. HAIR / FINE DETAIL: opaque-core foreground colour is propagated outward (multi-scale normalised convolution)
//     and alpha is re-solved in the unknown band from the mixing line  a = (I-B).(Fe-B) / |Fe-B|^2 .  This is the
//     known-background unmixing solve; unlike the chroma projection it is exact for dark or pale strands/motion blur.
//  4. GLASS / WATER: transmittance estimate T = (I.B)/(B.B) (least-squares scale of the screen) gives alpha = 1-T for
//     absorbing/refracting/reflective media that chroma keying reads as "screen".  Gated by local structure so smooth
//     screen shadows and lighting residue are not keyed.  F then comes out as the tint + reflections (I-(1-a)B)/a.
//  5. optional roto hint trimap, guided-filter edge snap, temporal prior, auto-subject clean-up (stray blobs/pin holes).
//  6. true foreground colour = unmixed, with propagated Fe as the prior for low-alpha fringe pixels, then despilled.
// P: [0]screen(0 auto,1 green,2 blue) [1]spillTol [2]clipBlack [3]clipWhite [4]despill [5]bandPx
//    [6]refineR [7]refineEps [8]despeckle [9]view(0 comp,1 matte,2 fg)
//    [10]eyedropper on [11..13] picked linear RGB
// small connected blobs (specks / tracking dots) and tiny pin-holes are removed; thin strands are never touched
inline void keyerCleanup(std::vector<float>& al, int w, int h, size_t minArea) {
  size_t n = (size_t)w * h;
  std::vector<int> lab(n, 0);
  std::vector<size_t> stk, pix;
  int cur = 0;
  for (size_t s0 = 0; s0 < n; s0++) {
    if (lab[s0]) continue;
    bool val = al[s0] > 0.3f;
    ++cur; stk.clear(); pix.clear(); stk.push_back(s0); lab[s0] = cur;
    int x0 = w, x1 = 0, y0 = h, y1 = 0; bool border = false;
    while (!stk.empty()) {
      size_t i = stk.back(); stk.pop_back(); pix.push_back(i);
      int x = (int)(i % w), y = (int)(i / w);
      x0 = std::min(x0, x); x1 = std::max(x1, x); y0 = std::min(y0, y); y1 = std::max(y1, y);
      if (x == 0 || y == 0 || x == w - 1 || y == h - 1) border = true;
      auto push = [&](size_t j) { if (!lab[j] && (al[j] > 0.3f) == val) { lab[j] = cur; stk.push_back(j); } };
      if (x > 0) push(i - 1);
      if (x < w - 1) push(i + 1);
      if (y > 0) push(i - w);
      if (y < h - 1) push(i + w);
    }
    if (pix.size() >= minArea) continue;
    int bw = x1 - x0 + 1, bh = y1 - y0 + 1;
    if (val) { if (std::min(bw, bh) >= 3) for (size_t i : pix) al[i] = 0.f; }      // compact speck; strands are thinner than 3px
    else if (!border && std::min(bw, bh) >= 2) for (size_t i : pix) al[i] = 1.f;   // pin-hole enclosed by subject
  }
}

inline void keyer(Buf& img, const Buf* hint, const float* P, const std::vector<float>* prior = nullptr, float tstr = 0.f) {
  int w = img.w, h = img.h;
  size_t n = (size_t)w * h;
  std::vector<float> I(n * 3), L(n), a0(n);
  parallel_for(h, [&](int y0, int y1) {
    for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; i++) {
      const float* p = &img.d[i * 4];
      float inv = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
      for (int k = 0; k < 3; k++) I[i * 3 + k] = p[k] * inv;
      a0[i] = p[3];
      L[i] = enc((I[i * 3] + I[i * 3 + 1] + I[i * 3 + 2]) / 3.f);
    }
  });
  auto dom = [](const float* c, int s) { return c[s] - std::max(c[(s + 1) % 3], c[(s + 2) % 3]); };
  int sc = (int)P[0];
  bool backdrop = false;   // plain (non green/blue) backdrop -> automatic subject mode
  if (sc == 0) {
    double dg = 0, db = 0; size_t strong = 0, cnt = 0;
    for (size_t i = 0; i < n; i += 3) {
      float g = std::max(0.f, dom(&I[i * 3], 1)), b = std::max(0.f, dom(&I[i * 3], 2));
      dg += g; db += b; cnt++; if (std::max(g, b) > 0.12f) strong++;
    }
    sc = dg >= db ? 1 : 2;
    if (!hint && P[10] < 0.5f && strong < cnt * 0.03) backdrop = true;
  }
  // screen colour + weights
  std::vector<float> wgt(n, 0.f);
  float Sc[3] = {0.1f, 0.1f, 0.1f};
  bool haveSc = false;
  if (backdrop) {
    int rw = std::max(2, std::min(w, h) / 40);
    std::vector<float> ch[3];
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++)
        if (x < rw || x >= w - rw || y < rw || y >= h - rw) for (int k = 0; k < 3; k++) ch[k].push_back(I[((size_t)y * w + x) * 3 + k]);
    for (int k = 0; k < 3; k++) { auto m = ch[k].begin() + ch[k].size() / 2; std::nth_element(ch[k].begin(), m, ch[k].end()); Sc[k] = *m; }
    haveSc = true;
    float mS = (Sc[0] + Sc[1] + Sc[2]) / 3.f;
    for (size_t i = 0; i < n; i++) {
      float d = 0; for (int k = 0; k < 3; k++) { float t = I[i * 3 + k] - Sc[k]; d += t * t; }
      wgt[i] = std::sqrt(d) / (mS + 0.05f) < 0.12f ? 1.f : 0.f;
    }
  } else if (hint) {
    for (size_t i = 0; i < n; i++) wgt[i] = hint->d[i] < 0.02f ? 1.f : 0.f;
  } else {
    int hist[256] = {0};
    for (size_t i = 0; i < n; i++) hist[(int)(clamp01(dom(&I[i * 3], sc)) * 255)]++;
    size_t acc = 0; int tb = 255;
    for (; tb > 0; tb--) { acc += hist[tb]; if (acc >= n / 10) break; }
    float thr = std::max(0.02f, tb / 255.f) * 0.7f;
    for (size_t i = 0; i < n; i++) wgt[i] = dom(&I[i * 3], sc) >= thr ? 1.f : 0.f;
  }
  if (!haveSc) {
    double S[3] = {0, 0, 0}, sw = 0;
    for (size_t i = 0; i < n; i++) if (wgt[i] > 0) { for (int k = 0; k < 3; k++) S[k] += I[i * 3 + k]; sw += 1; }
    if (sw > 8) for (int k = 0; k < 3; k++) Sc[k] = (float)(S[k] / sw);
    else { Sc[0] = Sc[1] = Sc[2] = 0.1f; Sc[sc] = 0.7f; }
  }
  if (P[10] > 0.5f) {   // eyedropper: user-picked screen colour (linear RGB in P[11..13])
    Sc[0] = P[11]; Sc[1] = P[12]; Sc[2] = P[13];
    int bk = 0; float bd = -1e9f;
    for (int k = 0; k < 3; k++) { float d0 = dom(Sc, k); if (d0 > bd) { bd = d0; bk = k; } }
    sc = bk;
  }
  float mSc = (Sc[0] + Sc[1] + Sc[2]) / 3.f;
  bool neutral = std::sqrt((Sc[0] - mSc) * (Sc[0] - mSc) + (Sc[1] - mSc) * (Sc[1] - mSc) + (Sc[2] - mSc) * (Sc[2] - mSc)) < 0.03f;
  // local screen estimate (normalised convolution), two passes
  float gsig = std::max(8.f, std::max(w, h) / 20.f);
  std::vector<float> B(n * 3);
  auto estimateB = [&]() {
    // The backdrop is smooth (sigma >= 8 px), so it is solved at 1/f resolution and interpolated back: ~16x less work.
    int f = (gsig >= 16.f && std::min(w, h) >= 160) ? 4 : (gsig >= 8.f && std::min(w, h) >= 64 ? 2 : 1);
    int lw = (w + f - 1) / f, lh = (h + f - 1) / f;
    Buf num(lw, lh, 4);
    parallel_for(lh, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++)
        for (int x = 0; x < lw; x++) {
          float acc[4] = {0, 0, 0, 0};
          for (int j = 0; j < f; j++) {
            int yy = std::min(h - 1, y * f + j);
            for (int i = 0; i < f; i++) {
              size_t k = (size_t)yy * w + std::min(w - 1, x * f + i);
              float wv = wgt[k];
              acc[0] += wv * I[k * 3]; acc[1] += wv * I[k * 3 + 1]; acc[2] += wv * I[k * 3 + 2]; acc[3] += wv;
            }
          }
          float inv = 1.f / (f * f);
          float* o = num.px(x, y);
          for (int k = 0; k < 4; k++) o[k] = acc[k] * inv;
        }
    });
    gaussian(num.d.data(), lw, lh, 4, gsig / f);
    parallel_for(h, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++)
        for (int x = 0; x < w; x++) {
          float sm[4];
          sampleClamp(num, (x + 0.5f) / f - 0.5f, (y + 0.5f) / f - 0.5f, sm);
          size_t i = (size_t)y * w + x;
          float t = smooth(0.02f, 0.2f, sm[3]), dn = std::max(sm[3], 1e-6f);
          for (int k = 0; k < 3; k++) B[i * 3 + k] = Sc[k] + (sm[k] / dn - Sc[k]) * t;
        }
    });
  };
  auto noiseSig = [&]() {
    double sa = 0, sn = 0;
    for (size_t i = 0; i < n; i++) if (wgt[i] > 0) {
      float d = 0, mB = 0; for (int k = 0; k < 3; k++) { float t = I[i * 3 + k] - B[i * 3 + k]; d += t * t; mB += B[i * 3 + k]; }
      sa += std::sqrt(d) / (mB / 3.f + 0.05f); sn += 1;
    }
    return sn > 8 ? (float)(sa / sn) : 0.01f;
  };
  estimateB();
  float sig = noiseSig();
  if (!hint) {   // refine: keep only pixels that actually look like the local screen, then re-estimate (cleaner B at edges / in shadow)
    float tight = std::max(0.07f, 4.f * sig);
    for (size_t i = 0; i < n; i++) {
      float d = 0, mB = 0; for (int k = 0; k < 3; k++) { float t = I[i * 3 + k] - B[i * 3 + k]; d += t * t; mB += B[i * 3 + k]; }
      wgt[i] = std::sqrt(d) / (mB / 3.f + 0.05f) < tight ? 1.f : 0.f;
    }
    estimateB();
    sig = noiseSig();
  }
  // seed alpha
  std::vector<float> al(n);
  float tol = P[1];
  float t0 = std::max(0.05f, 3.f * sig + 0.03f);
  parallel_for(h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < w; x++) {
        size_t i = (size_t)y * w + x;
        const float *c = &I[i * 3], *b = &B[i * 3];
        float mI = (c[0] + c[1] + c[2]) / 3.f, mB = (b[0] + b[1] + b[2]) / 3.f;
        float cb[3] = {b[0] - mB, b[1] - mB, b[2] - mB};
        float nB = std::sqrt(cb[0] * cb[0] + cb[1] * cb[1] + cb[2] * cb[2]);
        if (neutral || nB < 1e-4f) {   // plain backdrop: colour distance
          float d = 0; for (int k = 0; k < 3; k++) { float t = c[k] - b[k]; d += t * t; }
          float a = clamp01((std::sqrt(d) / (mB + 0.05f) - t0) / 0.2f);
          al[i] = clamp01((a - P[2]) / std::max(P[3] - P[2], 1e-3f));
          continue;
        }
        float s = ((c[0] - mI) * cb[0] + (c[1] - mI) * cb[1] + (c[2] - mI) * cb[2]) / nB;
        float sp = s / std::max(mI, 1e-3f), sB = nB / std::max(mB, 1e-3f);
        float a = 1.f - clamp01((sp - tol) / std::max(sB - tol, 1e-3f));
        a = clamp01((a - P[2]) / std::max(P[3] - P[2], 1e-3f));
        al[i] = 1.f + (a - 1.f) * smooth(0.004f, 0.05f, mI);  // near-black pixels: trust "foreground"
      }
  });
  // ---- hair / fine detail / motion blur: propagate the opaque foreground colour, re-solve alpha on the mixing line.
  //      P[14] hair strength (0..1), P[15] motion-blur edge width (0..1): wider propagation + a more tolerant residual gate,
  //      and a second, wider pass, so long streaks of blurred hair or limbs are unmixed instead of left half-green.
  float hairS = clamp01(P[14]), mbW = clamp01(P[15]);
  std::vector<float> Fe(n * 3, 0.f), nearW(n, 0.f);
  auto hairPass = [&](float scale, float coreLo) {
    // Propagated foreground colour is a smooth field: it is computed at 1/2 (sigma s1) and 1/4 (sigma 4*s1) resolution and
    // sampled back, which is several times cheaper than full-resolution blurs and visually identical.
    float s1 = std::max(2.5f, std::max(w, h) / 400.f) * scale;
    int hw = std::max(1, (w + 1) / 2), hh = std::max(1, (h + 1) / 2);
    Buf n1(hw, hh, 4);
    parallel_for(hh, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++)
        for (int x = 0; x < hw; x++) {
          float acc[4] = {0, 0, 0, 0};
          for (int j = 0; j < 2; j++)
            for (int i = 0; i < 2; i++) {
              size_t k = (size_t)std::min(h - 1, 2 * y + j) * w + std::min(w - 1, 2 * x + i);
              float c = smooth(coreLo, 0.99f, al[k]);
              acc[0] += c * I[k * 3]; acc[1] += c * I[k * 3 + 1]; acc[2] += c * I[k * 3 + 2]; acc[3] += c;
            }
          float* o = n1.px(x, y);
          for (int k = 0; k < 4; k++) o[k] = acc[k] * 0.25f;
        }
    });
    Buf n2 = down2(n1);
    gaussian(n1.d.data(), n1.w, n1.h, 4, s1 * 0.5f);
    gaussian(n2.d.data(), n2.w, n2.h, 4, s1);
    float gLo = 0.06f + 0.18f * mbW, gHi = 0.22f + 0.30f * mbW, boost = 0.4f + 1.2f * hairS;
    parallel_for(h, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++)
        for (int x = 0; x < w; x++) {
          size_t i = (size_t)y * w + x;
          float q1[4], q2[4];
          sampleClamp(n1, (x + 0.5f) * 0.5f - 0.5f, (y + 0.5f) * 0.5f - 0.5f, q1);
          float d1 = q1[3];
          float* f = &Fe[i * 3];
          float nw;
          if (d1 > 0.03f) { for (int k = 0; k < 3; k++) f[k] = q1[k] / d1; nw = smooth(0.03f, 0.15f, d1); }
          else {
            sampleClamp(n2, (x + 0.5f) * 0.25f - 0.5f, (y + 0.5f) * 0.25f - 0.5f, q2);
            float d2 = q2[3];
            if (d2 > 0.004f) { for (int k = 0; k < 3; k++) f[k] = q2[k] / d2; nw = 0.7f * smooth(0.004f, 0.03f, d2); }
            else { nearW[i] = 0.f; continue; }
          }
          nearW[i] = nw;
          const float *c = &I[i * 3], *b = &B[i * 3];
          float v[3], vv = 0, dv = 0, mB = (b[0] + b[1] + b[2]) / 3.f;
          for (int k = 0; k < 3; k++) { v[k] = f[k] - b[k]; vv += v[k] * v[k]; dv += (c[k] - b[k]) * v[k]; }
          float rel = std::sqrt(vv) / (mB + 0.05f);
          float as = clamp01(dv / std::max(vv, 1e-6f));
          float r2 = 0; for (int k = 0; k < 3; k++) { float t = c[k] - (as * f[k] + (1 - as) * b[k]); r2 += t * t; }
          float rn = std::sqrt(r2) / (mB + 0.05f);
          float conf = smooth(0.12f, 0.45f, rel) * (1.f - smooth(gLo, gHi, rn)) * nw * (1.f - smooth(0.9f, 0.99f, al[i]));
          conf = std::min(1.f, conf * boost);
          al[i] += (as - al[i]) * conf;
        }
    });
  };
  hairPass(1.f + 2.f * mbW, 0.9f);
  if (mbW > 0.25f) hairPass(3.f + 3.f * mbW, 0.95f);   // second, wider pass for long motion-blur streaks
  // ---- glass / water: transmittance alpha.  A region is accepted only if its outline is a real optical edge
  //      (sharp step in T); smooth screen shadows / lighting residue have soft outlines and are rejected.
  {
    float dz = std::min(0.12f, std::max(0.025f, 2.5f * sig + 0.02f));
    std::vector<float> T1(n), aT(n);
    for (size_t i = 0; i < n; i++) {
      const float *c = &I[i * 3], *b = &B[i * 3];
      float bb = b[0] * b[0] + b[1] * b[1] + b[2] * b[2], cb = c[0] * b[0] + c[1] * b[1] + c[2] * b[2];
      T1[i] = clamp01(1.f - cb / std::max(bb, 1e-6f));
      aT[i] = clamp01((T1[i] - dz) / (1.f - dz));
    }
    gaussian(aT.data(), w, h, 1, 0.8f);   // tame sensor noise before looking for edges
    const float thr = 0.06f;
    std::vector<int> lab(n, 0);
    std::vector<size_t> stk, pix;
    int cur = 0;
    for (size_t s0 = 0; s0 < n; s0++) {
      if (lab[s0] || aT[s0] <= thr) continue;
      ++cur; stk.clear(); pix.clear(); stk.push_back(s0); lab[s0] = cur;
      double step = 0; size_t nb = 0;
      while (!stk.empty()) {
        size_t i = stk.back(); stk.pop_back(); pix.push_back(i);
        int x = (int)(i % w), y = (int)(i / w);
        auto nbr = [&](bool ok, size_t j) {
          if (!ok) return;
          if (aT[j] > thr) { if (!lab[j]) { lab[j] = cur; stk.push_back(j); } }
          else { step += std::max(0.f, aT[i] - aT[j]); nb++; }
        };
        nbr(x > 0, i - 1); nbr(x < w - 1, i + 1); nbr(y > 0, i - w); nbr(y < h - 1, i + w);
        // 8-connected growth so diagonal strands stay one region (no edge sampling on diagonals)
        auto dg = [&](bool ok, size_t j) { if (ok && aT[j] > thr && !lab[j]) { lab[j] = cur; stk.push_back(j); } };
        dg(x > 0 && y > 0, i - w - 1); dg(x < w - 1 && y > 0, i - w + 1); dg(x > 0 && y < h - 1, i + w - 1); dg(x < w - 1 && y < h - 1, i + w + 1);
      }
      float g = nb ? (float)(step / nb) : 0.f;
      float gate = (pix.size() >= 8) ? smooth(0.03f, 0.08f, g) : 0.f;
      if (gate > 0) for (size_t i : pix) al[i] = std::max(al[i], gate * std::max(aT[i], T1[i] * smooth(thr, 3.f * thr, aT[i])) * 0.97f);
    }
  }
  // hint -> trimap
  if (hint) {
    std::vector<float> m(n);
    for (size_t i = 0; i < n; i++) m[i] = hint->d[i] > 0.5f ? 1.f : 0.f;
    auto bl = boxed(m, w, h, std::max(1, (int)P[5]));
    for (size_t i = 0; i < n; i++) {
      if (bl[i] > 0.999f) al[i] = 1.f;
      else if (bl[i] < 0.001f) al[i] = 0.f;
    }
  }
  int rr = (int)P[6];
  if (rr > 0) {
    al = guided(L, al, w, h, rr, std::max(1e-5f, P[7]));
    for (auto& v : al) v = clamp01(v);
  }
  if (prior && tstr > 0.f)   // temporal stabilisation: pull toward the motion-compensated previous matte where they agree
    for (size_t i = 0; i < n; i++) { float d0 = std::fabs(al[i] - (*prior)[i]); float k = tstr * (1.f - smooth(0.12f, 0.45f, d0)); al[i] += ((*prior)[i] - al[i]) * k; }
  if (!hint) keyerCleanup(al, w, h, std::max<size_t>(24, n / 2500));   // auto subject: drop stray blobs, fill pin-holes
  int ds = (int)P[8];
  if (ds > 0) {
    std::vector<float> m(n);
    for (size_t i = 0; i < n; i++) m[i] = al[i] > 0.5f ? 1.f : 0.f;
    auto e = boxed(m, w, h, ds);
    for (size_t i = 0; i < n; i++) e[i] = e[i] > 0.999f ? 1.f : 0.f;
    auto d = boxed(e, w, h, ds + 3);
    for (size_t i = 0; i < n; i++) if (d[i] < 0.001f && al[i] < 0.25f) al[i] = 0.f;   // haze only; compact specks are handled by keyerCleanup, hair/glass survive
  }
  int view = (int)P[9];
  parallel_for(h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < w; x++) {
        size_t i = (size_t)y * w + x;
        float a = al[i];
        float* o = &img.d[i * 4];
        if (a < 1e-4f) { o[0] = o[1] = o[2] = o[3] = 0; if (view == 1) o[3] = 1; continue; }
        float F[3], t = smooth(0.02f, 0.25f, a);
        float pw = nearW[i] * (1.f - smooth(0.08f, 0.45f, a));   // low alpha: lean on the propagated foreground colour (kills green fringe)
        for (int k = 0; k < 3; k++) {
          float un = std::max(0.f, (I[i * 3 + k] - (1 - a) * B[i * 3 + k]) / a);
          F[k] = I[i * 3 + k] + (un - I[i * 3 + k]) * t;
          F[k] += (Fe[i * 3 + k] - F[k]) * pw;
        }
        if (!neutral) { float ex = std::max(0.f, F[sc] - std::max(F[(sc + 1) % 3], F[(sc + 2) % 3])); F[sc] -= P[4] * ex; }
        if (view == 1) { o[0] = o[1] = o[2] = a; o[3] = 1; }
        else if (view == 2) { o[0] = F[0]; o[1] = F[1]; o[2] = F[2]; o[3] = 1; }
        else { float aa = a * a0[i]; o[0] = F[0] * aa; o[1] = F[1] * aa; o[2] = F[2] * aa; o[3] = aa; }
      }
  });
}

// =================================================================== depth map
// Monocular depth from classical cues (no network): haze/dark-channel transmission, ground-plane prior and
// local sharpness, fused and snapped to image edges with a guided filter.  0 = near, 1 = far.
// P: [0]wHaze [1]wVertical [2]wSharp [3]invert [4]refineR
inline Buf depthFromImage(const Buf& img, const float* P) {
  int w = img.w, h = img.h;
  int f = std::max(1, std::max(w, h) / 320);
  int sw = (w + f - 1) / f, sh = (h + f - 1) / f;
  std::vector<float> mn((size_t)sw * sh, 1.f), lum((size_t)sw * sh, 0.f);
  std::vector<float> fullL(img.n());
  for (int y = 0; y < h; y++)
    for (int x = 0; x < w; x++) {
      const float* p = img.px(x, y);
      float ia = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
      float r = enc(p[0] * ia), g = enc(p[1] * ia), b = enc(p[2] * ia);
      float l = 0.2126f * r + 0.7152f * g + 0.0722f * b;
      fullL[(size_t)y * w + x] = l;
      size_t si = (size_t)(y / f) * sw + (x / f);
      mn[si] = std::min(mn[si], std::min(r, std::min(g, b)));
      lum[si] += l / (f * f);
    }
  std::vector<float> dark = mn;
  const int pr = 3;
  for (int y = 0; y < sh; y++)
    for (int x = 0; x < sw; x++) {
      float m = 1.f;
      for (int j = std::max(0, y - pr); j <= std::min(sh - 1, y + pr); j++)
        for (int i = std::max(0, x - pr); i <= std::min(sw - 1, x + pr); i++) m = std::min(m, mn[(size_t)j * sw + i]);
      dark[(size_t)y * sw + x] = m;
    }
  std::vector<float> ds = dark;
  size_t top = std::max<size_t>(1, ds.size() / 1000);
  std::nth_element(ds.begin(), ds.begin() + (ds.size() - top), ds.end());
  float thr = ds[ds.size() - top], A = 0.4f;
  for (size_t i = 0; i < dark.size(); i++) if (dark[i] >= thr) A = std::max(A, lum[i]);
  std::vector<float> dh(dark.size()), dv(dark.size()), dS(dark.size());
  for (size_t i = 0; i < dark.size(); i++) dh[i] = -std::log(std::max(0.1f, 1.f - 0.95f * dark[i] / A));
  for (int y = 0; y < sh; y++) for (int x = 0; x < sw; x++) dv[(size_t)y * sw + x] = 1.f - (y + 0.5f) / sh;
  std::vector<float> gm(dark.size(), 0.f);
  for (int y = 1; y < sh - 1; y++)
    for (int x = 1; x < sw - 1; x++) {
      float gx = lum[(size_t)y * sw + x + 1] - lum[(size_t)y * sw + x - 1], gy = lum[(size_t)(y + 1) * sw + x] - lum[(size_t)(y - 1) * sw + x];
      gm[(size_t)y * sw + x] = std::sqrt(gx * gx + gy * gy);
    }
  boxBlur(gm.data(), sw, sh, 1, 3);
  normalizePct(gm, 0.02f, 0.98f);
  for (size_t i = 0; i < dS.size(); i++) dS[i] = 1.f - gm[i];
  normalizePct(dh, 0.02f, 0.98f);
  float wh = P[0], wv = P[1], ws = P[2], wsum = std::max(1e-3f, wh + wv + ws);
  std::vector<float> d(dark.size());
  for (size_t i = 0; i < d.size(); i++) d[i] = (wh * dh[i] + wv * dv[i] + ws * dS[i]) / wsum;
  auto full = resizePlane(d, sw, sh, w, h);
  int r = std::max(2, (int)P[4]);
  full = guided(fullL, full, w, h, r, 1e-3f);
  normalizePct(full, 0.01f, 0.99f);
  Buf out(w, h, 1);
  bool inv = P[3] > 0.5f;
  for (size_t i = 0; i < full.size(); i++) out.d[i] = inv ? 1.f - full[i] : full[i];
  return out;
}

// =================================================================== blurs
// kind: 0 lens (iris, optional blades), 1 flat disc, 2 square (box kernel), 3 gaussian-weighted disc, 4 ring (mirror lens / donut bokeh)
inline void diskSamples(int N, int blades, float rot, int kind, std::vector<float>& sx, std::vector<float>& sy, std::vector<float>& sw) {
  sx.resize(N); sy.resize(N); sw.assign(N, 1.f);
  const float PI = 3.14159265f;
  for (int i = 0; i < N; i++) {
    if (kind == 2) {
      float u = std::fmod(0.5f + i * 0.7548776662f, 1.f), v = std::fmod(0.5f + i * 0.5698402910f, 1.f);
      sx[i] = 2 * u - 1; sy[i] = 2 * v - 1; continue;
    }
    float f = (i + 0.5f) / N;
    float r = kind == 4 ? std::sqrt(0.55f + 0.45f * f) : std::sqrt(f), th = i * 2.39996323f;
    if (blades >= 3 && kind != 3) {
      float seg = 2 * PI / blades, t = std::fmod(th - rot, seg);
      if (t < 0) t += seg;
      r *= std::cos(PI / blades) / std::cos(t - PI / blades);
    }
    if (kind == 3) sw[i] = std::exp(-2.5f * r * r);
    sx[i] = r * std::cos(th); sy[i] = r * std::sin(th);
  }
}
// Depth-of-field lens blur, gather formulation with occlusion-aware weights (in-focus pixels never bleed).
// P: [0]focus [1]dof [2]falloff [3]maxRadiusPx [4]blades [5]rotation [6]highlightGain [7]samples [8]kind (see diskSamples)
inline Buf lensBlur(const Buf& src, const Buf& depth, const float* P) {
  int w = src.w, h = src.h;
  std::vector<float> coc(src.n());
  for (size_t i = 0; i < coc.size(); i++)
    coc[i] = P[3] * clamp01((std::fabs(depth.d[i] - P[0]) - P[1]) / std::max(P[2], 1e-3f));
  Buf out = src;
  int N = std::max(8, (int)P[7]);
  std::vector<float> sx, sy, sw;
  int kind = (int)P[8];
  diskSamples(N, (int)P[4], P[5], kind, sx, sy, sw);
  std::vector<float> sd(N);
  for (int i = 0; i < N; i++) sd[i] = std::hypot(sx[i], sy[i]);
  float hl = kind == 0 ? P[6] : 0.f;
  parallel_for(h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < w; x++) {
        size_t i = (size_t)y * w + x;
        float rp = coc[i];
        if (rp < 0.6f) continue;
        const float* c = src.px(x, y);
        float acc[4] = {c[0], c[1], c[2], c[3]}, ws = 1.f;
        for (int s = 0; s < N; s++) {
          int qx = std::min(std::max((int)std::lround(x + sx[s] * rp), 0), w - 1);
          int qy = std::min(std::max((int)std::lround(y + sy[s] * rp), 0), h - 1);
          float rq = coc[(size_t)qy * w + qx];
          float wt = clamp01(rq - sd[s] * rp + 1.f);
          if (wt <= 0) continue;
          wt *= sw[s];
          const float* q = src.px(qx, qy);
          if (hl > 0) { float lq = (q[0] + q[1] + q[2]) * 0.333f; if (lq > 0.8f) wt *= 1.f + hl * (lq - 0.8f); }
          for (int k = 0; k < 4; k++) acc[k] += q[k] * wt;
          ws += wt;
        }
        float t = smooth(0.6f, 1.6f, rp), inv = 1.f / ws;
        float* o = out.px(x, y);
        for (int k = 0; k < 4; k++) o[k] = c[k] + (acc[k] * inv - c[k]) * t;
      }
  });
  return out;
}
// Constant-radius blur with a selectable kernel, for the plain Blur effect.
// k: 2 disc, 3 hexagon, 4 lens bokeh (highlight bloom), 5 ring, 6 square
inline void uniformBokeh(Buf& b, float r, int k) {
  if (r < 0.6f) return;
  Buf d(b.w, b.h, 1);
  for (size_t i = 0; i < d.d.size(); i++) d.d[i] = 1.f;
  int kind = k == 4 ? 0 : k == 5 ? 4 : k == 6 ? 2 : 1;
  float P[9] = {0.f, 0.f, 0.001f, r, k == 3 ? 6.f : 0.f, 0.f, k == 4 ? 1.5f : 0.f, 48.f, (float)kind};
  Buf o = lensBlur(b, d, P);
  b.d.swap(o.d);
}
// Variable gaussian driven by depth, built from a streaming blur stack (O(1) per pixel per level).
// P: [0]focus [1]dof [2]falloff [3]maxSigma
inline Buf depthGaussian(const Buf& src, const Buf& depth, const float* P) {
  Buf out = src, prev = src;
  const float f[5] = {1.f / 16, 1.f / 8, 1.f / 4, 1.f / 2, 1.f};
  std::vector<float> sg(src.n());
  for (size_t i = 0; i < sg.size(); i++) sg[i] = P[3] * clamp01((std::fabs(depth.d[i] - P[0]) - P[1]) / std::max(P[2], 1e-3f));
  float sPrev = 0;
  for (int k = 0; k < 5; k++) {
    float sK = std::max(0.5f, P[3] * f[k]);
    Buf cur = src;
    gaussian(cur.d.data(), cur.w, cur.h, 4, sK);
    parallel_for(src.h, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++)
        for (int x = 0; x < src.w; x++) {
          float s = sg[(size_t)y * src.w + x];
          if (s <= sPrev || (s > sK && k < 4)) continue;
          float t = clamp01((s - sPrev) / std::max(1e-3f, sK - sPrev));
          const float *a = prev.px(x, y), *b = cur.px(x, y);
          float* o = out.px(x, y);
          for (int c = 0; c < 4; c++) o[c] = a[c] + (b[c] - a[c]) * t;
        }
    });
    prev = std::move(cur);
    sPrev = sK;
  }
  return out;
}
// P: [0]angleRad [1]lengthPx
inline void directionalBlur(Buf& b, const float* P) {
  int N = std::max(1, std::min(96, (int)std::ceil(std::fabs(P[1]))));
  if (N < 2) return;
  Buf s = b;
  float dx = std::cos(P[0]) * P[1], dy = std::sin(P[0]) * P[1];
  parallel_for(b.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < b.w; x++) {
        float acc[4] = {0, 0, 0, 0}, t4[4];
        for (int i = 0; i < N; i++) {
          float t = (i + 0.5f) / N - 0.5f;
          sampleClamp(s, x + dx * t, y + dy * t, t4);
          for (int k = 0; k < 4; k++) acc[k] += t4[k];
        }
        float* o = b.px(x, y);
        for (int k = 0; k < 4; k++) o[k] = acc[k] / N;
      }
  });
}

// =================================================================== optical flow (block matching, coarse to fine)
inline Buf blockFlow(const Buf& A, const Buf& B, int levels = 3, int bs = 8, int sr = 3) {
  std::vector<Gray> ga(1, toGray(A)), gb(1, toGray(B));
  for (int l = 1; l < levels; l++) { ga.push_back(half(ga.back())); gb.push_back(half(gb.back())); }
  std::vector<float> fx, fy;
  int gw = 0, gh = 0;
  for (int l = levels - 1; l >= 0; l--) {
    const Gray &a = ga[l], &b = gb[l];
    int ngw = (a.w + bs - 1) / bs, ngh = (a.h + bs - 1) / bs;
    std::vector<float> nx((size_t)ngw * ngh), ny((size_t)ngw * ngh);
    parallel_for(ngh, [&](int y0, int y1) {
      for (int by = y0; by < y1; by++)
        for (int bx = 0; bx < ngw; bx++) {
          float ox = 0, oy = 0;
          if (l < levels - 1) {
            int cx = std::min(bx / 2, gw - 1), cy = std::min(by / 2, gh - 1);
            ox = 2 * fx[(size_t)cy * gw + cx]; oy = 2 * fy[(size_t)cy * gw + cx];
          }
          int ix = (int)std::lround(ox), iy = (int)std::lround(oy);
          float best = 1e30f; int bdx = ix, bdy = iy;
          for (int dy = -sr; dy <= sr; dy++)
            for (int dx = -sr; dx <= sr; dx++) {
              int cdx = ix + dx, cdy = iy + dy;
              float sad = 0;
              for (int j = 0; j < bs; j++) {
                int yy = std::min(by * bs + j, a.h - 1), y2 = std::min(std::max(yy + cdy, 0), b.h - 1);
                for (int i = 0; i < bs; i++) {
                  int xx = std::min(bx * bs + i, a.w - 1), x2 = std::min(std::max(xx + cdx, 0), b.w - 1);
                  sad += std::fabs(a.d[(size_t)yy * a.w + xx] - b.d[(size_t)y2 * b.w + x2]);
                }
              }
              sad += 0.05f * (std::abs(dx) + std::abs(dy));
              if (sad < best) { best = sad; bdx = cdx; bdy = cdy; }
            }
          nx[(size_t)by * ngw + bx] = (float)bdx; ny[(size_t)by * ngw + bx] = (float)bdy;
        }
    });
    fx = std::move(nx); fy = std::move(ny); gw = ngw; gh = ngh;
  }
  boxBlur(fx.data(), gw, gh, 1, 1);
  boxBlur(fy.data(), gw, gh, 1, 1);
  Buf flow(A.w, A.h, 2);
  parallel_for(A.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      float gy = (y + 0.5f) / bs - 0.5f;
      int iy = (int)std::floor(gy); float ty = gy - iy;
      int ya = std::min(std::max(iy, 0), gh - 1), yb = std::min(std::max(iy + 1, 0), gh - 1);
      for (int x = 0; x < A.w; x++) {
        float gx = (x + 0.5f) / bs - 0.5f;
        int ix = (int)std::floor(gx); float tx = gx - ix;
        int xa = std::min(std::max(ix, 0), gw - 1), xb = std::min(std::max(ix + 1, 0), gw - 1);
        for (int k = 0; k < 2; k++) {
          const std::vector<float>& g = k ? fy : fx;
          float v0 = g[(size_t)ya * gw + xa] * (1 - tx) + g[(size_t)ya * gw + xb] * tx;
          float v1 = g[(size_t)yb * gw + xa] * (1 - tx) + g[(size_t)yb * gw + xb] * tx;
          flow.px(x, y)[k] = v0 * (1 - ty) + v1 * ty;
        }
      }
    }
  });
  return flow;
}
// Motion blur for footage: blur along per-pixel motion vectors.  P: [0]shutter(0..1, 0.5 = 180deg) [1]maxSamples
inline void vectorBlur(Buf& b, const Buf& flow, const float* P) {
  Buf s = b;
  int maxN = std::max(2, (int)P[1]);
  parallel_for(b.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++)
      for (int x = 0; x < b.w; x++) {
        const float* f = flow.px(x, y);
        float vx = f[0] * P[0], vy = f[1] * P[0], len = std::hypot(vx, vy);
        int N = std::min(maxN, (int)std::ceil(len));
        if (N < 2) continue;
        float acc[4] = {0, 0, 0, 0}, t4[4];
        for (int i = 0; i < N; i++) {
          float t = (i + 0.5f) / N - 0.5f;
          sampleClamp(s, x + vx * t, y + vy * t, t4);
          for (int k = 0; k < 4; k++) acc[k] += t4[k];
        }
        float* o = b.px(x, y);
        for (int k = 0; k < 4; k++) o[k] = acc[k] / N;
      }
  });
}

// =================================================================== tracking (pyramidal Lucas-Kanade)
struct Pyr { std::vector<Gray> l; };
inline Pyr buildPyr(const Buf& b, int levels) {
  Pyr p; p.l.push_back(toGray(b));
  for (int i = 1; i < levels; i++) { if (p.l.back().w < 24 || p.l.back().h < 24) break; p.l.push_back(half(p.l.back())); }
  return p;
}
// out: x, y, error.  returns false when the point is lost.
inline bool lkTrack(const Pyr& A, const Pyr& B, float px, float py, float gx, float gy, int win, int iters, float* out) {
  int L = (int)std::min(A.l.size(), B.l.size());
  float dx = (gx - px) / (float)(1 << (L - 1)), dy = (gy - py) / (float)(1 << (L - 1));
  bool ok = true;
  int n = 2 * win + 1;
  std::vector<float> T(n * n), Ix(n * n), Iy(n * n);
  for (int l = L - 1; l >= 0; l--) {
    const Gray &a = A.l[l], &b = B.l[l];
    float s = 1.f / (float)(1 << l), cx = px * s, cy = py * s;
    float gxx = 0, gxy = 0, gyy = 0;
    for (int j = -win; j <= win; j++)
      for (int i = -win; i <= win; i++) {
        float x = cx + i, y = cy + j; int k = (j + win) * n + (i + win);
        T[k] = bil(a, x, y);
        Ix[k] = (bil(a, x + 1, y) - bil(a, x - 1, y)) * 0.5f;
        Iy[k] = (bil(a, x, y + 1) - bil(a, x, y - 1)) * 0.5f;
        gxx += Ix[k] * Ix[k]; gxy += Ix[k] * Iy[k]; gyy += Iy[k] * Iy[k];
      }
    float det = gxx * gyy - gxy * gxy;
    float tr = gxx + gyy, me = 0.5f * (tr - std::sqrt(std::max(0.f, tr * tr - 4 * det))) / (n * n);
    if (det < 1e-9f || me < 1e-5f) { if (l == 0) ok = false; }
    else
      for (int it = 0; it < iters; it++) {
        float bx = 0, by = 0;
        for (int j = -win; j <= win; j++)
          for (int i = -win; i <= win; i++) {
            int k = (j + win) * n + (i + win);
            float e = T[k] - bil(b, cx + i + dx, cy + j + dy);
            bx += e * Ix[k]; by += e * Iy[k];
          }
        float ddx = (gyy * bx - gxy * by) / det, ddy = (gxx * by - gxy * bx) / det;
        dx += ddx; dy += ddy;
        if (ddx * ddx + ddy * ddy < 1e-4f) break;
      }
    if (l > 0) { dx *= 2; dy *= 2; }
  }
  float err = 0;
  {
    const Gray &a = A.l[0], &b = B.l[0];
    for (int j = -win; j <= win; j++)
      for (int i = -win; i <= win; i++) err += std::fabs(bil(a, px + i, py + j) - bil(b, px + dx + i, py + dy + j));
    err /= (n * n);
  }
  out[0] = px + dx; out[1] = py + dy; out[2] = err;
  if (out[0] < 0 || out[1] < 0 || out[0] >= A.l[0].w || out[1] >= A.l[0].h) ok = false;
  return ok && err < 0.12f;
}
// Least-squares similarity (Umeyama, 2D).  out: scale, angle, tx, ty  with  b = s*R(a)*pa + t
inline void similarity(const float* pa, const float* pb, int n, float* out) {
  if (n < 1) { out[0] = 1; out[1] = 0; out[2] = 0; out[3] = 0; return; }
  double ax = 0, ay = 0, bx = 0, by = 0;
  for (int i = 0; i < n; i++) { ax += pa[2 * i]; ay += pa[2 * i + 1]; bx += pb[2 * i]; by += pb[2 * i + 1]; }
  ax /= n; ay /= n; bx /= n; by /= n;
  if (n == 1) { out[0] = 1; out[1] = 0; out[2] = (float)(bx - ax); out[3] = (float)(by - ay); return; }
  double a = 0, b = 0, den = 0;
  for (int i = 0; i < n; i++) {
    double xa = pa[2 * i] - ax, ya = pa[2 * i + 1] - ay, xb = pb[2 * i] - bx, yb = pb[2 * i + 1] - by;
    a += xa * xb + ya * yb; b += xa * yb - ya * xb; den += xa * xa + ya * ya;
  }
  double th = std::atan2(b, a), s = den > 1e-9 ? std::sqrt(a * a + b * b) / den : 1.0;
  double c = std::cos(th), sn = std::sin(th);
  out[0] = (float)s; out[1] = (float)th;
  out[2] = (float)(bx - s * (c * ax - sn * ay)); out[3] = (float)(by - s * (sn * ax + c * ay));
}
// Homography from 4 point pairs (row-major 3x3, h33 = 1).  false if degenerate.
inline bool homography4(const float* src, const float* dst, float* H) {
  double M[8][9];
  for (int i = 0; i < 4; i++) {
    double x = src[2 * i], y = src[2 * i + 1], u = dst[2 * i], v = dst[2 * i + 1];
    double r0[9] = {x, y, 1, 0, 0, 0, -u * x, -u * y, u}, r1[9] = {0, 0, 0, x, y, 1, -v * x, -v * y, v};
    std::memcpy(M[2 * i], r0, sizeof(r0)); std::memcpy(M[2 * i + 1], r1, sizeof(r1));
  }
  for (int c = 0; c < 8; c++) {
    int p = c;
    for (int r = c + 1; r < 8; r++) if (std::fabs(M[r][c]) > std::fabs(M[p][c])) p = r;
    if (std::fabs(M[p][c]) < 1e-10) return false;
    for (int k = 0; k < 9; k++) std::swap(M[c][k], M[p][k]);
    for (int r = 0; r < 8; r++) {
      if (r == c) continue;
      double f = M[r][c] / M[c][c];
      for (int k = c; k < 9; k++) M[r][k] -= f * M[c][k];
    }
  }
  for (int i = 0; i < 8; i++) H[i] = (float)(M[i][8] / M[i][i]);
  H[8] = 1.f;
  return true;
}

// =================================================================== roto (geodesic seed propagation, Rotobrush-style)
struct RotoOpts { float edge = 1.f, refineR = 3.f, eps = 1e-3f; };

inline void geodesicDist(std::vector<float>& D, const std::vector<uint8_t>& seed, const std::vector<float>& Pf,
                         const std::vector<float>& ec, int w, int h, float gamma) {
  const float INF = 1e30f;
  D.assign((size_t)w * h, INF);
  for (size_t i = 0; i < D.size(); i++) if (seed[i]) D[i] = 0;
  auto cost = [&](size_t p, size_t q) {
    float dc = (std::fabs(ec[p * 3] - ec[q * 3]) + std::fabs(ec[p * 3 + 1] - ec[q * 3 + 1]) + std::fabs(ec[p * 3 + 2] - ec[q * 3 + 2])) / 3.f;
    return 0.02f + gamma * (3.f * std::fabs(Pf[p] - Pf[q]) + 4.f * dc);
  };
  static const int fdx[4] = {-1, -1, 0, 1}, fdy[4] = {0, -1, -1, -1};
  for (int it = 0; it < 3; it++) {
    for (int y = 0; y < h; y++)
      for (int x = 0; x < w; x++) {
        size_t p = (size_t)y * w + x;
        for (int k = 0; k < 4; k++) {
          int xx = x + fdx[k], yy = y + fdy[k];
          if (xx < 0 || yy < 0 || xx >= w) continue;
          size_t q = (size_t)yy * w + xx;
          float v = D[q] + cost(p, q) * ((fdx[k] && fdy[k]) ? 1.414f : 1.f);
          if (v < D[p]) D[p] = v;
        }
      }
    for (int y = h - 1; y >= 0; y--)
      for (int x = w - 1; x >= 0; x--) {
        size_t p = (size_t)y * w + x;
        for (int k = 0; k < 4; k++) {
          int xx = x - fdx[k], yy = y - fdy[k];
          if (xx < 0 || yy >= h || yy < 0 || xx >= w) continue;
          size_t q = (size_t)yy * w + xx;
          float v = D[q] + cost(p, q) * ((fdx[k] && fdy[k]) ? 1.414f : 1.f);
          if (v < D[p]) D[p] = v;
        }
      }
  }
}
inline Buf rotoCoreImpl(const Buf& img, const std::vector<uint8_t>& fg, const std::vector<uint8_t>& bg, const RotoOpts& o) {
  int w = img.w, h = img.h;
  size_t n = (size_t)w * h;
  std::vector<float> ec(n * 3);
  std::vector<float> L(n);
  for (size_t i = 0; i < n; i++) {
    const float* p = &img.d[i * 4];
    float ia = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
    for (int k = 0; k < 3; k++) ec[i * 3 + k] = clamp01(enc(p[k] * ia));
    L[i] = (ec[i * 3] + ec[i * 3 + 1] + ec[i * 3 + 2]) / 3.f;
  }
  const int NB = 12;
  std::vector<float> hf(NB * NB * NB, 0.f), hb(NB * NB * NB, 0.f);
  auto bin = [&](size_t i) {
    int r = std::min(NB - 1, (int)(ec[i * 3] * NB)), g = std::min(NB - 1, (int)(ec[i * 3 + 1] * NB)), b = std::min(NB - 1, (int)(ec[i * 3 + 2] * NB));
    return (r * NB + g) * NB + b;
  };
  float nf = 1, nb = 1;
  for (size_t i = 0; i < n; i++) { if (fg[i]) { hf[bin(i)] += 1; nf++; } if (bg[i]) { hb[bin(i)] += 1; nb++; } }
  std::vector<float> Pf(n);
  for (size_t i = 0; i < n; i++) {
    int b = bin(i);
    float a = (hf[b] + 0.3f) / nf, c = (hb[b] + 0.3f) / nb;
    Pf[i] = a / (a + c);
  }
  std::vector<float> Df, Db;
  parallel_each(2, [&](int k) { if (k == 0) geodesicDist(Df, fg, Pf, ec, w, h, o.edge); else geodesicDist(Db, bg, Pf, ec, w, h, o.edge); });
  Buf out(w, h, 1);
  for (size_t i = 0; i < n; i++) {
    float a = Db[i] / std::max(1e-6f, Df[i] + Db[i]);
    a = smooth(0.35f, 0.65f, a);
    if (fg[i]) a = 1; else if (bg[i]) a = 0;
    out.d[i] = a;
  }
  int r = (int)o.refineR;
  if (r > 0) {
    auto g = guided(L, out.d, w, h, r, o.eps);
    for (size_t i = 0; i < n; i++) out.d[i] = clamp01(g[i]);
  }
  return out;
}
// Geodesic matting is O(pixels x passes).  It is solved at <= ~560 px on the long side, then the result is upsampled and
// edge-snapped to the full-resolution picture with an O(1) guided filter: 4-16x faster with matching edges.
inline Buf rotoCore(const Buf& img, const std::vector<uint8_t>& fg, const std::vector<uint8_t>& bg, const RotoOpts& o) {
  int w = img.w, h = img.h, f = 1;
  while (std::max(w, h) / f > 560 && f < 8) f *= 2;
  if (f == 1) return rotoCoreImpl(img, fg, bg, o);
  Buf small = img;
  for (int k = f; k > 1; k /= 2) small = down2(small);
  int lw = small.w, lh = small.h;
  std::vector<uint8_t> sf((size_t)lw * lh, 0), sb((size_t)lw * lh, 0);
  std::vector<int> cf((size_t)lw * lh, 0), cb((size_t)lw * lh, 0);
  for (int y = 0; y < h; y++)
    for (int x = 0; x < w; x++) {
      size_t i = (size_t)y * w + x, j = (size_t)std::min(lh - 1, y / f) * lw + std::min(lw - 1, x / f);
      cf[j] += fg[i]; cb[j] += bg[i];
    }
  for (size_t j = 0; j < sf.size(); j++) { sf[j] = cf[j] > 0 && cf[j] >= cb[j]; sb[j] = cb[j] > 0 && cb[j] > cf[j]; }
  RotoOpts lo = o; lo.refineR = std::max(1.f, o.refineR);
  Buf a = rotoCoreImpl(small, sf, sb, lo);
  Buf out(w, h, 1);
  out.d = resizePlane(a.d, lw, lh, w, h);
  for (size_t i = 0; i < out.d.size(); i++) { if (fg[i]) out.d[i] = 1.f; else if (bg[i]) out.d[i] = 0.f; }
  int r = std::min(24, std::max(2, (int)(o.refineR * f * 0.5f)));
  std::vector<float> L(img.n());
  parallel_for(h, [&](int y0, int y1) {
    for (size_t i = (size_t)y0 * w; i < (size_t)y1 * w; i++) {
      const float* p = &img.d[i * 4]; float ia = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
      L[i] = enc((p[0] + p[1] + p[2]) * ia / 3.f);
    }
  });
  auto g = guided(L, out.d, w, h, r, std::max(1e-5f, o.eps));
  for (size_t i = 0; i < g.size(); i++) { float v = clamp01(g[i]); out.d[i] = fg[i] ? 1.f : (bg[i] ? 0.f : v); }
  return out;
}
inline void paintDisk(std::vector<uint8_t>& m, int w, int h, float cx, float cy, float r) {
  int x0 = std::max(0, (int)(cx - r)), x1 = std::min(w - 1, (int)(cx + r)), y0 = std::max(0, (int)(cy - r)), y1 = std::min(h - 1, (int)(cy + r));
  for (int y = y0; y <= y1; y++) for (int x = x0; x <= x1; x++) if ((x - cx) * (x - cx) + (y - cy) * (y - cy) <= r * r) m[(size_t)y * w + x] = 1;
}
// strokes: x,y,radius triplets
inline Buf rotoSegment(const Buf& img, const float* fgS, int nf, const float* bgS, int nb, const RotoOpts& o) {
  std::vector<uint8_t> fg(img.n(), 0), bg(img.n(), 0);
  for (int i = 0; i < nf; i++) paintDisk(fg, img.w, img.h, fgS[3 * i], fgS[3 * i + 1], fgS[3 * i + 2]);
  for (int i = 0; i < nb; i++) paintDisk(bg, img.w, img.h, bgS[3 * i], bgS[3 * i + 1], bgS[3 * i + 2]);
  return rotoCore(img, fg, bg, o);
}
// Carry a matte from frame A to B: warp by block flow, derive fg/bg seeds from eroded / dilated matte, re-segment.
inline Buf rotoPropagate(const Buf& prev, const Buf& next, const Buf& prevAlpha, float band, const RotoOpts& o) {
  int w = next.w, h = next.h;
  Buf flow = blockFlow(next, prev);  // backward flow: for pixels of `next`, where they were in `prev`
  std::vector<float> warped(next.n());
  for (int y = 0; y < h; y++)
    for (int x = 0; x < w; x++) {
      const float* f = flow.px(x, y);
      int sx = std::min(std::max((int)std::lround(x + f[0]), 0), w - 1), sy = std::min(std::max((int)std::lround(y + f[1]), 0), h - 1);
      warped[(size_t)y * w + x] = prevAlpha.d[(size_t)sy * w + sx];
    }
  std::vector<float> m(next.n());
  for (size_t i = 0; i < m.size(); i++) m[i] = warped[i] > 0.5f ? 1.f : 0.f;
  int r = std::max(2, (int)band);
  auto bl = boxed(m, w, h, r);
  std::vector<uint8_t> fg(next.n()), bg(next.n());
  bool any = false;
  for (size_t i = 0; i < fg.size(); i++) { fg[i] = bl[i] > 0.999f; bg[i] = bl[i] < 0.001f; any |= fg[i]; }
  if (!any) { Buf out(w, h, 1); out.d = warped; return out; }
  return rotoCore(next, fg, bg, o);
}


// Click-to-select an object to remove: seeds = click disk (object) vs screen-coloured pixels and the kept subject (background).
inline Buf objectSelect(const Buf& img, float cx, float cy, float rad, const Buf* keep) {
  int w = img.w, h = img.h; size_t n = img.n();
  std::vector<uint8_t> fg(n, 0), bg(n, 0);
  paintDisk(fg, w, h, cx, cy, rad);
  double dg = 0, db = 0;
  std::vector<float> dgv(n), dbv(n);
  for (size_t i = 0; i < n; i++) {
    const float* p = &img.d[i * 4]; float ia = p[3] > 1e-5f ? 1.f / p[3] : 0.f;
    float r = p[0] * ia, g = p[1] * ia, b = p[2] * ia;
    dgv[i] = g - std::max(r, b); dbv[i] = b - std::max(r, g);
    dg += std::max(0.f, dgv[i]); db += std::max(0.f, dbv[i]);
  }
  const std::vector<float>& dm = dg >= db ? dgv : dbv;
  for (size_t i = 0; i < n; i++) if (dm[i] > 0.15f && !fg[i]) bg[i] = 1;
  if (keep) for (size_t i = 0; i < n; i++) if (keep->d[i] > 0.5f && !fg[i]) bg[i] = 1;
  RotoOpts o; o.edge = 1.5f; o.refineR = 2.f;
  return rotoCore(img, fg, bg, o);
}

}  // namespace an
