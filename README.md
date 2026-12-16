# Anora 2D

Offline Android editor + compositor (arm64, Android 8+). Two modes in one app:

- **Editor** – cut, split, trim, move, speed, text/shapes, lossless (no re-render) cutting, per-project format (aspect, resolution, fps, codec, bitrate), PNG/EXR/video export.
- **Compositing** – layer stack with keyframes, masks, blend modes, motion blur, colour grading with curves and live scopes, keyer (Corridor-Key-style unmixing), classical roto with propagation, point tracking + match-move + stabilise + corner pin, lens distortion, depth-map generation with depth-of-field / depth blur, OpenEXR + render-pass import, image/EXR sequences.

The engine is C++ (`app/src/main/cpp`): linear-light float RGBA, O(1) box/guided filters, multithreaded. Host tests: `tests/host_test.cpp`.

## Build
GitHub Actions builds a release APK on every push (see `.github/workflows/build-apk.yml`): the APK is attached to the run and to a GitHub Release.
Locally: `gradle :app:assembleRelease` (needs Android SDK, NDK 27, CMake 3.22).

## AI matting model
The build downloads Robust Video Matting (`rvm_mobilenetv3_fp32.onnx`, ONNX, runs offline via ONNX Runtime) into the APK. It is a recurrent network (temporal memory), trained on people.
**Licence note:** RVM is GPL-3.0. Check that against how you intend to distribute the APK. You can also import any RVM-compatible `.onnx` inside the app (Roto -> AI matte).

## Honest limits
Roto strokes and depth generation are classical algorithms; the AI matte (people only) needs the model above. Audio is not yet mixed into rendered exports (lossless cuts keep it). Tiled / multipart EXR are not supported.
