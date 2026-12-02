# Third-Party Licenses

MOBILE TOWER uses and integrates the following open-source projects:

1. **PRoot** (`proot-me/proot`)
   - **License:** GNU General Public License v2.0 (GPL-2.0)
   - **Usage:** User-space `chroot` / `mount --bind` execution wrapper built from source for `arm64-v8a` via Android NDK (`scripts/build-proot-arm64.sh`).

2. **Samba talloc** (`https://www.samba.org/ftp/talloc/`)
   - **License:** GNU Lesser General Public License v3.0 (LGPL-3.0)
   - **Usage:** Hierarchical memory allocator linked by PRoot.

3. **Alpine Linux ARM64 Minirootfs** (`https://alpinelinux.org`)
   - **License:** MIT / GPL / various open-source licenses per package (`https://alpinelinux.org/about/`)
   - **Usage:** Minimal Linux ARM64 userspace filesystem downloaded directly from `dl-cdn.alpinelinux.org` and verified via SHA-256 checksum.

4. **Apache Commons Compress** (`org.apache.commons:commons-compress`)
   - **License:** Apache License 2.0
   - **Usage:** Streaming `.tar.gz` extraction with symlink and path validation.

5. **AndroidX / Jetpack Compose / Material 3**
   - **License:** Apache License 2.0
