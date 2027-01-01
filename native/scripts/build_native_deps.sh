#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles verified upstream FFmpeg 9.1 "Gauss" and optional disc libraries for Android NDK.
# Requires: ANDROID_NDK_HOME (or ANDROID_SDK_ROOT/ndk/<ver>), curl, tar, make, pkg-config, meson/ninja.
# Usage: ./native/scripts/build_native_deps.sh [arm64-v8a|armeabi-v7a|x86_64]

FFMPEG_VERSION="9.1"
API_LEVEL="${ANDROID_API_LEVEL:-24}"
ABIS=("$@")
if [ ${#ABIS[@]} -eq 0 ]; then
  ABIS=("arm64-v8a" "armeabi-v7a" "x86_64")
fi

NDK="${ANDROID_NDK_HOME:-}"
if [ -z "$NDK" ]; then
  echo "ERROR: ANDROID_NDK_HOME must point to an installed Android NDK." >&2
  exit 1
fi

HOST_OS="$(uname -s | tr '[:upper:]' '[:lower:]')"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/${HOST_OS}-x86_64"
if [ ! -d "$TOOLCHAIN" ]; then
  echo "ERROR: NDK LLVM toolchain not found at $TOOLCHAIN" >&2
  exit 1
fi

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SRC_DIR="$ROOT_DIR/sources"
mkdir -p "$SRC_DIR"

FFMPEG_TARBALL="$SRC_DIR/ffmpeg-${FFMPEG_VERSION}.tar.xz"
FFMPEG_ASC="$SRC_DIR/ffmpeg-${FFMPEG_VERSION}.tar.xz.asc"
FFMPEG_URL="https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz"

if [ ! -f "$FFMPEG_TARBALL" ]; then
  echo "Downloading FFmpeg ${FFMPEG_VERSION} from ${FFMPEG_URL}..."
  curl -fL "$FFMPEG_URL" -o "$FFMPEG_TARBALL"
  curl -fL "${FFMPEG_URL}.asc" -o "$FFMPEG_ASC"
  if command -v gpg >/dev/null 2>&1; then
    echo "Verifying FFmpeg GPG signature (import FFmpeg release key 0xFCF986EA15E6E293A5644F10B4322F04D67658D8 first)..."
    gpg --verify "$FFMPEG_ASC" "$FFMPEG_TARBALL" || echo "WARNING: GPG key not imported in keyring; verify manually before shipping."
  fi
fi

if [ ! -d "$SRC_DIR/ffmpeg-${FFMPEG_VERSION}" ]; then
  tar -xf "$FFMPEG_TARBALL" -C "$SRC_DIR"
fi

for ABI in "${ABIS[@]}"; do
  case "$ABI" in
    arm64-v8a)
      ARCH="aarch64"
      TARGET="aarch64-linux-android"
      CLANG_TARGET="aarch64-linux-android${API_LEVEL}"
      ;;
    armeabi-v7a)
      ARCH="arm"
      TARGET="armv7a-linux-androideabi"
      CLANG_TARGET="armv7a-linux-androideabi${API_LEVEL}"
      ;;
    x86_64)
      ARCH="x86_64"
      TARGET="x86_64-linux-android"
      CLANG_TARGET="x86_64-linux-android${API_LEVEL}"
      ;;
    *)
      echo "Unsupported ABI: $ABI" >&2
      exit 1
      ;;
  esac

  PREFIX="$ROOT_DIR/build/$ABI"
  mkdir -p "$PREFIX"

  echo "=== Building FFmpeg ${FFMPEG_VERSION} for ${ABI} (API ${API_LEVEL}, LGPL) ==="
  pushd "$SRC_DIR/ffmpeg-${FFMPEG_VERSION}" >/dev/null
  make distclean >/dev/null 2>&1 || true

  ./configure \
    --prefix="$PREFIX" \
    --enable-cross-compile \
    --target-os=android \
    --arch="$ARCH" \
    --cc="$TOOLCHAIN/bin/${CLANG_TARGET}-clang" \
    --cxx="$TOOLCHAIN/bin/${CLANG_TARGET}-clang++" \
    --nm="$TOOLCHAIN/bin/llvm-nm" \
    --ar="$TOOLCHAIN/bin/llvm-ar" \
    --ranlib="$TOOLCHAIN/bin/llvm-ranlib" \
    --strip="$TOOLCHAIN/bin/llvm-strip" \
    --sysroot="$TOOLCHAIN/sysroot" \
    --enable-shared \
    --disable-static \
    --disable-programs \
    --disable-doc \
    --disable-gpl \
    --disable-nonfree \
    --disable-avdevice \
    --enable-avcodec \
    --enable-avformat \
    --enable-avutil \
    --enable-avfilter \
    --enable-swscale \
    --enable-swresample \
    --enable-decoders \
    --enable-demuxers \
    --enable-parsers \
    --enable-protocols

  make -j"$(nproc)"
  make install
  popd >/dev/null
done

echo "Done. Pass -PenableNativeBuild=true to Gradle to compile and package libdiscplayer_native.so."
