# MOBILE TOWER

Turn an Android phone into a Linux-powered desktop host, then use a tablet browser as its display and input device.

> **Current status:** Native Android Kotlin app shell added. The Linux desktop engine and browser streaming connection are not implemented yet.

## Android app
- Native Kotlin + Jetpack Compose
- Android 12+ (API 31+)
- Built through GitHub Actions
- Debug APK is published as the workflow artifact after a successful CI run

## Planned host architecture
1. Android app controls a local host session.
2. An ARM64 Linux userspace runs on the phone.
3. A browser-compatible remote desktop service streams the desktop to the tablet.
4. Wine + Box64 may support selected Windows applications later; compatibility and performance are not guaranteed.

## Important limitations
- This is not Microsoft Windows and does not boot a Windows installation.
- Not every EXE can run. CPU architecture, Windows APIs, graphics support, and memory all affect compatibility.
- The exact Snapdragon model must be verified on the target phone before tuning performance.
- The host should remain LAN-only by default and require pairing/authentication before accepting connections.

## Repository layout
- `app/` — native Android application
- `web/` — initial browser desktop shell
- `docs/` — architecture and implementation notes
- `.github/workflows/` — Android CI build

## Next milestones
1. Verify the Kotlin app builds in GitHub Actions.
2. Add a secure Android foreground service.
3. Integrate an ARM64 Linux userspace.
4. Connect the browser desktop shell to the host service.
5. Evaluate Wine + Box64 for selected applications.
