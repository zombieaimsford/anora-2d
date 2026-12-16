#define TINYEXR_IMPLEMENTATION
#define TINYEXR_USE_MINIZ 1
#include "tinyexr.h"
#include "exr_io.h"
#include <strings.h>

namespace an {
static bool parse(const char* path, EXRVersion& v, EXRHeader& hd, std::string& err) {
  if (ParseEXRVersionFromFile(&v, path) != TINYEXR_SUCCESS) { err = "Not an OpenEXR file"; return false; }
  if (v.multipart || v.non_image) { err = "Multipart / deep EXR is not supported yet"; return false; }
  if (v.tiled) { err = "Tiled EXR is not supported yet"; return false; }
  InitEXRHeader(&hd);
  const char* e = nullptr;
  if (ParseEXRHeaderFromFile(&hd, &v, path, &e) != TINYEXR_SUCCESS) {
    err = e ? e : "EXR header error";
    if (e) FreeEXRErrorMessage(e);
    return false;
  }
  return true;
}
bool exrChannels(const char* path, std::vector<std::string>& names, int& w, int& h, std::string& err) {
  EXRVersion v; EXRHeader hd;
  if (!parse(path, v, hd, err)) return false;
  for (int i = 0; i < hd.num_channels; i++) names.push_back(hd.channels[i].name);
  w = hd.data_window.max_x - hd.data_window.min_x + 1;
  h = hd.data_window.max_y - hd.data_window.min_y + 1;
  FreeEXRHeader(&hd);
  return true;
}
bool exrLoad(const char* path, const std::string names[4], Buf& out, std::string& err) {
  EXRVersion v; EXRHeader hd;
  if (!parse(path, v, hd, err)) return false;
  for (int i = 0; i < hd.num_channels; i++) hd.requested_pixel_types[i] = TINYEXR_PIXELTYPE_FLOAT;
  EXRImage im; InitEXRImage(&im);
  const char* e = nullptr;
  if (LoadEXRImageFromFile(&im, &hd, path, &e) != TINYEXR_SUCCESS) {
    err = e ? e : "EXR decode error";
    if (e) FreeEXRErrorMessage(e);
    FreeEXRHeader(&hd);
    return false;
  }
  int w = im.width, h = im.height;
  out = Buf(w, h, 4);
  int idx[4];
  for (int k = 0; k < 4; k++) {
    idx[k] = -1;
    for (int i = 0; i < hd.num_channels; i++) if (!names[k].empty() && strcasecmp(hd.channels[i].name, names[k].c_str()) == 0) idx[k] = i;
  }
  for (int y = 0; y < h; y++)
    for (int x = 0; x < w; x++) {
      float* p = out.px(x, y);
      for (int k = 0; k < 4; k++) {
        if (idx[k] >= 0) p[k] = ((float**)im.images)[idx[k]][(size_t)y * w + x];
        else p[k] = (k == 3) ? 1.f : 0.f;
      }
    }
  FreeEXRImage(&im);
  FreeEXRHeader(&hd);
  return true;
}
bool exrSave(const Buf& b, const char* path, bool half, std::string& err) {
  const char* e = nullptr;
  if (SaveEXR(b.d.data(), b.w, b.h, 4, half ? 1 : 0, path, &e) != TINYEXR_SUCCESS) {
    err = e ? e : "EXR write error";
    if (e) FreeEXRErrorMessage(e);
    return false;
  }
  return true;
}
}  // namespace an
