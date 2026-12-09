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
    if (e.key && e.key.length === 1) {
      const cp = e.key.codePointAt(0);
      return cp <= 0xff ? cp : (0x01000000 | cp);
    }
    return 0;
  }

  class ByteQueue {
    constructor() { this.buf = new Uint8Array(0); }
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

  // Reusable RFB 3.8 WebSocket client supporting Mouse, Touch, Keyboard, CopyRect, DesktopSize, and ExtendedDesktopSize
  function createRfbClient({ canvas, stage, onHandshaking, onConnected, onClosed, onResize }) {
    const ctx = canvas.getContext('2d');
    let ws = null;
    let connected = false;
    let fbWidth = 1024;
    let fbHeight = 640;
    let imgData = null;
    let pointerMask = 0;
    let extScreenId = null;

    function sendKey(keysym, down) {
      if (!ws || ws.readyState !== WebSocket.OPEN || !keysym) return;
      const pkt = new Uint8Array(8);
      pkt[0] = 4;
      pkt[1] = down ? 1 : 0;
      pkt[4] = (keysym >>> 24) & 0xff;
      pkt[5] = (keysym >>> 16) & 0xff;
      pkt[6] = (keysym >>> 8) & 0xff;
      pkt[7] = keysym & 0xff;
      ws.send(pkt);
    }

    function sendPointer(x, y, mask) {
      if (!ws || ws.readyState !== WebSocket.OPEN) return;
      const cx = Math.max(0, Math.min(fbWidth - 1, Math.round(x)));
      const cy = Math.max(0, Math.min(fbHeight - 1, Math.round(y)));
      const pkt = new Uint8Array(6);
      pkt[0] = 5;
      pkt[1] = mask & 0xff;
      pkt[2] = (cx >> 8) & 0xff;
      pkt[3] = cx & 0xff;
      pkt[4] = (cy >> 8) & 0xff;
      pkt[5] = cy & 0xff;
      ws.send(pkt);
    }

    function canvasCoords(clientX, clientY) {
      const rect = canvas.getBoundingClientRect();
      if (!rect.width || !rect.height) return { x: 0, y: 0 };
      const fbAspect = fbWidth / Math.max(1, fbHeight);
      const boxAspect = rect.width / rect.height;
      let drawW = rect.width, drawH = rect.height, offX = 0, offY = 0;
      if (boxAspect > fbAspect) {
        drawW = rect.height * fbAspect;
        offX = (rect.width - drawW) / 2;
      } else {
        drawH = rect.width / fbAspect;
        offY = (rect.height - drawH) / 2;
      }
      const rx = (clientX - rect.left - offX) / Math.max(1, drawW);
      const ry = (clientY - rect.top - offY) / Math.max(1, drawH);
      return { x: rx * fbWidth, y: ry * fbHeight };
    }

    function requestDesktopResize(w, h) {
      if (!ws || ws.readyState !== WebSocket.OPEN || extScreenId === null) return false;
      const safeW = Math.max(480, Math.min(1920, Math.round(w)));
      const safeH = Math.max(360, Math.min(1200, Math.round(h)));
      if (Math.abs(safeW - fbWidth) < 8 && Math.abs(safeH - fbHeight) < 8) return false;
      const pkt = new Uint8Array(24);
      const dv = new DataView(pkt.buffer);
      pkt[0] = 251; // SetDesktopSize
      dv.setUint16(2, safeW, false);
      dv.setUint16(4, safeH, false);
      pkt[6] = 1; // 1 screen
      dv.setUint32(8, extScreenId >>> 0, false);
      dv.setUint16(12, 0, false);
      dv.setUint16(14, 0, false);
      dv.setUint16(16, safeW, false);
      dv.setUint16(18, safeH, false);
      dv.setUint32(20, 0, false);
      ws.send(pkt);
      return true;
    }

    function typeText(text, pressEnter = false) {
      if (!connected) return;
      for (const ch of String(text || '')) {
        const cp = ch.codePointAt(0);
        const sym = cp <= 0xff ? cp : (0x01000000 | cp);
        sendKey(sym, true);
        sendKey(sym, false);
      }
      if (pressEnter) {
        sendKey(0xff0d, true);
        sendKey(0xff0d, false);
      }
    }

    function disconnect() {
      if (ws) {
        try { ws.close(); } catch (_) {}
        ws = null;
      }
      connected = false;
      extScreenId = null;
    }

    function connect(wsPath) {
      disconnect();
      const proto = location.protocol === 'https:' ? 'wss:' : 'ws:';
      ws = new WebSocket(`${proto}//${location.host}${wsPath}`);
      ws.binaryType = 'arraybuffer';

      const q = new ByteQueue();
      let phase = 'version';
      let serverMsgState = 'idle';
      let pendingRects = 0;
      let currentRect = null;
      let extScreensLeft = 0;

      function requestFbUpdate(incremental) {
        if (!ws || ws.readyState !== WebSocket.OPEN) return;
        const pkt = new Uint8Array(10);
        pkt[0] = 3;
        pkt[1] = incremental ? 1 : 0;
        pkt[6] = (fbWidth >> 8) & 0xff;
        pkt[7] = fbWidth & 0xff;
        pkt[8] = (fbHeight >> 8) & 0xff;
        pkt[9] = fbHeight & 0xff;
        ws.send(pkt);
      }

      function sendPixelFormatAndEncodings() {
        const pf = new Uint8Array(20);
        pf[0] = 0;
        pf[4] = 32;
        pf[5] = 24;
        pf[6] = 0;
        pf[7] = 1;
        pf[8] = 0; pf[9] = 255;
        pf[10] = 0; pf[11] = 255;
        pf[12] = 0; pf[13] = 255;
        pf[14] = 0; pf[15] = 8; pf[16] = 16;
        ws.send(pf);

        // SetEncodings: Raw (0), CopyRect (1), DesktopSize (-223), ExtendedDesktopSize (-308)
        const enc = new Uint8Array(20);
        const dv = new DataView(enc.buffer);
        enc[0] = 2;
        dv.setUint16(2, 4, false);
        dv.setInt32(4, 0, false);
        dv.setInt32(8, 1, false);
        dv.setInt32(12, -223, false);
        dv.setInt32(16, -308, false);
        ws.send(enc);
        requestFbUpdate(false);
      }

      function resizeFb(w, h) {
        fbWidth = w;
        fbHeight = h;
        canvas.width = w;
        canvas.height = h;
        imgData = ctx.createImageData(w, h);
        onResize?.(w, h);
      }

      function finishRect() {
        pendingRects--;
        if (pendingRects <= 0) {
          serverMsgState = 'idle';
          requestFbUpdate(true);
        } else {
          serverMsgState = 'rect_header';
        }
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
            ws.send(new Uint8Array([1]));
            phase = 'sec_result';
          } else if (phase === 'sec_result') {
            if (q.length < 4) return;
            const status = q.readU32();
            if (status !== 0) {
              toast('VNC handshake failed');
              ws.close();
              return;
            }
            ws.send(new Uint8Array([1]));
            phase = 'server_init';
          } else if (phase === 'server_init') {
            if (q.length < 24) return;
            const peekNameLen = (q.peekU8(20) << 24 | q.peekU8(21) << 16 | q.peekU8(22) << 8 | q.peekU8(23)) >>> 0;
            if (q.length < 24 + peekNameLen) return;
            const w = q.readU16();
            const h = q.readU16();
            q.readBytes(16);
            const nameLen = q.readU32();
            const name = new TextDecoder().decode(q.readBytes(nameLen));
            resizeFb(w, h);
            connected = true;
            phase = 'normal';
            onConnected?.(name, w, h);
            sendPixelFormatAndEncodings();
          } else if (serverMsgState === 'idle') {
            if (q.length < 1) return;
            const msgType = q.peekU8(0);
            if (msgType === 0) {
              if (q.length < 4) return;
              q.readU8();
              q.readU8();
              pendingRects = q.readU16();
              serverMsgState = pendingRects > 0 ? 'rect_header' : 'idle';
              if (pendingRects === 0) requestFbUpdate(true);
            } else if (msgType === 1) {
              if (q.length < 6) return;
              const count = (q.peekU8(4) << 8) | q.peekU8(5);
              if (q.length < 6 + count * 6) return;
              q.readBytes(6 + count * 6);
            } else if (msgType === 2) {
              q.readU8();
            } else if (msgType === 3) {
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
            if (enc === -223) {
              resizeFb(w, h);
              finishRect();
            } else if (enc === -308) {
              currentRect = { x, y, w, h, enc };
              serverMsgState = 'ext_desktop_head';
            } else {
              currentRect = { x, y, w, h, enc };
              serverMsgState = 'rect_body';
            }
          } else if (serverMsgState === 'ext_desktop_head') {
            if (q.length < 4) return;
            extScreensLeft = q.readU8();
            q.readBytes(3);
            if (extScreensLeft === 0) {
              if (currentRect.w > 0 && currentRect.h > 0 && (currentRect.w !== fbWidth || currentRect.h !== fbHeight)) {
                resizeFb(currentRect.w, currentRect.h);
              }
              finishRect();
            } else {
              serverMsgState = 'ext_desktop_screens';
            }
          } else if (serverMsgState === 'ext_desktop_screens') {
            const need = extScreensLeft * 16;
            if (q.length < need) return;
            for (let i = 0; i < extScreensLeft; i++) {
              const sid = q.readU32();
              q.readBytes(12);
              if (i === 0) extScreenId = sid;
            }
            if (currentRect.w > 0 && currentRect.h > 0 && (currentRect.w !== fbWidth || currentRect.h !== fbHeight)) {
              resizeFb(currentRect.w, currentRect.h);
            }
            finishRect();
          } else if (serverMsgState === 'rect_body') {
            const { x, y, w, h, enc } = currentRect;
            if (enc === 0) {
              const need = w * h * 4;
              if (q.length < need) return;
              const raw = q.readBytes(need);
              const dst = imgData.data;
              const fbW = fbWidth;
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
            } else if (enc === 1) {
              if (q.length < 4) return;
              const sx = q.readU16();
              const sy = q.readU16();
              const patch = ctx.getImageData(sx, sy, w, h);
              ctx.putImageData(patch, x, y);
            } else {
              ws.close();
              return;
            }
            finishRect();
          }
        }
      }

      ws.onopen = () => onHandshaking?.();
      ws.onmessage = (ev) => {
        q.push(new Uint8Array(ev.data));
        processQueue();
      };
      ws.onclose = () => {
        connected = false;
        onClosed?.();
      };
    }

    canvas.addEventListener('contextmenu', e => e.preventDefault());
    canvas.addEventListener('pointerdown', e => {
      stage.focus();
      try { canvas.setPointerCapture(e.pointerId); } catch (_) {}
      const bit = e.pointerType === 'touch' ? 1 : (e.button === 0 ? 1 : (e.button === 1 ? 2 : 4));
      pointerMask |= bit;
      const p = canvasCoords(e.clientX, e.clientY);
      sendPointer(p.x, p.y, pointerMask);
    });
    canvas.addEventListener('pointermove', e => {
      if (!connected) return;
      if (e.pointerType === 'touch' && pointerMask === 0) return;
      const p = canvasCoords(e.clientX, e.clientY);
      sendPointer(p.x, p.y, pointerMask);
    });
    const onPointerUp = (e) => {
      if (!connected) return;
      const bit = e.pointerType === 'touch' ? 1 : (e.button === 0 ? 1 : (e.button === 1 ? 2 : 4));
      pointerMask &= ~bit;
      const p = canvasCoords(e.clientX, e.clientY);
      sendPointer(p.x, p.y, pointerMask);
    };
    canvas.addEventListener('pointerup', onPointerUp);
    canvas.addEventListener('pointercancel', onPointerUp);

    canvas.addEventListener('wheel', e => {
      if (!connected) return;
      e.preventDefault();
      const p = canvasCoords(e.clientX, e.clientY);
      const btn = e.deltaY < 0 ? 8 : 16;
      sendPointer(p.x, p.y, pointerMask | btn);
      sendPointer(p.x, p.y, pointerMask);
    }, { passive: false });

    stage.addEventListener('keydown', e => {
      if (!connected) return;
      e.preventDefault();
      e.stopPropagation();
      sendKey(keyToX11Sym(e), true);
    });
    stage.addEventListener('keyup', e => {
      if (!connected) return;
      e.preventDefault();
      e.stopPropagation();
      sendKey(keyToX11Sym(e), false);
    });

    return {
      connect,
      disconnect,
      requestDesktopResize,
      typeText,
      isConnected: () => connected,
      getDimensions: () => ({ width: fbWidth, height: fbHeight })
    };
  }

  // 1. Standalone Rootless App Window (Runs Firefox, Wine .exe, X11 Terminal directly inside MOBILE TOWER windows)
  WM.registerApp('seamless-app', {
    title: 'Linux App',
    width: 1020,
    height: 680,
    mount(container, win, opts) {
      const state = {
        sessionId: opts.sessionId || 'app',
        target: opts.target || 'firefox',
        appTitle: opts.appTitle || 'Linux App',
        showLogs: false,
        showKbd: false,
        destroyed: false,
        pollTimer: null,
        resizeTimer: null,
        lastStatus: null
      };

      container.innerHTML = `
        <div class="seamless-app">
          <div class="seamless-bar">
            <span class="seamless-status-dot"></span>
            <span class="seamless-status-text">Launching ${escapeHtml(state.appTitle)} directly inside MOBILE TOWER…</span>
            <span style="flex:1"></span>
            <button class="btn-ghost" data-act="kbd" title="Type Text / URL">${Icons.icon('terminal', 13)} Text Input</button>
            <button class="btn-ghost" data-act="relaunch" title="Relaunch App">${Icons.icon('refresh', 13)} Relaunch</button>
            <button class="btn-ghost" data-act="logs" title="Toggle App Logs">${Icons.icon('info', 13)} Logs</button>
            <button class="btn-ghost" data-act="fullscreen" title="Fullscreen">${Icons.icon('maximize', 13)}</button>
          </div>
          <div class="seamless-kbd-bar" hidden>
            <input class="search-input seamless-kbd-input" style="flex:1" placeholder="Type text or URL to send directly into ${escapeHtml(state.appTitle)}…" autocomplete="off" spellcheck="false">
            <button class="btn-secondary" data-act="send-text">Type</button>
            <button class="btn-primary" data-act="send-enter">Type + Enter</button>
          </div>
          <div class="seamless-stage" tabindex="0">
            <canvas class="seamless-canvas" hidden></canvas>
            <div class="seamless-overlay">
              <div class="seamless-card">
                <div class="glyph glyph-orange" style="width:48px;height:48px;border-radius:14px;margin:0 auto 10px">${Icons.icon(state.target === 'firefox' ? 'browser' : (state.target.endsWith('.exe') ? 'exe' : 'desktop'), 24)}</div>
                <h3 style="margin:0 0 6px">${escapeHtml(state.appTitle)}</h3>
                <p class="cc-sub seamless-overlay-msg" style="margin:0 0 14px">Starting rootless X11 surface inside MOBILE TOWER…</p>
                <div class="seamless-overlay-actions" style="display:flex;gap:8px;justify-content:center;flex-wrap:wrap"></div>
              </div>
            </div>
            <div class="display-logs" hidden></div>
          </div>
        </div>
      `;

      const dotEl = container.querySelector('.seamless-status-dot');
      const statusEl = container.querySelector('.seamless-status-text');
      const kbdBar = container.querySelector('.seamless-kbd-bar');
      const kbdInput = container.querySelector('.seamless-kbd-input');
      const stage = container.querySelector('.seamless-stage');
      const canvas = container.querySelector('.seamless-canvas');
      const overlay = container.querySelector('.seamless-overlay');
      const overlayMsg = container.querySelector('.seamless-overlay-msg');
      const overlayActions = container.querySelector('.seamless-overlay-actions');
      const logsEl = container.querySelector('.display-logs');

      const rfb = createRfbClient({
        canvas,
        stage,
        onHandshaking: () => {
          statusEl.textContent = `Connecting ${state.appTitle}…`;
        },
        onConnected: (_name, w, h) => {
          dotEl.className = 'seamless-status-dot live';
          overlay.hidden = true;
          canvas.hidden = false;
          statusEl.textContent = `${state.appTitle} · Live Window (${w}x${h})`;
          stage.focus();
        },
        onResize: (w, h) => {
          if (rfb.isConnected()) {
            statusEl.textContent = `${state.appTitle} · Live Window (${w}x${h})`;
          }
        },
        onClosed: () => {
          if (state.destroyed) return;
          dotEl.className = 'seamless-status-dot';
          statusEl.textContent = `${state.appTitle} disconnected`;
        }
      });

      function renderLogs() {
        if (state.showLogs) {
          logsEl.hidden = false;
          logsEl.textContent = (state.lastStatus?.logs || []).join('\n') || 'Waiting for app output…';
          logsEl.scrollTop = logsEl.scrollHeight;
        } else {
          logsEl.hidden = true;
        }
      }

      async function launchSession() {
        overlay.hidden = false;
        canvas.hidden = true;
        dotEl.className = 'seamless-status-dot';
        overlayMsg.textContent = `Starting isolated ${state.appTitle} surface…`;
        overlayActions.innerHTML = '';

        const stageRect = stage.getBoundingClientRect();
        const reqW = Math.max(640, Math.min(1920, Math.round(stageRect.width || 1000)));
        const reqH = Math.max(420, Math.min(1200, Math.round(stageRect.height || 620)));

        try {
          const st = await api('/api/apps/launch', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              sessionId: state.sessionId,
              target: state.target,
              appTitle: state.appTitle,
              width: reqW,
              height: reqH
            })
          });
          state.lastStatus = st;
          renderLogs();
          rfb.connect(st.wsPath || `/ws/vnc?session=${encodeURIComponent(state.sessionId)}`);
        } catch (err) {
          dotEl.className = 'seamless-status-dot err';
          statusEl.textContent = `Failed to launch ${state.appTitle}`;
          overlayMsg.textContent = err.message;
          overlayActions.innerHTML = `
            <button class="btn-primary" data-err-act="pkgs">Open Package Manager</button>
            <button class="btn-secondary" data-err-act="retry">Retry Launch</button>
          `;
          overlayActions.querySelector('[data-err-act="pkgs"]').onclick = () => WM.openApp('packages');
          overlayActions.querySelector('[data-err-act="retry"]').onclick = launchSession;
        }
      }

      async function pollSession() {
        if (state.destroyed) return;
        try {
          const st = await api(`/api/apps/status?sessionId=${encodeURIComponent(state.sessionId)}`);
          state.lastStatus = st;
          renderLogs();
          if (st.found && st.appExited) {
            dotEl.className = st.appExitCode === 0 ? 'seamless-status-dot' : 'seamless-status-dot err';
            overlay.hidden = false;
            canvas.hidden = true;
            rfb.disconnect();
            overlayMsg.textContent = st.appExitCode === 0
              ? `${state.appTitle} closed.`
              : `${state.appTitle} exited with code ${st.appExitCode ?? -1}. Open Logs for diagnostics.`;
            overlayActions.innerHTML = `
              <button class="btn-primary" data-exit-act="relaunch">Relaunch ${escapeHtml(state.appTitle)}</button>
              <button class="btn-secondary" data-exit-act="logs">View Logs</button>
            `;
            overlayActions.querySelector('[data-exit-act="relaunch"]').onclick = launchSession;
            overlayActions.querySelector('[data-exit-act="logs"]').onclick = () => {
              state.showLogs = true;
              renderLogs();
            };
          }
        } catch (_) {}
      }

      container.querySelector('[data-act="kbd"]').onclick = () => {
        state.showKbd = !state.showKbd;
        kbdBar.hidden = !state.showKbd;
        if (state.showKbd) kbdInput.focus();
      };
      container.querySelector('[data-act="send-text"]').onclick = () => {
        rfb.typeText(kbdInput.value, false);
        kbdInput.value = '';
      };
      container.querySelector('[data-act="send-enter"]').onclick = () => {
        rfb.typeText(kbdInput.value, true);
        kbdInput.value = '';
      };
      kbdInput.addEventListener('keydown', e => {
        if (e.key === 'Enter') {
          e.preventDefault();
          rfb.typeText(kbdInput.value, true);
          kbdInput.value = '';
        }
      });
      container.querySelector('[data-act="relaunch"]').onclick = async () => {
        rfb.disconnect();
        await api('/api/apps/stop', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ sessionId: state.sessionId })
        }).catch(() => {});
        launchSession();
      };
      container.querySelector('[data-act="logs"]').onclick = () => {
        state.showLogs = !state.showLogs;
        renderLogs();
      };
      container.querySelector('[data-act="fullscreen"]').onclick = () => {
        if (!document.fullscreenElement) stage.requestFullscreen?.();
        else document.exitFullscreen?.();
      };

      state.pollTimer = setInterval(pollSession, 3000);
      requestAnimationFrame(launchSession);

      return {
        onOpen() {
          stage.focus();
        },
        onResize() {
          clearTimeout(state.resizeTimer);
          state.resizeTimer = setTimeout(() => {
            const r = stage.getBoundingClientRect();
            if (r.width >= 480 && r.height >= 360) {
              rfb.requestDesktopResize(r.width, r.height);
            }
          }, 260);
        },
        onDestroy() {
          state.destroyed = true;
          clearInterval(state.pollTimer);
          clearTimeout(state.resizeTimer);
          rfb.disconnect();
          fetch('/api/apps/stop', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ sessionId: state.sessionId }),
            keepalive: true
          }).catch(() => {});
        }
      };
    }
  });

  // 2. Full Linux Computer Display (XFCE4 Desktop on :1)
  WM.registerApp('display', {
    title: 'Linux Desktop Display',
    width: 980,
    height: 640,
    mount(container, win, opts) {
      const state = {
        status: null,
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
            <button class="btn-secondary" data-act="run-ff" hidden>${Icons.icon('browser', 14)} Firefox</button>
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
      const logsEl = container.querySelector('.display-logs');
      const connLabel = container.querySelector('.display-conn-label');
      const resSel = container.querySelector('.display-res');
      const startBtn = container.querySelector('[data-act="start"]');
      const stopBtn = container.querySelector('[data-act="stop"]');

      const rfb = createRfbClient({
        canvas,
        stage,
        onHandshaking: () => { connLabel.textContent = 'Handshaking RFB VNC session…'; },
        onConnected: (name, w, h) => {
          canvas.hidden = false;
          setupEl.hidden = true;
          connLabel.textContent = `Connected: ${name} (${w}x${h})`;
          win.titleEl.textContent = `Linux Desktop Display — ${w}x${h}`;
        },
        onClosed: () => {
          if (state.status?.running) {
            connLabel.textContent = 'Display connection closed. Click Start Desktop to reconnect.';
          }
        }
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

        if (st.running && rfb.isConnected()) {
          setupEl.hidden = true;
          canvas.hidden = false;
          return;
        }

        canvas.hidden = true;
        setupEl.hidden = false;
        connLabel.textContent = state.pendingExe
          ? `Starting X11 Desktop & launching ${state.pendingExe}…`
          : (st.running ? 'Display server running — connecting…' : 'Desktop Display Offline');

        setupEl.innerHTML = `
          <div class="display-setup-card">
            <div style="display:flex;align-items:center;gap:12px;margin-bottom:10px">
              <div class="glyph glyph-blue" style="width:44px;height:44px;border-radius:12px">${Icons.icon('desktop', 22)}</div>
              <div>
                <h3 style="margin:0">Linux Computer Display &amp; Windows .exe Runner</h3>
                <p class="cc-sub" style="margin:2px 0 0">${state.pendingExe ? `Launching ${escapeHtml(state.pendingExe)} inside X11…` : 'Stream the full XFCE4 Linux computer environment, or click app icons on MOBILE TOWER Desktop to open apps directly in native windows.'}</p>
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
              ${st.prootBundled && st.ubuntuInstalled && st.vncInstalled && st.firefoxInstalled ? `<button class="btn-secondary" data-act="launch-firefox-now">${Icons.icon('browser', 14)} Open Firefox Window</button>` : ''}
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
          WM.openSeamlessApp('firefox', { appTitle: 'Firefox' });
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
          rfb.connect('/ws/vnc?session=desktop');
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
          if (!rfb.isConnected()) rfb.connect('/ws/vnc?session=desktop');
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
          if (state.status.running && !rfb.isConnected()) {
            rfb.connect('/ws/vnc?session=desktop');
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
        rfb.disconnect();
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
          title: 'Launch Windows .exe in Seamless Window',
          description: 'Enter path to .exe or .msi inside Linux workspace',
          defaultValue: '/home/tower/Downloads/'
        });
        if (path) WM.openSeamlessApp(path, { appTitle: path.split('/').pop() });
      };
      container.querySelector('[data-act="run-term"]').onclick = () => WM.openSeamlessApp('xfce4-terminal', { appTitle: 'X11 Terminal' });
      container.querySelector('[data-act="run-ff"]').onclick = () => WM.openSeamlessApp('firefox', { appTitle: 'Firefox' });
      container.querySelector('[data-act="run-wine"]').onclick = () => WM.openSeamlessApp('winefile', { appTitle: 'Wine File (.exe)' });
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
          rfb.disconnect();
        }
      };
    }
  });
})();
