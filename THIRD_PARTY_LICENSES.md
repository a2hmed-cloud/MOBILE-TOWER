# Third-Party Licenses

MOBILE TOWER uses and integrates the following open-source projects:

1. **PRoot (Android / Termux fork)** (`termux/proot`, derived from `proot-me/proot`)
   - **License:** GNU General Public License v2.0 (GPL-2.0)
   - **Usage:** User-space `chroot` / `mount --bind` execution wrapper and unbundled Android W^X loader (`libproot.so`, `libproot_loader.so`) cross-compiled from source for `arm64-v8a` via Android NDK (`scripts/build-proot-arm64.sh`).

2. **Samba talloc & lib/replace** (`https://www.samba.org/ftp/talloc/`)
   - **License:** GNU Lesser General Public License v3.0 (LGPL-3.0)
   - **Usage:** Hierarchical pool-based memory allocator and Samba `lib/replace` portability headers/objects, configured via Waf and linked statically (`libtalloc.a`) into `libproot.so`.

3. **Waf Build System** (bundled inside Samba `talloc` source archive)
   - **License:** BSD 3-Clause License
   - **Usage:** Build-time configuration and compilation tool only (not distributed in the APK).

4. **Alpine Linux ARM64 Minirootfs** (`https://alpinelinux.org`)
   - **License:** MIT / GPL / various open-source licenses per package (`https://alpinelinux.org/about/`)
   - **Usage:** Minimal Linux ARM64 userspace filesystem downloaded directly from `dl-cdn.alpinelinux.org` and verified via SHA-256 checksum.

5. **Apache Commons Compress** (`org.apache.commons:commons-compress`)
   - **License:** Apache License 2.0
   - **Usage:** Streaming `.tar.gz` extraction with symlink and path validation.

6. **AndroidX / Jetpack Compose / Material 3**
   - **License:** Apache License 2.0
