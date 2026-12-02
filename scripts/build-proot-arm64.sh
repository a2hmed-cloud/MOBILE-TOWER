#!/usr/bin/env bash
set -euo pipefail

# Builds talloc and proot (from official upstream sources) for Android ARM64 (arm64-v8a)
# and installs libproot.so, libproot_loader.so, and libtalloc.so into app/src/main/jniLibs/arm64-v8a/.

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
WORK_DIR="${TMPDIR:-/tmp}/mt-proot-build"
NDK_DIR="${ANDROID_NDK_HOME:-${ANDROID_NDK_ROOT:-}}"

if [[ -z "$NDK_DIR" ]]; then
  echo "ERROR: ANDROID_NDK_HOME or ANDROID_NDK_ROOT must be set." >&2
  exit 1
fi

HOST_TAG="$(uname -s | tr '[:upper:]' '[:lower:]')-$(uname -m)"
TOOLCHAIN="$NDK_DIR/toolchains/llvm/prebuilt/$HOST_TAG"
if [[ ! -d "$TOOLCHAIN" ]]; then
  TOOLCHAIN="$(find "$NDK_DIR/toolchains/llvm/prebuilt" -maxdepth 1 -mindepth 1 -type d | head -n1)"
fi

export CC="$TOOLCHAIN/bin/aarch64-linux-android31-clang"
export AR="$TOOLCHAIN/bin/llvm-ar"
export STRIP="$TOOLCHAIN/bin/llvm-strip"

rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR" "$JNILIBS_DIR"
cd "$WORK_DIR"

# 1. Build static libtalloc from official Samba release
TALLOC_VER="2.4.2"
curl -fsSL "https://www.samba.org/ftp/talloc/talloc-${TALLOC_VER}.tar.gz" -o talloc.tar.gz
tar xzf talloc.tar.gz
cd "talloc-${TALLOC_VER}"
$CC -O2 -fPIC -DHAVE_STRDUP=1 -I. -c talloc.c -o talloc.o
$AR rcs "$WORK_DIR/libtalloc.a" talloc.o

# 2. Build PRoot from official proot-me/proot
cd "$WORK_DIR"
git clone --depth 1 https://github.com/proot-me/proot.git proot-src
cd proot-src/src

make -j"$(nproc)" \
  CC="$CC" \
  LD="$CC" \
  STRIP="$STRIP" \
  CFLAGS="-O2 -I. -I$WORK_DIR/talloc-${TALLOC_VER} -D_FILE_OFFSET_BITS=64 -D_GNU_SOURCE -Wno-error" \
  LDFLAGS="-L$WORK_DIR -ltalloc -Wl,-z,noexecstack" \
  proot loader/loader

cp proot "$JNILIBS_DIR/libproot.so"
cp loader/loader "$JNILIBS_DIR/libproot_loader.so"
chmod 755 "$JNILIBS_DIR/libproot.so" "$JNILIBS_DIR/libproot_loader.so"
echo "Built ARM64 PRoot binaries into $JNILIBS_DIR"
