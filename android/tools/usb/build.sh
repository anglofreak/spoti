#!/usr/bin/env bash
# Spotishit - an open music player framework.
# Copyright (C) 2026 Spotishit contributors. Portions are derived from the
# upstream projects listed in NOTICE.md, whose authors retain their copyright.
#
# This file is part of Spotishit and is distributed under the terms of the
# GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
# the project root. Spotishit is not affiliated with, endorsed by, or
# sponsored by any music streaming service.
#
# Builds libspotdac.so, the native side of the bit-perfect outputs, from
# app/src/main/cpp/dac and libusb into app/src/main/jniLibs.
#
# Usage:  NDK=/path/to/android-ndk-r30 LIBUSB=/path/to/libusb-1.0.27 tools/usb/build.sh [ABI:TARGET OUTPUT]
#   LIBUSB  the unpacked release https://github.com/libusb/libusb/releases/tag/v1.0.27
#           (libusb-1.0.27.tar.bz2, SHA-256 ffaa41d741a8a3bee244ac8e54a72ea05bf2879663c098c82fc5757853441575)
#   ABI:TARGET OUTPUT  builds one library elsewhere, such as x86_64:x86_64-linux-android for an emulator
#         NDK=... tools/usb/build.sh check TARGET OUTPUT
#   builds tests/packet_clock_check.c for TARGET, such as aarch64-linux-android; run OUTPUT on a device
set -euo pipefail

API=26
ANDROID="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
SOURCES="$ANDROID/app/src/main/cpp/dac"

CLANG="$(ls "$NDK"/toolchains/llvm/prebuilt/*/bin/clang{,.exe} 2>/dev/null | head -1)"
FLAGS=(-std=gnu11 -O2 -fPIC -fvisibility=hidden -ffunction-sections -fdata-sections)

if [ "${1:-}" = check ]; then
  "$CLANG" --target="$2$API" "${FLAGS[@]}" -Wall -Wextra -I"$SOURCES" "$ANDROID/tools/usb/tests/packet_clock_check.c" -lm -o "$3"
  exit
fi

build() {
  local target="$1$API" out="$2" work
  work="$(mktemp -d)"
  local objects=()
  # The source list and the config.h that libusb has for Android (android/jni/libusb.mk), without
  # its log texts.
  sed 's/^#define ENABLE_LOGGING 1$//' "$LIBUSB/android/config.h" > "$work/config.h"
  for name in core descriptor hotplug io sync strerror os/linux_usbfs os/events_posix os/threads_posix os/linux_netlink; do
    local object="$work/$(basename "$name").o"
    "$CLANG" --target="$target" "${FLAGS[@]}" -w \
      -I"$work" -I"$LIBUSB/libusb" -I"$LIBUSB/libusb/os" -c "$LIBUSB/libusb/$name.c" -o "$object"
    objects+=("$object")
  done
  for name in usb_output built_in_output; do
    "$CLANG" --target="$target" "${FLAGS[@]}" -Wall -Wextra -Wno-unused-parameter \
      -I"$LIBUSB/libusb" -c "$SOURCES/$name.c" -o "$work/$name.o"
    objects+=("$work/$name.o")
  done
  "$CLANG" --target="$target" -shared -s "${objects[@]}" -laaudio -llog -ldl \
    -Wl,--gc-sections -Wl,--no-undefined -Wl,-z,max-page-size=16384 -Wl,-soname,libspotdac.so -o "$out"
  rm -rf "$work"
}

if [ $# -eq 2 ]; then
  build "${1#*:}" "$2"
  exit
fi
for target in arm64-v8a:aarch64-linux-android armeabi-v7a:armv7a-linux-androideabi; do
  build "${target#*:}" "$ANDROID/app/src/main/jniLibs/${target%%:*}/libspotdac.so"
done
(cd "$ANDROID/app/src/main/jniLibs" && sha256sum */libspotdac.so)
