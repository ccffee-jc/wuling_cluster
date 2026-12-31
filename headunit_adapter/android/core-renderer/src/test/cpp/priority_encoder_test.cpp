// Pixel checks use raw 4:2:0 planes. RGB upsampling would mix adjacent MCUs.
#include "priority_jpeg.h"
#include <turbojpeg.h>

#include <algorithm>
#include <cassert>
#include <cstdio>
#include <random>
#include <vector>

using Bytes = std::vector<uint8_t>;
constexpr int width = 1280, height = 480, pixels = width * height;
constexpr int mcus = pixels / 256, capacity = 384 * 1024;

// Return the 16x16 mask index for a byte in any of the three I420 planes.
static int mcu(int offset) {
    const bool luma = offset < pixels;
    const int i = luma ? offset : (offset - pixels) % (pixels / 4);
    const int stride = luma ? width : width / 2;
    const int side = luma ? 16 : 8;
    return i / stride / side * (width / 16) + (i % stride) / side;
}

static Bytes encode(const Bytes& input, const Bytes& mask, int quality, bool planar) {
    Bytes out(capacity);
    size_t size = 0;
    assert(encodePriorityJpeg(input.data(), width, height, mask.data(), quality,
                              out.data(), out.size(), &size, planar));
    assert(size > 4 && size <= out.size());
    out.resize(size);
    assert(out[0] == 0xff && out[1] == 0xd8 && out[size-2] == 0xff && out.back() == 0xd9);
    return out;
}

static Bytes decode(const Bytes& jpeg) {
    auto decoder = tj3Init(TJINIT_DECOMPRESS);
    assert(decoder && !tj3Set(decoder, TJPARAM_STOPONWARNING, 1));
    assert(!tj3DecompressHeader(decoder, jpeg.data(), jpeg.size()));
    assert(tj3Get(decoder, TJPARAM_JPEGWIDTH) == width);
    assert(tj3Get(decoder, TJPARAM_JPEGHEIGHT) == height);
    assert(tj3Get(decoder, TJPARAM_SUBSAMP) == TJSAMP_420);
    assert(tj3Get(decoder, TJPARAM_PRECISION) == 8);
    assert(tj3Get(decoder, TJPARAM_PROGRESSIVE) == 0);
    Bytes out(pixels * 3 / 2);
    assert(!tj3DecompressToYUV8(decoder, jpeg.data(), jpeg.size(), out.data(), 1));
    tj3Destroy(decoder);
    return out;
}

static void checkLimits(const Bytes& nv, const Bytes& mask) {
    const auto expected = encode(nv, mask, 90, false);
    Bytes out(expected.size() + 1, 0xab);
    size_t n = 0;
    assert(encodePriorityJpeg(nv.data(), width, height, mask.data(), 90,
                              out.data(), expected.size(), &n));
    assert(n == expected.size() && out.back() == 0xab);
    assert(std::equal(expected.begin(), expected.end(), out.begin()));
    const auto fail = [&](const uint8_t* src, int w, int h, const uint8_t* m, int q,
                          uint8_t* dst, size_t limit) {
        std::fill(out.begin(), out.end(), 0xab);
        n = 42;
        assert(!encodePriorityJpeg(src, w, h, m, q, dst, limit, &n));
        assert(n == 0);
        assert(std::all_of(out.begin() + limit, out.end(), [](uint8_t b) { return b == 0xab; }));
    };
    for (size_t limit : {size_t(0), size_t(1), expected.size()/2, expected.size()-1})
        fail(nv.data(), width, height, mask.data(), 90, out.data(), limit);
    for (int q : {0, 101})
        fail(nv.data(), width, height, mask.data(), q, out.data(), expected.size());
    fail(nullptr, width, height, mask.data(), 90, out.data(), expected.size());
    fail(nv.data(), width, height, nullptr, 90, out.data(), expected.size());
    fail(nv.data(), width, height, mask.data(), 90, nullptr, expected.size());
    fail(nv.data(), width-1, height, mask.data(), 90, out.data(), expected.size());
    fail(nv.data(), width, height-1, mask.data(), 90, out.data(), expected.size());
    assert(!encodePriorityJpeg(nv.data(), width, height, mask.data(), 90,
                               out.data(), out.size(), nullptr));
}

int main() {
    std::mt19937 rng(42);
    Bytes i420(pixels * 3 / 2), mask(mcus), unprotected(mcus);
    for (int j = 0; j < mcus; ++j)
        mask[j] = (j % 13 == 0 || j == mcus-1) ? 0xff : 0;
    // Constrain noise to a subset of MCUs so even Q100 fits the receiver's budget.
    // Include flat blocks and blocks with only one non-uniform chroma plane.
    for (int i = 0; i < int(i420.size()); ++i) {
        const int j = mcu(i), plane = i < pixels ? 0 : 1 + (i - pixels) / (pixels / 4);
        const bool noisy = j % 13 <= 1 || j == mcus-1 || (j % 13 == 2 + plane);
        i420[i] = noisy ? uint8_t(rng()) : uint8_t(50 + 60 * plane);
    }
    Bytes nv = i420;
    for (int i = 0; i < pixels / 4; ++i) {
        nv[pixels + i*2] = i420[pixels + pixels/4 + i];
        nv[pixels + i*2 + 1] = i420[pixels + i];
    }
    const auto full = decode(encode(i420, unprotected, 100, true));
    int64_t fullError = 0;
    for (int i = 0; i < int(i420.size()); ++i) {
        const int diff = i420[i] - full[i];
        fullError += diff * diff;
    }
    assert(fullError < int64_t(i420.size())); // Q100 RMSE below one level
    int64_t previous = INT64_MAX;
    for (int q : {1, 50, 78, 88, 90, 95, 100}) {
        const auto encoded = encode(i420, mask, q, true);
        assert(encoded == encode(nv, mask, q, false));
        const auto mixed = decode(encoded);
        const auto base = decode(encode(i420, unprotected, q, true));
        int64_t error = 0;
        for (int i = 0; i < int(i420.size()); ++i) {
            assert(mixed[i] == (mask[mcu(i)] ? full[i] : base[i]));
            const int diff = i420[i] - mixed[i];
            error += diff * diff;
        }
        assert(error < previous);
        previous = error;
    }
    checkLimits(nv, mask);
    std::puts("Priority JPEG: NV21/I420 byte identity, Q100 protection, quality and bounds passed");
}
