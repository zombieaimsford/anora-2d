#include <jni.h>
#include <android/bitmap.h>
#include <chrono>
#include <string>
#include "vision.h"
#include "exr_io.h"
#include "lut.h"

using namespace an;
#define FN(ret, name) extern "C" JNIEXPORT ret JNICALL Java_app_anora2d_Native_##name
static inline Buf* B(jlong h) { return reinterpret_cast<Buf*>(h); }
static inline jlong H(Buf* b) { return reinterpret_cast<jlong>(b); }

struct FA { JNIEnv* e; jfloatArray a; float* p; int n;
  FA(JNIEnv* e_, jfloatArray a_) : e(e_), a(a_), p(nullptr), n(0) { if (a) { n = e->GetArrayLength(a); p = e->GetFloatArrayElements(a, nullptr); } }
  ~FA() { if (p) e->ReleaseFloatArrayElements(a, p, JNI_ABORT); } };
static jfloatArray mkArr(JNIEnv* e, const std::vector<float>& v) {
  jfloatArray r = e->NewFloatArray((jsize)v.size());
  if (!v.empty()) e->SetFloatArrayRegion(r, 0, (jsize)v.size(), v.data());
  return r;
}
static std::string str(JNIEnv* e, jstring s) { const char* c = e->GetStringUTFChars(s, nullptr); std::string r = c; e->ReleaseStringUTFChars(s, c); return r; }
static std::string g_err;

FN(void, nSetThreads)(JNIEnv*, jclass, jint n) { g_threads = std::max(1, std::min(8, (int)n)); (void)pool(); }
FN(jlong, nCreate)(JNIEnv*, jclass, jint w, jint h, jint c) { return H(new Buf(w, h, c)); }
FN(void, nFree)(JNIEnv*, jclass, jlong h) { delete B(h); }
FN(jlong, nClone)(JNIEnv*, jclass, jlong h) { return H(new Buf(*B(h))); }
FN(jint, nWidth)(JNIEnv*, jclass, jlong h) { return B(h)->w; }
FN(jint, nHeight)(JNIEnv*, jclass, jlong h) { return B(h)->h; }
FN(void, nFill)(JNIEnv*, jclass, jlong h, jfloat r, jfloat g, jfloat b, jfloat a) {
  Buf* x = B(h); for (size_t i = 0; i < x->n(); i++) { float* p = &x->d[i * x->c]; if (x->c == 4) { p[0] = r * a; p[1] = g * a; p[2] = b * a; p[3] = a; } else p[0] = r; }
}
FN(jlong, nDown2)(JNIEnv*, jclass, jlong h) { return H(new Buf(down2(*B(h)))); }

// Android ARGB_8888 bitmaps are premultiplied sRGB.
FN(jboolean, nFromBitmap)(JNIEnv* e, jclass, jlong h, jobject bmp) {
  AndroidBitmapInfo info; void* px;
  if (AndroidBitmap_getInfo(e, bmp, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
  Buf* b = B(h);
  if ((int)info.width != b->w || (int)info.height != b->h) return JNI_FALSE;
  if (AndroidBitmap_lockPixels(e, bmp, &px) < 0) return JNI_FALSE;
  static float lut8[256]; static bool init = false;
  if (!init) { for (int i = 0; i < 256; i++) lut8[i] = dec(i / 255.f); init = true; }
  parallel_for(b->h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      const uint8_t* row = (const uint8_t*)px + (size_t)y * info.stride;
      for (int x = 0; x < b->w; x++) {
        const uint8_t* s = row + x * 4; float* d = b->px(x, y);
        float a = s[3] / 255.f;
        if (s[3] == 255) { d[0] = lut8[s[0]]; d[1] = lut8[s[1]]; d[2] = lut8[s[2]]; d[3] = 1.f; }
        else if (s[3] == 0) { d[0] = d[1] = d[2] = d[3] = 0; }
        else { float ia = 255.f / s[3]; for (int k = 0; k < 3; k++) d[k] = dec(std::min(1.f, s[k] * ia / 255.f)) * a; d[3] = a; }
      }
    }
  });
  AndroidBitmap_unlockPixels(e, bmp);
  return JNI_TRUE;
}
FN(jboolean, nToBitmap)(JNIEnv* e, jclass, jlong h, jobject bmp, jfloat exposure) {
  AndroidBitmapInfo info; void* px;
  if (AndroidBitmap_getInfo(e, bmp, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return JNI_FALSE;
  Buf* b = B(h);
  if ((int)info.width != b->w || (int)info.height != b->h) return JNI_FALSE;
  if (AndroidBitmap_lockPixels(e, bmp, &px) < 0) return JNI_FALSE;
  float ev = std::exp2(exposure);
  parallel_for(b->h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      uint8_t* row = (uint8_t*)px + (size_t)y * info.stride;
      for (int x = 0; x < b->w; x++) {
        const float* s = b->px(x, y); uint8_t* d = row + x * 4;
        float a = clamp01(s[3]);
        if (a <= 1e-6f) { d[0] = d[1] = d[2] = d[3] = 0; continue; }
        float ia = ev / s[3];
        for (int k = 0; k < 3; k++) d[k] = (uint8_t)(clamp01(enc(s[k] * ia)) * a * 255.f + 0.5f);
        d[3] = (uint8_t)(a * 255.f + 0.5f);
      }
    }
  });
  AndroidBitmap_unlockPixels(e, bmp);
  return JNI_TRUE;
}
// RGBA -> planar/semi-planar YUV 4:2:0 (BT.709 limited range) straight into MediaCodec image planes.
FN(void, nToYuv)(JNIEnv* e, jclass, jlong h, jobject yb, jint ys, jobject ub, jint us, jint up, jobject vb, jint vs, jint vp) {
  Buf* b = B(h);
  uint8_t* Y = (uint8_t*)e->GetDirectBufferAddress(yb); uint8_t* U = (uint8_t*)e->GetDirectBufferAddress(ub); uint8_t* V = (uint8_t*)e->GetDirectBufferAddress(vb);
  parallel_for(b->h / 2, [&](int y0, int y1) {
    for (int cy = y0; cy < y1; cy++)
      for (int cx = 0; cx < b->w / 2; cx++) {
        float su = 0, sv = 0;
        for (int j = 0; j < 2; j++) for (int i = 0; i < 2; i++) {
          int x = cx * 2 + i, y = cy * 2 + j; const float* p = b->px(x, y);
          float r = clamp01(enc(p[0])), g = clamp01(enc(p[1])), bl = clamp01(enc(p[2]));
          float yy = 0.2126f * r + 0.7152f * g + 0.0722f * bl;
          Y[(size_t)y * ys + x] = (uint8_t)(16.f + 219.f * yy + 0.5f);
          su += (bl - yy) / 1.8556f; sv += (r - yy) / 1.5748f;
        }
        U[(size_t)cy * us + cx * up] = (uint8_t)(128.f + 224.f * su * 0.25f + 0.5f);
        V[(size_t)cy * vs + cx * vp] = (uint8_t)(128.f + 224.f * sv * 0.25f + 0.5f);
      }
  });
}

// ---- EXR / render passes
FN(jobjectArray, nExrChannels)(JNIEnv* e, jclass, jstring path) {
  std::vector<std::string> n; int w, h; g_err.clear();
  bool ok = exrChannels(str(e, path).c_str(), n, w, h, g_err);
  jclass sc = e->FindClass("java/lang/String");
  jobjectArray r = e->NewObjectArray(ok ? (jsize)n.size() + 2 : 0, sc, nullptr);
  if (ok) { e->SetObjectArrayElement(r, 0, e->NewStringUTF(std::to_string(w).c_str())); e->SetObjectArrayElement(r, 1, e->NewStringUTF(std::to_string(h).c_str()));
    for (size_t i = 0; i < n.size(); i++) e->SetObjectArrayElement(r, (jsize)i + 2, e->NewStringUTF(n[i].c_str())); }
  return r;
}
FN(jlong, nLoadExr)(JNIEnv* e, jclass, jstring path, jstring r, jstring g, jstring b, jstring a) {
  std::string names[4] = {str(e, r), str(e, g), str(e, b), str(e, a)};
  Buf* out = new Buf(); g_err.clear();
  if (!exrLoad(str(e, path).c_str(), names, *out, g_err)) { delete out; return 0; }
  return H(out);
}
FN(jboolean, nSaveExr)(JNIEnv* e, jclass, jlong h, jstring path, jboolean half) { g_err.clear(); return exrSave(*B(h), str(e, path).c_str(), half, g_err); }
FN(jstring, nLastError)(JNIEnv* e, jclass) { return e->NewStringUTF(g_err.c_str()); }

// ---- compositing primitives
FN(void, nBlend)(JNIEnv* e, jclass, jlong dst, jlong src, jfloatArray inv, jfloat opacity, jint mode, jlong mask) {
  FA m(e, inv); blendLayer(*B(dst), *B(src), m.p, opacity, mode, mask ? B(mask) : nullptr);
}
FN(void, nMaskPoly)(JNIEnv* e, jclass, jlong mask, jfloatArray pts, jfloat feather, jboolean invert, jint mode) {
  FA p(e, pts); rasterPoly(*B(mask), p.p, p.n / 2, feather, invert, mode);
}
FN(void, nMultiplyAlpha)(JNIEnv*, jclass, jlong img, jlong matte, jboolean invert) {  // matte: 1 channel, same size
  Buf* b = B(img); Buf* m = B(matte);
  if (m->w != b->w || m->h != b->h) return;
  for (size_t i = 0; i < b->n(); i++) { float a = m->d[i * m->c]; if (invert) a = 1 - a; for (int k = 0; k < 4; k++) b->d[i * 4 + k] *= a; }
}
FN(jlong, nResizeMatte)(JNIEnv*, jclass, jlong h, jint w, jint hh) {
  Buf* s = B(h); Buf* o = new Buf(w, hh, 1); o->d = resizePlane(s->d, s->w, s->h, w, hh); return H(o);
}
FN(jlong, nChannel)(JNIEnv*, jclass, jlong h, jint ch) {  // extract one channel as a 1-ch buffer
  Buf* s = B(h); Buf* o = new Buf(s->w, s->h, 1); for (size_t i = 0; i < s->n(); i++) o->d[i] = s->d[i * s->c + ch]; return H(o);
}
FN(void, nNormalize)(JNIEnv*, jclass, jlong h, jboolean invert) {  // percentile stretch (for Z passes)
  Buf* b = B(h); normalizePct(b->d, 0.01f, 0.99f); if (invert) for (auto& v : b->d) v = 1 - v;
}
FN(jboolean, nMatteToBitmap)(JNIEnv* e, jclass, jlong h, jobject bmp) {  // 1-ch matte -> grey RGBA bytes (no transfer curve)
  AndroidBitmapInfo info; void* px; Buf* b = B(h);
  if (AndroidBitmap_getInfo(e, bmp, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || (int)info.width != b->w || (int)info.height != b->h) return JNI_FALSE;
  if (AndroidBitmap_lockPixels(e, bmp, &px) < 0) return JNI_FALSE;
  for (int y = 0; y < b->h; y++) { uint8_t* row = (uint8_t*)px + (size_t)y * info.stride;
    for (int x = 0; x < b->w; x++) { uint8_t v = (uint8_t)(clamp01(b->d[(size_t)y * b->w + x]) * 255.f + 0.5f); row[x * 4] = row[x * 4 + 1] = row[x * 4 + 2] = v; row[x * 4 + 3] = 255; } }
  AndroidBitmap_unlockPixels(e, bmp); return JNI_TRUE;
}
FN(jlong, nMatteFromBitmap)(JNIEnv* e, jclass, jobject bmp) {
  AndroidBitmapInfo info; void* px;
  if (AndroidBitmap_getInfo(e, bmp, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) return 0;
  if (AndroidBitmap_lockPixels(e, bmp, &px) < 0) return 0;
  Buf* b = new Buf(info.width, info.height, 1);
  for (int y = 0; y < b->h; y++) { const uint8_t* row = (const uint8_t*)px + (size_t)y * info.stride; for (int x = 0; x < b->w; x++) b->d[(size_t)y * b->w + x] = row[x * 4] / 255.f; }
  AndroidBitmap_unlockPixels(e, bmp); return H(b);
}

// ---- effects.  id: 1 key 2 gaussian 3 lens blur 4 depth gaussian 5 grade 6 distort 7 directional 8 vector blur
FN(void, nEffect)(JNIEnv* e, jclass, jlong h, jint id, jfloatArray params, jlong aux) {
  FA p(e, params); Buf* b = B(h);
  switch (id) {
    case 1: { float P[16] = {0}; std::memcpy(P, p.p, sizeof(float) * std::min(p.n, 16)); keyer(*b, aux ? B(aux) : nullptr, P); break; }
    case 2: { int k = p.n > 1 ? (int)p.p[1] : 0;
      if (k <= 0) gaussian(b->d.data(), b->w, b->h, 4, p.p[0]);
      else if (k == 1) boxBlur(b->d.data(), b->w, b->h, 4, (int)std::lround(p.p[0]));
      else uniformBokeh(*b, p.p[0], k);
      break; }
    case 3: if (aux) { Buf o = lensBlur(*b, *B(aux), p.p); b->d.swap(o.d); } break;
    case 4: if (aux) { Buf o = depthGaussian(*b, *B(aux), p.p); b->d.swap(o.d); } break;
    case 5: colorGrade(*b, p.p); break;
    case 6: { Buf o = lensDistort(*b, p.p); b->d.swap(o.d); } break;
    case 7: directionalBlur(*b, p.p); break;
    case 8: if (aux) { Buf f = blockFlow(*b, *B(aux)); vectorBlur(*b, f, p.p); } break;
  }
}
FN(jlong, nDepthGen)(JNIEnv* e, jclass, jlong h, jfloatArray params) { FA p(e, params); return H(new Buf(depthFromImage(*B(h), p.p))); }
FN(jlong, nGrayView)(JNIEnv*, jclass, jlong depth) {  // depth (1ch) -> displayable RGBA
  Buf* d = B(depth); Buf* o = new Buf(d->w, d->h, 4);
  for (size_t i = 0; i < d->n(); i++) { float v = clamp01(d->d[i]); o->d[i * 4] = o->d[i * 4 + 1] = o->d[i * 4 + 2] = v; o->d[i * 4 + 3] = 1; }
  return H(o);
}

// ---- tracking / roto / scopes
// pts: x,y pairs in A; guess: x,y pairs (or null) in B.  returns x,y,err,ok per point.
FN(jfloatArray, nTrack)(JNIEnv* e, jclass, jlong a, jlong b, jfloatArray pts, jfloatArray guess, jint win, jint levels) {
  FA p(e, pts), g(e, guess); int n = p.n / 2; Pyr pa = buildPyr(*B(a), levels), pb = buildPyr(*B(b), levels);
  std::vector<float> out((size_t)n * 4);
  for (int i = 0; i < n; i++) { float o[3]; float gx = g.p ? g.p[2 * i] : p.p[2 * i], gy = g.p ? g.p[2 * i + 1] : p.p[2 * i + 1];
    bool ok = lkTrack(pa, pb, p.p[2 * i], p.p[2 * i + 1], gx, gy, win, 30, o);
    out[4 * i] = o[0]; out[4 * i + 1] = o[1]; out[4 * i + 2] = o[2]; out[4 * i + 3] = ok ? 1.f : 0.f; }
  return mkArr(e, out);
}
// Pyramids are built once per frame and reused (a track step used to rebuild four of them).
FN(jlong, nPyrBuild)(JNIEnv*, jclass, jlong h, jint levels) { return reinterpret_cast<jlong>(new Pyr(buildPyr(*B(h), levels))); }
FN(void, nPyrFree)(JNIEnv*, jclass, jlong p) { delete reinterpret_cast<Pyr*>(p); }
FN(jfloatArray, nTrackPyr)(JNIEnv* e, jclass, jlong a, jlong b, jfloatArray pts, jfloatArray guess, jint win) {
  FA p(e, pts), g(e, guess); int n = p.n / 2; const Pyr& pa = *reinterpret_cast<Pyr*>(a); const Pyr& pb = *reinterpret_cast<Pyr*>(b);
  std::vector<float> out((size_t)n * 4);
  parallel_each(n, [&](int i) { float o[3]; float gx = g.p ? g.p[2 * i] : p.p[2 * i], gy = g.p ? g.p[2 * i + 1] : p.p[2 * i + 1];
    bool ok = lkTrack(pa, pb, p.p[2 * i], p.p[2 * i + 1], gx, gy, win, 30, o);
    out[4 * i] = o[0]; out[4 * i + 1] = o[1]; out[4 * i + 2] = o[2]; out[4 * i + 3] = ok ? 1.f : 0.f; });
  return mkArr(e, out);
}
// Snap a matte to the picture's edges (guided filter, O(1) per pixel).  Used to sharpen low-resolution AI mattes.
FN(void, nGuide)(JNIEnv*, jclass, jlong img, jlong matte, jint r, jfloat eps) {
  Buf* im = B(img); Buf* m = B(matte); if (im->w != m->w || im->h != m->h) return;
  Gray g = toGray(*im); auto o = guided(g.d, m->d, im->w, im->h, std::max(1, (int)r), std::max(1e-6f, (float)eps));
  for (size_t i = 0; i < o.size(); i++) m->d[i] = clamp01(o[i]);
}
FN(jfloatArray, nSimilarity)(JNIEnv* e, jclass, jfloatArray a, jfloatArray b) {
  FA pa(e, a), pb(e, b); float o[4]; similarity(pa.p, pb.p, std::min(pa.n, pb.n) / 2, o); return mkArr(e, std::vector<float>(o, o + 4));
}
FN(jfloatArray, nHomography)(JNIEnv* e, jclass, jfloatArray s, jfloatArray d) {
  FA ps(e, s), pd(e, d); float H3[9]; if (!homography4(ps.p, pd.p, H3)) return mkArr(e, {}); return mkArr(e, std::vector<float>(H3, H3 + 9));
}
FN(jlong, nRotoSeg)(JNIEnv* e, jclass, jlong h, jfloatArray fg, jfloatArray bg, jfloat edge, jfloat refine) {
  FA f(e, fg), g(e, bg); RotoOpts o; o.edge = edge; o.refineR = refine;
  return H(new Buf(rotoSegment(*B(h), f.p, f.n / 3, g.p, g.n / 3, o)));
}
FN(jlong, nRotoProp)(JNIEnv*, jclass, jlong prev, jlong next, jlong alpha, jfloat band, jfloat refine) {
  RotoOpts o; o.refineR = refine; return H(new Buf(rotoPropagate(*B(prev), *B(next), *B(alpha), band, o)));
}
FN(void, nScope)(JNIEnv* e, jclass, jlong h, jint kind, jintArray out, jint W, jint Hh) {
  std::vector<uint32_t> tmp((size_t)W * Hh); scope(*B(h), kind, tmp.data(), W, Hh); e->SetIntArrayRegion(out, 0, W * Hh, (const jint*)tmp.data());
}
FN(jfloat, nBench)(JNIEnv*, jclass) {  // ms for a representative 640x360 workload -> used to tier the device
  using clk = std::chrono::steady_clock;
  Buf b(640, 360, 4); for (size_t i = 0; i < b.d.size(); i++) b.d[i] = (float)((i * 2654435761u) % 1000) / 1000.f;
  auto t0 = clk::now(); gaussian(b.d.data(), b.w, b.h, 4, 12.f);
  float P[10] = {0, 0, 0, 0, 0, 0.5f, 0.5f, 1, 0, 0}; Buf o = lensDistort(b, P);
  float key[16] = {1, 0.05f, 0.05f, 0.95f, 0.8f, 12, 4, 0.001f, 0, 0, 0, 0, 0, 0, 0.75f, 0.3f}; keyer(o, nullptr, key);
  return std::chrono::duration<float, std::milli>(clk::now() - t0).count();
}

// ---- keyer with temporal context, eyedropper sample, object select, LUTs, ML helpers
FN(void, nKeyTemporal)(JNIEnv* e, jclass, jlong h, jlong hint, jfloatArray params, jlong prev, jlong prevHint, jfloat strength) {
  FA p(e, params); Buf* b = B(h); Buf* pv = B(prev);
  float P[16] = {0}; std::memcpy(P, p.p, sizeof(float) * std::min(p.n, 16));
  std::vector<float> prior;
  if (pv->w == b->w && pv->h == b->h) {
    // The previous frame's matte only has to be a stable guide, so it is keyed at half resolution when the frame is large.
    bool lo = b->w > 640;
    Buf pc = lo ? down2(*pv) : *pv; float p2[16]; std::memcpy(p2, P, sizeof(p2)); p2[9] = 1;   // matte view of the previous frame
    Buf ph; if (prevHint) ph = lo ? down2(*B(prevHint)) : *B(prevHint);
    if (lo) { p2[5] = std::max(1.f, std::floor(P[5] * 0.5f)); p2[6] = std::floor(P[6] * 0.5f); p2[8] = std::floor(P[8] * 0.5f); }
    keyer(pc, prevHint ? &ph : nullptr, p2);
    Buf flow = blockFlow(*b, *pv);                                           // where each current pixel was in the previous frame
    prior.resize(b->n());
    float sc = lo ? 0.5f : 1.f; int pw = pc.w, phh = pc.h;
    parallel_for(b->h, [&](int y0, int y1) {
      for (int y = y0; y < y1; y++) for (int x = 0; x < b->w; x++) {
        const float* f = flow.px(x, y);
        float sx = std::min(std::max(x + f[0], 0.f), (float)(b->w - 1)), sy = std::min(std::max(y + f[1], 0.f), (float)(b->h - 1));
        float q[4]; sampleClamp(pc, sx * sc, sy * sc, q); (void)pw; (void)phh;
        prior[(size_t)y * b->w + x] = q[0];
      }
    });
  }
  keyer(*b, hint ? B(hint) : nullptr, P, prior.empty() ? nullptr : &prior, prior.empty() ? 0.f : strength);
}
FN(jfloatArray, nSample)(JNIEnv* e, jclass, jlong h, jfloat x, jfloat y, jint rad) {   // average un-premultiplied linear RGB around (x,y)
  Buf* b = B(h); double s[3] = {0, 0, 0}; int cnt = 0;
  for (int j = -rad; j <= rad; j++) for (int i = -rad; i <= rad; i++) {
    int xx = (int)x + i, yy = (int)y + j; if (xx < 0 || yy < 0 || xx >= b->w || yy >= b->h) continue;
    const float* p = b->px(xx, yy); if (p[3] < 1e-4f) continue; for (int k = 0; k < 3; k++) s[k] += p[k] / p[3]; cnt++;
  }
  std::vector<float> o = {cnt ? (float)(s[0] / cnt) : 0.f, cnt ? (float)(s[1] / cnt) : 0.f, cnt ? (float)(s[2] / cnt) : 0.f};
  return mkArr(e, o);
}
FN(jlong, nObjectSelect)(JNIEnv*, jclass, jlong h, jfloat x, jfloat y, jfloat r, jlong keep) { return H(new Buf(objectSelect(*B(h), x, y, r, keep ? B(keep) : nullptr))); }
FN(void, nUnion)(JNIEnv*, jclass, jlong a, jlong b) { Buf* x = B(a); Buf* y = B(b); if (x->d.size() == y->d.size()) for (size_t i = 0; i < x->d.size(); i++) x->d[i] = std::max(x->d[i], y->d[i]); }
FN(jboolean, nApplyLut)(JNIEnv* e, jclass, jlong h, jstring path, jfloat amount) { auto L = getLut(str(e, path)); if (!L) return JNI_FALSE; applyLut(*B(h), *L, amount); return JNI_TRUE; }
FN(jboolean, nExportCube)(JNIEnv* e, jclass, jfloatArray params, jint n, jstring path) { FA p(e, params); return exportCube(p.p, n, str(e, path).c_str()); }
// Buffer -> planar CHW float RGB (display-encoded 0..1) at the requested size, for neural networks.
FN(jfloatArray, nToPlanar)(JNIEnv* e, jclass, jlong h, jint W, jint H2) {
  Buf* b = B(h); std::vector<float> o((size_t)3 * W * H2);
  parallel_for(H2, [&](int y0, int y1) { for (int y = y0; y < y1; y++) for (int x = 0; x < W; x++) {
    float s[4]; sampleClamp(*b, (x + 0.5f) * b->w / W - 0.5f, (y + 0.5f) * b->h / H2 - 0.5f, s);
    float ia = s[3] > 1e-5f ? 1.f / s[3] : 0.f;
    for (int k = 0; k < 3; k++) o[(size_t)k * W * H2 + (size_t)y * W + x] = clamp01(enc(s[k] * ia)); } });
  return mkArr(e, o);
}
FN(jfloatArray, nGetChannel)(JNIEnv* e, jclass, jlong h, jint ch) {  // raw float values of one channel
  Buf* b = B(h); int k = std::min((int)ch, b->c - 1); std::vector<float> o(b->n());
  for (size_t i = 0; i < b->n(); i++) o[i] = b->d[i * b->c + k];
  return mkArr(e, o);
}
FN(jlong, nMatteFromFloats)(JNIEnv* e, jclass, jfloatArray data, jint W, jint H2) { FA d(e, data); Buf* b = new Buf(W, H2, 1); std::memcpy(b->d.data(), d.p, std::min((size_t)d.n, b->d.size()) * 4); return H(b); }

// Decoder output (8-bit YUV420, or the high bytes of P010) -> linear float RGBA, scaled and rotated in one pass.
FN(void, nFromYuv)(JNIEnv* e, jclass, jlong h, jobject yb, jint ys, jint yp, jobject ub, jint us, jint up, jobject vb, jint vs, jint vp,
                   jint hi, jint cl, jint ct, jint sw, jint sh, jint rot, jboolean bt709, jboolean full) {
  Buf* b = B(h);
  const uint8_t* Y = (const uint8_t*)e->GetDirectBufferAddress(yb);
  const uint8_t* U = (const uint8_t*)e->GetDirectBufferAddress(ub);
  const uint8_t* V = (const uint8_t*)e->GetDirectBufferAddress(vb);
  if (!Y || !U || !V || sw < 2 || sh < 2) return;
  const float ky = full ? 1.f : 255.f / 219.f, kc = full ? 1.f : 255.f / 224.f, off = full ? 0.f : 16.f;
  const float rv = (bt709 ? 1.5748f : 1.402f) * kc, gu = (bt709 ? 0.1873f : 0.344f) * kc, gv = (bt709 ? 0.4681f : 0.714f) * kc, bu = (bt709 ? 1.8556f : 1.772f) * kc;
  const float scale = (float)((rot == 90 || rot == 270) ? sh : sw) / std::max(1, b->w);
  const bool box = scale >= 1.5f; const int o = box ? std::max(1, (int)(scale / 4.f)) : 0;
  parallel_for(b->h, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      const float fy = (y + 0.5f) / b->h;
      for (int x = 0; x < b->w; x++) {
        const float fx = (x + 0.5f) / b->w;
        float nx = fx, ny = fy;
        if (rot == 90) { nx = fy; ny = 1.f - fx; } else if (rot == 180) { nx = 1.f - fx; ny = 1.f - fy; } else if (rot == 270) { nx = 1.f - fy; ny = fx; }
        const int sx = std::min(sw - 1, (int)(nx * sw)), sy = std::min(sh - 1, (int)(ny * sh));
        auto lum = [&](int i, int j) { i = std::max(0, std::min(sw - 1, i)) + cl; j = std::max(0, std::min(sh - 1, j)) + ct; return (float)Y[(size_t)j * ys + (size_t)i * yp + hi]; };
        float yy = box ? 0.25f * (lum(sx - o, sy - o) + lum(sx + o, sy - o) + lum(sx - o, sy + o) + lum(sx + o, sy + o)) : lum(sx, sy);
        yy = (yy - off) * ky;
        const size_t ci = (size_t)((sx + cl) / 2), cj = (size_t)((sy + ct) / 2);
        const float cu = U[cj * us + ci * up + hi] - 128.f, cv = V[cj * vs + ci * vp + hi] - 128.f;
        float* d = b->px(x, y);
        d[0] = lutAt(luts().dec, clamp01((yy + rv * cv) / 255.f));
        d[1] = lutAt(luts().dec, clamp01((yy - gu * cu - gv * cv) / 255.f));
        d[2] = lutAt(luts().dec, clamp01((yy + bu * cu) / 255.f));
        d[3] = 1.f;
      }
    }
  });
}

// ---- direct paths for untouched clips: no float compositing, no colour round trip
static inline void srcXY(int x, int y, int dw, int dh, int sw, int sh, int rot, int& sx, int& sy) {
  const float fx = (x + 0.5f) / dw, fy = (y + 0.5f) / dh; float nx = fx, ny = fy;
  if (rot == 90) { nx = fy; ny = 1.f - fx; } else if (rot == 180) { nx = 1.f - fx; ny = 1.f - fy; } else if (rot == 270) { nx = 1.f - fy; ny = fx; }
  sx = std::max(0, std::min(sw - 1, (int)(nx * sw))); sy = std::max(0, std::min(sh - 1, (int)(ny * sh)));
}
#define SRC_PLANES const uint8_t* Y = (const uint8_t*)e->GetDirectBufferAddress(yb); const uint8_t* U = (const uint8_t*)e->GetDirectBufferAddress(ub); \
  const uint8_t* V = (const uint8_t*)e->GetDirectBufferAddress(vb); if (!Y || !U || !V || sw < 2 || sh < 2) return JNI_FALSE;

FN(jboolean, nYuvToBitmap)(JNIEnv* e, jclass, jobject bmp, jobject yb, jint ys, jint yp, jobject ub, jint us, jint up, jobject vb, jint vs, jint vp,
                           jint hi, jint cl, jint ct, jint sw, jint sh, jint rot) {
  SRC_PLANES
  AndroidBitmapInfo info; void* px;
  if (AndroidBitmap_getInfo(e, bmp, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || AndroidBitmap_lockPixels(e, bmp, &px) < 0) return JNI_FALSE;
  const int dw = (int)info.width, dh = (int)info.height;
  parallel_for(dh, [&](int y0, int y1) {
    for (int y = y0; y < y1; y++) {
      uint8_t* d = (uint8_t*)px + (size_t)y * info.stride;
      for (int x = 0; x < dw; x++, d += 4) {
        int sx, sy; srcXY(x, y, dw, dh, sw, sh, rot, sx, sy);
        const int c = 298 * (Y[(size_t)(sy + ct) * ys + (size_t)(sx + cl) * yp + hi] - 16) + 128;
        const size_t ci = (sx + cl) / 2, cj = (sy + ct) / 2;
        const int u = U[cj * us + ci * up + hi] - 128, v = V[cj * vs + ci * vp + hi] - 128;   // BT.709 limited
        d[0] = (uint8_t)std::max(0, std::min(255, (c + 459 * v) >> 8));
        d[1] = (uint8_t)std::max(0, std::min(255, (c - 55 * u - 136 * v) >> 8));
        d[2] = (uint8_t)std::max(0, std::min(255, (c + 541 * u) >> 8));
        d[3] = 255;
      }
    }
  });
  AndroidBitmap_unlockPixels(e, bmp);
  return JNI_TRUE;
}

FN(jboolean, nYuvToYuv)(JNIEnv* e, jclass, jobject yb, jint ys, jint yp, jobject ub, jint us, jint up, jobject vb, jint vs, jint vp,
                        jint hi, jint cl, jint ct, jint sw, jint sh, jint rot,
                        jobject oy, jint oys, jobject ou, jint ous, jint oup, jobject ov, jint ovs, jint ovp, jint dw, jint dh) {
  SRC_PLANES
  uint8_t* DY = (uint8_t*)e->GetDirectBufferAddress(oy); uint8_t* DU = (uint8_t*)e->GetDirectBufferAddress(ou); uint8_t* DV = (uint8_t*)e->GetDirectBufferAddress(ov);
  if (!DY || !DU || !DV) return JNI_FALSE;
  parallel_for(dh / 2, [&](int a, int b) {
    for (int cy = a; cy < b; cy++) {
      for (int j = 0; j < 2; j++) {
        const int y = cy * 2 + j; uint8_t* d = DY + (size_t)y * oys;
        if (rot == 0 && yp == 1) { std::memcpy(d, Y + (size_t)(y + ct) * ys + cl + hi, dw); continue; }
        for (int x = 0; x < dw; x++) { int sx, sy; srcXY(x, y, dw, dh, sw, sh, rot, sx, sy); d[x] = Y[(size_t)(sy + ct) * ys + (size_t)(sx + cl) * yp + hi]; }
      }
      for (int cx = 0; cx < dw / 2; cx++) {
        int sx, sy; srcXY(cx, cy, dw / 2, dh / 2, sw, sh, rot, sx, sy);
        const size_t ci = (sx + cl) / 2, cj = (sy + ct) / 2;
        DU[(size_t)cy * ous + cx * oup] = U[cj * us + ci * up + hi];
        DV[(size_t)cy * ovs + cx * ovp] = V[cj * vs + ci * vp + hi];
      }
    }
  });
  return JNI_TRUE;
}
