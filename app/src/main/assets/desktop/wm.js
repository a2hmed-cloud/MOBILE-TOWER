window.MT = window.MT || {};

(function () {
  const WM = {
    windows: new Map(),
    zCounter: 20,
    activeId: null,
    appFactories: {},

    registerApp(id, config) {
      this.appFactories[id] = config;
    },

    openSeamlessApp(target, opts = {}) {
      const raw = String(target || '').trim();
      const cleanId = raw.replace(/[^a-zA-Z0-9_-]/g, '_').slice(0, 44) || 'app';
      const winId = `seamless:${cleanId}`;
      const title = opts.appTitle || raw.split('/').pop() || 'Linux App';
      return this.openApp(winId, { ...opts, sessionId: cleanId, target: raw, appTitle: title });
    },

    openApp(id, opts = {}) {
      const existing = this.windows.get(id);
      if (existing) {
        if (existing.minimized) this.restoreWindow(id);
        this.focusWindow(id);
        if (existing.instance?.onOpen) existing.instance.onOpen(opts);
        return existing;
      }

      const cfg = this.appFactories[id] || (id.startsWith('seamless:') ? this.appFactories['seamless-app'] : null);
      if (!cfg) return null;

      const layer = document.getElementById('window-layer');
      const vw = layer.clientWidth || window.innerWidth;
      const vh = layer.clientHeight || window.innerHeight - 32;
      const isNarrow = vw < 720;

      const offset = (this.windows.size % 5) * 24;
      const width = isNarrow ? Math.max(300, vw - 16) : Math.min(cfg.width || 780, vw - 36);
      const height = isNarrow ? Math.max(320, vh - 90) : Math.min(cfg.height || 520, vh - 100);
      const left = isNarrow ? 8 : Math.max(16, Math.round((vw - width) / 2) + offset - 30);
      const top = isNarrow ? 8 : Math.max(14, Math.round((vh - height) / 2) + offset - 35);

      const el = document.createElement('section');
      el.className = 'mt-window opening';
      el.dataset.winId = id;
      el.style.left = `${left}px`;
      el.style.top = `${top}px`;
      el.style.width = `${width}px`;
      el.style.height = `${height}px`;

      const winTitle = opts.appTitle || cfg.title;
      el.innerHTML = `
        <div class="win-titlebar">
          <div class="traffic-lights">
            <button class="tl-btn tl-close" title="Close" aria-label="Close">×</button>
            <button class="tl-btn tl-min" title="Minimize" aria-label="Minimize">−</button>
            <button class="tl-btn tl-max" title="Maximize" aria-label="Maximize">+</button>
          </div>
          <div class="win-title">${escapeHtml(winTitle)}</div>
        </div>
        <div class="win-body"></div>
        <div class="resize-handle rh-n" data-dir="n"></div>
        <div class="resize-handle rh-s" data-dir="s"></div>
        <div class="resize-handle rh-e" data-dir="e"></div>
        <div class="resize-handle rh-w" data-dir="w"></div>
        <div class="resize-handle rh-nw" data-dir="nw"></div>
        <div class="resize-handle rh-ne" data-dir="ne"></div>
        <div class="resize-handle rh-sw" data-dir="sw"></div>
        <div class="resize-handle rh-se" data-dir="se"></div>
      `;

      layer.appendChild(el);
      setTimeout(() => el.classList.remove('opening'), 250);

      const body = el.querySelector('.win-body');
      const titleEl = el.querySelector('.win-title');
      const winObj = {
        id,
        title: winTitle,
        el,
        body,
        titleEl,
        minimized: false,
        maximized: false,
        instance: null
      };

      this.windows.set(id, winObj);
      this.setupWindowEvents(winObj);
      this.focusWindow(id);
      this.updateDockIndicators();

      if (cfg.mount) {
        winObj.instance = cfg.mount(body, winObj, opts);
      }
      return winObj;
    },

    focusWindow(id) {
      this.windows.forEach((w, wid) => {
        w.el.classList.toggle('active', wid === id);
      });
      const win = this.windows.get(id);
      if (!win) return;
      win.el.style.zIndex = ++this.zCounter;
      this.activeId = id;
      document.getElementById('mb-active-app').textContent = win.title;
    },

    closeWindow(id) {
      const win = this.windows.get(id);
      if (!win) return;
      if (win.instance?.onDestroy) win.instance.onDestroy();
      win.el.remove();
      this.windows.delete(id);
      if (this.activeId === id) {
        const remaining = Array.from(this.windows.values()).filter(w => !w.minimized);
        const topWin = remaining.sort((a, b) => Number(b.el.style.zIndex) - Number(a.el.style.zIndex))[0];
        if (topWin) this.focusWindow(topWin.id);
        else {
          this.activeId = null;
          document.getElementById('mb-active-app').textContent = 'Desktop';
        }
      }
      this.updateDockIndicators();
    },

    minimizeWindow(id) {
      const win = this.windows.get(id);
      if (!win) return;
      win.minimized = true;
      win.el.classList.add('minimized');
      if (this.activeId === id) {
        this.activeId = null;
        document.getElementById('mb-active-app').textContent = 'Desktop';
      }
      this.updateDockIndicators();
    },

    restoreWindow(id) {
      const win = this.windows.get(id);
      if (!win) return;
      win.minimized = false;
      win.el.classList.remove('minimized');
      this.focusWindow(id);
      this.updateDockIndicators();
    },

    toggleMaximize(id) {
      const win = this.windows.get(id);
      if (!win) return;
      win.maximized = !win.maximized;
      win.el.classList.toggle('maximized', win.maximized);
      this.focusWindow(id);
      if (win.instance?.onResize) win.instance.onResize();
    },

    minimizeAll() {
      this.windows.forEach((_, id) => this.minimizeWindow(id));
    },

    restoreAll() {
      this.windows.forEach((_, id) => this.restoreWindow(id));
    },

    cascadeWindows() {
      let i = 0;
      this.windows.forEach((w) => {
        w.minimized = false;
        w.maximized = false;
        w.el.classList.remove('minimized', 'maximized');
        w.el.style.left = `${36 + i * 28}px`;
        w.el.style.top = `${24 + i * 28}px`;
        this.focusWindow(w.id);
        i++;
      });
      this.updateDockIndicators();
    },

    updateDockIndicators() {
      document.querySelectorAll('#dock .dock-item[data-open]').forEach(btn => {
        const id = btn.getAttribute('data-open');
        btn.classList.toggle('running', this.windows.has(id));
      });
    },

    setupWindowEvents(win) {
      const el = win.el;
      el.addEventListener('pointerdown', () => this.focusWindow(win.id));

      el.querySelector('.tl-close').addEventListener('click', (e) => {
        e.stopPropagation();
        this.closeWindow(win.id);
      });
      el.querySelector('.tl-min').addEventListener('click', (e) => {
        e.stopPropagation();
        this.minimizeWindow(win.id);
      });
      el.querySelector('.tl-max').addEventListener('click', (e) => {
        e.stopPropagation();
        this.toggleMaximize(win.id);
      });

      const bar = el.querySelector('.win-titlebar');
      bar.addEventListener('dblclick', () => this.toggleMaximize(win.id));

      let drag = null;
      bar.addEventListener('pointerdown', (e) => {
        if (e.target.closest('.traffic-lights') || win.maximized) return;
        const rect = el.getBoundingClientRect();
        const layerRect = document.getElementById('window-layer').getBoundingClientRect();
        drag = {
          sx: e.clientX,
          sy: e.clientY,
          ox: rect.left - layerRect.left,
          oy: rect.top - layerRect.top
        };
        bar.setPointerCapture(e.pointerId);
      });
      bar.addEventListener('pointermove', (e) => {
        if (!drag) return;
        const layer = document.getElementById('window-layer');
        const maxLeft = Math.max(0, layer.clientWidth - 120);
        const maxTop = Math.max(0, layer.clientHeight - 60);
        const nx = Math.max(-el.offsetWidth + 120, Math.min(maxLeft, drag.ox + (e.clientX - drag.sx)));
        const ny = Math.max(0, Math.min(maxTop, drag.oy + (e.clientY - drag.sy)));
        el.style.left = `${nx}px`;
        el.style.top = `${ny}px`;
      });
      bar.addEventListener('pointerup', () => { drag = null; });
      bar.addEventListener('pointercancel', () => { drag = null; });

      // Resizing
      el.querySelectorAll('.resize-handle').forEach(handle => {
        let rs = null;
        handle.addEventListener('pointerdown', (e) => {
          if (win.maximized) return;
          e.stopPropagation();
          const layerRect = document.getElementById('window-layer').getBoundingClientRect();
          const r = el.getBoundingClientRect();
          rs = {
            dir: handle.dataset.dir,
            sx: e.clientX,
            sy: e.clientY,
            left: r.left - layerRect.left,
            top: r.top - layerRect.top,
            width: r.width,
            height: r.height
          };
          handle.setPointerCapture(e.pointerId);
        });
        handle.addEventListener('pointermove', (e) => {
          if (!rs) return;
          const dx = e.clientX - rs.sx;
          const dy = e.clientY - rs.sy;
          let { left, top, width, height, dir } = rs;
          const minW = 320, minH = 240;

          if (dir.includes('e')) width = Math.max(minW, rs.width + dx);
          if (dir.includes('s')) height = Math.max(minH, rs.height + dy);
          if (dir.includes('w')) {
            const nw = Math.max(minW, rs.width - dx);
            left = rs.left + (rs.width - nw);
            width = nw;
          }
          if (dir.includes('n')) {
            const nh = Math.max(minH, rs.height - dy);
            top = Math.max(0, rs.top + (rs.height - nh));
            height = nh;
          }

          el.style.left = `${left}px`;
          el.style.top = `${top}px`;
          el.style.width = `${width}px`;
          el.style.height = `${height}px`;
        });
        handle.addEventListener('pointerup', () => {
          if (rs && win.instance?.onResize) win.instance.onResize();
          rs = null;
        });
      });
    }
  };

  function escapeHtml(str) {
    return String(str ?? '')
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;');
  }

  function formatBytes(bytes) {
    if (!Number.isFinite(bytes) || bytes < 0) return '0 B';
    const units = ['B', 'KB', 'MB', 'GB', 'TB'];
    let v = bytes, i = 0;
    while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
    return `${v.toFixed(i === 0 ? 0 : 1)} ${units[i]}`;
  }

  async function api(url, opts = {}) {
    const res = await fetch(url, opts);
    if (res.status === 401) {
      window.location.href = '/';
      throw new Error('Authentication required');
    }
    const ct = res.headers.get('content-type') || '';
    const data = ct.includes('application/json') ? await res.json() : await res.text();
    if (!res.ok) {
      throw new Error((data && data.error) ? data.error : `HTTP ${res.status}`);
    }
    return data;
  }

  function toast(message) {
    const stack = document.getElementById('toast-stack');
    const t = document.createElement('div');
    t.className = 'toast';
    t.textContent = message;
    stack.appendChild(t);
    setTimeout(() => t.remove(), 3000);
  }

  function promptModal({ title, description = '', defaultValue = '', placeholder = '' }) {
    return new Promise((resolve) => {
      const backdrop = document.getElementById('prompt-backdrop');
      const titleEl = document.getElementById('prompt-title');
      const descEl = document.getElementById('prompt-desc');
      const inputEl = document.getElementById('prompt-input');
      const okBtn = document.getElementById('prompt-ok');
      const cancelBtn = document.getElementById('prompt-cancel');

      titleEl.textContent = title;
      descEl.textContent = description;
      inputEl.value = defaultValue;
      inputEl.placeholder = placeholder;
      backdrop.hidden = false;
      inputEl.focus();
      inputEl.select();

      const cleanup = (val) => {
        backdrop.hidden = true;
        okBtn.onclick = null;
        cancelBtn.onclick = null;
        inputEl.onkeydown = null;
        resolve(val);
      };

      okBtn.onclick = () => cleanup(inputEl.value);
      cancelBtn.onclick = () => cleanup(null);
      inputEl.onkeydown = (e) => {
        if (e.key === 'Enter') cleanup(inputEl.value);
        if (e.key === 'Escape') cleanup(null);
      };
    });
  }

  function showContextMenu(x, y, items) {
    const menu = document.getElementById('context-menu');
    menu.innerHTML = '';
    items.forEach(item => {
      if (item.sep) {
        menu.appendChild(document.createElement('hr'));
        return;
      }
      const btn = document.createElement('button');
      btn.textContent = item.label;
      btn.onclick = () => {
        menu.hidden = true;
        item.action();
      };
      menu.appendChild(btn);
    });
    menu.hidden = false;
    const mw = menu.offsetWidth || 200;
    const mh = menu.offsetHeight || 180;
    menu.style.left = `${Math.min(x, window.innerWidth - mw - 10)}px`;
    menu.style.top = `${Math.min(y, window.innerHeight - mh - 10)}px`;
  }

  function setTheme(theme) {
    document.documentElement.setAttribute('data-theme', theme);
    localStorage.setItem('mt_theme', theme);
    document.getElementById('cc-theme-dark')?.classList.toggle('active', theme === 'dark');
    document.getElementById('cc-theme-light')?.classList.toggle('active', theme === 'light');
  }

  function setWallpaper(wall) {
    document.documentElement.setAttribute('data-wallpaper', wall);
    localStorage.setItem('mt_wallpaper', wall);
  }

  // Dock proximity magnification
  function initDockMagnification() {
    const dock = document.getElementById('dock');
    const items = () => dock.querySelectorAll('.dock-item');
    dock.addEventListener('pointermove', (e) => {
      if (e.pointerType === 'touch') return;
      items().forEach(item => {
        const rect = item.getBoundingClientRect();
        const center = rect.left + rect.width / 2;
        const dist = Math.abs(e.clientX - center);
        const factor = Math.max(0, 1 - dist / 140);
        const scale = 1 + factor * 0.34;
        const lift = factor * 10;
        item.style.transform = `translateY(${-lift}px) scale(${scale})`;
      });
    });
    dock.addEventListener('pointerleave', () => {
      items().forEach(item => { item.style.transform = ''; });
    });
  }

  window.MT.WM = WM;
  window.MT.api = api;
  window.MT.escapeHtml = escapeHtml;
  window.MT.formatBytes = formatBytes;
  window.MT.toast = toast;
  window.MT.prompt = promptModal;
  window.MT.contextMenu = showContextMenu;
  window.MT.setTheme = setTheme;
  window.MT.setWallpaper = setWallpaper;
  window.MT.initDockMagnification = initDockMagnification;
})();
