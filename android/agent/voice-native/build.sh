#!/usr/bin/env bash
# Rebuilds src/main/jniLibs/arm64-v8a/libagentvoice.so, the engine that speaks Agent's answers.
#   ./build.sh         for the phone
#   ./build.sh host    the same code for this computer, to test it (prints the path)
# Needs git, cmake, a C++ compiler (host only), rustup's cargo with the aarch64-linux-android target, and an NDK (ANDROID_NDK).
# Sources and objects go to $AGENT_VOICE_BUILD, outside the checkout. JOBS limits how much is compiled at once.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
work=${AGENT_VOICE_BUILD:-$HOME/.cache/agent-voice-build}
ndk=${ANDROID_NDK:-$(printf '%s\n' "${ANDROID_HOME:-/opt/android-sdk}"/ndk/* | tail -n 1)}
target=${1:-phone}
api=33
jobs=${JOBS:-$(nproc)}

# DongLao-TTS v1.2.0 (its cpp/third_party/ggml is ggml d314a447da2df37401c19a97b6fa07d287fcf0ca, unchanged) and sea-g2p v0.10.0, the version the model learned with
donglao=fb4094bdf7621174ca3f630803187eb8ca365fdc
sea=dae5ca83ea45f356c43bdb70a1bcd42e8729ff16
rust=1.101.0

checkout() {  # directory, repository, commit
  [ -d "$work/$1" ] || { git init -q "$work/$1"; git -C "$work/$1" fetch -q --depth 1 "$2" "$3"; }
  git -C "$work/$1" checkout -q --force "$3" 2>/dev/null || { git -C "$work/$1" fetch -q --depth 1 "$2" "$3"; git -C "$work/$1" checkout -q --force "$3"; }
}
mkdir -p "$work"
checkout donglao https://github.com/DongLaoAI/donglao-tts.git $donglao
checkout sea-g2p https://github.com/pnnbao97/sea-g2p.git $sea
git -C "$work/sea-g2p" apply "$work/donglao/cpp/third_party/sea_g2p/patches/capi_phonemize_raw.patch"

out=$work/$target
common=(-DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF -DGGML_CCACHE=OFF -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF -DGGML_BUILD_TESTS=OFF -DGGML_BUILD_EXAMPLES=OFF)
hide="-fvisibility=hidden -ffunction-sections -fdata-sections -ffile-prefix-map=$work=."
if [ "$target" = host ]; then
  triple=x86_64-unknown-linux-gnu
  cxx=(c++ "-I${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}/include" "-I${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}/include/linux")
  args=(-DGGML_AVX2=ON -DGGML_FMA=ON -DGGML_F16C=ON -DGGML_BMI2=ON)
  libs=(-lpthread -ldl -lm)
  so=$out/libagentvoice.so
else
  triple=aarch64-linux-android
  bin=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin
  cxx=("$bin/$triple$api-clang++" -march=armv8.2-a+dotprod+fp16 -static-libstdc++ -Wl,-z,max-page-size=16384)
  # one build for the Fold6's Cortex-X4/A720/A520; ggml chooses i8mm only at compile time in a static library, so it stays off
  args=(-DCMAKE_TOOLCHAIN_FILE="$ndk/build/cmake/android.toolchain.cmake" -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$api -DANDROID_STL=c++_static
        -DGGML_CPU_ARM_ARCH=armv8.2-a+dotprod+fp16)
  libs=(-ldl -lm)
  so=$here/../src/main/jniLibs/arm64-v8a/libagentvoice.so
  export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$bin/$triple$api-clang
fi

cmake -S "$work/donglao/cpp" -B "$out/cmake" "${common[@]}" "${args[@]}" -DCMAKE_C_FLAGS="$hide" -DCMAKE_CXX_FLAGS="$hide"
cmake --build "$out/cmake" -j "$jobs" --target dtts

RUSTFLAGS="--remap-path-prefix=$work=. --remap-path-prefix=${CARGO_HOME:-$HOME/.cargo}=cargo --remap-path-prefix=${RUSTUP_HOME:-$HOME/.rustup}=rustup" \
  cargo "+$rust" rustc --manifest-path "$work/sea-g2p/Cargo.toml" --target-dir "$out/cargo" --locked --jobs "$jobs" --release --target $triple \
  --no-default-features --features capi --lib --crate-type staticlib

mkdir -p "$(dirname "$so")"
printf '{ global: Java_io_github_andrewhnn_agent_voice_Native_*; local: *; };\n' > "$out/exports"
# shellcheck disable=SC2046
"${cxx[@]}" -std=c++17 -O3 $hide -fPIC -shared -s -Wl,--gc-sections -Wl,--build-id=none -Wl,--no-undefined -Wl,--version-script="$out/exports" \
  -Wl,-soname,libagentvoice.so -I"$work/donglao/cpp/src" -I"$work/donglao/cpp/third_party/sea_g2p" -I"$work/donglao/cpp/third_party/ggml/include" \
  "$here/jni.cpp" -Wl,--start-group "$out/cmake/libdtts.a" $(find "$out/cmake" -name 'libggml*.a') "$out/cargo/$triple/release/libsea_g2p_rs.a" -Wl,--end-group \
  "${libs[@]}" -o "$so"
ls -l "$so"
