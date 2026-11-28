// Thin JNI layer over the flat PH-CIE C ABI. No algorithm lives here.
// Ownership rules:
//  * Frame/output buffers are DIRECT ByteBuffers owned by Kotlin (native byte order, float32 RGB). They are
//    read/written in place; nothing is copied or retained after the call returns.
//  * Buffers created by nativeAlloc are malloc memory (outside the Java heap); Kotlin frees each exactly once via nativeFree.
//  * The cancel token is a native handle created/destroyed by Kotlin (create/set/destroy).
#include <jni.h>

#include <atomic>
#include <cstdint>
#include <cstdlib>
#include <stdlib.h>   // posix_memalign

#include <vector>

#include "phcie/phcie_c.h"

namespace {
// Bytes currently held by nativeAlloc buffers (diagnostics + leak tests). Allocation is plain malloc memory that is
// NOT part of the ART Java heap: on Android, ByteBuffer.allocateDirect() memory is a non-movable byte[] counted against
// the (256 MB) heap growth limit, which is what made 4K float frames throw OutOfMemoryError.
std::atomic<int64_t> g_nativeBytes{0};
std::atomic<int64_t> g_nativeBuffers{0};
constexpr size_t kAlign = 64;
constexpr jlong kMaxAlloc = static_cast<jlong>(1) << 31;  // 2 GiB: a single frame buffer can never legitimately exceed this

bool directFloats(JNIEnv* env, jobject buf, jlong minFloats, float** out) {
  if (!buf) return false;
  void* p = env->GetDirectBufferAddress(buf);
  if (!p || env->GetDirectBufferCapacity(buf) < minFloats * static_cast<jlong>(sizeof(float))) return false;
  *out = static_cast<float*>(p);
  return true;
}
}  // namespace

extern "C" {

// Allocates [bytes] (> 0, <= 2 GiB) of 64-byte aligned native memory and wraps it in a direct ByteBuffer.
// Returns null (never throws OutOfMemoryError into the Java heap) when the request is invalid or malloc fails.
// The caller owns the memory and MUST pass the same buffer to nativeFree exactly once; using the buffer afterwards is a use-after-free.
JNIEXPORT jobject JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeAlloc(JNIEnv* env, jclass, jlong bytes) {
  if (bytes <= 0 || bytes > kMaxAlloc) return nullptr;
  const size_t sz = (static_cast<size_t>(bytes) + kAlign - 1) / kAlign * kAlign;
  void* p = nullptr;                                    // posix_memalign, not aligned_alloc: the latter needs API 28 and minSdk is 26
  if (posix_memalign(&p, kAlign, sz) != 0 || !p) return nullptr;
  jobject buf = env->NewDirectByteBuffer(p, bytes);
  if (!buf) { std::free(p); return nullptr; }          // NewDirectByteBuffer failed (pending exception is cleared by the caller's null check)
  g_nativeBytes.fetch_add(bytes); g_nativeBuffers.fetch_add(1);
  return buf;
}

// Releases a buffer returned by nativeAlloc. Returns the number of bytes freed, or -1 if [buf] is not a direct buffer.
// Only call once per buffer; Kotlin's NativeBuffers wrapper enforces that.
JNIEXPORT jlong JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeFree(JNIEnv* env, jclass, jobject buf) {
  if (!buf) return -1;
  void* p = env->GetDirectBufferAddress(buf);
  const jlong cap = env->GetDirectBufferCapacity(buf);
  if (!p || cap <= 0) return -1;
  std::free(p);
  g_nativeBytes.fetch_sub(cap); g_nativeBuffers.fetch_sub(1);
  return cap;
}

JNIEXPORT jlong JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeAllocatedBytes(JNIEnv*, jclass) { return g_nativeBytes.load(); }
JNIEXPORT jlong JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeAllocatedBuffers(JNIEnv*, jclass) { return g_nativeBuffers.load(); }

// Returns a PHCIE_* status code. frames: Array<ByteBuffer> (direct). out/outMask: direct float buffers.
JNIEXPORT jint JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeFuse(
    JNIEnv* env, jclass, jobjectArray frames, jfloatArray times, jfloatArray isos, jint w, jint h, jint alignMode,
    jint threads, jint tileRows, jlong cancelHandle, jobject out, jobject outMask, jfloatArray outGhostFraction) {
  if (!frames || !times || !isos || w < 1 || h < 1) return PHCIE_ERR_ARG;
  const jsize n = env->GetArrayLength(frames);
  if (n < 1 || env->GetArrayLength(times) < n || env->GetArrayLength(isos) < n) return PHCIE_ERR_ARG;
  const jlong px = static_cast<jlong>(w) * h;
  std::vector<const float*> fp(static_cast<size_t>(n));
  for (jsize i = 0; i < n; ++i) {
    jobject b = env->GetObjectArrayElement(frames, i);
    float* p = nullptr;
    const bool ok = directFloats(env, b, px * 3, &p);
    env->DeleteLocalRef(b);
    if (!ok) return PHCIE_ERR_ARG;
    fp[static_cast<size_t>(i)] = p;
  }
  float* outp = nullptr; float* maskp = nullptr;
  if (!directFloats(env, out, px * 3, &outp)) return PHCIE_ERR_ARG;
  if (outMask && !directFloats(env, outMask, px, &maskp)) return PHCIE_ERR_ARG;

  jfloat* t = env->GetFloatArrayElements(times, nullptr);
  jfloat* iso = env->GetFloatArrayElements(isos, nullptr);
  if (!t || !iso) { if (t) env->ReleaseFloatArrayElements(times, t, JNI_ABORT); if (iso) env->ReleaseFloatArrayElements(isos, iso, JNI_ABORT); return PHCIE_ERR_INTERNAL; }
  float ghost = 0.f;
  const int rc = phcie_fuse_ex(fp.data(), t, iso, n, w, h, alignMode, threads, tileRows,
                               reinterpret_cast<void*>(static_cast<intptr_t>(cancelHandle)), nullptr, nullptr, outp,
                               maskp, &ghost);
  env->ReleaseFloatArrayElements(times, t, JNI_ABORT);
  env->ReleaseFloatArrayElements(isos, iso, JNI_ABORT);
  if (rc == PHCIE_OK && outGhostFraction && env->GetArrayLength(outGhostFraction) >= 1)
    env->SetFloatArrayRegion(outGhostFraction, 0, 1, &ghost);
  return rc;
}

JNIEXPORT jint JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeTonemap(
    JNIEnv* env, jclass, jobject radiance, jint w, jint h, jobject outSrgb) {
  if (w < 1 || h < 1) return PHCIE_ERR_ARG;
  const jlong n = static_cast<jlong>(w) * h * 3;
  float *in = nullptr, *out = nullptr;
  if (!directFloats(env, radiance, n, &in) || !directFloats(env, outSrgb, n, &out)) return PHCIE_ERR_ARG;
  return phcie_tonemap(in, w, h, out);
}

// ints:  [0]wb [1]useManualGains [2]useCcm [3]denoise [4]sharpen [5]sharpenRadius [6]threads            (>= 7)
// floats:[0..2]gains rgb [3..11]ccm [12]noiseA [13]noiseB [14]denoiseStrength [15]toneRange [16]toneSaturation
//        [17]toneDetail [18]toneShadow [19]toneHighlight [20]sharpenAmount [21]sharpenThreshold [22]sharpenOvershoot (>= 23)
//        [23]toneWhiteLevel (optional: arrays of 23 floats still work and mean 0 = auto)
JNIEXPORT jint JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeFinish(
    JNIEnv* env, jclass, jobject radiance, jint w, jint h, jintArray ints, jfloatArray floats, jobject outSrgb) {
  if (w < 1 || h < 1 || !ints || !floats || env->GetArrayLength(ints) < 7 || env->GetArrayLength(floats) < 23) return PHCIE_ERR_ARG;
  const jlong n = static_cast<jlong>(w) * h * 3;
  float *in = nullptr, *out = nullptr;
  if (!directFloats(env, radiance, n, &in) || !directFloats(env, outSrgb, n, &out)) return PHCIE_ERR_ARG;
  jint iv[7]; jfloat fv[23];
  env->GetIntArrayRegion(ints, 0, 7, iv);
  env->GetFloatArrayRegion(floats, 0, 23, fv);
  if (env->ExceptionCheck()) return PHCIE_ERR_INTERNAL;
  phcie_finish_params p;
  phcie_finish_params_default(&p);
  p.white_balance = iv[0]; p.use_manual_gains = iv[1]; p.use_ccm = iv[2]; p.denoise = iv[3]; p.sharpen = iv[4];
  p.sharpen_radius = iv[5]; p.threads = iv[6];
  p.gain_r = fv[0]; p.gain_g = fv[1]; p.gain_b = fv[2];
  for (int i = 0; i < 9; ++i) p.ccm[i] = fv[3 + i];
  p.noise_a = fv[12]; p.noise_b = fv[13]; p.denoise_strength = fv[14];
  p.tone_target_range = fv[15]; p.tone_saturation = fv[16]; p.tone_detail_gain = fv[17];
  p.tone_shadow_lift = fv[18]; p.tone_highlight_compress = fv[19];
  p.sharpen_amount = fv[20]; p.sharpen_threshold = fv[21]; p.sharpen_max_overshoot = fv[22];
  if (env->GetArrayLength(floats) >= 24) { jfloat wl = 0.f; env->GetFloatArrayRegion(floats, 23, 1, &wl); if (env->ExceptionCheck()) return PHCIE_ERR_INTERNAL; p.tone_white_level = wl; }
  return phcie_finish(in, w, h, &p, out);
}

JNIEXPORT jint JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeNeonEnabled(JNIEnv*, jclass) {
  return phcie_neon_enabled();
}

JNIEXPORT jlong JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeCancelCreate(JNIEnv*, jclass) {
  return static_cast<jlong>(reinterpret_cast<intptr_t>(phcie_cancel_create()));
}
JNIEXPORT void JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeCancelSet(JNIEnv*, jclass, jlong h) {
  phcie_cancel_set(reinterpret_cast<void*>(static_cast<intptr_t>(h)));
}
JNIEXPORT void JNICALL Java_com_patronhubdevs_intelligenthdr_imaging_hdr_NativeHdr_nativeCancelDestroy(JNIEnv*, jclass, jlong h) {
  phcie_cancel_destroy(reinterpret_cast<void*>(static_cast<intptr_t>(h)));
}

}  // extern "C"
