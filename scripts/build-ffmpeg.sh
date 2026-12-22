#!/usr/bin/env bash
# Compila um FFmpeg mínimo (arm64-v8a, Android API 26+) com apenas demuxers/muxers/parsers/bsfs
# necessários para copiar/remuxar streams (sem rede, sem encoders, sem decoders).
# O binário resultante é empacotado como app/src/main/jniLibs/arm64-v8a/libffmpeg.so
set -euo pipefail

FFMPEG_VERSION="${FFMPEG_VERSION:-7.1}"
ANDROID_API="${ANDROID_API:-26}"
OUT_DIR="${1:-app/src/main/jniLibs/arm64-v8a}"
WORK="${RUNNER_TEMP:-/tmp}/nexo-ffmpeg-build"

NDK="${ANDROID_NDK_HOME:-${ANDROID_NDK_LATEST_HOME:-}}"
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  for d in "$ANDROID_HOME/ndk"/* "$ANDROID_SDK_ROOT/ndk"/* /usr/local/lib/android/sdk/ndk/*; do
    if [ -d "$d" ]; then NDK="$d"; fi
  done
fi
if [ -z "$NDK" ] || [ ! -d "$NDK" ]; then
  echo "ERRO: NDK não encontrado" >&2
  exit 1
fi
echo "NDK: $NDK"

HOST_TAG="linux-x86_64"
TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
if [ ! -d "$TOOLCHAIN" ]; then
  HOST_TAG="$(ls "$NDK/toolchains/llvm/prebuilt" | head -n1)"
  TOOLCHAIN="$NDK/toolchains/llvm/prebuilt/$HOST_TAG"
fi
CC="$TOOLCHAIN/bin/aarch64-linux-android${ANDROID_API}-clang"
if [ ! -x "$CC" ]; then
  CC="$(ls "$TOOLCHAIN"/bin/aarch64-linux-android*-clang | sort -V | head -n1)"
fi
CXX="${CC%clang}clang++"
AR="$TOOLCHAIN/bin/llvm-ar"
NM="$TOOLCHAIN/bin/llvm-nm"
RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
STRIP="$TOOLCHAIN/bin/llvm-strip"
SYSROOT="$TOOLCHAIN/sysroot"

mkdir -p "$WORK"
cd "$WORK"
if [ ! -d "ffmpeg-$FFMPEG_VERSION" ]; then
  echo "Baixando FFmpeg $FFMPEG_VERSION…"
  curl -fsSL --retry 3 "https://ffmpeg.org/releases/ffmpeg-${FFMPEG_VERSION}.tar.xz" -o ffmpeg.tar.xz
  tar xf ffmpeg.tar.xz
fi
cd "ffmpeg-$FFMPEG_VERSION"

./configure \
  --prefix="$WORK/prefix" \
  --enable-cross-compile \
  --target-os=android \
  --arch=aarch64 \
  --cpu=armv8-a \
  --cc="$CC" \
  --cxx="$CXX" \
  --ar="$AR" \
  --nm="$NM" \
  --ranlib="$RANLIB" \
  --strip="$STRIP" \
  --sysroot="$SYSROOT" \
  --enable-static \
  --disable-shared \
  --enable-pic \
  --enable-small \
  --disable-doc \
  --disable-debug \
  --disable-symver \
  --disable-ffplay \
  --enable-ffmpeg \
  --disable-ffprobe \
  --disable-avdevice \
  --disable-avfilter \
  --disable-postproc \
  --disable-swscale \
  --disable-swresample \
  --disable-network \
  --disable-autodetect \
  --disable-everything \
  --extra-cflags="-Os -ffunction-sections -fdata-sections -fno-asynchronous-unwind-tables" \
  --extra-ldflags="-Wl,--gc-sections" \
  --enable-protocol=file,pipe \
  --enable-demuxer=flv,live_flv,mov,matroska,ogg,mpegts,aac,mp3,image2,mjpeg \
  --enable-muxer=mp4,mov,ipod,matroska,webm,segment,ogg,mp3,adts \
  --enable-parser=h264,hevc,aac,mpeg4video,vp9,av1,opus,vorbis,flac,mjpeg \
  --enable-bsf=extract_extradata,aac_adtstoasc,h264_mp4toannexb,hevc_mp4toannexb,vp9_superframe,av1_frame_merge,setts,dump_extra

make -j"$(nproc)" ffmpeg
"$STRIP" --strip-all ffmpeg || true
ls -la ffmpeg
"$STRIP" -g0 ffmpeg 2>/dev/null || true

ROOT_DIR="$(cd -P "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
if [ ! -d "$ROOT_DIR/$OUT_DIR" ] && [ -d "$ROOT_DIR/app" ]; then
  mkdir -p "$ROOT_DIR/$OUT_DIR"
  DEST="$ROOT_DIR/$OUT_DIR/libffmpeg.so"
else
  mkdir -p "$OUT_DIR"
  DEST="$OUT_DIR/libffmpeg.so"
fi
cp ffmpeg "$DEST"
chmod 644 "$DEST"
echo "FFmpeg pronto: $DEST ($(stat -c%s "$DEST") bytes)"
