# MOBILE TOWER

Turn an Android phone into a Linux-powered desktop host, then use a tablet browser as its display and input device.

> **Current status:** Kotlin Android app with a local host prototype and an optional Alpine ARM64 root-filesystem installer. A working Linux execution runtime and desktop stream are still pending.

## Current Android app
- Kotlin + Jetpack Compose.
- User-started foreground host service.
- Local status page on port 8765 with a temporary pairing code.
- Downloads the official Alpine ARM64 minirootfs and checks its SHA-256 checksum before extraction.
- GitHub Actions builds a debug APK artifact.

## Important limits
- Installing the Alpine filesystem does not itself execute Linux programs. A compatible Android PRoot runtime still needs to be integrated and tested.
- The tablet page is currently a connection/status test, not a remote desktop.
- The first pairing prototype uses plain HTTP and is intended only for a trusted private Wi-Fi network. Do not expose it to the public internet.
- This is not Microsoft Windows. Wine/Box64 compatibility, if added later, will vary by application and device.

## Next milestones
1. Validate the latest Android build and rootfs installer.
2. Integrate and test a compatible ARM64 PRoot runtime.
3. Launch a minimal Linux shell.
4. Add a lightweight desktop and browser remote-display transport.
5. Evaluate optional Windows-app compatibility.
