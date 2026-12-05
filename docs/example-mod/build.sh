#!/bin/sh
# Build libhellomod.so (arm64) with the Android NDK, then copy it to the
# loader's mods folder on the phone with adb. Needs ANDROID_NDK_HOME set.
set -e
: "${ANDROID_NDK_HOME:?set ANDROID_NDK_HOME to your NDK dir}"
TOOLCHAIN="$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin"
BUILD_DIR="$(pwd)/build"
cmake -S . -B "$BUILD_DIR" \
    -DCMAKE_TOOLCHAIN_FILE="$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake" \
    -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-26 \
    -DANDROID_STL=c++_shared \
    -DCMAKE_BUILD_TYPE=Release
cmake --build "$BUILD_DIR"
echo "Built: $BUILD_DIR/libhellomod.so"
echo "Install (debug build, no root):"
echo "  adb push $BUILD_DIR/libhellomod.so /data/local/tmp/libhellomod.so"
echo "  adb shell run-as git.example.subwayloader cp /data/local/tmp/libhellomod.so files/mods/libhellomod.so"
echo "Or import it from inside the app: Unity Loader -> Import Mod (.so)"
