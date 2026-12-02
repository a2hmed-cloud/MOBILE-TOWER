# MOBILE TOWER

Turn an Android phone into a small Linux-powered computer host, then use a tablet browser as its display and input device.

> **Status: prototype scaffold.** This repository is the starting point, not a working Windows/EXE emulator yet.

## Target device
- Android 12+
- ARM64 Android phone (initial target: Snapdragon 662, 8 GB RAM, 128 GB storage)
- Tablet browser on the same Wi-Fi network

## Product plan
1. Android host app starts/stops a local desktop session.
2. Linux ARM64 userspace provides the desktop environment and services.
3. A browser client connects to the phone over the local network.
4. Remote display/input is provided by a browser-compatible streaming stack.
5. Wine + Box64 may run *some* Windows applications; compatibility and performance are not guaranteed.

## Important limitations
- This does **not** install or boot Microsoft Windows.
- `.exe` support depends on CPU architecture, Windows APIs, graphics, drivers, and available memory.
- The Snapdragon 662 is ARM64. Many Windows programs are x86/x64 and need translation; games and demanding apps may be too slow or incompatible.
- Keep the host server LAN-only by default. Do not expose it to the public internet without authentication and transport security.

## Repository layout
- `web/` — initial browser desktop shell
- `docs/` — architecture and implementation notes
- `.github/workflows/` — CI placeholder for future Android APK build

## Next milestone
Build the Android host service and connect the browser shell to a real Linux desktop session. See [architecture](docs/ARCHITECTURE.md).
