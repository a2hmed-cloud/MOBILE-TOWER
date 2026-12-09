#!/usr/bin/env bash
set -euo pipefail

# Cross-compiles Samba talloc (including lib/replace via Waf) and termux/proot
# from official upstream sources for Android ARM64 (arm64-v8a / API 31),
# installing libproot.so and libproot_loader.so into app/src/main/jniLibs/arm64-v8a/.

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
JNILIBS_DIR="$ROOT_DIR/app/src/main/jniLibs/arm64-v8a"
WORK_DIR="${TMPDIR:-/tmp}/mt-proot-build"
TALLOC_PREFIX="$WORK_DIR/talloc-install"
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
export CXX="$TOOLCHAIN/bin/aarch64-linux-android31-clang++"
export LD="$CC"
export AR="$TOOLCHAIN/bin/llvm-ar"
export RANLIB="$TOOLCHAIN/bin/llvm-ranlib"
export STRIP="$TOOLCHAIN/bin/llvm-strip"
export OBJCOPY="$TOOLCHAIN/bin/llvm-objcopy"
export OBJDUMP="$TOOLCHAIN/bin/llvm-objdump"

rm -rf "$WORK_DIR"
mkdir -p "$WORK_DIR" "$TALLOC_PREFIX/lib/pkgconfig" "$TALLOC_PREFIX/include" "$JNILIBS_DIR"
cd "$WORK_DIR"

# 1. Cross-compile talloc + lib/replace using Samba's Waf build system
TALLOC_VER="2.4.2"
curl -fsSL "https://www.samba.org/ftp/talloc/talloc-${TALLOC_VER}.tar.gz" -o talloc.tar.gz
tar xzf talloc.tar.gz
cd "talloc-${TALLOC_VER}"

cat > "$WORK_DIR/cross-answers.txt" <<'EOF'
Checking uname sysname type: "Linux"
Checking uname machine type: "aarch64"
Checking uname release type: "dontcare"
Checking uname version type: "dontcare"
Checking simple C program: OK
building library support: OK
Checking for large file support: OK
Checking for -D_FILE_OFFSET_BITS=64: OK
Checking for WORDS_BIGENDIAN: OK
Checking for C99 vsnprintf: OK
Checking for HAVE_SECURE_MKSTEMP: OK
rpath library support: OK
-Wl,--version-script support: FAIL
Checking correct behavior of strtoll: OK
Checking for working strptime: OK
Checking correct behavior of strptime: OK
Checking for HAVE_IFACE_GETIFADDRS: OK
Checking for HAVE_IFACE_IFCONF: OK
Checking for HAVE_IFACE_IFREQ: OK
Checking getconf LFS_CFLAGS: NO
Checking for large file support without additional flags: OK
Checking for HAVE_SHARED_MMAP: OK
Checking for HAVE_MREMAP: OK
Checking for HAVE_INCOHERENT_MMAP: NO
Checking getconf large file support flags work: OK
Checking value of NSIG: "65"
Checking value of _NSIG: "65"
Checking value of SIGRTMAX: "64"
Checking value of SIGRTMIN: "36"
Checking for small off_t: NO
Checking for working mmap: OK
Checking for strnlen: OK
Checking for HAVE_LITTLE_ENDIAN - little endian: OK
Checking for HAVE_BIG_ENDIAN - big endian: NO
Checking whether setreuid is available: OK
Checking whether setresuid is available: OK
Checking whether seteuid is available: OK
Checking whether setuidx is available: NO
Checking whether fcntl locking is available: OK
Checking whether fcntl lock supports open file description locks: OK
Checking whether the realpath function allows a NULL argument: OK
Checking for ftruncate extend: OK
Checking for POSIX capabilities: NO
Checking whether we can use Linux thread-specific credentials: NO
Checking for the maximum value of the 'time_t' type: OK
Checking for __attribute__ constructor: OK
Checking for __attribute__ destructor: OK
Checking for __attribute__ format: OK
Checking for __attribute__ unused: OK
EOF

# Samba Waf requires a deterministic Python hash seed for cross-compilation.
export PYTHONHASHSEED=1

export CFLAGS="-O2 -fPIC -D_GNU_SOURCE"
export LDFLAGS="-Wl,-z,noexecstack"

if ! python3 ./buildtools/bin/waf configure \
  --prefix="$TALLOC_PREFIX" \
  --disable-python \
  --disable-rpath \
  --cross-compile \
  --cross-answers="$WORK_DIR/cross-answers.txt"; then
  echo "=== Waf cross-answers snapshot ===" >&2
  cat "$WORK_DIR/cross-answers.txt" >&2 || true
  echo "=== Waf config.log tail ===" >&2
  tail -n 60 bin/config.log >&2 || true
  exit 1
fi

python3 ./buildtools/bin/waf build -j"$(nproc)"
python3 ./buildtools/bin/waf install

# Package Waf-compiled talloc + lib/replace objects as static libtalloc.a
# so libproot.so has no external versioned libtalloc.so.2 runtime dependency on Android.
mapfile -t TALLOC_OBJS < <(find bin/default -maxdepth 4 -type f -name '*.o' ! -name '*test*' ! -name '*pytalloc*')
if [[ ${#TALLOC_OBJS[@]} -eq 0 ]]; then
  echo "ERROR: No compiled talloc object files found under bin/default" >&2
  exit 1
fi

rm -f "$TALLOC_PREFIX/lib"/libtalloc.so*
"$AR" rcs "$TALLOC_PREFIX/lib/libtalloc.a" "${TALLOC_OBJS[@]}"
"$RANLIB" "$TALLOC_PREFIX/lib/libtalloc.a"
cp -f talloc.h "$TALLOC_PREFIX/include/talloc.h"

cat > "$TALLOC_PREFIX/lib/pkgconfig/talloc.pc" <<EOF
prefix=$TALLOC_PREFIX
exec_prefix=\${prefix}
libdir=\${exec_prefix}/lib
includedir=\${prefix}/include

Name: talloc
Description: A hierarchical pool based memory system with destructors
Version: $TALLOC_VER
Libs: -L\${libdir} -ltalloc
Cflags: -I\${includedir}
EOF

# 2. Build PRoot and its unbundled Android loader from termux/proot
cd "$WORK_DIR"
git clone --depth 1 https://github.com/termux/proot.git proot-src
cd proot-src/src

# The upstream ashmem_memfd extension uses strcmp/memset but omits string.h.
# Patch the source at build time instead of carrying a fork of PRoot.
ASHMEM_SOURCE="extension/ashmem_memfd/ashmem_memfd.c"
if [[ -f "$ASHMEM_SOURCE" ]] && ! grep -q '^#include <string.h>' "$ASHMEM_SOURCE"; then
  sed -i '1i#include <string.h>' "$ASHMEM_SOURCE"
fi

export PKG_CONFIG_PATH="$TALLOC_PREFIX/lib/pkgconfig"
export PROOT_UNBUNDLE_LOADER="/data/local/tmp/proot-loader"
# PRoot includes talloc headers from the isolated cross-build prefix.
export CPPFLAGS="-DARG_MAX=131072 -I$TALLOC_PREFIX/include"
export CFLAGS="${CFLAGS:-} -I$TALLOC_PREFIX/include"
export CFLAGS="-O2"
# Make the freshly built static talloc archive visible to every PRoot link step.
export LDFLAGS="-L$TALLOC_PREFIX/lib -Wl,-z,noexecstack"
export LIBRARY_PATH="$TALLOC_PREFIX/lib${LIBRARY_PATH:+:$LIBRARY_PATH}"

make -f GNUmakefile -j"$(nproc)" V=1 proot loader/loader

"$STRIP" --strip-unneeded proot || true
"$STRIP" --strip-unneeded loader/loader || true

cp proot "$JNILIBS_DIR/libproot.so"
cp loader/loader "$JNILIBS_DIR/libproot_loader.so"
chmod 755 "$JNILIBS_DIR/libproot.so" "$JNILIBS_DIR/libproot_loader.so"

echo "=== Verifying built ARM64 ELF binaries ==="
file "$JNILIBS_DIR/libproot.so" "$JNILIBS_DIR/libproot_loader.so"
if command -v readelf >/dev/null 2>&1; then
  readelf -h "$JNILIBS_DIR/libproot.so" | grep -E "Class:|Machine:|Type:"
  readelf -d "$JNILIBS_DIR/libproot.so" | grep -E "NEEDED" || true
fi
echo "Built ARM64 PRoot binaries into $JNILIBS_DIR"
