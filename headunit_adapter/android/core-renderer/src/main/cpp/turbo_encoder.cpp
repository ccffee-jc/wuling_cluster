// Full-frame path for all Turbo builds. Each compositor thread owns one encoder and bounded output.
#include <android/bitmap.h>
#include <jni.h>
#include <turbojpeg.h>
#include <cstdint>
#include <optional>

struct Encoder {
    tjhandle handle = tj3Init(TJINIT_COMPRESS);
    unsigned char* jpeg = nullptr;
    ~Encoder() {
        if (jpeg) tj3Free(jpeg);
        if (handle) tj3Destroy(handle);
    }
};

// A compositor thread can remain alive long after projection stops. Release
// both the output buffer and codec on trim, without creating them on cleanup.
static thread_local std::optional<Encoder> worker;

extern "C" JNIEXPORT void JNICALL
Java_org_wulingcluster_renderer_NativeYuvConverter_releaseTurbo(JNIEnv*, jobject) {
    worker.reset();
}

extern "C" JNIEXPORT jint JNICALL
Java_org_wulingcluster_renderer_NativeYuvConverter_encodeTurbo(
    JNIEnv* env, jobject, jobject bitmap, jbyteArray i420, jint x, jint y, jint w,
    jint h, jint quality, jbyteArray output, jint capacity) {
    if (!output || capacity <= 0 || capacity > env->GetArrayLength(output)) return 0;
    if (w <= 0 || h <= 0 || w > 4096 || h > 2160 || ((w | h) & 1)) return 0;
    if (!worker) worker.emplace();
    auto& enc = *worker;
    auto tj = enc.handle;
    if (!tj || tj3Set(tj, TJPARAM_SUBSAMP, TJSAMP_420) ||
        tj3Set(tj, TJPARAM_QUALITY, quality) || tj3Set(tj, TJPARAM_FASTDCT, 0)) return 0;
    size_t size = 0;
    int rc;
#ifdef CLUSTER_RGBA
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 || x < 0 || y < 0 ||
        x > static_cast<int>(info.width) - w || y > static_cast<int>(info.height) - h)
        return 0;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) return 0;
    const auto* src = static_cast<unsigned char*>(pixels) + y * info.stride + x * 4;
    rc = tj3Compress8(tj, src, w, info.stride, h, TJPF_RGBA, &enc.jpeg, &size);
    AndroidBitmap_unlockPixels(env, bitmap);
#else
    const int n = w * h / 4;
    if (!i420 || env->GetArrayLength(i420) != n * 6) return 0;
    auto* buf = env->GetByteArrayElements(i420, nullptr);
    if (!buf) return 0;
    const auto* yPlane = reinterpret_cast<const unsigned char*>(buf);
    const unsigned char* planes[] = {yPlane, yPlane + n * 4, yPlane + n * 5};
    const int strides[] = {w, w / 2, w / 2};
    rc = tj3CompressFromYUVPlanes8(tj, planes, w, strides, h, &enc.jpeg, &size);
    env->ReleaseByteArrayElements(i420, buf, JNI_ABORT);
#endif
    if (rc || size < 16 || size > INT32_MAX) return 0;
    // Negative length reports an over-budget frame without publishing a truncated JPEG.
    if (size > static_cast<size_t>(capacity)) return -static_cast<jint>(size);
    env->SetByteArrayRegion(output, 0, size, reinterpret_cast<jbyte*>(enc.jpeg));
    return static_cast<jint>(size);
}
