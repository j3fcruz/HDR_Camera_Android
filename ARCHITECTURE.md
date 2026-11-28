# ARCHITECTURE (M0, final module boundaries)
Dependency rule: `app -> feature/camera/imaging/ai/video -> core:model`. Interfaces live in `*/api` or `core/model`; implementations depend inward only. `imaging/*` and `native/imaging` have NO Android dependencies (host-testable).

```
app                      Compose host, nav graph, DI wiring
core/common              Result, dispatchers, logging
core/model               Pure Kotlin domain types + repository/engine interfaces
core/database            Room (patronhub_camera.db), DAOs, migrations
core/datastore           Settings (Proto/Preferences DataStore)
core/media               MediaStore read/write, temp-file manager
core/permissions         Permission state + rationale
camera/api               CameraEngine, CapabilityProvider interfaces
camera/{camerax,camera2,capabilities,capture}
imaging/{alignment,hdr,fusion,denoise,tonemap,color,superresolution}   Kotlin facades over PH-CIE
ai/{runtime,models,acceleration,inference}    LiteRT, model manifest + SHA-256 verify
video/{recording,encoding,stabilization}
native/imaging           C++17 PH-CIE, CMake, built as libphcie.so (+ host static lib for ctest)
```

## JNI architecture
- C++ public API `phcie/*.h` is JNI-free (plain structs, `std::span`/raw buffers). Host `ctest` runs it directly.
- Single thin layer `native/imaging/jni/phcie_jni.cpp`; Kotlin side `imaging/hdr/NativeHdrBridge.kt` is the only class declaring `external fun`.
- Data crossing JNI: direct `ByteBuffer`/`AHardwareBuffer` handles, no per-pixel arrays; errors as status codes -> Kotlin sealed `Result`; never throw C++ exceptions across JNI.
- ABI: arm64-v8a (release), x86_64 (emulator/CI). 16 KB page alignment required for Play targets on current Android: link with `-Wl,-z,max-page-size=16384` (verify against current Play requirement at M5).
- Large frames (12–50 MP): tiled processing with bounded working set; allocation budget enforced in C++.

## Storage
Originals immutable in MediaStore (RELATIVE_PATH `Pictures/PatronHubDevs/`); derived assets linked via Room `MediaAsset(originalId)`. No BLOBs. Temp files in `cacheDir/phcie-tmp`, swept on start.
