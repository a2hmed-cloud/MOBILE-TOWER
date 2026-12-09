# Architecture

## System Components
1. **Android Host Service (`LocalHostService.kt`, `HttpProtocol.kt`, `SessionAuthManager.kt`)**
   - Binds TCP port `8765` on `0.0.0.0` (LAN-only default) inside a `specialUse` foreground service.
   - Issues an 8-character `SecureRandom` pairing code per session and exchanges it via `POST /api/auth/pair` or `?code=` for an `HttpOnly` session cookie (`mt_session`) / Bearer token.
   - Supports HTTP `206 Partial Content` byte-range streaming (`HttpProtocol.sendFileInline`) and `X-Content-Type-Options: nosniff` + `Content-Security-Policy: sandbox` headers for untrusted file previews.
2. **Linux Runtime Manager (`LinuxRuntimeManager.kt`, `AlpineInstaller.kt`)**
   - Manages `filesDir/linux-rootfs`.
   - `PROOT_ALPINE` mode: executes `bash` or `/bin/sh` inside Alpine rootfs via `nativeLibraryDir/libproot.so`.
   - `ANDROID_SH` mode: executes real POSIX processes via `/system/bin/sh` when `libproot.so` is not bundled, surfacing the exact mode honestly in UI and API responses.
3. **Terminal Process Manager (`TerminalProcessManager.kt`)**
   - Manages multi-tab shell sessions with both command execution (`cd`/`pwd`, autocomplete, bounded output, timeouts) and persistent interactive stdin/stdout streaming (`spawnInteractiveShell`, `writeInteractiveInput`, `readInteractiveOutput`, `SIGINT`/`SIGKILL`), strictly gating `pwsh` behind disk binary detection.
4. **Package Manager (`PackageManager.kt`) & Download Manager (`DownloadManager.kt`)**
   - `PackageManager` tracks `wizardCompleted`, verifies rootfs/APK binaries (`bash`, `chromium`, `firefox`, `qemu-x86_64`, `wine`) directly on disk, manages built-in desktop modules, and runs `apk update` / `apk upgrade`.
   - `DownloadManager` performs chunked HTTP/HTTPS downloads to verified sandbox paths with `.part` resume via HTTP `Range`, live speed/ETA tracking, and SHA-256 verification.
5. **Secure Filesystem API & Previews (`FilesystemApiHandler.kt`)**
   - Canonical path validation, null-byte rejection, symlink boundary checks, protected system root guards, SHA-256 metadata, real DOS/COFF PE `.exe` header parsing, and safe ZIP/TAR/TAR.GZ/7Z listing and ZipSlip-safe extraction via Apache Commons Compress.
6. **Linux Desktop Display & Box64/Wine (`UbuntuDesktopInstaller.kt`, `DesktopDisplayManager.kt`, `WebSocketVncBridge.kt`, `display.js`)**
   - `UbuntuDesktopInstaller` fetches official Canonical Ubuntu 24.04 LTS ARM64 base tarballs verified against `SHA256SUMS`, preserves GNU tar hardlinks/symlinks safely, and shares `/home/tower` via PRoot bind-mount.
   - `DesktopDisplayManager` launches `Xvnc` (`DISPLAY=:1`, `127.0.0.1:5901`) + XFCE4/Openbox sessions and runs GUI Linux apps or Windows `.exe`/`.msi` binaries through `Box64 + Wine WoW64`.
   - `WebSocketVncBridge` performs RFC 6455 WebSocket handshake and pumps binary RFB frames directly to `display.js` HTML5 `<canvas>`.
7. **Desktop Web Client (`app/src/main/assets/desktop/`)**
   - Modular vanilla HTML/CSS/JS shell with zero emojis (inline vector SVG icon system in `icons.js`): `wm.js`, `display.js`, `preview.js`, `packages.js`, `downloads.js`, `sysmon.js`, `files.js`, `terminal.js`, `browser.js`, `apps.js`.

## Authenticated API Surface
- `POST /api/auth/pair` · `GET /api/auth/status` · `POST /api/auth/logout`
- `GET /api/system/{status,metrics}` · `POST /api/runtime/{selftest,install-alpine}` · `POST /api/notifications/clear`
- `GET /api/files/{list,search,info,read,raw,archive-list,download}` · `POST /api/files/{mkdir,touch,write,rename,copy,move,delete,upload,archive-extract}`
- `GET /api/terminal/{sessions,read,complete}` · `POST /api/terminal/{sessions,exec,write,signal,terminate}`
- `GET /api/packages/catalog` · `POST /api/packages/{install,remove,check-updates,update-all,wizard}`
- `GET /api/downloads/list` · `POST /api/downloads/{start,pause,resume,cancel,retry,remove}`
- `GET /api/browser/{state,frame}` · `POST /api/browser/{tab,navigate,action,input,bookmark}`
- `GET /ws/vnc` (WebSocket) · `GET /api/display/{status,logs}` · `POST /api/display/{start,stop,launch,logs/clear}`
