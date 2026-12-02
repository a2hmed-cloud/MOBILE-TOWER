# Architecture

## Current implementation (v0.2.0)
- Native Android app built with Kotlin and Jetpack Compose.
- User-started Android foreground service.
- Local HTTP status page on TCP port 8765.
- Random per-session eight-character pairing code; requests without the code receive HTTP 401.
- The status page clearly reports that the Linux desktop engine and remote display are not installed yet.

## Planned runtime topology

```text
Android phone (host)
  ├─ MOBILE TOWER Android app
  ├─ Foreground host service
  ├─ ARM64 Linux userspace (next)
  ├─ Desktop environment (later)
  └─ Browser-compatible remote display (later)
             │ Wi-Fi
             ▼
Tablet browser
  ├─ Desktop shell
  ├─ Remote display (later)
  └─ Keyboard / pointer input (later)
```

## Next components
- **Linux userspace:** evaluate a maintained ARM64 userspace approach; benchmark storage, memory, and graphics before choosing a desktop environment.
- **Desktop transport:** evaluate a browser-compatible remote desktop stack after Linux session startup works.
- **Windows compatibility:** evaluate Wine + Box64 only after the Linux desktop is stable. Not every Windows program will be compatible or fast enough.

## Security and platform notes
- The server is intended for a trusted local Wi-Fi network, not public internet exposure.
- A random pairing code is generated for each host session; do not share it outside the trusted network.
- This first HTTP prototype is not production-grade transport security. Add TLS and stronger pairing before broader use.
- The service is user-started and has a persistent notification while active.
- Android may restrict foreground-service startup and background operation depending on OS version and device policy.

## Milestones
1. Native Android controller and local host lifecycle — implemented in source, awaiting CI/device test.
2. Secure pairing and network discovery — prototype only; harden before release.
3. ARM64 Linux userspace.
4. Browser remote display and input.
5. Optional Wine/Box64 compatibility experiments.
6. Device testing, thermal and memory profiling.
