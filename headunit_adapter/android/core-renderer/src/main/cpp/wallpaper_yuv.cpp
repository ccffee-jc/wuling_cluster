#include <android/bitmap.h>
#include <jni.h>
#include "wallpaper_yuv.h"

extern "C" JNIEXPORT jboolean JNICALL
Java_org_wulingcluster_theme_WallpaperYuv_convert(
    JNIEnv* env, jobject, jobject bitmap, jobject y, jobject u, jobject v,
    jint yStride, jint uStride, jint vStride, jint uvStep,
    jfloat gain, jboolean bt709, jboolean fullRange) {
    AndroidBitmapInfo info{};
    if (!bitmap || !y || !u || !v ||
        AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
        info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        info.width > 4096 || info.height > 4096 || info.stride > INT32_MAX) return JNI_FALSE;
    // The caller supplies direct ByteBuffer slices starting at each plane's first sample.
    auto plane = [env](jobject buffer, int stride) -> wallpaper_yuv::Plane {
        return {static_cast<const uint8_t*>(env->GetDirectBufferAddress(buffer)),
                env->GetDirectBufferCapacity(buffer), stride};
    };
    const auto yp = plane(y, yStride), up = plane(u, uStride), vp = plane(v, vStride);
    if (env->ExceptionCheck()) return JNI_FALSE;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS)
        return JNI_FALSE;
    const bool ok = wallpaper_yuv::convert(
        static_cast<uint8_t*>(pixels), int64_t(info.stride) * info.height, info.stride,
        info.width, info.height, yp, up, vp, uvStep, gain, bt709, fullRange);
    return AndroidBitmap_unlockPixels(env, bitmap) == ANDROID_BITMAP_RESULT_SUCCESS && ok
        ? JNI_TRUE : JNI_FALSE;
}
