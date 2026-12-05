#!/usr/bin/env bash
# Cross-compiles the native runtimes Trinity runs as child processes:
#   llama-server     (llama.cpp, OpenAI-compatible inference server, RPC client for sharding)
#   ggml-rpc-server  (llama.cpp RPC worker: lends this phone's RAM/CPU to a sharded model)
#   whisper-server   (whisper.cpp speech-to-text server, model kept in memory)
# for Android arm64 in three CPU variants and copies them to app/src/main/jniLibs as lib*.so,
# because nativeLibraryDir is the only directory an app may execute files from.
#
# Approach adapted from DistAI (MIT, https://github.com/alex8819/DistAi, native/build-android.sh).
# Upstream versions are pinned in native/UPSTREAM.lock and documented in docs/UPSTREAM.md.
set -euo pipefail

HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$HERE/.."
OUT="$ROOT/app/src/main/jniLibs/arm64-v8a"
SRC_DIR="$HERE/src"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/AppData/Local/Android/Sdk}}"
NDK="${ANDROID_NDK:-$( (ls -d "$SDK"/ndk/* 2>/dev/null || true) | sort -V | tail -1)}"
[ -d "$NDK" ] || { echo "Android NDK not found (set ANDROID_NDK)"; exit 1; }
PRE="$(ls -d "$NDK"/toolchains/llvm/prebuilt/* | head -1)"
CMAKE_BIN="$( (ls -d "$SDK"/cmake/*/bin 2>/dev/null || true) | sort -V | tail -1)"
[ -n "$CMAKE_BIN" ] && PATH="$CMAKE_BIN:$PATH"
winpath() { if command -v cygpath >/dev/null; then cygpath -m "$1"; else echo "$1"; fi; }
JOBS="${JOBS:-$(nproc)}"
API=26
ONLY="${ONLY:-llama,rpc,whisper}"

# shellcheck disable=SC1091
source "$HERE/UPSTREAM.lock"

fetch() { # name url commit
  local dir="$SRC_DIR/$1"
  if [ ! -d "$dir/.git" ]; then
    mkdir -p "$dir"
    git -C "$dir" init -q
    git -C "$dir" remote add origin "$2"
  fi
  if [ "$(git -C "$dir" rev-parse HEAD 2>/dev/null || true)" != "$3" ]; then
    git -C "$dir" fetch -q --depth 1 origin "$3"
    git -C "$dir" checkout -q --force FETCH_HEAD
  fi
}
fetch llama.cpp https://github.com/ggml-org/llama.cpp.git "$LLAMA_CPP_COMMIT"
fetch whisper.cpp https://github.com/ggml-org/whisper.cpp.git "$WHISPER_CPP_COMMIT"

# Trinity/DistAI patches on llama.cpp (applied once; skipped if already applied)
for p in "$HERE"/patches/llama.cpp/*.patch; do
  [ -e "$p" ] || continue
  git -C "$SRC_DIR/llama.cpp" apply --reverse --check "$p" 2>/dev/null || git -C "$SRC_DIR/llama.cpp" apply "$p"
done

# stdout/stderr unbuffered so the app reads child-process logs in real time
UNBUF="$HERE/build/unbuffer.o"; mkdir -p "$HERE/build"
"$PRE/bin/clang" --target=aarch64-linux-android$API -O2 -c "$HERE/unbuffer.c" -o "$UNBUF"

declare -A VARIANTS=(
  [v8]="armv8-a"
  [v82]="armv8.2-a+dotprod+fp16"
  [v86]="armv8.6-a+dotprod+fp16+i8mm"
)
COMMON=(
  -G Ninja
  -DCMAKE_TOOLCHAIN_FILE="$(winpath "$NDK")/build/cmake/android.toolchain.cmake"
  -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-$API -DANDROID_STL=c++_static
  -DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON
  -DCMAKE_BUILD_TYPE=Release -DBUILD_SHARED_LIBS=OFF
  -DCMAKE_EXE_LINKER_FLAGS="$(winpath "$UNBUF") -Wl,-z,max-page-size=16384"
  -DGGML_OPENMP=OFF -DGGML_NATIVE=OFF
)

mkdir -p "$OUT"
for v in v8 v82 v86; do
  arch="${VARIANTS[$v]}"
  if [[ "$ONLY" == *llama* || "$ONLY" == *rpc* ]]; then
    b="$HERE/build/llama-$v"
    echo "=== llama.cpp $v ($arch) ==="
    cmake -S "$SRC_DIR/llama.cpp" -B "$b" "${COMMON[@]}" \
      -DGGML_RPC=ON -DGGML_LLAMAFILE=ON -DGGML_CPU_ARM_ARCH="$arch" \
      -DLLAMA_OPENSSL=OFF -DLLAMA_BUILD_TESTS=OFF -DLLAMA_BUILD_EXAMPLES=OFF \
      -DLLAMA_BUILD_UI=OFF -DLLAMA_USE_PREBUILT_UI=OFF -DLLAMA_SUBPROCESS=OFF \
      > "$b.cmake.log" 2>&1 || { tail -40 "$b.cmake.log"; exit 1; }
    cmake --build "$b" --target llama-server ggml-rpc-server -j"$JOBS" > "$b.build.log" 2>&1 \
      || { grep -m20 -B2 -A8 "error" "$b.build.log"; exit 1; }
    "$PRE/bin/llvm-strip" -o "$OUT/libllamaserver_$v.so" "$b/bin/llama-server"
    "$PRE/bin/llvm-strip" -o "$OUT/librpcserver_$v.so" "$b/bin/ggml-rpc-server"
  fi
  if [[ "$ONLY" == *whisper* ]]; then
    b="$HERE/build/whisper-$v"
    echo "=== whisper.cpp $v ($arch) ==="
    cmake -S "$SRC_DIR/whisper.cpp" -B "$b" "${COMMON[@]}" \
      -DGGML_CPU_ARM_ARCH="$arch" \
      -DWHISPER_BUILD_TESTS=OFF -DWHISPER_BUILD_EXAMPLES=ON -DWHISPER_BUILD_SERVER=ON \
      -DWHISPER_SDL2=OFF -DWHISPER_CURL=OFF \
      > "$b.cmake.log" 2>&1 || { tail -40 "$b.cmake.log"; exit 1; }
    cmake --build "$b" --target whisper-server -j"$JOBS" > "$b.build.log" 2>&1 \
      || { grep -m20 -B2 -A8 "error" "$b.build.log"; exit 1; }
    "$PRE/bin/llvm-strip" -o "$OUT/libwhisperserver_$v.so" "$b/bin/whisper-server"
  fi
done
ls -l "$OUT"
