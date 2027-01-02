#pragma once

#include <cstddef>
#include <cstdint>
#include <algorithm>

// 0 is untouched, 1 is a candidate, 2 has at least one different Y, V or U.
struct StripChanges {
    static constexpr int stripW = 320;
    static constexpr int stripH = 16;
    static constexpr int width = 1280;
    static constexpr int height = 480;
    static constexpr int cols = width / stripW;
    static constexpr int count = cols * (height / stripH);
    uint8_t flags[count]{};
};

// 4:2:0 shares one chroma sample across a 2x2 cell. At an isolated colored stroke
// on a neutral background, attenuate that shared color without touching any Y.
static inline int edgeLoss(int a, int b, int c, int d) {
    const int lo = std::min(std::min(a, b), std::min(c, d));
    const int hi = std::max(std::max(a, b), std::max(c, d));
    if (lo > 24 || hi < 64) return 0;
    const int avg = (a + b + c + d + 2) >> 2;
    return std::clamp(2 * (hi + lo + 32 - 2 * avg), 0, 128);
}

static inline int colorSpan(int r, int g, int b) {
    return std::max(std::max(r, g), b) - std::min(std::min(r, g), b);
}

static inline uint8_t blendNeutral(uint8_t c, int loss) {
    return static_cast<uint8_t>((c * (256 - loss) + 128 * loss + 128) >> 8);
}

// Integer BT.601 coefficients shared by the scalar tail and NEON. JPEG uses
// the full code range. OEM overlays and the compatibility setting retain video levels.
template<bool fullRange>
struct YuvMatrix {
    static constexpr int yr = fullRange ? 77 : 66;
    static constexpr int yg = fullRange ? 150 : 129;
    static constexpr int yb = fullRange ? 29 : 25;
    static constexpr int yOffset = fullRange ? 0 : 16;
    static constexpr int uv = fullRange ? 128 : 112;
    static constexpr int ug = fullRange ? 85 : 74;
    static constexpr int ur = fullRange ? 43 : 38;
    static constexpr int vg = fullRange ? 107 : 94;
    static constexpr int vb = fullRange ? 21 : 18;
    // Include rounding in the bias. Full-range red/blue must reach 65535,
    // never 65536, before narrowing the unsigned 16-bit chroma lanes.
    static constexpr int bias = (128 << 8) + (fullRange ? 127 : 128);

    static inline uint8_t luma(int r, int g, int b) {
        return static_cast<uint8_t>(((yr * r + yg * g + yb * b + 128) >> 8) + yOffset);
    }
};

#if defined(__aarch64__)
#include <arm_neon.h>

template<bool fullRange>
static inline uint8x8_t luma8(uint8x8_t r, uint8x8_t g, uint8x8_t b) {
    using M = YuvMatrix<fullRange>;
    uint16x8_t y = vmull_u8(r, vdup_n_u8(M::yr));
    y = vmlal_u8(y, g, vdup_n_u8(M::yg));
    y = vmlal_u8(y, b, vdup_n_u8(M::yb));
    return vadd_u8(vrshrn_n_u16(y, 8), vdup_n_u8(M::yOffset));
}

template<bool fullRange>
static inline uint8x16_t luma16(const uint8x16x4_t& src) {
    return vcombine_u8(
        luma8<fullRange>(vget_low_u8(src.val[0]), vget_low_u8(src.val[1]), vget_low_u8(src.val[2])),
        luma8<fullRange>(vget_high_u8(src.val[0]), vget_high_u8(src.val[1]), vget_high_u8(src.val[2])));
}

static inline uint8x8_t average2x2(uint8x16_t a, uint8x16_t b) {
    return vrshrn_n_u16(vpadalq_u8(vpaddlq_u8(a), b), 2);
}

static inline uint8x16_t colorSpan16(const uint8x16x4_t& src) {
    const auto high = vmaxq_u8(vmaxq_u8(src.val[0], src.val[1]), src.val[2]);
    const auto low = vminq_u8(vminq_u8(src.val[0], src.val[1]), src.val[2]);
    return vsubq_u8(high, low);
}

static inline uint8x8_t edgeLoss8(uint8x16_t a, uint8x16_t b) {
    const auto low = vminq_u8(a, b);
    const auto high = vmaxq_u8(a, b);
    const auto lo = vpmin_u8(vget_low_u8(low), vget_high_u8(low));
    const auto hi = vpmax_u8(vget_low_u8(high), vget_high_u8(high));
    const auto mixed = vand_u8(vcle_u8(lo, vdup_n_u8(24)), vcge_u8(hi, vdup_n_u8(64)));
    const auto sum = vaddq_u16(vaddl_u8(hi, lo), vdupq_n_u16(32));
    const auto half = vqsubq_u16(sum, vshll_n_u8(average2x2(a, b), 1));
    return vand_u8(mixed, vshl_n_u8(vmin_u8(vqmovn_u16(half), vdup_n_u8(64)), 1));
}

static inline uint8x8_t blendNeutral8(uint8x8_t c, uint8x8_t loss) {
    const auto scaled = vmlsl_u8(vshlq_n_u16(vmovl_u8(c), 8), c, loss);
    return vraddhn_u16(scaled, vshll_n_u8(loss, 7));
}

template<bool compare, bool protectColorEdges, bool planar, bool fullRange>
static inline bool convert16(const uint8_t* top, const uint8_t* bottom,
                             uint8_t* y0, uint8_t* y1, uint8_t* chroma,
                             uint8_t* vPlane, int edgeLimit) {
    const uint8x16x4_t a = vld4q_u8(top);
    const uint8x16x4_t b = vld4q_u8(bottom);
    using M = YuvMatrix<fullRange>;
    const auto first = luma16<fullRange>(a);
    const auto second = luma16<fullRange>(b);
    const uint8x8_t red = average2x2(a.val[0], b.val[0]);
    const uint8x8_t green = average2x2(a.val[1], b.val[1]);
    const uint8x8_t blue = average2x2(a.val[2], b.val[2]);
    const uint16x8_t bias = vdupq_n_u16(M::bias);
    uint16x8_t v = vmlal_u8(bias, red, vdup_n_u8(M::uv));
    v = vmlsl_u8(v, green, vdup_n_u8(M::vg));
    v = vmlsl_u8(v, blue, vdup_n_u8(M::vb));
    uint16x8_t u = vmlal_u8(bias, blue, vdup_n_u8(M::uv));
    u = vmlsl_u8(u, green, vdup_n_u8(M::ug));
    u = vmlsl_u8(u, red, vdup_n_u8(M::ur));
    auto cr = vshrn_n_u16(v, 8);
    auto cb = vshrn_n_u16(u, 8);
    if constexpr (protectColorEdges) {
        auto loss = vmin_u8(edgeLoss8(colorSpan16(a), colorSpan16(b)), vdup_n_u8(edgeLimit));
        if constexpr (fullRange) loss = vshr_n_u8(loss, 1);
        cr = blendNeutral8(cr, loss);
        cb = blendNeutral8(cb, loss);
    }
    if constexpr (compare) {
        const auto diff = vorrq_u8(veorq_u8(vld1q_u8(y0), first), veorq_u8(vld1q_u8(y1), second));
        const auto old = planar ? vcombine_u8(vld1_u8(chroma), vld1_u8(vPlane)) : vld1q_u8(chroma);
        const auto now = planar ? vcombine_u8(cb, cr) : vcombine_u8(vzip1_u8(cr, cb), vzip2_u8(cr, cb));
        if (vmaxvq_u8(vorrq_u8(diff, veorq_u8(old, now))) == 0) return false;
    }
    vst1q_u8(y0, first);
    vst1q_u8(y1, second);
    if constexpr (planar) {
        vst1_u8(chroma, cb);
        vst1_u8(vPlane, cr);
    } else {
        vst1q_u8(chroma, vcombine_u8(vzip1_u8(cr, cb), vzip2_u8(cr, cb)));
    }
    return true;
}
#endif

// PriorityGrid marks pairs of rows in each 16x16 block. Test just the current
// pair so activating a lamp never changes the conversion of untouched rows.
template<bool track, bool protectColorEdges, bool planar, bool fullRange = false>
inline void convertYuv420(const uint8_t* base, int stride, int cropX, int cropY,
                          int cropW, int cropH, uint8_t* yPlane, const int32_t* rects,
                          int rectCount, StripChanges* changes, const uint8_t* priority,
                          int normalEdgeLimit) {
    using M = YuvMatrix<fullRange>;
    auto* chroma = yPlane + cropW * cropH;
    for (int k = 0; k < rectCount * 4; k += 4) {
        for (int j = rects[k + 1]; j < rects[k + 3]; j += 2) {
            const uint8_t* row0 = base + static_cast<size_t>(cropY + j) * stride + static_cast<size_t>(cropX) * 4;
            const uint8_t* row1 = row0 + stride;
            uint8_t* yOut0 = yPlane + static_cast<size_t>(j) * cropW;
            uint8_t* yOut1 = yOut0 + cropW;
            uint8_t* cRow = chroma + static_cast<size_t>(j >> 1) * (planar ? cropW / 2 : cropW);
            uint8_t* vRow = planar ? cRow + cropW * cropH / 4 : cRow;

            int i = rects[k];
            while (i < rects[k + 2]) {
                int endX = rects[k + 2];
                int edgeLimit = normalEdgeLimit;
                if constexpr (protectColorEdges) {
                    if (priority) {
                        const int col = i / 16;
                        endX = std::min(endX, (col + 1) * 16);
                        if (priority[(j / 16) * (cropW / 16) + col] & (1u << ((j % 16) / 2)))
                            edgeLimit = 128;
                    }
                }
                uint8_t* flag = nullptr;
                if constexpr (track) {
                    const int col = i / StripChanges::stripW;
                    endX = std::min(endX, (col + 1) * StripChanges::stripW);
                    flag = &changes->flags[j / StripChanges::stripH * StripChanges::cols + col];
                    if (*flag == 0) *flag = 1;
                }
#if defined(__aarch64__)
                if constexpr (track) {
                    if (*flag != 2) {
                        while (i + 16 <= endX) {
                            const bool changed = convert16<true, protectColorEdges, planar, fullRange>(
                                row0 + i * 4, row1 + i * 4, yOut0 + i, yOut1 + i,
                                cRow + (planar ? i / 2 : i), vRow + i / 2, edgeLimit);
                            i += 16;
                            if (changed) { *flag = 2; break; }
                        }
                    }
                }
                for (; i + 16 <= endX; i += 16)
                    convert16<false, protectColorEdges, planar, fullRange>(
                        row0 + i * 4, row1 + i * 4, yOut0 + i, yOut1 + i,
                        cRow + (planar ? i / 2 : i), vRow + i / 2, edgeLimit);
#endif
                for (; i < endX; i += 2) {
                    const uint8_t* p00 = row0 + i * 4;
                    const uint8_t* p01 = p00 + 4;
                    const uint8_t* p10 = row1 + i * 4;
                    const uint8_t* p11 = p10 + 4;
                    const int r00 = p00[0], g00 = p00[1], b00 = p00[2];
                    const int r01 = p01[0], g01 = p01[1], b01 = p01[2];
                    const int r10 = p10[0], g10 = p10[1], b10 = p10[2];
                    const int r11 = p11[0], g11 = p11[1], b11 = p11[2];
                    const auto a = M::luma(r00, g00, b00);
                    const auto b = M::luma(r01, g01, b01);
                    const auto c = M::luma(r10, g10, b10);
                    const auto d = M::luma(r11, g11, b11);
                    const int rAvg = (r00 + r01 + r10 + r11 + 2) >> 2;
                    const int gAvg = (g00 + g01 + g10 + g11 + 2) >> 2;
                    const int bAvg = (b00 + b01 + b10 + b11 + 2) >> 2;
                    auto cr = static_cast<uint8_t>((M::bias + M::uv * rAvg - M::vg * gAvg - M::vb * bAvg) >> 8);
                    auto cb = static_cast<uint8_t>((M::bias + M::uv * bAvg - M::ug * gAvg - M::ur * rAvg) >> 8);
                    if constexpr (protectColorEdges) {
                        int loss = std::min(edgeLimit, edgeLoss(
                            colorSpan(r00, g00, b00), colorSpan(r01, g01, b01),
                            colorSpan(r10, g10, b10), colorSpan(r11, g11, b11)));
                        // Retain some bleed control, but preserve more color on thin lines,
                        // even when the raw attenuation is below the priority cap.
                        if constexpr (fullRange) loss >>= 1;
                        cr = blendNeutral(cr, loss);
                        cb = blendNeutral(cb, loss);
                    }
                    auto& outV = vRow[planar ? i / 2 : i];
                    auto& outU = cRow[planar ? i / 2 : i + 1];
                    if constexpr (track) {
                        if (*flag != 2 && (a != yOut0[i] || b != yOut0[i+1] ||
                            c != yOut1[i] || d != yOut1[i+1] || cr != outV || cb != outU))
                            *flag = 2;
                    }
                    yOut0[i] = a;
                    yOut0[i + 1] = b;
                    yOut1[i] = c;
                    yOut1[i + 1] = d;
                    outV = cr;
                    outU = cb;
                }
            }
        }
    }
}

// Preserve the NV21 call signature and full-strength edge policy for existing callers.
template<bool track, bool protectColorEdges = false>
inline void convertNv21(const uint8_t* base, int stride, int cropX, int cropY,
                        int cropW, int cropH, uint8_t* nv21, const int32_t* rects,
                        int rectCount, StripChanges* changes) {
    convertYuv420<track, protectColorEdges, false>(base, stride, cropX, cropY, cropW, cropH,
                                                 nv21, rects, rectCount, changes, nullptr, 128);
}
