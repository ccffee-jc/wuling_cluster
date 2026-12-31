#!/usr/bin/env python3
"""Regenerate the priority JPEG codebooks from tracked previews.

Requires Python 3, Pillow and a host C++17 compiler. Run from any directory:
  python3 headunit_adapter/android/tools/generate-priority-huffman.py
Pass --check to verify the tracked header without overwriting it.
The encoder's current codebooks are only used to transport symbol IDs. The
histograms and the new tables don't depend on the previous code lengths.
"""
import argparse
import heapq
import os
from collections import Counter
from pathlib import Path
import struct
import subprocess
import tempfile

from PIL import Image

ANDROID = Path(__file__).resolve().parents[1]
CPP = ANDROID / "core-renderer/src/main/cpp"
PREVIEWS = ANDROID.parents[1] / "docs/previews"
TABLES = {0: "dcY", 16: "acY", 1: "dcC", 17: "acC"}

# Train against the same conversion, DCT and quantization used in production.
# Cover both small colored indicators and protected text across the header.
HOST = r"""
#include "nv21.h"
#include "priority_jpeg.h"
#include <cstdio>
#include <cstdlib>

int main(int argc, char** argv) {
    constexpr int w = 1280, h = 480;
    static uint8_t rgba[w*h*4], vu[w*h*3/2], mask[80*30], dst[w*h*3];
    if (argc != 2 || fread(rgba, sizeof(rgba), 1, stdin) != 1) return 1;
    int32_t frame[] = {0, 0, w, h};
    convertNv21<false, true>(rgba, w*4, 0, 0, w, h, vu, frame, 1, nullptr);
    for (int row = 0; row < 4; ++row)
        for (int col = 24; col < 64; ++col)
            mask[row * 80 + col] = 1;
    size_t n;
    if (!encodePriorityJpeg(vu, w, h, mask, atoi(argv[1]), dst, sizeof(dst), &n)) return 2;
    return fwrite(dst, 1, n, stdout) == n ? 0 : 3;
}
"""


def observe(jpeg, histogram):
    """Walk the native encoder's single 4:2:0 scan, skipping magnitude bits."""
    tables = {}
    pos = 2
    while True:
        marker, length = struct.unpack_from(">HH", jpeg, pos)
        segment = jpeg[pos + 4:pos + length + 2]
        pos += length + 2
        if marker == 0xffda:
            break
        if marker == 0xffc4:
            table = tables[segment[0]] = {}
            code, i = 0, 17
            for width, count in enumerate(segment[1:17], 1):
                for symbol in segment[i:i + count]:
                    table[format(code, f"0{width}b")] = symbol
                    code += 1
                code *= 2
                i += count

    bits = "".join(f"{b:08b}" for b in jpeg[pos:-2].replace(b"\xff\0", b"\xff"))
    offset = 0

    def read(table):
        nonlocal offset
        for width in range(1, 17):
            symbol = tables[table].get(bits[offset:offset + width])
            if symbol is not None:
                histogram[table][symbol] += 1
                offset += width + (symbol & 15)
                return symbol
        raise ValueError("Invalid Huffman prefix")

    for _ in range(80 * 30):
        for channel in (0, 0, 0, 0, 1, 1):
            read(channel)
            k = 1
            while k < 64:
                symbol = read(channel + 16)
                if symbol == 0:
                    break
                k += 1 + (symbol >> 4)  # includes ZRL, which skips 16 entries
    assert 0 <= len(bits) - offset < 8 and all(b == "1" for b in bits[offset:])


def codebook(counts, ac):
    # Include every baseline symbol. Reserve the all-ones code with a dummy
    # leaf, then drop one code of maximum length before canonical ordering.
    symbols = [0, 240] + [16 * r + n for r in range(16) for n in range(1, 11)] if ac else list(range(12))
    assert set(counts) <= set(symbols)
    floor = 1
    while True:
        sizes = Counter()
        tree = [(max(counts[s], floor), [s]) for s in symbols] + [(1, [256])]
        heapq.heapify(tree)
        while len(tree) > 1:
            a, left = heapq.heappop(tree)
            b, right = heapq.heappop(tree)
            sizes.update(left + right)
            heapq.heappush(tree, (a + b, left + right))
        if max(sizes.values()) <= 16:
            break
        floor *= 2  # raise the minimum frequency until all codes fit in JPEG
    lengths = Counter(sizes.values())
    lengths[max(lengths)] -= 1
    ranked = sorted(symbols, key=lambda s: (-counts[s], s))
    assert sum(lengths.values()) == len(symbols)
    assert sum(n << (16 - width) for width, n in lengths.items()) < 65536
    return [lengths[i] for i in range(1, 17)], ranked


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--check", action="store_true", help="fail if the header needs regeneration")
    args = cli.parse_args()
    hist = {key: Counter() for key in TABLES}
    with tempfile.TemporaryDirectory() as tmp:
        binary = Path(tmp) / "sample"
        subprocess.run([os.getenv("CXX", "c++"), "-std=c++17", "-O2", "-I", CPP,
                        CPP / "priority_jpeg.cpp", "-x", "c++", "-", "-o", binary],
                       input=HOST.encode(), check=True)
        for scene in ("day", "night"):
            image = Image.open(PREVIEWS / f"default_theme_{scene}.png")
            assert image.size == (1280, 480)
            for q in (78, 88, 90, 95):
                jpeg = subprocess.check_output([binary, str(q)], input=image.convert("RGBA").tobytes())
                observe(jpeg, hist)
    lines = ["#pragma once", "", "// Generated by tools/generate-priority-huffman.py from the day and night previews.",
             "// Each DHT has sixteen length counts followed by symbols in canonical order."]
    for key, name in TABLES.items():
        lengths, symbols = codebook(hist[key], key >= 16)
        lines.append(f"constexpr uint8_t {name}[] = {{")
        lines.append("    " + ", ".join(map(str, lengths)) + ",")
        for i in range(0, len(symbols), 16):
            lines.append("    " + ", ".join(f"0x{s:02x}" for s in symbols[i:i + 16]) + ",")
        lines.append("};")
    target = CPP / "priority_huffman.h"
    generated = "\n".join(lines) + "\n"
    if args.check:
        if target.read_text(encoding="utf-8") != generated:
            raise SystemExit(f"Re-run {Path(__file__).name} to refresh {target.name}")
    else:
        target.write_text(generated, encoding="utf-8")


if __name__ == "__main__":
    main()
