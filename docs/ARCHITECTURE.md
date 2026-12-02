# Architecture

## System Components
1. **Android Host Service (`LocalHostService.kt`, `HttpProtocol.kt`, `SessionAuthManager.kt`)**
   - Binds TCP port `8765` on `0.0.0.0` (LAN-only default) inside a `specialUse` foreground service.
   - Issues an 8-character `SecureRandom` pairing code per session and exchanges it via `POST /api/auth/pair` or `?code=` for an `HttpOnly` session cookie (`mt_session`) / Bearer token.
   - Rejects unauthenticated `/api/*` requests with `HTTP 401`.
2. **Linux Runtime Manager (`LinuxRuntimeManager.kt`, `AlpineInstaller.kt`)**
   - Manages `filesDir/linux-rootfs`.
   - `PROOT_ALPINE` mode: executes `/bin/sh -c <cmd>` inside Alpine rootfs via `nativeLibraryDir/libproot.so` (built from `proot-me/proot` via Android NDK in CI).
   - `ANDROID_SH` mode: executes real POSIX processes via `/system/bin/sh -c <cmd>` inside the sandboxed rootfs workspace when `libproot.so` is not bundled, surfacing the exact mode honestly in UI and API responses.
   - Enforces bounded output capture (`512 KB`), command timeouts, and `Process.destroyForcibly()` termination.
3. **Terminal Process Manager (`TerminalProcessManager.kt`)**
   - Multi-session state (`cwd`, history, active process handle), safe directory traversal, Tab autocomplete from filesystem + `$PATH`, and PowerShell-inspired cmdlet aliases.
4. **Secure Filesystem API (`FilesystemApiHandler.kt`)**
   - Canonical path validation (`canonicalFile.toPath().startsWith(rootCanonical.toPath())`), null-byte rejection, symlink boundary checks, and protected system root guards.
   - Supports list, search, read preview, raw download, mkdir, touch, write, rename, copy, move, delete, and binary upload.
5. **Browser Integration (`BrowserEngineManager.kt`)**
   - Manages Android System WebView (Chromium) instances attached to `MainActivity`, supporting multi-tab navigation, bookmarks, history, file downloads into `/home/tower/Downloads`, JPEG frame capture, and click/scroll/text input forwarding.
6. **Desktop Web Client (`app/src/main/assets/desktop/`)**
   - Modular vanilla HTML/CSS/JS desktop shell: `wm.js` (Window Manager & Dock), `files.js` (File Manager), `terminal.js` (Terminal), `browser.js` (Chromium client), `apps.js` (Notes, Settings, About, Spotlight, Control Center, Notification Center).

## Authenticated API Surface
- `POST /api/auth/pair` · `GET /api/auth/status` · `POST /api/auth/logout`
- `GET /api/system/status` · `POST /api/runtime/selftest` · `POST /api/runtime/install-alpine` · `POST /api/notifications/clear`
- `GET /api/files/{list,search,read,download}` · `POST /api/files/{mkdir,touch,write,rename,copy,move,delete,upload}`
- `GET /api/terminal/{sessions,complete}` · `POST /api/terminal/{sessions,exec,terminate}`
- `GET /api/browser/{state,frame}` · `POST /api/browser/{tab,navigate,action,input,bookmark}`
