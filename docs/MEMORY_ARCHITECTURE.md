# HDR memory architecture (build 2026.11.27)

## Root cause of the field crash
`HDR failed at capture: OutOfMemoryError: Failed to allocate a 99532819 byte allocation ... growth limit 268435456`

| Fact | Evidence |
|---|---|
| 99,532,819 = 99,532,800 + 19 | arithmetic, checked in `MemoryBudgetTest` |
| 99,532,800 = 3840 x 2160 x 3 channels x 4 bytes | one float32 RGB frame at 4K |
| +19 = 12-byte array header + 7-byte alignment pad | how ART's `MemoryRef` allocates `ByteBuffer.allocateDirect(n)`: a non-movable `byte[n + 7]` **inside the Java heap** (OBSERVED from the exact size; AOSP implementation recalled, not re-read here) |
| Heap limit 256 MiB, 61 MB headroom | from the error text |

So: (1) the allocation was a *direct float frame buffer* (`HdrEngine.allocateFloats`) requested by `FloatBufferPool.acquire()`, owned by the capture workflow; (2) on Android that memory counts against the 256 MiB Java heap, so one 4K frame took 39 % of it and a 5-frame bracket (+ output + Studio render buffer = 7 buffers, 664 MB at 4K, 504 MB at 6 MP) could never fit; (3) the frame was 4K because CameraX's `CLOSEST_HIGHER_THEN_LOWER` fallback chose 3840x2160 (8.3 MP) for a 6 MP request, so the 6 MP maximum was not enforced; (4) `DeviceBudget.fitsPixels` compared the need with *system RAM*, never with the Java heap, so the guard passed.

Other contributors removed: whole-frame `IntArray(w*h)` (4 B/px of Java heap) in `JpegFrames.toFloatRgb` and `StudioSession.render`; a latent size mismatch for 16:9 / 1:1 / Full (buffers were sized from the uncropped stream, the JPEG is the view-port crop).

## Ownership and lifetime
```
camera JPEG bytes (Java, 1 frame at a time, dropped right after decode; only the base frame is kept)
   -> BitmapFactory (native pixels) -> one createBitmap pass (subsample/scale/rotate) -> band-wise float conversion (1 MiB IntArray)
   -> FloatBufferPool.acquire()  = NativeBuffers.allocate()  [malloc, 64-byte aligned, NOT Java heap]
fusion (native, in place): frames + 1 output buffers
   -> frames released AND freed (pool.trim(0)) the moment fusion ends
HdrFused (radiance)  -> StudioSession (radiance + render buffer) -> Studio closes it -> pool.close() frees everything
```
* Every buffer has one owner; `release` rejects double release and foreign buffers; `close()` frees idle buffers at once and in-use ones when released; nothing waits for the GC.
* `CaptureCoordinator` closes the pool on success-without-session, failure, cancellation and exceptions; `StudioSession.close()` closes it for sessions.
* `onTrimMemory` (critical / background) closes an idle Studio session. A running job is never touched. The camera is not unbound while a job runs (existing deferred release), and the capture rotation is locked for the whole bracket.
* Peak native memory: capture/fusion `(frames + 1) x 12 B/px (+8 B/px decode)`, after fusion `2 x 12 B/px (+4 B/px bitmap)`. 5 frames at 6 MP: 6 x 74.6 MB = 448 MB for a few seconds, then 149 MB held by the Studio.

## Memory budget (`HdrMemoryBudget`, pure Kotlin, evaluated before the first frame)
Inputs: real frame size, requested frames, Java heap max/used, system available/total RAM. Reserve 320 MB for UI/camera/system; one job may use 80 % of the rest and at most 45 % of total RAM; Java transient <= 50 % of free heap.
Order of fallbacks, always with a visible notice: (1) lower resolution (never below 1.9 MP), (2) fewer bracket frames (never below 3), (3) refuse with a readable reason. The 6 MP maximum applies to every aspect ratio (`CaptureGeometry.capByPixels` in the CameraX resolution filter, plus the budget). Exposure values of the frames that are taken are unchanged.

## Diagnostics
`JobMemoryTracker`: Java heap used/max, native heap, native frame buffers, retained frame buffers, active jobs, peaks, duration, estimated working set. One line, numbers only. Shown in Settings -> Device; logged (`HdrMemory`) only in debuggable builds.

## Not verified (needs your device)
Everything Android-specific: CameraX `ResolutionFilter` behaviour and JPEG crop semantics on your phone, Bitmap/BitmapRegionDecoder paths, real peak memory, Gradle/NDK build, lint, instrumented and stress tests. See `REMEDIATION_REV13.md` for the checklist.
