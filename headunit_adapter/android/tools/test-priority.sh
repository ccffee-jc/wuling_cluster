#!/usr/bin/env bash
# Decode priority JPEGs with the same libjpeg-turbo version used for Android.
set -euo pipefail
cd "$(dirname "$0")/.."
base="$PWD/build/jpeg-comparison"
src="$base/libjpeg-turbo-3.1.3"
obj="$base/host"
if [[ ! -f "$src/CMakeLists.txt" ]]; then
    echo "Run tools/prepare-jpeg.sh first." >&2
    exit 1
fi
if [[ ! -f "$obj/libturbojpeg.a" ]]; then
    cmake -S "$src" -B "$obj" -DENABLE_SHARED=OFF -DWITH_TOOLS=OFF \
        -DWITH_TESTS=OFF -DCMAKE_BUILD_TYPE=Release
    cmake --build "$obj" --target turbojpeg-static --parallel 4
fi
cpp=core-renderer/src/main/cpp
"${CXX:-c++}" -std=c++17 -O2 -Wall -Wextra -Werror -I"$cpp" -I"$base" \
    "$cpp/priority_jpeg.cpp" core-renderer/src/test/cpp/priority_encoder_test.cpp \
    "$obj/libturbojpeg.a" -o "$obj/test-priority"
"$obj/test-priority"
