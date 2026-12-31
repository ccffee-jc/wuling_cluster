// Host regression using the same conversion and libjpeg-turbo API as the NDK build.
#include "restart_encoder.h"
#include <algorithm>
#include <cassert>
#include <cstdio>
#include <random>

using E = RestartEncoder;
using Bytes = std::vector<uint8_t>;

static void compare(const Bytes& nv, E& cached, const StripChanges* changes, int quality,
                    int expected) {
    // Convert the NV21 reference independently of production conversion.
    Bytes planar(nv.size());
    std::copy_n(nv.begin(), E::pixels, planar.begin());
    for (int i = 0; i < E::pixels / 4; ++i) {
        planar[E::pixels + i] = nv[E::pixels + 2 * i + 1];
        planar[E::pixels + E::pixels / 4 + i] = nv[E::pixels + 2 * i];
    }
    assert(cached.prepare(quality, changes));
    assert(cached.changed() == expected);
    if (cached.needsFullFrame()) {
        assert(cached.compress(planar.data()));
    } else {
        cached.gather(planar.data());
        assert(cached.compress());
    }
    if (expected == 0) assert(cached.duplicate());

    // Use an independent full-frame compression to check strip packing, the
    // DRI and RST markers, the precision setting and the seed path.
    auto codec = tj3Init(TJINIT_COMPRESS);
    assert(codec && !tj3Set(codec, TJPARAM_SUBSAMP, TJSAMP_420));
    assert(!tj3Set(codec, TJPARAM_QUALITY, quality));
    assert(!tj3Set(codec, TJPARAM_FASTDCT, 0));
    assert(!tj3Set(codec, TJPARAM_RESTARTBLOCKS, 20));
    unsigned char* jpeg = nullptr;
    size_t size = 0;
    assert(!tj3CompressFromYUV8(codec, planar.data(), E::width, 1, E::height, &jpeg, &size));
    assert(cached.bytes().size() == size);
    assert(std::equal(cached.bytes().begin(), cached.bytes().end(), jpeg));
    tj3Free(jpeg);
    tj3Destroy(codec);
}

// The priority grid stores eight row-pair bits per MCU. Enabling one
// pair must not alter neighboring rows, including after partial updates.
static void selectiveEdgeProtection() {
    constexpr int w = 48, h = 16, n = w * h, stride = (w + 4) * 4;
    Bytes rgba(stride * (h + 2), 0), legacy(n * 3 / 2), planar(legacy), all(legacy);
    // One saturated red pixel in each 2x2 cell, with nonzero bitmap offsets.
    for (int y = 0; y < h; y += 2)
        for (int x = 0; x < w; x += 2) rgba[(y + 1) * stride + (x + 2) * 4] = 255;
    const int32_t full[] = {0, 0, w, h}, patch[] = {14, 2, 34, 4};
    uint8_t mask[3] = {0, 2, 0x80};
    convertNv21<false, true>(rgba.data(), stride, 2, 1, w, h, legacy.data(), full, 1, nullptr);
    auto convert = [&](Bytes& out, const int32_t* rect) {
        convertYuv420<false, true, true>(rgba.data(), stride, 2, 1, w, h, out.data(),
                                          rect, 1, nullptr, mask, 32);
    };
    convert(planar, full);
    assert(std::equal(legacy.begin(), legacy.begin() + n, planar.begin()));
    for (int i = 0; i < n / 4; ++i) {
        const int y = i / (w / 2), x = i % (w / 2);
        const bool protectedPair = (y == 1 && x >= 8 && x < 16) || (y == 7 && x >= 16);
        // Red VU is 156/119 before blending. Both channels use the same limit.
        assert(planar[n + i] == (protectedPair ? legacy[n + 2*i + 1] : blendNeutral(119, 32)));
        assert(planar[n + n / 4 + i] == (protectedPair ? legacy[n + 2*i] : blendNeutral(156, 32)));
    }
    mask[1] = 0;
    convert(planar, patch);
    convert(all, full);
    assert(planar == all);
}

int main() {
    selectiveEdgeProtection();
    E cached;
    const int stride = E::width * 4 + 16;
    Bytes rgba(stride * E::height, 0), nv(E::pixels * 3 / 2), full(nv);
    Bytes i420(nv);
    std::mt19937 rng(42);
    const int32_t big[] = {0,0,E::width,E::height};
    const auto convert = [&](const int32_t* rects, int count) {
        StripChanges changes;
        StripChanges planarChanges;
        const auto previous = nv;
        // Include deliberately stale chroma entries injected by the tests below.
        std::copy_n(nv.begin(), E::pixels, i420.begin());
        for (int i = 0; i < E::pixels / 4; ++i) {
            i420[E::pixels + i] = nv[E::pixels + 2*i + 1];
            i420[E::pixels + E::pixels / 4 + i] = nv[E::pixels + 2*i];
        }
        convertYuv420<true, false, true>(rgba.data(), stride, 0, 0, E::width, E::height,
                                         i420.data(), rects, count, &planarChanges, nullptr, 32);
        convertNv21<true>(rgba.data(), stride, 0, 0, E::width, E::height, nv.data(),
                          rects, count, &changes);
        convertNv21<false>(rgba.data(), stride, 0, 0, E::width, E::height, full.data(),
                           big, 1, nullptr);
        assert(full == nv);
        assert(std::equal(i420.begin(), i420.begin() + E::pixels, nv.begin()));
        for (int i = 0; i < E::pixels / 4; ++i) {
            assert(i420[E::pixels + i] == nv[E::pixels + 2*i + 1]);
            assert(i420[E::pixels + E::pixels / 4 + i] == nv[E::pixels + 2*i]);
        }
        assert(std::equal(changes.flags, changes.flags + StripChanges::count, planarChanges.flags));
        // Independent oracle scans the entire Y and VU planes, including unchanged pixels.
        bool changed[StripChanges::count]{};
        for (int i = 0; i < E::pixels * 3 / 2; ++i) {
            if (previous[i] == nv[i]) continue;
            int row = i < E::pixels ? i / E::width : (i - E::pixels) / E::width * 2;
            changed[(row / 16) * 4 + (i % E::width) / 320] = true;
        }
        for (int i = 0; i < StripChanges::count; ++i)
            assert((changes.flags[i] == 2) == changed[i]);
        return changes;
    };
    convert(big, 1);
    for (int frame = 0; frame < 160; ++frame) {
        const int quality = frame < 80 ? 78 : 89;
        const int x = (rng() % 1120) & ~1, y = (rng() % 398) & ~1;
        const int32_t rects[] = {x, y, x+160, y+82, 1278, 478, 1280, 480};
        for (int j = 0; j < 82; ++j) {
            const uint8_t g = uint8_t(rng()), b = uint8_t(rng());
            auto* start = rgba.data() + (y+j)*stride + x*4;
            for (int i = 0; i < 160; ++i) {
                start[i*4] = uint8_t(frame+16);
                start[i*4+1] = g;
                start[i*4+2] = b;
            }
        }
        rgba[(E::height-1)*stride + (E::width-1)*4] = uint8_t(frame);
        const auto changes = convert(rects, 2);
        const int expected = std::count(changes.flags, changes.flags + StripChanges::count, 2);
        assert(expected < 20);
        compare(nv, cached, &changes, quality, frame == 0 || frame == 80 ? 120 : expected);
    }
    auto changes = convert(big, 1);
    compare(nv, cached, &changes, 89, 0);
    assert(cached.candidates() == 120);
    for (const int i : {0, E::pixels-1, E::pixels, E::pixels+1, int(nv.size())-1}) {
        nv[i] ^= 255;
        changes = convert(big, 1);  // stale Y, V or U, even if the other planes match
        assert(std::count(changes.flags, changes.flags + StripChanges::count, 2) == 1);
        nv[i] ^= 255;
        compare(nv, cached, &changes, 89, 1);
        nv[i] ^= 255;
        compare(nv, cached, &changes, 89, 1);
    }
    changes = {};
    std::fill_n(changes.flags, 60, 2);
    compare(nv, cached, &changes, 89, 60);
    changes.flags[60] = 2;
    assert(!cached.prepare(89, &changes) && !cached.duplicate());
    compare(nv, cached, &changes, 89, 120);
    changes.flags[1] = 3;
    assert(!cached.prepare(89, &changes));
    assert(!cached.prepare(0, nullptr));
    assert(!cached.prepare(101, nullptr));

    std::fill(nv.begin(), nv.end(), 128);
    compare(nv, cached, nullptr, 89, 120);
    changes = {};
    changes.flags[5] = 2;
    nv[E::width * 16 + 320] = 129;
    compare(nv, cached, &changes, 89, 1);
    assert(cached.duplicate()); // quantized away
    nv[E::width * 16 + 320] = 220;
    compare(nv, cached, &changes, 89, 1);
    assert(!cached.duplicate());
    compare(nv, cached, nullptr, 89, 120);
    assert(!cached.duplicate());
    // An invalid or oversized seed invalidates the cache. Even a one-strip
    // change on the next frame must re-establish the entire image.
    assert(cached.prepare(95, nullptr) && cached.needsFullFrame());
    assert(!cached.compress());
    Bytes noisy(nv.size());
    for (auto& value : noisy) value = static_cast<uint8_t>(rng());
    assert(cached.prepare(95, &changes) && cached.needsFullFrame());
    assert(!cached.compress(noisy.data()));
    compare(nv, cached, &changes, 95, 120);
    std::puts("160/160 incremental I420 JPEGs match full NV21 references; boundaries and resets passed");
}
