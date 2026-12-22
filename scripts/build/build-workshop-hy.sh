#!/usr/bin/env bash
set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/../.." && pwd -P)
source_dir=${1:-${TML_LLAMA_SOURCE_DIR:-}}
ndk=${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-${NDK:-}}}
if [[ $# -gt 1 || ! -f "$source_dir/include/llama.h" ]]; then
    echo 'Usage: bash scripts/build/build-workshop-hy.sh /path/to/llama.cpp' >&2
    exit 2
fi
if [[ ! -f "$ndk/build/cmake/android.toolchain.cmake" ]]; then
    echo 'Set ANDROID_NDK_HOME to the Android NDK directory.' >&2
    exit 2
fi
source_dir=$(cd -- "$source_dir" && pwd -P)
ndk=$(cd -- "$ndk" && pwd -P)
build="$root/build/workshop-hy"
cmake -S "$root/android/native/workshop-hy" -B "$build" -G Ninja \
    -DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-28 -DANDROID_STL=c++_shared \
    -DCMAKE_BUILD_TYPE=Release -DTML_LLAMA_SOURCE_DIR="$source_dir"
cmake --build "$build" --target workshop_hy --parallel "${CMAKE_BUILD_PARALLEL_LEVEL:-2}"

library="$build/jniLibs/arm64-v8a/libworkshop_hy.so"
if command -v readelf >/dev/null; then
    reader=readelf
else
    readers=("$ndk"/toolchains/llvm/prebuilt/*/bin/llvm-readelf)
    reader=${readers[0]}
fi
symbols=$("$reader" --dyn-syms --wide "$library")
for method in openNative inferNative closeNative; do
    name="Java_app_com_tmlpocket_feature_launcher_ui_WorkshopModel_$method"
    if ! grep -Eq "GLOBAL +DEFAULT +[0-9]+ +${name}$" <<< "$symbols"; then
        echo "Missing JNI export: $name" >&2
        exit 1
    fi
done
needed=$("$reader" -d "$library")
if grep -Eq 'NEEDED.*lib(llama|ggml|omp)' <<< "$needed"; then
    echo 'Unexpected shared inference dependency.' >&2
    exit 1
fi
printf 'Verified %s\n' "$library"
