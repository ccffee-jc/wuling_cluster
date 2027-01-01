#pragma once

#include <cstddef>
#include <cstdint>
#if defined(__ARM_NEON)
#include <arm_neon.h>
#endif

namespace wallpaper_yuv {

struct Plane {
    const uint8_t* data;
    int64_t bytes;
    int stride;
};

// Image.Plane may stop at the final sample instead of exposing a padded last row.
inline bool fits(Plane p, int rows, int rowBytes) {
    const int64_t needed = int64_t(rows - 1) * p.stride + rowBytes;
    return p.data && p.stride >= rowBytes && needed <= p.bytes && needed <= PTRDIFF_MAX;
}

// Q13 coefficients, with the Y centre (128 in both ranges) translated into Q6.
struct Matrix {
    int16_t y, rv, gu, gv, bu, bias;
};

inline Matrix matrix(bool bt709, bool full) {
    if (bt709) return full ? Matrix{8192, 12901, -1535, -3835, 15201, 8192}
                          : Matrix{9539, 14686, -1747, -4366, 17305, 8346};
    return full ? Matrix{8192, 11485, -2819, -5850, 14516, 8192}
                : Matrix{9539, 13075, -3209, -6660, 16525, 8346};
}

inline int q6(int input, int coefficient) {
    return ((input - 128) * coefficient + 64) >> 7;
}

inline uint8_t channel(int value, int gain) {
    const int rgb = value <= 0 ? 0 : value >= 255 * 64 ? 255 : (value + 32) >> 6;
    return static_cast<uint8_t>((rgb * gain + 128) >> 8);
}

#if defined(__ARM_NEON)
// Centering before widening preserves the sign and allows rounding 8 lanes at once.
inline int16x8_t centered(uint8x8_t x) {
    return vreinterpretq_s16_u16(vshll_n_u8(veor_u8(x, vdup_n_u8(128)), 8));
}

inline uint8x16_t color(int16x8_t lo, int16x8_t hi, int16x8_t chroma, int gain) {
    const auto d = vzipq_s16(chroma, chroma);
    // Saturate before narrowing: out-of-gamut blues may exceed the signed Q6 range.
    const auto a = vqrshrun_n_s16(vqaddq_s16(lo, d.val[0]), 6);
    const auto b = vqrshrun_n_s16(vqaddq_s16(hi, d.val[1]), 6);
    if (gain == 256) return vcombine_u8(a, b);
    const auto g = vdup_n_u8(static_cast<uint8_t>(gain));
    return vcombine_u8(vrshrn_n_u16(vmull_u8(a, g), 8), vrshrn_n_u16(vmull_u8(b, g), 8));
}

inline void paint16(uint8_t* dst, const uint8_t* y, Matrix m, int gain,
                    int16x8_t r, int16x8_t g, int16x8_t b) {
    const auto input = vld1q_u8(y);
    const auto bias = vdupq_n_s16(m.bias);
    const auto lo = vaddq_s16(bias, vqrdmulhq_n_s16(centered(vget_low_u8(input)), m.y));
    const auto hi = vaddq_s16(bias, vqrdmulhq_n_s16(centered(vget_high_u8(input)), m.y));
    const uint8x16x4_t rgba = {{color(lo, hi, r, gain), color(lo, hi, g, gain),
                               color(lo, hi, b, gain), vdupq_n_u8(255)}};
    vst4q_u8(dst, rgba);
}
#endif

inline bool convert(uint8_t* dst, int64_t capacity, int stride, int width, int height,
                    Plane y, Plane u, Plane v, int step, float gain, bool bt709, bool full) {
    if (width < 2 || height < 2 || width > 4096 || height > 4096 || ((width | height) & 1) ||
        (step != 1 && step != 2) || !(gain >= 0.f && gain <= 1.f)) return false;
    const int chromaBytes = (width / 2 - 1) * step + 1;
    if (!fits({dst, capacity, stride}, height, 4 * width) || !fits(y, height, width) ||
        !fits(u, height / 2, chromaBytes) || !fits(v, height / 2, chromaBytes)) return false;
    const Matrix m = matrix(bt709, full);
    const int dim = static_cast<int>(gain * 256.f + .5f);
    for (int row = 0; row < height; row += 2) {
        const auto* luma = y.data + size_t(row) * y.stride;
        const auto* cb = u.data + size_t(row / 2) * u.stride;
        const auto* cr = v.data + size_t(row / 2) * v.stride;
        auto* out = dst + size_t(row) * stride;
        int x = 0;
#if defined(__ARM_NEON)
        // An interleaved view can have exactly 15 bytes for 8 samples. Do not issue
        // a 16-byte load there, even if its sibling plane covers the missing byte.
        for (; x + 16 <= width - (step - 1); x += 16) {
            uint8x8_t us, vs;
            if (step == 1) {
                us = vld1_u8(cb + x / 2);
                vs = vld1_u8(cr + x / 2);
            } else if (cb + 1 == cr) {
                const auto uv = vld2_u8(cb + x);
                us = uv.val[0]; vs = uv.val[1];
            } else if (cr + 1 == cb) {
                const auto vu = vld2_u8(cr + x);
                us = vu.val[1]; vs = vu.val[0];
            } else {
                us = vld2_u8(cb + x).val[0];
                vs = vld2_u8(cr + x).val[0];
            }
            const auto du = centered(us), dv = centered(vs);
            const auto r = vqrdmulhq_n_s16(dv, m.rv);
            const auto g = vaddq_s16(vqrdmulhq_n_s16(du, m.gu), vqrdmulhq_n_s16(dv, m.gv));
            const auto b = vqrdmulhq_n_s16(du, m.bu);
            paint16(out + 4 * x, luma + x, m, dim, r, g, b);
            paint16(out + stride + 4 * x, luma + y.stride + x, m, dim, r, g, b);
        }
#endif
        for (; x < width; x += 2) {
            const int k = (x / 2) * step;
            const int r = q6(cr[k], m.rv);
            const int g = q6(cb[k], m.gu) + q6(cr[k], m.gv);
            const int b = q6(cb[k], m.bu);
            for (int dy = 0; dy < 2; ++dy) for (int dx = 0; dx < 2; ++dx) {
                const int base = m.bias + q6(luma[size_t(dy) * y.stride + x + dx], m.y);
                auto* pixel = out + size_t(dy) * stride + 4 * (x + dx);
                pixel[0] = channel(base + r, dim);
                pixel[1] = channel(base + g, dim);
                pixel[2] = channel(base + b, dim);
                pixel[3] = 255;
            }
        }
    }
    return true;
}
}  // namespace wallpaper_yuv
