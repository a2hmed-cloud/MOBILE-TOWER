# MOBILE TOWER

Turn an Android phone into a local desktop host, then connect from a tablet or computer browser to use a complete interactive desktop workspace.

## What is implemented
- **Android Host App (Kotlin + Jetpack Compose):**
  - Foreground service (`LocalHostService`) serving an authenticated HTTP/1.1 API and desktop shell on port `8765` over local Wi-Fi.
  - Per-session 8-character pairing code with constant-time verification and `mt_session` token/cookie authentication on all `/api/*` endpoints.
  - Alpine Linux ARM64 rootfs installer (`AlpineInstaller`) with `latest-releases.yaml` discovery, SHA-256 verification, and safe tar/symlink extraction.
  - Real Linux execution engine (`LinuxRuntimeManager`) supporting PRoot (`libproot.so` + `libproot_loader.so` built from official `proot-me/proot` source in CI) when bundled, and real Android POSIX shell (`/system/bin/sh`) execution inside the private workspace when PRoot binaries are not bundled.
  - Real Chromium browser host (`BrowserEngineManager`) backed by Android System WebView with multi-tab browsing, bookmarks, history, download manager (saving to `/home/tower/Downloads`), live frame streaming, and pointer/scroll/text input forwarding.
- **Desktop Web Environment (`app/src/main/assets/desktop/`):**
  - Translucent glass menu bar, magnetic bottom Dock, draggable & 8-edge resizable windows with traffic-light controls, Spotlight launcher (`Ctrl+K`), Control Center, Notification Center, and Dark/Light themes.
  - **Files:** Real Linux filesystem manager with breadcrumbs, list/grid views, search, folder/file creation, rename, copy, move, delete, upload, and download.
  - **Terminal:** PowerShell-inspired multi-session Linux terminal with command history, Tab autocomplete, syntax highlighting, working directory tracking, and process termination (`Ctrl+C`).
  - **Browser:** Multi-tab Chromium WebView remote window with address bar, bookmarks, history, downloads, and input forwarding.
  - **Notes & System Settings:** Real file editor and live runtime diagnostics (`/bin/sh -c "uname -m && echo MOBILE_TOWER_READY"` self-test).

## Important limits & honesty notes
- **PRoot native binaries:** `libproot.so` and `libproot_loader.so` are compiled from upstream `proot-me/proot` and Samba `talloc` via `scripts/build-proot-arm64.sh` inside GitHub Actions (`.github/workflows/android-ci.yml`). If you compile locally without running the NDK script, the runtime runs in `ANDROID_SH` mode using `/system/bin/sh` and clearly reports that PRoot is not bundled.
- **PowerShell:** The terminal is a **PowerShell-inspired Linux shell** with cmdlet-style aliases (`Get-ChildItem`, `Set-Location`, etc.) unless `pwsh` is explicitly installed in the Alpine rootfs.
- **Network security:** Designed for a trusted local Wi-Fi network (LAN-only). Do not expose port `8765` directly to the public internet.
- **Windows EXE compatibility:** Not implemented or claimed.
