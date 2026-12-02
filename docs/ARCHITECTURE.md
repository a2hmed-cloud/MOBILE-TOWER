# Architecture

## Runtime topology

```text
Android phone (host)
  ├─ MOBILE TOWER Android app
  ├─ Session supervisor
  ├─ ARM64 Linux userspace
  ├─ Desktop environment
  ├─ Browser streaming gateway
  └─ Authenticated LAN endpoint
             │ Wi-Fi
             ▼
Tablet browser
  ├─ Desktop shell
  ├─ Remote display
  └─ Keyboard / pointer input
```

## Proposed components
- **Android app:** Flutter UI for Start / Stop / status / connection QR and pairing.
- **Host service:** Android foreground service responsible for session lifecycle. Android battery and background-execution rules must be respected.
- **Linux userspace:** evaluate proot-based Debian/Ubuntu ARM64 first; benchmark memory, storage and graphics before choosing a desktop environment.
- **Desktop transport:** evaluate noVNC + a VNC server for the first prototype. Browser streaming is not equivalent to native GPU output and may add latency.
- **Windows compatibility:** evaluate Wine + Box64 only after the Linux desktop is stable. Keep compatibility testing separate from the core host.

## Security baseline
- Bind to the local network only when explicitly enabled.
- Require a one-time pairing code or strong generated password.
- Do not hard-code credentials.
- Do not expose an unauthenticated VNC or shell port.
- Provide a visible Stop Server control.
- Do not run arbitrary uploaded executables automatically.

## Milestones
1. Browser shell and product UI.
2. Android host app shell and foreground-service lifecycle.
3. Local network discovery and authenticated pairing.
4. Real Linux desktop session.
5. Browser remote display and input.
6. Optional Wine/Box64 compatibility experiments.
7. APK CI, device testing, thermal and memory profiling.
