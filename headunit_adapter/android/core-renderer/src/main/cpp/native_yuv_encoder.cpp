#include <jni.h>
#include <android/bitmap.h>
#include <cstdint>
#include "nv21.h"
#include "priority_jpeg.h"

extern "C" JNIEXPORT jint JNICALL
Java_org_wulingcluster_renderer_NativeYuvConverter_encodePriority(
    JNIEnv* env, jobject, jbyteArray yuv, jbyteArray mask, jint quality,
    jbyteArray output, jint capacity, jboolean planar) {
    constexpr int w = 1280, h = 480;
    uint8_t regions[(w / 16) * (h / 16)];
    if (!yuv || !mask || !output || quality < 1 || quality > 100 ||
        env->GetArrayLength(yuv) != w * h * 3 / 2 ||
        env->GetArrayLength(mask) != static_cast<jsize>(sizeof(regions)) ||
        capacity <= 0 || env->GetArrayLength(output) < capacity) return 0;
    env->GetByteArrayRegion(mask, 0, sizeof(regions), reinterpret_cast<jbyte*>(regions));
    if (env->ExceptionCheck()) return 0;

    // Don't hold a GC critical section while running a complete DCT/entropy pass.
    auto* source = env->GetByteArrayElements(yuv, nullptr);
    if (!source) return 0;
    auto* dest = env->GetByteArrayElements(output, nullptr);
    size_t size = 0;
    const bool ok = dest && encodePriorityJpeg(
        reinterpret_cast<const uint8_t*>(source), w, h, regions, quality,
        reinterpret_cast<uint8_t*>(dest), static_cast<size_t>(capacity), &size, planar);
    if (dest) env->ReleaseByteArrayElements(output, dest, ok ? 0 : JNI_ABORT);
    env->ReleaseByteArrayElements(yuv, source, JNI_ABORT);
    return ok && size <= static_cast<size_t>(capacity) ? static_cast<jint>(size) : 0;
}

template<bool planar>
static auto selectConverter(bool track, bool protect, bool fullRange) {
    if (fullRange) {
        // Only full-screen themes opt in. They always retain edge protection.
        return track ? convertYuv420<true, true, planar, true> : convertYuv420<false, true, planar, true>;
    }
    if (track) return protect ? convertYuv420<true, true, planar> : convertYuv420<true, false, planar>;
    return protect ? convertYuv420<false, true, planar> : convertYuv420<false, false, planar>;
}

/**
 * 零拷贝锁定 Android RGBA_8888 Bitmap 并直接转换矩形区域 (cropX, cropY, cropW, cropH) 为 NV21 或 I420。
 * 全屏主题可选择 JPEG 全范围或原有限幅，原车叠加层使用原有限幅。
 */
extern "C" JNIEXPORT jboolean JNICALL
Java_org_wulingcluster_renderer_NativeYuvConverter_bitmapRgbaToYuv420(
    JNIEnv* env,
    jobject /*thiz*/,
    jobject bitmap,
    jint cropX,
    jint cropY,
    jint cropW,
    jint cropH,
    jbyteArray outYuv,
    jintArray damage,
    jint rectCount,
    jbyteArray stripFlags,
    jboolean protectColorEdges,
    jboolean planar,
    jbyteArray priorityMask,
    jint normalEdgeLimit,
    jboolean fullRange
) {
    AndroidBitmapInfo info;
    if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS) {
        return JNI_FALSE;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
        return JNI_FALSE;
    }
    if (cropX < 0 || cropY < 0 || cropW <= 0 || cropH <= 0 ||
        (cropW & 1) != 0 || (cropH & 1) != 0 ||
        cropW > 4096 || cropH > 2160 ||
        cropX > static_cast<int>(info.width) - cropW ||
        cropY > static_cast<int>(info.height) - cropH) {
        return JNI_FALSE;
    }

    const int ySize = cropW * cropH;
    const int totalSize = ySize + (ySize >> 1);
    if ((fullRange && !protectColorEdges) || !outYuv || env->GetArrayLength(outYuv) < totalSize ||
        normalEdgeLimit < 0 || normalEdgeLimit > 128) {
        return JNI_FALSE;
    }

    // Rects are relative to the output window, not the Android bitmap. Read and
    // validate them before locking either pixel buffer.
    jint rects[8 * 4] = {0, 0, cropW, cropH};
    if (rectCount != 0) {
        if (!damage || rectCount < 0 || rectCount > 8 ||
            env->GetArrayLength(damage) < rectCount * 4) return JNI_FALSE;
        env->GetIntArrayRegion(damage, 0, rectCount * 4, rects);
        if (env->ExceptionCheck()) return JNI_FALSE;
        for (int k = 0; k < rectCount * 4; k += 4) {
            auto* r = rects + k;
            if (((r[0] | r[1] | r[2] | r[3]) & 1) || r[0] < 0 || r[1] < 0 ||
                r[2] > cropW || r[3] > cropH || r[0] >= r[2] || r[1] >= r[3])
                return JNI_FALSE;
        }
    } else rectCount = 1;

    if (stripFlags && (cropW != StripChanges::width || cropH != StripChanges::height ||
        env->GetArrayLength(stripFlags) != StripChanges::count)) return JNI_FALSE;
    uint8_t regions[(1280 / 16) * (480 / 16)];
    if (priorityMask) {
        if (cropW != 1280 || cropH != 480 ||
            env->GetArrayLength(priorityMask) != static_cast<jsize>(sizeof(regions)))
            return JNI_FALSE;
        env->GetByteArrayRegion(priorityMask, 0, sizeof(regions), reinterpret_cast<jbyte*>(regions));
        if (env->ExceptionCheck()) return JNI_FALSE;
    }
    StripChanges changes;
    void* pixels = nullptr;
    if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS || !pixels) {
        return JNI_FALSE;
    }

    auto* yuv = reinterpret_cast<uint8_t*>(env->GetPrimitiveArrayCritical(outYuv, nullptr));
    if (!yuv) {
        AndroidBitmap_unlockPixels(env, bitmap);
        return JNI_FALSE;
    }

    const auto* base = reinterpret_cast<const uint8_t*>(pixels);
    const uint32_t stride = info.stride;
    // Select once per conversion, outside the inner 2x2 loop.
    const auto convert = planar ? selectConverter<true>(stripFlags != nullptr, protectColorEdges, fullRange)
                                : selectConverter<false>(stripFlags != nullptr, protectColorEdges, fullRange);
    convert(base, stride, cropX, cropY, cropW, cropH, yuv, rects, rectCount,
            stripFlags ? &changes : nullptr, priorityMask ? regions : nullptr, normalEdgeLimit);

    env->ReleasePrimitiveArrayCritical(outYuv, yuv, 0);
    AndroidBitmap_unlockPixels(env, bitmap);
    if (stripFlags)
        env->SetByteArrayRegion(stripFlags, 0, StripChanges::count,
                                reinterpret_cast<const jbyte*>(changes.flags));
    return JNI_TRUE;
}

extern "C" JNIEXPORT jint JNICALL
Java_org_wulingcluster_renderer_NativeYuvConverter_jpegMode(JNIEnv*, jobject) {
#if defined(CLUSTER_RESTART)
    return 3;
#elif defined(CLUSTER_RGBA)
    return 2;
#elif defined(CLUSTER_TURBO)
    return 1;
#else
    return 0;
#endif
}
