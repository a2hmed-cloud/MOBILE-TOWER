# MOBILE TOWER

Turn an Android phone into a local ARM64 desktop host, then connect from a tablet or computer browser to use a complete interactive desktop workspace.

## What is implemented
- **Android Host App (Kotlin + Jetpack Compose):**
  - Foreground service (`LocalHostService`) serving an authenticated HTTP/1.1 API and desktop shell on port `8765` over local Wi-Fi.
  - Per-session 8-character pairing code with constant-time verification and `mt_session` token/cookie authentication on all `/api/*` endpoints.
  - Alpine Linux ARM64 rootfs installer (`AlpineInstaller`) with `latest-releases.yaml` discovery, SHA-256 verification, and safe tar/symlink extraction.
  - Real Linux execution engine (`LinuxRuntimeManager`) supporting PRoot (`libproot.so` + `libproot_loader.so` built from official `proot-me/proot` source in CI) when bundled, and real Android POSIX shell (`/system/bin/sh`) execution inside the private workspace when PRoot binaries are not bundled.
  - Real Chromium browser host (`BrowserEngineManager`) backed by Android System WebView with multi-tab browsing, bookmarks, history, live frame streaming, fullscreen toggle, and pointer/scroll/keyboard input forwarding.
  - Real **Package Manager** (`PackageManager.kt`) with first-run **"Build Your Desktop"** wizard, on-disk verification of installed Alpine packages (`bash`, `chromium`, `firefox`, `qemu-x86_64`, `wine`), and `apk` update/upgrade commands.
  - Real **Download Manager** (`DownloadManager.kt`) with HTTP/HTTPS streaming, `Range`-based pause/resume, live speed/ETA progress, and SHA-256 checksum verification.
- **Desktop Web Environment (`app/src/main/assets/desktop/`):**
  - Crisp Lucide-style inline SVG vector icon system (zero emojis), translucent glass menu bar with Clock & Calendar popover, magnetic bottom Dock, draggable & 8-edge resizable windows, Spotlight launcher (`Ctrl+K`), Control Center, Notification Center, and Dark/Light themes.
  - **Linux Desktop Display (`display.js` + `DesktopDisplayManager.kt` + `WebSocketVncBridge.kt`):** Full HTML5 Canvas RFB 3.8 VNC client streamed over an authenticated RFC 6455 `/ws/vnc` WebSocket tunnel from TigerVNC (`Xvnc`) + XFCE4 inside Ubuntu 24.04 LTS ARM64 (`UbuntuDesktopInstaller.kt`), sharing `/home/tower` seamlessly.
  - **Files & Modular Preview System:** Multi-selection bulk operations, sorting, drag-drop upload, SHA-256 inspection, HTTP `206 Partial Content` media playback, safe ZIP/TAR/TAR.GZ/7Z inspection & extraction, sandboxed HTML preview, syntax-highlighted code editor, and real PE header inspector + Display launcher for Windows `.exe` files.
  - **Terminal:** Multi-tab interactive shell (`bash`, `ash`, or `sh (Android)`), optional persistent stdin/stdout stream mode, Tab autocomplete, Up/Down history, and `Ctrl+C` (`SIGINT`) handling. Only exposes `pwsh` if genuinely installed on disk.
  - **System Monitor:** Live CPU cores, load average, RAM/storage gauges, and process termination.

## Important limits & honesty notes
- **PRoot native binaries:** `libproot.so` and `libproot_loader.so` are compiled from upstream `termux/proot` and Samba `talloc` via `scripts/build-proot-arm64.sh` inside GitHub Actions (`.github/workflows/android-ci.yml`). If you compile locally without running the NDK script, the runtime runs in `ANDROID_SH` mode using `/system/bin/sh` and clearly reports that PRoot is not bundled.
- **PowerShell (`pwsh`):** Not installed by default; the terminal honestly labels the active shell (`bash`, `ash`, or `sh (Android)`) and only unlocks `pwsh` tabs if a real `pwsh` binary exists on disk.
- **Full Desktop & Windows `.exe` Apps/Games:** Install **Ubuntu 24.04 ARM64 Desktop Base**, **X11 + TigerVNC + XFCE4 Desktop**, and **Box64 + Wine WoW64** from **Package Manager** (requires a PRoot-bundled APK from GitHub Actions). Graphics run over software Mesa (`LIBGL_ALWAYS_SOFTWARE=1`) inside TigerVNC, which supports desktop apps and lightweight/2D DirectX/OpenGL `.exe` programs; heavy 3D AAA games are limited by software rendering without a native Turnip/VirGL Vulkan passthrough driver.
- **Network security:** Designed for a trusted local Wi-Fi network (LAN-only). Do not expose port `8765` directly to the public internet.
