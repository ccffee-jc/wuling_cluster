#pragma once

#include <array>
#include <cstddef>
#include <cstdint>
#include <turbojpeg.h>
#include <vector>
#include <memory>
#include "nv21.h"

// F510S: each 320 x 16 strip is exactly 20 complete 4:2:0 MCUs. The restart
// interval resets DC predictors and byte-aligns the next independent strip.
class RestartEncoder {
public:
    static constexpr int width = StripChanges::width;
    static constexpr int height = StripChanges::height;
    static constexpr int pixels = width * height;
    static constexpr int capacity = 384 * 1024;
    RestartEncoder();
    ~RestartEncoder();
    RestartEncoder(const RestartEncoder&) = delete;
    RestartEncoder& operator=(const RestartEncoder&) = delete;

    // A seed borrows the full I420 frame during compress. For patches, gather
    // selected strips under a short JNI lock and release it before compress.
    bool prepare(int quality, const StripChanges* changes);
    bool needsFullFrame() const { return seed; }
    void gather(const uint8_t* i420);
    bool compress(const uint8_t* fullFrame = nullptr);
    const std::vector<uint8_t>& bytes() const { return output; }
    int candidates() const { return candidateCount; }
    int changed() const { return selectedCount; }
    bool duplicate() const { return valid && !newBytes; }

private:
    static constexpr int stripW = StripChanges::stripW;
    static constexpr int stripH = StripChanges::stripH;
    static constexpr int cols = width / stripW;
    static constexpr int rows = height / stripH;
    static constexpr int total = cols * rows;
    static constexpr int interval = stripW / 16;

    tjhandle codec;
    uint8_t* jpeg = nullptr;
    // Normal patches use at most half a frame.
    std::unique_ptr<uint8_t[]> scratch;
    std::vector<uint8_t> header;
    std::vector<uint8_t> output;
    std::array<std::vector<uint8_t>, total> parts;
    std::array<int, total> selected{};
    int candidateCount = 0;
    int selectedCount = 0;
    bool newBytes = false;
    int lastQuality = 0;
    bool valid = false;
    bool seed = false;
    bool parse(size_t size, int w, int h);
};
