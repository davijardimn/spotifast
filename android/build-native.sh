#!/usr/bin/env bash
set -eu
cd "$(dirname "$0")"
ndk_bin="${ANDROID_NDK_HOME:?}/toolchains/llvm/prebuilt/linux-x86_64/bin"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$ndk_bin/aarch64-linux-android26-clang"
export CC_aarch64_linux_android="$CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER"
export CXX_aarch64_linux_android="$ndk_bin/aarch64-linux-android26-clang++"
export AR_aarch64_linux_android="$ndk_bin/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS="-C link-arg=-Wl,-z,max-page-size=16384"
cargo build --manifest-path native/Cargo.toml --locked --target aarch64-linux-android --release
mkdir -p app/build/generated/jniLibs/arm64-v8a
cp "${CARGO_TARGET_DIR:-native/target}/aarch64-linux-android/release/libspotifast_android.so" app/build/generated/jniLibs/arm64-v8a/
