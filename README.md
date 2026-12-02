# MOBILE TOWER

Turn an Android phone into a Linux-powered desktop host, then use a tablet browser as its display and input device.

> **Current status:** Native Kotlin app with a first local foreground-host prototype. The Linux desktop engine and remote display are not implemented yet.

## Current Android build
- Kotlin + Jetpack Compose UI.
- User-started Android foreground service with Start / Stop controls.
- Local status page on port 8765.
- Per-session random pairing code.
- GitHub Actions builds a debug APK artifact.

## Planned host architecture
1. Run an ARM64 Linux userspace on the phone.
2. Start a lightweight desktop environment.
3. Stream the desktop to the tablet browser with remote keyboard and pointer input.
4. Evaluate Wine + Box64 for selected Windows applications later; compatibility and performance are not guaranteed.

## Important limitations
- This is not Microsoft Windows and does not boot a Windows installation.
- The current browser page is only a connection/status test, not a usable desktop.
- The first pairing prototype uses plain HTTP and is intended only for a trusted private Wi-Fi network. Do not expose it to the public internet.
- Not every EXE can run. CPU architecture, Windows APIs, graphics support, and memory all affect compatibility.
- Verify the exact Snapdragon model before performance tuning.

## Repository layout
- `app/` — native Android application and local host service
- `web/` — initial browser desktop shell
- `docs/` — architecture and implementation notes
- `.github/workflows/` — Android CI build

## Next milestones
1. Verify CI and install the debug APK on the target phone.
2. Replace prototype pairing with TLS-backed authentication.
3. Integrate an ARM64 Linux userspace.
4. Connect a browser remote-display stack.
5. Evaluate Wine/Box64 for selected applications.
