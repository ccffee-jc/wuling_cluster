#pragma once

#include <cstddef>
#include <cstdint>

// Input is a complete 1280x480 NV21 or planar I420 (Y, Cb, Cr) frame. One nonzero byte per protected
// 16x16 MCU, row-major (80x30). Only the first *length bytes are valid on
// success. On failure *length is zero and callers must discard the output.
bool encodePriorityJpeg(const uint8_t* yuv, int width, int height, const uint8_t* mask,
                        int quality, uint8_t* dst, size_t capacity, size_t* length,
                        bool planar = false);
