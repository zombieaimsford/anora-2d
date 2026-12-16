// 3D LUT (.cube) import / apply / export.
#pragma once
#include <cstdio>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include "engine.h"
namespace an {
struct Lut3 { int n = 0; float lo[3] = {0, 0, 0}, hi[3] = {1, 1, 1}; std::vector<float> d; };

inline bool parseCube(const char* path, Lut3& L) {
  FILE* f = fopen(path, "r"); if (!f) return false;
  char line[512]; size_t idx = 0; bool ok = true;
  while (fgets(line, sizeof(line), f)) {
    if (line[0] == '#' || line[0] == '\n' || line[0] == '\r') continue;
    if (!strncmp(line, "TITLE", 5)) continue;
    if (!strncmp(line, "LUT_1D_SIZE", 11)) { ok = false; break; }
    if (!strncmp(line, "LUT_3D_SIZE", 11)) { L.n = atoi(line + 11); if (L.n < 2 || L.n > 129) { ok = false; break; } L.d.assign((size_t)L.n * L.n * L.n * 3, 0.f); continue; }
    if (!strncmp(line, "DOMAIN_MIN", 10)) { sscanf(line + 10, "%f %f %f", &L.lo[0], &L.lo[1], &L.lo[2]); continue; }
    if (!strncmp(line, "DOMAIN_MAX", 10)) { sscanf(line + 10, "%f %f %f", &L.hi[0], &L.hi[1], &L.hi[2]); continue; }
    float a, b, c;
    if (L.n > 0 && sscanf(line, "%f %f %f", &a, &b, &c) == 3 && idx + 2 < L.d.size()) { L.d[idx++] = a; L.d[idx++] = b; L.d[idx++] = c; }
  }
  fclose(f);
  return ok && L.n > 0 && idx == L.d.size();
}
inline std::shared_ptr<Lut3> getLut(const std::string& path) {
  static std::mutex m; static std::map<std::string, std::shared_ptr<Lut3>> cache;
  std::lock_guard<std::mutex> g(m);
  auto it = cache.find(path); if (it != cache.end()) return it->second;
  auto L = std::make_shared<Lut3>();
  if (!parseCube(path.c_str(), *L)) return nullptr;
  cache[path] = L; return L;
}
inline void applyLut(Buf& b, const Lut3& L, float amount) {
  int n = L.n;
  parallel_for(b.h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) for (int x = 0; x < b.w; x++) {
      float* p = b.px(x, y); float a = p[3]; if (a <= 1e-6f) continue;
      float ia = 1.f / a, c[3], fi[3]; int i0[3], i1[3];
      for (int k = 0; k < 3; k++) {
        c[k] = clamp01(enc(p[k] * ia));
        float t = (c[k] - L.lo[k]) / std::max(1e-6f, L.hi[k] - L.lo[k]); t = clamp01(t) * (n - 1);
        i0[k] = std::min((int)t, n - 2); i1[k] = i0[k] + 1; fi[k] = t - i0[k];
      }
      float o[3] = {0, 0, 0};
      for (int cb = 0; cb < 2; cb++) for (int cg = 0; cg < 2; cg++) for (int cr = 0; cr < 2; cr++) {
        float w = (cr ? fi[0] : 1 - fi[0]) * (cg ? fi[1] : 1 - fi[1]) * (cb ? fi[2] : 1 - fi[2]);
        const float* s = &L.d[(((size_t)(cb ? i1[2] : i0[2]) * n + (cg ? i1[1] : i0[1])) * n + (cr ? i1[0] : i0[0])) * 3];
        for (int k = 0; k < 3; k++) o[k] += s[k] * w;
      }
      for (int k = 0; k < 3; k++) { float g = dec(o[k]); float orig = p[k] * ia; p[k] = (orig + (g - orig) * amount) * a; }
    }
  });
}
// Bakes a colour-grade parameter block (see colorGrade) into an N^3 .cube file (display-referred input/output).
inline bool exportCube(const float* P, int N, const char* path) {
  Buf b(N, N * N, 4);
  for (int bi = 0; bi < N; bi++) for (int gi = 0; gi < N; gi++) for (int ri = 0; ri < N; ri++) {
    float* p = b.px(ri, bi * N + gi);
    p[0] = dec((float)ri / (N - 1)); p[1] = dec((float)gi / (N - 1)); p[2] = dec((float)bi / (N - 1)); p[3] = 1.f;
  }
  colorGrade(b, P);
  FILE* f = fopen(path, "w"); if (!f) return false;
  fprintf(f, "TITLE \"Anora 2D grade\"\nLUT_3D_SIZE %d\nDOMAIN_MIN 0 0 0\nDOMAIN_MAX 1 1 1\n", N);
  for (int bi = 0; bi < N; bi++) for (int gi = 0; gi < N; gi++) for (int ri = 0; ri < N; ri++) {
    const float* p = b.px(ri, bi * N + gi);
    fprintf(f, "%.6f %.6f %.6f\n", clamp01(enc(p[0])), clamp01(enc(p[1])), clamp01(enc(p[2])));
  }
  fclose(f); return true;
}
}  // namespace an
