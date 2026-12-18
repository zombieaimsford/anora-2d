// Host-side sanity tests for the engine (g++ -O2 -std=c++17 -Ivendor -I. tests/host_test.cpp exr_impl.cpp vendor/miniz.c)
#include <cstdio>
#include <cstdlib>
#include "../vision.h"
#include "../exr_io.h"
#include "../lut.h"
using namespace an;
static int fails = 0;
#define CHECK(c, msg) do { if (!(c)) { printf("FAIL: %s\n", msg); fails++; } else printf("ok:   %s\n", msg); } while (0)

static Buf makeScene(int w, int h, int ox = 0, int oy = 0) {
  Buf b(w, h, 4);
  for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
    float* p = b.px(x, y);
    float dx = x - (w / 2 + ox), dy = y - (h / 2 + oy);
    bool in = dx * dx + dy * dy < (h / 4.f) * (h / 4.f);
    float tex = 0.5f + 0.4f * std::sin((x - ox) * 0.35f) * std::cos((y - oy) * 0.3f);
    float r = in ? dec(0.8f * tex + 0.1f) : 0.02f, g = in ? dec(0.6f * tex + 0.15f) : 0.65f, bl = in ? dec(0.5f * tex + 0.1f) : 0.05f;
    p[0] = r; p[1] = g; p[2] = bl; p[3] = 1;
  }
  return b;
}
int main() {
  g_threads = 2;
  // gaussian keeps energy
  { Buf b(64, 64, 4); for (size_t i = 0; i < b.d.size(); i++) b.d[i] = (i / 4 % 64 < 32) ? 1.f : 0.f;
    double s0 = 0; for (float v : b.d) s0 += v; gaussian(b.d.data(), 64, 64, 4, 5.f); double s1 = 0; for (float v : b.d) s1 += v;
    CHECK(std::fabs(s0 - s1) / s0 < 0.02, "gaussian preserves energy"); }
  // every blur kernel keeps average brightness and does not produce NaNs
  { for (int k = 1; k <= 6; k++) { Buf b = makeScene(96, 72); double s0 = 0; for (float v : b.d) s0 += v;
      uniformBokeh(b, 6.f, k); double s1 = 0; bool ok = true; for (float v : b.d) { s1 += v; if (!(v == v)) ok = false; }
      char m[64]; snprintf(m, 64, "bokeh kind %d stable and energy-preserving", k); CHECK(ok && std::fabs(s0 - s1) / s0 < 0.08, m); }
    Buf b = makeScene(96, 72); Buf c = b; uniformBokeh(b, 6.f, 3); uniformBokeh(c, 6.f, 6); double d = 0; for (size_t i = 0; i < b.d.size(); i++) d += std::fabs(b.d[i] - c.d[i]);
    CHECK(d > 1.0, "hexagon and square kernels differ"); }
  // keyer: green screen + disc
  { Buf b = makeScene(160, 120); keyer(b, nullptr, std::vector<float>{0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0}.data());
    float c = b.px(80, 60)[3], o = b.px(3, 3)[3];
    printf("      alpha centre=%.3f corner=%.3f\n", c, o);
    CHECK(c > 0.95f && o < 0.05f, "keyer: disc opaque, screen transparent");
    float spill = b.px(80, 60)[1] - std::max(b.px(80, 60)[0], b.px(80, 60)[2]);
    CHECK(spill < 0.2f, "keyer: no green spill in subject"); }
  // keyer: tinted glass (alpha 0.4 over green) is kept as translucent, soft screen shadow is not keyed
  { int W = 200, H = 140; Buf b(W, H, 4); std::vector<float> P = {0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0};
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { float* p = b.px(x, y);
      float lm = 1.f + 0.1f * (x - W / 2.f) / W, sd = (x - 40.f) * (x - 40.f) + (y - 100.f) * (y - 100.f), sh = 1.f - 0.25f * std::exp(-sd / (2 * 30.f * 30.f));
      float ex = (x - 130.f) / 40.f, ey = (y - 70.f) / 30.f; float ga = (ex * ex + ey * ey < 1.f) ? 0.4f : 0.f;
      float Bc[3] = {0.02f * lm * sh, 0.65f * lm * sh, 0.05f * lm * sh}, G[3] = {0.02f, 0.045f, 0.08f};
      for (int k = 0; k < 3; k++) p[k] = ga * G[k] + (1 - ga) * Bc[k]; p[3] = 1; }
    keyer(b, nullptr, P.data());
    float ag = b.px(130, 70)[3], as = b.px(40, 100)[3];
    printf("      glass alpha=%.3f (true 0.40)  shadow alpha=%.3f (true 0)\n", ag, as);
    CHECK(ag > 0.25f && ag < 0.55f, "keyer: glass keyed as translucent");
    CHECK(as < 0.08f, "keyer: smooth screen shadow not keyed"); }
  // keyer: thin dark strand over green screen survives (hair)
  { int W = 160, H = 100; Buf b(W, H, 4); std::vector<float> P = {0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0};
    for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) { float* p = b.px(x, y); bool in = (x - 80) * (x - 80) + (y - 90) * (y - 90) < 30 * 30;
      float cov = (std::fabs(x - 60.f - (90 - y) * 0.15f) < 0.9f && y < 60 && y > 20) ? 0.55f : 0.f;   // ~1px dark strand, 55% coverage
      float F[3] = {0.05f, 0.03f, 0.02f}, Bc[3] = {0.02f, 0.65f, 0.05f};
      for (int k = 0; k < 3; k++) p[k] = in ? dec(0.45f) : cov * F[k] + (1 - cov) * Bc[k]; p[3] = 1; }
    keyer(b, nullptr, P.data());
    double m = 0; int c = 0; for (int y = 25; y < 55; y++) for (int x = 0; x < W; x++) if (std::fabs(x - 60.f - (90 - y) * 0.15f) < 0.9f) { m += b.px(x, y)[3]; c++; }
    m /= std::max(1, c); printf("      strand mean alpha=%.3f (true 0.55)\n", m);
    CHECK(m > 0.3 && m < 0.8, "keyer: thin strand keyed with partial alpha"); }
  // keyer: plain grey backdrop is detected automatically (auto subject)
  { Buf b(160, 120, 4); std::vector<float> P = {0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0};
    for (int y = 0; y < 120; y++) for (int x = 0; x < 160; x++) { float* p = b.px(x, y); bool in = (x - 80) * (x - 80) + (y - 60) * (y - 60) < 30 * 30;
      p[0] = in ? 0.6f : 0.25f; p[1] = in ? 0.15f : 0.25f; p[2] = in ? 0.1f : 0.25f; p[3] = 1; }
    keyer(b, nullptr, P.data());
    printf("      grey backdrop alpha centre=%.3f corner=%.3f\n", b.px(80, 60)[3], b.px(3, 3)[3]);
    CHECK(b.px(80, 60)[3] > 0.95f && b.px(3, 3)[3] < 0.05f, "keyer: plain backdrop auto-detected, subject isolated"); }
  // keyer: stray tracking dot on the screen is removed by auto subject clean-up
  { Buf b = makeScene(160, 120); for (int y = 8; y < 12; y++) for (int x = 8; x < 12; x++) { float* p = b.px(x, y); p[0] = 0.7f; p[1] = 0.7f; p[2] = 0.7f; }
    keyer(b, nullptr, std::vector<float>{0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0}.data());
    CHECK(b.px(9, 9)[3] < 0.05f && b.px(80, 60)[3] > 0.95f, "keyer: tracking dot removed, subject kept"); }
  // eyedropper: custom screen colour gives the same key
  { Buf b = makeScene(160, 120); std::vector<float> P = {0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 1, 0.02f, 0.65f, 0.05f};
    keyer(b, nullptr, P.data()); CHECK(b.px(80, 60)[3] > 0.95f && b.px(3, 3)[3] < 0.05f, "keyer with picked screen colour"); }
  // temporal prior pulls noisy alpha toward previous
  { Buf b = makeScene(160, 120); std::vector<float> P = {0, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 2, 0, 0, 0, 0, 0};
    std::vector<float> prior(b.n(), 1.f); keyer(b, nullptr, P.data(), &prior, 0.8f); CHECK(b.px(80, 60)[3] > 0.95f, "keyer temporal path runs"); }
  // object select: blob on screen
  { Buf b = makeScene(160, 120); for (int y = 10; y < 30; y++) for (int x = 10; x < 30; x++) { float* p = b.px(x, y); p[0] = 0.5f; p[1] = 0.5f; p[2] = 0.5f; }
    Buf m = objectSelect(b, 20, 20, 4, nullptr); CHECK(m.px(20, 20)[0] > 0.8f && m.px(100, 100)[0] < 0.2f, "click-select object on screen"); }
  // LUT export + apply round trip (identity grade -> identity cube)
  { std::vector<float> P(16 + 1024, 0.f); P[3]=1; P[4]=1; P[8]=P[9]=P[10]=1; P[11]=P[12]=P[13]=1; P[14]=1; for (int k=0;k<4;k++) for (int i=0;i<256;i++) P[16+k*256+i]=i/255.f;
    bool ok = exportCube(P.data(), 17, "/tmp/an_id.cube"); auto L = getLut("/tmp/an_id.cube"); Buf b = makeScene(32, 32); Buf c = b; if (L) applyLut(c, *L, 1.f);
    double e = 0; for (size_t i = 0; i < b.d.size(); i++) e = std::max(e, (double)std::fabs(b.d[i] - c.d[i]));
    printf("      cube identity max err %.5f\n", e); CHECK(ok && L && e < 0.02, ".cube export/import identity"); }
  // tracker: shifted scene
  { Buf a = makeScene(160, 120), b = makeScene(160, 120, 3, 2);
    auto pa = buildPyr(a, 3), pb = buildPyr(b, 3); float out[3];
    bool ok = lkTrack(pa, pb, 80.f, 60.f, 80.f, 60.f, 9, 25, out);
    printf("      track -> (%.2f, %.2f) err %.4f\n", out[0], out[1], out[2]);
    CHECK(ok && std::fabs(out[0] - 83.f) < 0.6f && std::fabs(out[1] - 62.f) < 0.6f, "LK tracker recovers (3,2) shift"); }
  // block flow
  { Buf a = makeScene(160, 120), b = makeScene(160, 120, 4, 0); Buf f = blockFlow(a, b);
    printf("      flow centre = (%.2f, %.2f)\n", f.px(80, 60)[0], f.px(80, 60)[1]);
    CHECK(f.px(80, 60)[0] > 2.0f, "block flow sees rightward motion"); }
  // similarity + homography
  { float pa[8] = {0, 0, 10, 0, 10, 10, 0, 10}, pb[8], o[4]; float s = 2, th = 0.5f;
    for (int i = 0; i < 4; i++) { pb[2*i] = s*(std::cos(th)*pa[2*i]-std::sin(th)*pa[2*i+1])+5; pb[2*i+1] = s*(std::sin(th)*pa[2*i]+std::cos(th)*pa[2*i+1])-3; }
    similarity(pa, pb, 4, o);
    CHECK(std::fabs(o[0]-2)<1e-3 && std::fabs(o[1]-0.5f)<1e-3 && std::fabs(o[2]-5)<1e-2 && std::fabs(o[3]+3)<1e-2, "similarity solve");
    float H[9]; bool ok = homography4(pa, pb, H); float x = 5, y = 5, wq = H[6]*x+H[7]*y+H[8];
    float u = (H[0]*x+H[1]*y+H[2])/wq, v = (H[3]*x+H[4]*y+H[5])/wq;
    float eu = s*(std::cos(th)*5-std::sin(th)*5)+5, ev = s*(std::sin(th)*5+std::cos(th)*5)-3;
    CHECK(ok && std::fabs(u-eu)<1e-2 && std::fabs(v-ev)<1e-2, "homography maps centre correctly"); }
  // blend identity + translate
  { Buf d(32, 32, 4), s(32, 32, 4); for (size_t i = 0; i < s.d.size(); i++) s.d[i] = (i % 4 == 3) ? 1.f : 0.5f;
    float id[9] = {1,0,0, 0,1,0, 0,0,1}; blendLayer(d, s, id, 1.f, 0, nullptr);
    CHECK(std::fabs(d.px(10,10)[0]-0.5f)<1e-4, "blend identity");
    Buf d2(32, 32, 4); float tr[9] = {1,0,-8, 0,1,0, 0,0,1}; blendLayer(d2, s, tr, 1.f, 0, nullptr);
    CHECK(d2.px(4,10)[3]<0.01f && d2.px(20,10)[3]>0.99f, "blend translate leaves empty area"); }
  // colour grade identity
  { Buf b = makeScene(32, 32); Buf c = b; std::vector<float> P(16 + 1024, 0.f);
    P[3]=1; P[4]=1; P[8]=P[9]=P[10]=1; P[11]=P[12]=P[13]=1; P[14]=1;
    for (int k=0;k<4;k++) for (int i=0;i<256;i++) P[16+k*256+i]=i/255.f;
    colorGrade(c, P.data()); double e=0; for (size_t i=0;i<b.d.size();i++) e=std::max(e,(double)std::fabs(b.d[i]-c.d[i]));
    printf("      grade identity max err %.5f\n", e); CHECK(e < 0.01, "colour grade identity"); }
  // depth + lens blur run
  { Buf b = makeScene(160, 120); float dp[5] = {1, 1, 0.5f, 0, 4}; Buf d = depthFromImage(b, dp);
    CHECK(d.c == 1 && d.d.size() == b.n(), "depth map generated");
    float lp[9] = {0.2f, 0.05f, 0.3f, 8, 6, 0, 0.5f, 24, 0}; Buf o = lensBlur(b, d, lp);
    float dg[4] = {0.2f, 0.05f, 0.3f, 6}; Buf o2 = depthGaussian(b, d, dg);
    CHECK(o.d.size() == b.d.size() && o2.d.size() == b.d.size(), "lens blur + depth gaussian run"); }
  // lens distortion identity
  { Buf b = makeScene(64, 64); float P[10] = {0,0,0,0,0,0.5f,0.5f,1,0,0}; Buf o = lensDistort(b, P);
    CHECK(std::fabs(o.px(30,30)[1]-b.px(30,30)[1])<1e-3, "lens distortion identity"); }
  // roto
  { Buf b = makeScene(96, 72); float fgS[3] = {48, 36, 6}; float bgS[6] = {5, 5, 5, 90, 66, 5};
    Buf a = rotoSegment(b, fgS, 1, bgS, 2, RotoOpts());
    printf("      roto centre=%.2f corner=%.2f\n", a.px(48,36)[0], a.px(4,4)[0]);
    CHECK(a.px(48,36)[0] > 0.9f && a.px(4,4)[0] < 0.1f, "roto segmentation"); }
  // mask polygon
  { Buf m(40, 40, 1); float sq[8] = {10,10, 30,10, 30,30, 10,30}; rasterPoly(m, sq, 4, 0, false, 0);
    CHECK(m.d[20*40+20] > 0.99f && m.d[2*40+2] < 0.01f, "polygon mask"); }
  // EXR round trip
  { Buf b = makeScene(40, 30); b.px(5,5)[0] = 7.5f; std::string err;
    bool s = exrSave(b, "/tmp/an_test.exr", false, err);
    std::vector<std::string> names; int w=0,h=0; bool c = exrChannels("/tmp/an_test.exr", names, w, h, err);
    std::string m[4] = {"R","G","B","A"}; Buf l; bool ld = exrLoad("/tmp/an_test.exr", m, l, err);
    printf("      exr: save=%d chans=%zu load=%d %s\n", s, names.size(), ld, err.c_str());
    CHECK(s && c && ld && w == 40 && std::fabs(l.px(5,5)[0] - 7.5f) < 1e-4, "EXR float round trip (HDR value kept)"); }
  // scopes
  { Buf b = makeScene(64, 64); std::vector<uint32_t> o(128*64); for (int k=0;k<4;k++) scope(b, k, o.data(), 128, 64); CHECK(true, "scopes run"); }
  printf(fails ? "\n%d FAILED\n" : "\nALL PASSED\n", fails);
  return fails;
}
