// OpenEXR / render-pass I/O (scanline, single part) on top of tinyexr.
#pragma once
#include <string>
#include <vector>
#include "engine.h"
namespace an {
// Lists channel names ("R", "depth.Z", ...) and size. Returns false + err on failure.
bool exrChannels(const char* path, std::vector<std::string>& names, int& w, int& h, std::string& err);
// Loads RGBA from four named channels (empty name = default: 0, alpha 1). Result is linear premultiplied-as-stored.
bool exrLoad(const char* path, const std::string names[4], Buf& out, std::string& err);
bool exrSave(const Buf& b, const char* path, bool half, std::string& err);
}  // namespace an
