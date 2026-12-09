(function () {
  const { WM, api, escapeHtml, toast, prompt, Icons } = window.MT;

  const SPECIAL_KEYSYMS = {
    Backspace: 0xff08,
    Tab: 0xff09,
    Enter: 0xff0d,
    Escape: 0xff1b,
    Delete: 0xffff,
    Home: 0xff50,
    Left: 0xff51,
    ArrowLeft: 0xff51,
    Up: 0xff52,
    ArrowUp: 0xff52,
    Right: 0xff53,
    ArrowRight: 0xff53,
    Down: 0xff54,
    ArrowDown: 0xff54,
    PageUp: 0xff55,
    PageDown: 0xff56,
    End: 0xff57,
    Insert: 0xff63,
    F1: 0xffbe, F2: 0xffbf, F3: 0xffc0, F4: 0xffc1,
    F5: 0xffc2, F6: 0xffc3, F7: 0xffc4, F8: 0xffc5,
    F9: 0xffc6, F10: 0xffc7, F11: 0xffc8, F12: 0xffc9,
    Shift: 0xffe1,
    Control: 0xffe3,
    Meta: 0xffe7,
    Alt: 0xffe9
  };

  function keyToX11Sym(e) {
    if (SPECIAL_KEYSYMS[e.key]) return SPECIAL_KEYSYMS[e.key];
    if (e.key && e.key.length === 1) return e.key.codePointAt(0);
    return 0;
  }

  // Minimal stateful RFB 3.8 binary stream reader over WebSocket chunks
  class ByteQueue {
    constructor() {
      this.buf = new Uint8Array(0);
    }
    push(chunk) {
      const next = new Uint8Array(this.buf.length + chunk.length);
      next.set(this.buf, 0);
      next.set(chunk, this.buf.length);
      this.buf = next;
    }
    get length() { return this.buf.length; }
    peekU8(offset = 0) { return this.buf[offset]; }
    readBytes(n) {
      const slice = this.buf.slice(0, n);
      this.buf = this.buf.slice(n);
      return slice;
    }
    readU8() { const v = this.buf[0]; this.buf = this.buf.slice(1); return v; }
    readU16() { const v = (this.buf[0] << 8) | this.buf[1]; this.buf = this.buf.slice(2); return v; }
    readU32() {
      const v = ((this.buf[0] << 24) >>> 0) + (this.buf[1] << 16) + (this.buf[2] << 8) + this.buf[3];
      this.buf = this.buf.slice(4);
      return v;
    }
    readS32() {
      const v = (this.buf[0] << 24) | (this.buf[1] << 16) | (this.buf[2] << 8) | this.buf[3];
      this.buf = this.buf.slice(4);
      return v;
    }
  }

  WM.registerApp('display', {
    title: 'Linux Desktop Display',
    width: 980,
    height: 640,
    mount(container, win, opts) {
      const state = {
        status: null,
        ws: null,
        connected: false,
        fbWidth: 1280,
        fbHeight: 720,
        showLogs: false,
        resChoice: '1280x720',
        pollTimer: null,
        pendingExe: opts?.launchTarget || null
      };

      container.innerHTML = `
        <div class="display-app">
          <div class="files-toolbar">
            <button class="btn-primary" data-act="start">${Icons.icon('play', 14)} Start Desktop</button>
            <button class="btn-secondary" data-act="stop">${Icons.icon('stop', 14)} Stop</button>
            <select class="search-input display-res" style="min-width:115px" aria-label="Resolution">
              <option value="1280x720">1280 x 720</option>
              <option value="1600x900">1600 x 900</option>
              <option value="1920x1080">1920 x 1080</option>
            </select>
            <button class="btn-secondary" data-act="run-exe">${Icons.icon('exe', 14)} Run .exe</button>
            <button class="btn-secondary" data-act="run-term">${Icons.icon('terminal', 14)} X11 Term</button>
            <button class="btn-secondary" data-act="run-ff">${Icons.icon('browser', 14)} Firefox</button>
            <button class="btn-secondary" data-act="run-wine" hidden>${Icons.icon('folder', 14)} Wine File</button>
            <span style="flex:1"></span>
            <button class="btn-secondary" data-act="logs">${Icons.icon('info', 14)} Logs</button>
            <button class="btn-secondary" data-act="fullscreen" title="Fullscreen">${Icons.icon('maximize', 14)}</button>
          </div>
          <div class="display-stage" tabindex="0">
            <div class="display-setup"></div>
            <canvas class="display-canvas" hidden></canvas>
            <div class="display-logs" hidden></div>
          </div>
          <div class="files-statusbar">
            <span class="display-conn-label">Checking Linux Display…</span>
            <span class="display-hint">Click display canvas for mouse &amp; keyboard capture</span>
          </div>
        </div>
      `;

      const stage = container.querySelector('.display-stage');
      const setupEl = container.querySelector('.display-setup');
      const canvas = container.querySelector('.display-canvas');
      const ctx = canvas.getContext('2d');
      const logsEl = container.querySelector('.display-logs');
      const connLabel = container.querySelector('.display-conn-label');
      const resSel = container.querySelector('.display-res');
      const startBtn = container.querySelector('[data-act="start"]');
      const stopBtn = container.querySelector('[data-act="stop"]');

      let imgData = null;
      let pointerMask = 0;

      function sendKey(keysym, down) {
        if (!state.ws || state.ws.readyState !== WebSocket.OPEN || !keysym) return;
        const pkt = new Uint8Array(8);
        pkt[0] = 4; // KeyEvent
        pkt[1] = down ? 1 : 0;
        pkt[4] = (keysym >>> 24) & 0xff;
        pkt[5] = (keysym >>> 16) & 0xff;
        pkt[6] = (keysym >>> 8) & 0xff;
        pkt[7] = keysym & 0xff;
        state.ws.send(pkt);
      }

      function sendPointer(x, y, mask) {
        if (!state.ws || state.ws.readyState !== WebSocket.OPEN) return;
        const cx = Math.max(0, Math.min(state.fbWidth - 1, Math.round(x)));
        const cy = Math.max(0, Math.min(state.fbHeight - 1, Math.round(y)));
        const pkt = new Uint8Array(6);
        pkt[0] = 5; // PointerEvent
        pkt[1] = mask & 0xff;
        pkt[2] = (cx >> 8) & 0xff;
        pkt[3] = cx & 0xff;
        pkt[4] = (cy >> 8) & 0xff;
        pkt[5] = cy & 0xff;
        state.ws.send(pkt);
      }

      function canvasCoords(clientX, clientY) {
        const rect = canvas.getBoundingClientRect();
        if (!rect.width || !rect.height) return { x: 0, y: 0 };
        return {
          x: ((clientX - rect.left) / rect.width) * state.fbWidth,
          y: ((clientY - rect.top) / rect.height) * state.fbHeight
        };
      }

      function disconnectWs() {
        if (state.ws) {
          try { state.ws.close(); } catch (_) {}
          state.ws = null;
        }
        state.connected = false;
      }

      function connectVnc() {
        disconnectWs();
        const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
        const ws = new WebSocket(`${proto}//${location.host}/ws/vnc`);
        ws.binaryType = 'arraybuffer';
        state.ws = ws;

        const q = new ByteQueue();
        let phase = 'version'; // version | sec_types | sec_result | server_init | normal
        let serverMsgState = 'idle';
        let pendingRects = 0;
        let currentRect = null;

        function requestFbUpdate(incremental) {
          if (ws.readyState !== WebSocket.OPEN) return;
          const pkt = new Uint8Array(10);
          pkt[0] = 3; // FramebufferUpdateRequest
          pkt[1] = incremental ? 1 : 0;
          pkt[4] = 0; pkt[5] = 0;
          pkt[6] = (state.fbWidth >> 8) & 0xff;
          pkt[7] = state.fbWidth & 0xff;
          pkt[8] = (state.fbHeight >> 8) & 0xff;
          pkt[9] = state.fbHeight & 0xff;
          ws.send(pkt);
        }

        function sendPixelFormatAndEncodings() {
          // SetPixelFormat: 32bpp RGBA little-endian directly matching HTML5 ImageData
          const pf = new Uint8Array(20);
          pf[0] = 0;
          pf[4] = 32; // bpp
          pf[5] = 24; // depth
          pf[6] = 0;  // little-endian
          pf[7] = 1;  // true-color
          pf[8] = 0; pf[9] = 255;   // red-max
          pf[10] = 0; pf[11] = 255; // green-max
          pf[12] = 0; pf[13] = 255; // blue-max
          pf[14] = 0;  // red-shift
          pf[15] = 8;  // green-shift
          pf[16] = 16; // blue-shift
          ws.send(pf);

          // SetEncodings: Raw (0), CopyRect (1), DesktopSize (-223)
          const enc = new Uint8Array(16);
          const dv = new DataView(enc.buffer);
          enc[0] = 2;
          dv.setUint16(2, 3, false);
          dv.setInt32(4, 0, false);
          dv.setInt32(8, 1, false);
          dv.setInt32(12, -223, false);
          ws.send(enc);

          requestFbUpdate(false);
        }

        function resizeCanvas(w, h) {
          state.fbWidth = w;
          state.fbHeight = h;
          canvas.width = w;
          canvas.height = h;
          imgData = ctx.createImageData(w, h);
        }

        function processQueue() {
          while (true) {
            if (phase === 'version') {
              if (q.length < 12) return;
              q.readBytes(12);
              ws.send(new TextEncoder().encode('RFB 003.008\n'));
              phase = 'sec_types';
            } else if (phase === 'sec_types') {
              if (q.length < 1) return;
              const count = q.peekU8(0);
              if (count === 0) {
                if (q.length < 5) return;
                q.readU8();
                const msgLen = q.readU32();
                if (q.length < msgLen) return;
                const msg = new TextDecoder().decode(q.readBytes(msgLen));
                toast(`VNC refused: ${msg}`);
                ws.close();
                return;
              }
              if (q.length < 1 + count) return;
              q.readU8();
              const types = q.readBytes(count);
              if (!Array.from(types).includes(1)) {
                toast('VNC server requires unsupported auth type');
                ws.close();
                return;
              }
              ws.send(new Uint8Array([1])); // None
              phase = 'sec_result';
            } else if (phase === 'sec_result') {
              if (q.length < 4) return;
              const status = q.readU32();
              if (status !== 0) {
                toast('VNC security handshake failed');
                ws.close();
                return;
              }
              ws.send(new Uint8Array([1])); // ClientInit (shared=1)
              phase = 'server_init';
            } else if (phase === 'server_init') {
              if (q.length < 24) return;
              const peekNameLen = (q.peekU8(20) << 24 | q.peekU8(21) << 16 | q.peekU8(22) << 8 | q.peekU8(23)) >>> 0;
              if (q.length < 24 + peekNameLen) return;
              const w = q.readU16();
              const h = q.readU16();
              q.readBytes(16); // pixel format
              const nameLen = q.readU32();
              const name = new TextDecoder().decode(q.readBytes(nameLen));
              resizeCanvas(w, h);
              canvas.hidden = false;
              setupEl.hidden = true;
              state.connected = true;
              connLabel.textContent = `Connected: ${name} (${w}x${h})`;
              win.titleEl.textContent = `Linux Desktop Display — ${w}x${h}`;
              phase = 'normal';
              sendPixelFormatAndEncodings();
            } else {
              // Normal RFB server messages
              if (serverMsgState === 'idle') {
                if (q.length < 1) return;
                const msgType = q.peekU8(0);
                if (msgType === 0) { // FramebufferUpdate
                  if (q.length < 4) return;
                  q.readU8();
                  q.readU8(); // padding
                  pendingRects = q.readU16();
                  serverMsgState = pendingRects > 0 ? 'rect_header' : 'idle';
                  if (pendingRects === 0) requestFbUpdate(true);
                } else if (msgType === 1) { // SetColourMapEntries
                  if (q.length < 6) return;
                  const count = (q.peekU8(4) << 8) | q.peekU8(5);
                  if (q.length < 6 + count * 6) return;
                  q.readBytes(6 + count * 6);
                } else if (msgType === 2) { // Bell
                  q.readU8();
                } else if (msgType === 3) { // ServerCutText
                  if (q.length < 8) return;
                  const len = ((q.peekU8(4) << 24) >>> 0) + (q.peekU8(5) << 16) + (q.peekU8(6) << 8) + q.peekU8(7);
                  if (q.length < 8 + len) return;
                  q.readBytes(8 + len);
                } else {
                  ws.close();
                  return;
                }
              } else if (serverMsgState === 'rect_header') {
                if (q.length < 12) return;
                const x = q.readU16();
                const y = q.readU16();
                const w = q.readU16();
                const h = q.readU16();
                const enc = q.readS32();
                if (enc === -223) { // DesktopSize pseudo-encoding
                  resizeCanvas(w, h);
                  pendingRects--;
                  if (pendingRects === 0) {
                    serverMsgState = 'idle';
                    requestFbUpdate(true);
                  }
                } else {
                  currentRect = { x, y, w, h, enc };
                  serverMsgState = 'rect_body';
                }
              } else if (serverMsgState === 'rect_body') {
                const { x, y, w, h, enc } = currentRect;
                if (enc === 0) { // Raw 32bpp
                  const need = w * h * 4;
                  if (q.length < need) return;
                  const raw = q.readBytes(need);
                  const dst = imgData.data;
                  const fbW = state.fbWidth;
                  for (let row = 0; row < h; row++) {
                    const srcRow = row * w * 4;
                    const dstRow = ((y + row) * fbW + x) * 4;
                    for (let col = 0; col < w * 4; col += 4) {
                      dst[dstRow + col] = raw[srcRow + col];
                      dst[dstRow + col + 1] = raw[srcRow + col + 1];
                      dst[dstRow + col + 2] = raw[srcRow + col + 2];
                      dst[dstRow + col + 3] = 255;
                    }
                  }
                  ctx.putImageData(imgData, 0, 0, x, y, w, h);
                } else if (enc === 1) { // CopyRect
                  if (q.length < 4) return;
                  const sx = q.readU16();
                  const sy = q.readU16();
                  const patch = ctx.getImageData(sx, sy, w, h);
                  ctx.putImageData(patch, x, y);
                } else {
                  ws.close();
                  return;
                }
                pendingRects--;
                if (pendingRects === 0) {
                  serverMsgState = 'idle';
                  requestFbUpdate(true);
                } else {
                  serverMsgState = 'rect_header';
                }
              }
            }
          }
        }

        ws.onopen = () => { connLabel.textContent = 'Handshaking RFB VNC session…'; };
        ws.onmessage = (ev) => {
          q.push(new Uint8Array(ev.data));
          processQueue();
        };
        ws.onclose = () => {
          state.connected = false;
          if (state.status?.running) {
            connLabel.textContent = 'Display connection closed. Click Start Desktop to reconnect.';
          }
        };
      }

      canvas.addEventListener('contextmenu', e => e.preventDefault());
      canvas.addEventListener('mousedown', e => {
        stage.focus();
        const bit = e.button === 0 ? 1 : (e.button === 1 ? 2 : 4);
        pointerMask |= bit;
        const p = canvasCoords(e.clientX, e.clientY);
        sendPointer(p.x, p.y, pointerMask);
      });
      canvas.addEventListener('mousemove', e => {
        const p = canvasCoords(e.clientX, e.clientY);
        sendPointer(p.x, p.y, pointerMask);
      });
      window.addEventListener('mouseup', e => {
        if (!state.connected) return;
        const bit = e.button === 0 ? 1 : (e.button === 1 ? 2 : 4);
        pointerMask &= ~bit;
        const p = canvasCoords(e.clientX, e.clientY);
        sendPointer(p.x, p.y, pointerMask);
      });
      canvas.addEventListener('wheel', e => {
        if (!state.connected) return;
        e.preventDefault();
        const p = canvasCoords(e.clientX, e.clientY);
        const btn = e.deltaY < 0 ? 8 : 16;
        sendPointer(p.x, p.y, pointerMask | btn);
        sendPointer(p.x, p.y, pointerMask);
      }, { passive: false });

      stage.addEventListener('keydown', e => {
        if (!state.connected) return;
        e.preventDefault();
        e.stopPropagation();
        sendKey(keyToX11Sym(e), true);
      });
      stage.addEventListener('keyup', e => {
        if (!state.connected) return;
        e.preventDefault();
        e.stopPropagation();
        sendKey(keyToX11Sym(e), false);
      });

      function renderSetup() {
        const st = state.status;
        if (!st) return;

        startBtn.disabled = !st.prootBundled || !st.ubuntuInstalled || !st.vncInstalled;
        stopBtn.disabled = !st.running;

        const runFfBtn = container.querySelector('[data-act="run-ff"]');
        const runWineBtn = container.querySelector('[data-act="run-wine"]');
        if (runFfBtn) runFfBtn.hidden = !st.firefoxInstalled;
        if (runWineBtn) runWineBtn.hidden = !(st.wineInstalled && st.box64Installed);

        if (state.showLogs) {
          logsEl.hidden = false;
          logsEl.textContent = (st.logs || []).join('\n') || 'No X11/Wine logs captured yet.';
          logsEl.scrollTop = logsEl.scrollHeight;
        } else {
          logsEl.hidden = true;
        }

        if (st.running && state.connected) {
          setupEl.hidden = true;
          canvas.hidden = false;
          return;
        }

        canvas.hidden = true;
        setupEl.hidden = false;
        if (state.pendingExe) {
          connLabel.textContent = `Starting X11 Desktop & launching ${state.pendingExe}…`;
        } else {
          connLabel.textContent = st.running ? 'Display server running — connecting…' : 'Desktop Display Offline';
        }

        setupEl.innerHTML = `
          <div class="display-setup-card">
            <div style="display:flex;align-items:center;gap:12px;margin-bottom:10px">
              <div class="glyph glyph-blue" style="width:44px;height:44px;border-radius:12px">${Icons.icon('desktop', 22)}</div>
              <div>
                <h3 style="margin:0">Linux Computer Display &amp; Windows .exe Runner</h3>
                <p class="cc-sub" style="margin:2px 0 0">${state.pendingExe ? `Launching ${escapeHtml(state.pendingExe)} inside your X11 desktop window…` : 'Stream a live XFCE4 desktop, Firefox, Linux GUI apps, and Box64 + Wine Windows programs directly inside MOBILE TOWER.'}</p>
              </div>
            </div>
            <div class="kv-grid">
              <div class="kv-box"><small>1. PROOT NATIVE BINARY</small><strong>${st.prootBundled ? 'Bundled (libproot.so)' : 'Missing (Build via GitHub CI)'}</strong></div>
              <div class="kv-box"><small>2. UBUNTU 24.04 ARM64 BASE</small><strong>${st.ubuntuInstalled ? 'Installed' : 'Not Installed'}</strong></div>
              <div class="kv-box"><small>3. X11 + TIGERVNC + XFCE4</small><strong>${st.vncInstalled ? 'Installed' : 'Not Installed'}</strong></div>
              <div class="kv-box"><small>4. BOX64 + WINE / FIREFOX</small><strong>${st.wineInstalled && st.box64Installed ? 'Wine Ready' : 'Wine Not Installed'}${st.firefoxInstalled ? ' · Firefox Ready' : ''}</strong></div>
            </div>
            ${!st.prootBundled ? `<div class="pkg-note" style="margin-top:12px">PRoot native binary (libproot.so) is not bundled in this local preview APK. Build the APK using the repository's GitHub Actions <strong>Android CI</strong> workflow (which compiles PRoot + NDK) to unlock Ubuntu, X11, and Box64+Wine execution on your phone.</div>` : ''}
            <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:14px">
              ${!st.ubuntuInstalled ? `<button class="btn-primary" data-install="ubuntu-desktop-base">Install Ubuntu 24.04 Base</button>` : ''}
              ${st.ubuntuInstalled && !st.vncInstalled ? `<button class="btn-primary" data-install="x11-xfce-desktop">Install X11 + XFCE4 Desktop</button>` : ''}
              ${st.vncInstalled && !(st.wineInstalled && st.box64Installed) ? `<button class="btn-secondary" data-install="box64-wine">Install Box64 + Wine (.exe)</button>` : ''}
              ${st.prootBundled && st.ubuntuInstalled && st.vncInstalled ? `<button class="btn-primary" data-act="connect-now">${Icons.icon('play', 14)} Launch Full Desktop Display</button>` : ''}
              ${st.prootBundled && st.ubuntuInstalled && st.vncInstalled && st.firefoxInstalled ? `<button class="btn-secondary" data-act="launch-firefox-now">${Icons.icon('browser', 14)} Launch Firefox</button>` : ''}
              <button class="btn-secondary" data-act="open-pkgs">${Icons.icon('packages', 14)} Package Manager</button>
            </div>
          </div>
        `;

        setupEl.querySelectorAll('[data-install]').forEach(btn => {
          btn.onclick = async () => {
            btn.disabled = true;
            try {
              const res = await api('/api/packages/install', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ packageId: btn.dataset.install })
              });
              toast(res.message || 'Installation started');
              WM.openApp('packages');
            } catch (err) {
              toast(err.message);
              btn.disabled = false;
            }
          };
        });
        setupEl.querySelector('[data-act="open-pkgs"]').onclick = () => WM.openApp('packages');
        setupEl.querySelector('[data-act="connect-now"]')?.addEventListener('click', startAndConnect);
        setupEl.querySelector('[data-act="launch-firefox-now"]')?.addEventListener('click', () => {
          win.titleEl.textContent = 'Firefox — Linux Desktop';
          win.title = 'Firefox — Linux Desktop';
          document.getElementById('mb-active-app').textContent = win.title;
          launchTarget('firefox');
        });
      }

      async function startAndConnect() {
        const [w, h] = resSel.value.split('x').map(Number);
        connLabel.textContent = `Starting Xvnc (${w}x${h})…`;
        try {
          state.status = await api('/api/display/start', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ width: w, height: h })
          });
          connectVnc();
        } catch (err) {
          toast(err.message);
          refreshStatus();
        }
      }

      async function launchTarget(target) {
        connLabel.textContent = `Starting X11 & launching ${target}…`;
        try {
          const res = await api('/api/display/launch', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ target })
          });
          state.status = res.displayStatus;
          if (!state.connected) connectVnc();
          toast(`Launched ${target}`);
        } catch (err) {
          toast(err.message);
          state.showLogs = true;
          refreshStatus();
        }
      }

      async function refreshStatus() {
        try {
          state.status = await api('/api/display/status');
          renderSetup();
          if (state.status.running && !state.connected) {
            connectVnc();
          }
          if (state.pendingExe) {
            const target = state.pendingExe;
            state.pendingExe = null;
            await launchTarget(target);
          }
        } catch (_) {}
      }

      startBtn.onclick = startAndConnect;
      stopBtn.onclick = async () => {
        disconnectWs();
        state.status = await api('/api/display/stop', { method: 'POST' });
        renderSetup();
        toast('Desktop Display stopped');
      };
      resSel.onchange = () => {
        state.resChoice = resSel.value;
        if (state.status?.running) startAndConnect();
      };
      container.querySelector('[data-act="run-exe"]').onclick = async () => {
        const path = await prompt({
          title: 'Launch Windows .exe with Box64 + Wine',
          description: 'Enter path to .exe or .msi inside Linux workspace',
          defaultValue: '/home/tower/Downloads/'
        });
        if (path) launchTarget(path);
      };
      container.querySelector('[data-act="run-term"]').onclick = () => launchTarget('xfce4-terminal');
      container.querySelector('[data-act="run-ff"]').onclick = () => {
        win.titleEl.textContent = 'Firefox — Linux Desktop';
        win.title = 'Firefox — Linux Desktop';
        document.getElementById('mb-active-app').textContent = win.title;
        launchTarget('firefox');
      };
      container.querySelector('[data-act="run-wine"]').onclick = () => {
        win.titleEl.textContent = 'Wine File — Windows (.exe) Runner';
        win.title = 'Wine File — Windows (.exe) Runner';
        document.getElementById('mb-active-app').textContent = win.title;
        launchTarget('winefile');
      };
      container.querySelector('[data-act="logs"]').onclick = () => {
        state.showLogs = !state.showLogs;
        renderSetup();
      };
      container.querySelector('[data-act="fullscreen"]').onclick = () => {
        if (!document.fullscreenElement) stage.requestFullscreen?.();
        else document.exitFullscreen?.();
      };

      state.pollTimer = setInterval(refreshStatus, 4000);
      refreshStatus();

      return {
        onOpen(o) {
          if (o?.appTitle) {
            win.titleEl.textContent = o.appTitle;
            win.title = o.appTitle;
            document.getElementById('mb-active-app').textContent = win.title;
          }
          if (o?.launchTarget) {
            state.pendingExe = o.launchTarget;
            refreshStatus();
          }
        },
        onDestroy() {
          clearInterval(state.pollTimer);
          disconnectWs();
        }
      };
    }
  });
})();
