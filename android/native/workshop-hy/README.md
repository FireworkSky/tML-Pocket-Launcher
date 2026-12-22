# Offline Workshop translation JNI

The optional `workshop_hy` target builds for Android API 28+, `arm64-v8a`. Its CPU backend requires ARMv8.2-A with dot product and FP16 vector arithmetic. It uses the launcher's `libc++_shared.so`; llama.cpp and its CPU backend are linked statically. No translation model is fetched or bundled.

## Standalone build

Use Git, Bash, Ninja, CMake 3.22.1 or newer and the Android NDK from [Development](../../../docs/development.md). From the repository root, set `ANDROID_NDK_HOME` to the NDK directory. Use a clean, separate checkout of the pinned llama.cpp revision, not an installed library or the latest branch:

```bash
export TML_LLAMA_SOURCE_DIR="$PWD/build/deps/llama.cpp"
git clone --no-checkout https://github.com/ggml-org/llama.cpp.git "$TML_LLAMA_SOURCE_DIR"
git -C "$TML_LLAMA_SOURCE_DIR" checkout --detach f5e6915c28f10330885fcb9243a93ae98d3115ab
bash scripts/build/build-workshop-hy.sh
```

An existing checkout at that revision also works: pass its directory as the script's sole argument. The script builds offline, checks the three JNI exports and rejects dynamic inference dependencies. `CMAKE_BUILD_PARALLEL_LEVEL` controls parallelism (default: 2).

The standalone output is `build/workshop-hy/jniLibs/arm64-v8a/libworkshop_hy.so`. It is not automatically copied into the app. For a source build inside the launcher, the parent Android CMake project can call `add_subdirectory(workshop-hy)` for ARM64 with `TML_LLAMA_SOURCE_DIR` set to the absolute checkout path. Do not package the standalone output a second time. Keep the dependency's license notice with distributed builds.

## Runtime checks

- Check that the ARM64 APK contains `lib/arm64-v8a/libworkshop_hy.so` and `lib/arm64-v8a/libc++_shared.so`. No ARM32 translation library is provided.
- On a supported device, import a verified pack. Open a Workshop entry, switch between the original and its translation, and change entries while a request is active. A cancelled or incomplete result must not replace the current text.
- Confirm that a failed import leaves the prior pack usable. The launcher must handle an absent optional library separately from the `cpu` error reported by `openNative` on unsupported hardware.

`app.com.tmlpocket.feature.launcher.ui.WorkshopModel` owns each handle on a single worker. It passes UTF-8 bytes, not JNI modified UTF-8. `inferNative` polls `BooleanSupplier.getAsBoolean()` and returns null on cancellation or incomplete output. Finish the outstanding call before `closeNative` and never reuse a closed handle.
