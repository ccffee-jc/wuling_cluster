#include "priority_jpeg.h"

#include <algorithm>
#include <cstring>
#if defined(__aarch64__)
#include <arm_neon.h>
#endif

namespace {
constexpr int kWidth = 1280;
constexpr int kHeight = 480;
constexpr uint8_t zigzag[64] = {
     0,  1,  8, 16,  9,  2,  3, 10, 17, 24, 32, 25, 18, 11,  4,  5,
    12, 19, 26, 33, 40, 48, 41, 34, 27, 20, 13,  6,  7, 14, 21, 28,
    35, 42, 49, 56, 57, 50, 43, 36, 29, 22, 15, 23, 30, 37, 44, 51,
    58, 59, 52, 45, 38, 31, 39, 46, 53, 60, 61, 54, 47, 55, 62, 63,
};

// JPEG Annex K example matrices in transmission order. They set the
// background AC steps only. The actual DQT in the file is unity everywhere.
constexpr uint8_t luma[64] = {
    16, 11, 12, 14, 12, 10, 16, 14, 13, 14, 18, 17, 16, 19, 24, 40,
    26, 24, 22, 22, 24, 49, 35, 37, 29, 40, 58, 51, 61, 60, 57, 51,
    56, 55, 64, 72, 92, 78, 64, 68, 87, 69, 55, 56, 80, 109, 81, 87,
    95, 98, 103, 104, 103, 62, 77, 113, 121, 112, 100, 120, 92, 101, 103, 99,
};
constexpr uint8_t chroma[64] = {
    17, 18, 18, 24, 21, 24, 47, 26, 26, 47, 99, 66, 56, 66, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
    99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99, 99,
};

// With unity DQT, non-zero AC amplitudes are larger than those assumed
// by the Annex K defaults. Reuse offline codebooks so each frame still
// needs only one DCT / entropy pass, without caching image coefficients.
#include "priority_huffman.h"

struct Code {
    uint16_t value;
    uint8_t count;
};

struct Codes {
    Code bySymbol[256]{};

    constexpr explicit Codes(const uint8_t* spec) {
        int v = 0;
        int symbol = 16;
        for (int n = 1; n <= 16; ++n) {
            for (int k = 0; k < spec[n - 1]; ++k)
                bySymbol[spec[symbol++]] = {static_cast<uint16_t>(v++), static_cast<uint8_t>(n)};
            v <<= 1;
        }
    }
};

constexpr Codes yDC(dcY), yAC(acY), cDC(dcC), cAC(acC);

struct Writer {
    uint8_t* dst;
    size_t capacity;
    size_t size = 0;
    uint64_t bits = 0;
    int pending = 0;
    bool overflow = false;

    void byte(uint8_t b) {
        if (size < capacity) dst[size++] = b;
        else overflow = true;
    }

    void marker(uint8_t m) {
        byte(0xff);
        byte(m);
    }

    void word(int n) {
        byte(static_cast<uint8_t>(n >> 8));
        byte(static_cast<uint8_t>(n));
    }

    template<size_t N>
    void dht(uint8_t id, const uint8_t (&spec)[N]) {
        marker(0xc4);
        word(3 + N);
        byte(id);
        for (uint8_t b : spec) byte(b);
    }

    void header() {
        marker(0xd8); // SOI
        marker(0xe0); // JFIF 1.01
        word(16);
        constexpr uint8_t jfif[] = {'J','F','I','F',0,1,1,0,0,1,0,1,0,0};
        for (uint8_t b : jfif) byte(b);
        for (int id = 0; id <= 1; ++id) {
            marker(0xdb);
            word(67);
            byte(id);
            for (int i = 0; i < 64; ++i) byte(1);
        }
        marker(0xc0); // SOF0: 8-bit YCbCr, 2x2 Y and one Cb/Cr each
        word(17);
        byte(8);
        word(kHeight);
        word(kWidth);
        constexpr uint8_t components[] = {3, 1,0x22,0, 2,0x11,1, 3,0x11,1};
        for (uint8_t b : components) byte(b);
        dht(0x00, dcY);
        dht(0x10, acY);
        dht(0x01, dcC);
        dht(0x11, acC);
        marker(0xda); // One interleaved sequential scan
        word(12);
        constexpr uint8_t scan[] = {3, 1,0x00, 2,0x11, 3,0x11, 0,63,0};
        for (uint8_t b : scan) byte(b);
    }

    // At most 16 Huffman and 11 amplitude bits arrive per symbol.
    void put(uint32_t value, int n) {
        bits = (bits << n) | value;
        pending += n;
        while (pending >= 8) {
            pending -= 8;
            const auto b = static_cast<uint8_t>(bits >> pending);
            byte(b);
            if (b == 0xff) byte(0);
        }
    }

    void symbol(Code c) { put(c.value, c.count); }

    void amplitude(const Codes& table, int run, int v) {
        const unsigned magnitude = static_cast<unsigned>(v < 0 ? -v : v);
#if defined(__GNUC__) || defined(__clang__)
        const int n = magnitude ? 32 - __builtin_clz(magnitude) : 0;
#else
        int n = 0;
        for (unsigned x = magnitude; x; x >>= 1) ++n;
#endif
        const auto code = table.bySymbol[(run << 4) | n];
        const unsigned suffix = v < 0 ? ((1u << n) - 1 - magnitude) : magnitude;
        put((static_cast<uint32_t>(code.value) << n) | suffix, code.count + n);
    }

    void finish() {
        if (pending) put((1u << (8 - pending)) - 1, 8 - pending);
        marker(0xd9);
    }
};

// Orthonormal 8-point DCT with Q13 cosine weights. The first pass saves
// four fractional bits. Transposing each pass restores row-major output.
#if defined(__aarch64__)
// Each lane runs one column of the scalar pass. With 8-bit input, the
// largest intermediate after pass 1 is 5792. Two butterfly stages fit in
// int16, but the DC sum of all eight rows must accumulate in int32.
template<int shift>
inline void pass(const int16_t* src, int16_t* dst) {
    constexpr int c1 = 4017, c2 = 3784, c3 = 3406, c4 = 2896;
    constexpr int c5 = 2276, c6 = 1567, c7 = 799;
    const auto pair = [](int16x8_t a, int ca, int16x8_t b, int cb) {
        const auto lo = vmlal_n_s16(vmull_n_s16(vget_low_s16(a), ca), vget_low_s16(b), cb);
        const auto hi = vmlal_high_n_s16(vmull_high_n_s16(a, ca), b, cb);
        return vcombine_s16(vmovn_s32(vrshrq_n_s32(lo, shift)), vmovn_s32(vrshrq_n_s32(hi, shift)));
    };
    const auto p0 = vld1q_s16(src),      p7 = vld1q_s16(src + 56);
    const auto p1 = vld1q_s16(src + 8),  p6 = vld1q_s16(src + 48);
    const auto p2 = vld1q_s16(src + 16), p5 = vld1q_s16(src + 40);
    const auto p3 = vld1q_s16(src + 24), p4 = vld1q_s16(src + 32);
    const auto a = vaddq_s16(p0, p7), b = vaddq_s16(p1, p6);
    const auto c = vaddq_s16(p2, p5), d = vaddq_s16(p3, p4);
    const auto e = vsubq_s16(p0, p7), f = vsubq_s16(p1, p6);
    const auto g = vsubq_s16(p2, p5), h = vsubq_s16(p3, p4);
    const auto odd = [=](int ce, int cf, int cg, int ch) {
        auto lo = vmlal_n_s16(vmull_n_s16(vget_low_s16(e), ce), vget_low_s16(f), cf);
        auto hi = vmlal_high_n_s16(vmull_high_n_s16(e, ce), f, cf);
        lo = vmlal_n_s16(vmlal_n_s16(lo, vget_low_s16(g), cg), vget_low_s16(h), ch);
        hi = vmlal_high_n_s16(vmlal_high_n_s16(hi, g, cg), h, ch);
        return vcombine_s16(vmovn_s32(vrshrq_n_s32(lo, shift)), vmovn_s32(vrshrq_n_s32(hi, shift)));
    };
    const auto ad = vaddq_s16(a, d), bc = vaddq_s16(b, c);
    const auto da = vsubq_s16(a, d), db = vsubq_s16(b, c);
    const int16x8_t rows[8] = {
        pair(ad, c4, bc, c4), odd(c1, c3, c5, c7),
        pair(da, c2, db, c6), odd(c3, -c7, -c1, -c5),
        pair(ad, c4, bc, -c4), odd(c5, -c1, c7, c3),
        pair(da, c6, db, -c2), odd(c7, -c5, c3, -c1)
    };
    // Transpose 8x8, first interleaving pairs, then groups of 4 and 8.
    int32x4_t pairs[8];
    for (int i = 0; i < 8; i += 2) {
        pairs[i] = vreinterpretq_s32_s16(vtrn1q_s16(rows[i], rows[i+1]));
        pairs[i+1] = vreinterpretq_s32_s16(vtrn2q_s16(rows[i], rows[i+1]));
    }
    for (int i = 0; i < 2; ++i) {
        const auto even = vreinterpretq_s16_s32(vtrn1q_s32(pairs[i], pairs[i+2]));
        const auto oddPair = vreinterpretq_s16_s32(vtrn2q_s32(pairs[i], pairs[i+2]));
        const auto evenHi = vreinterpretq_s16_s32(vtrn1q_s32(pairs[i+4], pairs[i+6]));
        const auto oddHi = vreinterpretq_s16_s32(vtrn2q_s32(pairs[i+4], pairs[i+6]));
        vst1q_s16(dst + 8 * i, vcombine_s16(vget_low_s16(even), vget_low_s16(evenHi)));
        vst1q_s16(dst + 8 * i + 16, vcombine_s16(vget_low_s16(oddPair), vget_low_s16(oddHi)));
        vst1q_s16(dst + 8 * i + 32, vcombine_s16(vget_high_s16(even), vget_high_s16(evenHi)));
        vst1q_s16(dst + 8 * i + 48, vcombine_s16(vget_high_s16(oddPair), vget_high_s16(oddHi)));
    }
}
#else
template<int shift>
inline void pass(const int16_t* src, int16_t* dst) {
    constexpr int c1 = 4017, c2 = 3784, c3 = 3406, c4 = 2896;
    constexpr int c5 = 2276, c6 = 1567, c7 = 799;
    const auto round = [](int n) { return static_cast<int16_t>((n + (1 << (shift - 1))) >> shift); };
    for (int x = 0; x < 8; ++x) {
        const auto* p = src + x;
        auto* row = dst + 8 * x;
        const int a = p[0] + p[56], b = p[8] + p[48], c = p[16] + p[40], d = p[24] + p[32];
        const int e = p[0] - p[56], f = p[8] - p[48], g = p[16] - p[40], h = p[24] - p[32];
        row[0] = round(c4 * ((a + d) + (b + c)));
        row[4] = round(c4 * ((a + d) - (b + c)));
        row[2] = round(c2 * (a - d) + c6 * (b - c));
        row[6] = round(c6 * (a - d) - c2 * (b - c));
        row[1] = round(c1 * e + c3 * f + c5 * g + c7 * h);
        row[3] = round(c3 * e - c7 * f - c1 * g - c5 * h);
        row[5] = round(c5 * e - c1 * f + c7 * g + c3 * h);
        row[7] = round(c7 * e - c5 * f + c3 * g - c1 * h);
    }
}

#endif

// Lossy background AC is quantized and reconstructed before coding.
// A 20-bit reciprocal is exact for integer division here: numerator <=
// 1151, step <= 255, hence the reciprocal error is less than 1 / step.
struct Step {
    uint16_t q;
    uint16_t zeroLimit;
    int reciprocal;

    int apply(int value) const {
        const int magnitude = value < 0 ? -value : value;
        // A coefficient rounds to zero iff |v| + floor(q/2) < q. Keep ties
        // for even steps, and skip both multiplies along the sparse AC tail.
        if (magnitude <= zeroLimit) return 0;
        return reconstruct(value);
    }

    int reconstruct(int value) const {
        const int magnitude = value < 0 ? -value : value;
        const int rounded = ((magnitude + q / 2) * reciprocal) >> 20;
        return value < 0 ? -rounded * q : rounded * q;
    }
};

void makeSteps(Step* steps, const uint8_t* base, int quality) {
    const int scale = quality < 50 ? 5000 / quality : 200 - 2 * quality;
    for (int i = 0; i < 64; ++i) {
        const int q = std::clamp((base[i] * scale + 50) / 100, 1, 255);
        steps[i] = {static_cast<uint16_t>(q), static_cast<uint16_t>((q - 1) / 2),
                    ((1 << 20) + q - 1) / q};
    }
}

struct QuantTable {
    Step steps[64];
#if defined(__aarch64__)
    alignas(16) uint8_t limits[64];
#endif

    QuantTable(const uint8_t* base, int quality) {
        makeSteps(steps, base, quality);
#if defined(__aarch64__)
        for (int i = 0; i < 64; ++i) limits[i] = static_cast<uint8_t>(steps[i].zeroLimit);
#endif
    }
};

#if defined(__aarch64__)
// Identify the surviving ACs before scalar quantization. Saturating |coefficient|
// to a byte preserves the strict comparison since every zero limit is <= 127.
// The original 16-bit values are still used for the actual amplitudes.
inline uint64_t acMask(const int16_t* data, const QuantTable* quant) {
    uint8x16x4_t magnitudes;
    for (int i = 0; i < 4; ++i) {
        const auto* row = data + 16 * i;
        const auto low = vqmovun_s16(vabsq_s16(vld1q_s16(row)));
        magnitudes.val[i] = vqmovun_high_s16(low, vabsq_s16(vld1q_s16(row + 8)));
    }
    // Each group of eight consecutive zigzag entries contributes a mask byte.
    constexpr uint8_t bits[] = {1,2,4,8,16,32,64,128,1,2,4,8,16,32,64,128};
    constexpr uint8_t exact[64] = {};
    const auto* limits = quant ? quant->limits : exact;
    uint8x16_t groups[4];
    for (int i = 0; i < 4; ++i) {
        const auto mag = vqtbl4q_u8(magnitudes, vld1q_u8(zigzag + 16 * i));
        groups[i] = vandq_u8(vcgtq_u8(mag, vld1q_u8(limits + 16 * i)), vld1q_u8(bits));
    }
    const auto pairs = vpaddq_u8(vpaddq_u8(groups[0], groups[1]), vpaddq_u8(groups[2], groups[3]));
    const auto bytes = vpadd_u8(vget_low_u8(pairs), vget_high_u8(pairs));
    return vget_lane_u64(vreinterpret_u64_u8(bytes), 0) & ~uint64_t{1}; // DC sent separately.
}
#endif

inline uint64_t load64(const uint8_t* p) {
    uint64_t value;
    std::memcpy(&value, p, sizeof(value));
    return value;
}

// Most dashboard backgrounds are flat. Test 8 samples per load (the two
// interleaved components together for NV21) and bypass both transforms.
template<bool vu, int stride = kWidth>
inline bool flat(const uint8_t* src) {
    uint64_t repeat;
    if constexpr (vu) {
        uint16_t pair;
        std::memcpy(&pair, src, sizeof(pair));
        repeat = 0x0001000100010001ULL * pair;
    } else {
        repeat = 0x0101010101010101ULL * src[0];
    }
    for (int y = 0; y < 8; ++y) {
        const auto* row = src + y * stride;
        if (load64(row) != repeat) return false;
        if constexpr (vu) if (load64(row + 8) != repeat) return false;
    }
    return true;
}

template<bool color>
inline void emitDC(Writer& w, int& predictor, int dc) {
    const int value = std::clamp(dc, -1024, 1023);
    w.amplitude(color ? cDC : yDC, 0, value - predictor);
    predictor = value;
}

template<bool color, bool planar = false>
void block(Writer& w, const uint8_t* src, bool uniform, int& predictor, const QuantTable* quant) {
    constexpr int stride = color && planar ? kWidth / 2 : kWidth;
    const Codes& table = color ? cAC : yAC;
    if (uniform) {
        emitDC<color>(w, predictor, (int(src[0]) - 128) * 8);
        w.symbol(table.bySymbol[0]);
        return;
    }

    alignas(16) int16_t data[64], scratch[64];
    for (int y = 0; y < 8; ++y) {
        const auto* row = src + y * stride;
        for (int x = 0; x < 8; ++x)
            data[y * 8 + x] = static_cast<int16_t>(int(row[x * (color && !planar ? 2 : 1)]) - 128);
    }
    pass<9>(data, scratch);
    pass<17>(scratch, data);
    // Keep DC at full precision everywhere to avoid steps at mask boundaries.
    emitDC<color>(w, predictor, data[0]);
    int next = 1;
#if defined(__aarch64__)
    for (uint64_t mask = acMask(data, quant); mask; mask &= mask - 1) {
        const int k = __builtin_ctzll(mask);
        int v = data[zigzag[k]];
        if (quant) v = quant->steps[k].reconstruct(v);
#else
    for (int k = 1; k < 64; ++k) {
        int v = data[zigzag[k]];
        if (quant) v = quant->steps[k].apply(v);
        if (!v) continue;
#endif
        int zeros = k - next;
        while (zeros >= 16) {
            w.symbol(table.bySymbol[0xf0]);
            zeros -= 16;
        }
        // Reconstructed AC can overshoot. Baseline AC allows ten magnitude bits.
        w.amplitude(table, zeros, std::clamp(v, -1023, 1023));
        next = k + 1;
    }
    if (next < 64) w.symbol(table.bySymbol[0]);
}
}  // namespace

bool encodePriorityJpeg(const uint8_t* yuv, int width, int height, const uint8_t* mask,
                        int quality, uint8_t* dst, size_t capacity, size_t* length,
                        bool planar) {
    if (!length) return false;
    *length = 0;
    if (!yuv || !mask || !dst || width != kWidth || height != kHeight ||
        quality < 1 || quality > 100 || capacity == 0) return false;
    Writer w{dst, capacity};
    w.header();
    if (w.overflow) return false;
    const QuantTable ySteps(luma, quality), cSteps(chroma, quality);
    int yDCValue = 0, cbDCValue = 0, crDCValue = 0;
    const auto* uv = yuv + kWidth * kHeight;
    for (int y = 0; y < kHeight; y += 16) {
        for (int x = 0; x < kWidth; x += 16) {
            const bool exact = *mask++ != 0 || quality == 100;
            const auto* qy = exact ? nullptr : &ySteps;
            const auto* qc = exact ? nullptr : &cSteps;
            const auto* pixel = yuv + y * kWidth + x;
            for (int dy : {0, 8}) {
                for (int dx : {0, 8}) {
                    const auto* src = pixel + dy * kWidth + dx;
                    block<false>(w, src, flat<false>(src), yDCValue, qy);
                }
            }
            if (planar) {
                const auto* cb = uv + (y / 2) * (kWidth / 2) + x / 2;
                const auto* cr = cb + kWidth * kHeight / 4;
                block<true, true>(w, cb, flat<false, kWidth / 2>(cb), cbDCValue, qc);
                block<true, true>(w, cr, flat<false, kWidth / 2>(cr), crDCValue, qc);
            } else {
                // NV21 stores Cr first. JPEG interleaves Cb, then Cr.
                const auto* vu = uv + (y / 2) * kWidth + x;
                const bool uniform = flat<true>(vu);
                block<true>(w, vu + 1, uniform, cbDCValue, qc);
                block<true>(w, vu, uniform, crDCValue, qc);
            }
            if (w.overflow) return false;
        }
    }
    w.finish();
    if (w.overflow) return false;
    *length = w.size;
    return true;
}
