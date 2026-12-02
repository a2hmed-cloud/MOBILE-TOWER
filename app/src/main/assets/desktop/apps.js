(function () {
  const { WM, api, escapeHtml, formatBytes, toast, prompt, contextMenu, setTheme, setWallpaper, initDockMagnification } = window.MT;

  let latestSystemStatus = null;

  // Notes & Text Editor (connected to real /home/tower/Notes and Linux files)
  WM.registerApp('notes', {
    title: 'Notes',
    width: 720,
    height: 480,
    mount(container, win, opts) {
      let currentPath = opts.openFile || null;

      container.innerHTML = `
        <div class="notes-app">
          <aside class="notes-list">
            <button class="btn-primary" data-act="new-note" style="margin-bottom:6px">+ New Note</button>
            <div class="notes-files" style="display:flex;flex-direction:column;gap:3px"></div>
          </aside>
          <div class="notes-editor">
            <div style="display:flex;align-items:center;gap:8px">
              <strong class="note-path" style="font-size:12.5px;flex:1;overflow:hidden;text-overflow:ellipsis">Select or create a note</strong>
              <button class="btn-primary" data-act="save">Save</button>
            </div>
            <textarea class="notes-textarea" placeholder="Write notes or edit Linux text files…"></textarea>
          </div>
        </div>
      `;

      const listEl = container.querySelector('.notes-files');
      const pathEl = container.querySelector('.note-path');
      const editorEl = container.querySelector('.notes-textarea');

      async function loadNotesList() {
        try {
          const data = await api('/api/files/list?path=%2Fhome%2Ftower%2FNotes');
          listEl.innerHTML = '';
          (data.entries || []).filter(e => !e.isDir).forEach(entry => {
            const btn = document.createElement('button');
            btn.className = 'side-btn' + (entry.path === currentPath ? ' active' : '');
            btn.textContent = `📝 ${entry.name}`;
            btn.onclick = () => openFile(entry.path);
            listEl.appendChild(btn);
          });
          if (!currentPath && data.entries?.length) {
            const first = data.entries.find(e => !e.isDir);
            if (first) openFile(first.path);
          }
        } catch (_) {}
      }

      async function openFile(path) {
        try {
          const data = await api(`/api/files/read?path=${encodeURIComponent(path)}`);
          if (data.isBinary) {
            toast('Cannot open binary file in text editor');
            return;
          }
          currentPath = data.path;
          pathEl.textContent = data.path;
          editorEl.value = data.content || '';
          win.titleEl.textContent = `Notes — ${data.name}`;
          loadNotesList();
        } catch (err) { toast(err.message); }
      }

      async function saveCurrent() {
        if (!currentPath) {
          const name = await prompt({ title: 'Save Note', description: 'Enter filename in /home/tower/Notes', defaultValue: 'Note.md' });
          if (!name) return;
          currentPath = `/home/tower/Notes/${name}`;
        }
        try {
          await api('/api/files/write', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: currentPath, content: editorEl.value })
          });
          pathEl.textContent = currentPath;
          toast('Saved to Linux filesystem');
          loadNotesList();
        } catch (err) { toast(err.message); }
      }

      container.querySelector('[data-act="save"]').onclick = saveCurrent;
      container.querySelector('[data-act="new-note"]').onclick = async () => {
        const name = await prompt({ title: 'New Note', description: 'Filename in /home/tower/Notes', placeholder: 'ideas.md' });
        if (!name) return;
        const target = `/home/tower/Notes/${name}`;
        await api('/api/files/touch', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ path: target, content: `# ${name}\n\n` })
        });
        openFile(target);
      };

      if (opts?.openFile) openFile(opts.openFile);
      else loadNotesList();

      return {
        onOpen(o) { if (o?.openFile) openFile(o.openFile); }
      };
    }
  });

  // System Settings
  WM.registerApp('settings', {
    title: 'System Settings',
    width: 740,
    height: 520,
    mount(container) {
      container.innerHTML = `<div class="settings-app">Loading system status…</div>`;
      const root = container.querySelector('.settings-app');

      async function render() {
        const st = await api('/api/system/status');
        latestSystemStatus = st;
        const rt = st.runtime || {};
        root.innerHTML = `
          <div class="settings-card">
            <h3>Appearance & Desktop</h3>
            <div style="display:flex;gap:12px;flex-wrap:wrap;align-items:center">
              <button class="btn-secondary" data-theme="dark">Dark Mode</button>
              <button class="btn-secondary" data-theme="light">Light Mode</button>
              <button class="btn-secondary" data-wall="dusk">Blue Dusk</button>
              <button class="btn-secondary" data-wall="aurora">Aurora</button>
              <button class="btn-secondary" data-wall="midnight">Obsidian</button>
              <button class="btn-secondary" data-wall="daylight">Studio Light</button>
            </div>
          </div>

          <div class="settings-card">
            <h3>Linux Runtime & PRoot Diagnostics</h3>
            <p class="cc-sub">${escapeHtml(rt.details || '')}</p>
            <div class="kv-grid">
              <div class="kv-box"><small>RUNTIME MODE</small><strong>${escapeHtml(rt.modeLabel || 'Unknown')}</strong></div>
              <div class="kv-box"><small>ALPINE ROOTFS</small><strong>${rt.alpineInstalled ? escapeHtml(rt.alpineVersion || 'Installed') : 'Not Installed'}</strong></div>
              <div class="kv-box"><small>PROOT NATIVE BINARY</small><strong>${rt.prootBundled ? 'Bundled (libproot.so)' : 'Not Bundled in this APK'}</strong></div>
              <div class="kv-box"><small>POWERSHELL (pwsh)</small><strong>${rt.powerShellInstalled ? 'Installed' : 'Not Installed (Wrapper Active)'}</strong></div>
            </div>
            <div style="display:flex;gap:10px;flex-wrap:wrap;margin-top:12px">
              <button class="btn-primary" id="st-run-selftest">Run Runtime Self-Test</button>
              ${!rt.alpineInstalled ? '<button class="btn-secondary" id="st-install-alpine">Install Alpine ARM64 Base</button>' : ''}
            </div>
            <div class="code-box" id="st-selftest-out">Click "Run Runtime Self-Test" to execute: /bin/sh -c "uname -m && echo MOBILE_TOWER_READY"</div>
          </div>

          <div class="settings-card">
            <h3>Android Host Hardware</h3>
            <div class="kv-grid">
              <div class="kv-box"><small>DEVICE</small><strong>${escapeHtml(st.hostName)}</strong></div>
              <div class="kv-box"><small>ANDROID</small><strong>${escapeHtml(st.androidVersion)}</strong></div>
              <div class="kv-box"><small>HOST ADDRESS</small><strong>${escapeHtml(st.address)}</strong></div>
              <div class="kv-box"><small>ABIS</small><strong>${escapeHtml((rt.abis || []).join(', '))}</strong></div>
              <div class="kv-box"><small>MEMORY AVAILABLE</small><strong>${formatBytes(st.memoryAvailBytes)} / ${formatBytes(st.memoryTotalBytes)}</strong></div>
              <div class="kv-box"><small>STORAGE FREE</small><strong>${formatBytes(st.storageFreeBytes)} / ${formatBytes(st.storageTotalBytes)}</strong></div>
            </div>
          </div>
        `;

        root.querySelectorAll('[data-theme]').forEach(b => b.onclick = () => setTheme(b.dataset.theme));
        root.querySelectorAll('[data-wall]').forEach(b => b.onclick = () => setWallpaper(b.dataset.wall));
        root.querySelector('#st-run-selftest').onclick = async () => {
          const outBox = root.querySelector('#st-selftest-out');
          outBox.textContent = 'Running real process test…';
          try {
            const res = await api('/api/runtime/selftest', { method: 'POST' });
            outBox.textContent =
              `Command: ${res.command}\nMode: ${res.modeLabel}\nExit Code: ${res.exitCode} (${res.durationMs}ms)\nPassed: ${res.passed}\n\nSTDOUT:\n${res.stdout || '(empty)'}\n${res.stderr ? `\nSTDERR:\n${res.stderr}` : ''}\nNote: ${res.note}`;
          } catch (err) {
            outBox.textContent = `Self-test error: ${err.message}`;
          }
        };
        root.querySelector('#st-install-alpine')?.addEventListener('click', async () => {
          await api('/api/runtime/install-alpine', { method: 'POST' });
          toast('Alpine ARM64 installation started on host');
        });
      }

      render();
      return { onOpen() { render(); } };
    }
  });

  // About Mobile Tower
  WM.registerApp('about', {
    title: 'About Mobile Tower',
    width: 520,
    height: 410,
    mount(container) {
      const rt = latestSystemStatus?.runtime || {};
      container.innerHTML = `
        <div class="settings-app" style="text-align:center;align-items:center">
          <div class="glyph glyph-purple" style="width:72px;height:72px;font-size:34px;border-radius:20px">🗼</div>
          <h2 style="margin:6px 0 0">MOBILE TOWER</h2>
          <p class="cc-sub" style="max-width:400px">
            Phone-powered desktop workspace hosted on Android and streamed over your local Wi-Fi network.
          </p>
          <div class="kv-grid" style="width:100%;text-align:left">
            <div class="kv-box"><small>HOST DEVICE</small><strong>${escapeHtml(latestSystemStatus?.hostName || 'Android Host')}</strong></div>
            <div class="kv-box"><small>RUNTIME</small><strong>${escapeHtml(rt.modeLabel || 'Active')}</strong></div>
            <div class="kv-box"><small>BROWSER ENGINE</small><strong>Android System WebView (Chromium)</strong></div>
            <div class="kv-box"><small>SECURITY</small><strong>LAN Session Auth + Canonical FS Sandbox</strong></div>
          </div>
        </div>
      `;
    }
  });

  // Menu Bar, Overlays, Spotlight, Control Center, Notification Center, Keyboard Shortcuts
  function initDesktopShell() {
    const savedTheme = localStorage.getItem('mt_theme') || 'dark';
    const savedWall = localStorage.getItem('mt_wallpaper') || 'dusk';
    setTheme(savedTheme);
    setWallpaper(savedWall);
    initDockMagnification();

    // Open apps from Desktop Icons & Dock
    document.querySelectorAll('[data-open]').forEach(el => {
      el.addEventListener('click', () => WM.openApp(el.getAttribute('data-open')));
    });

    // Menu bar dropdowns
    document.querySelectorAll('.mb-item[data-menu]').forEach(btn => {
      btn.addEventListener('click', (e) => {
        e.stopPropagation();
        const id = `menu-${btn.dataset.menu}`;
        const target = document.getElementById(id);
        const wasOpen = target.classList.contains('open');
        document.querySelectorAll('.mb-dropdown').forEach(d => d.classList.remove('open'));
        if (!wasOpen) target.classList.add('open');
      });
    });

    document.querySelectorAll('.mb-dropdown button[data-action]').forEach(btn => {
      btn.addEventListener('click', async () => {
        const act = btn.dataset.action;
        document.querySelectorAll('.mb-dropdown').forEach(d => d.classList.remove('open'));
        if (act === 'new-terminal') WM.openApp('terminal');
        else if (act === 'open-files') WM.openApp('files');
        else if (act === 'open-browser') WM.openApp('browser');
        else if (act === 'open-settings') WM.openApp('settings');
        else if (act === 'open-about') WM.openApp('about');
        else if (act === 'close-window' && WM.activeId) WM.closeWindow(WM.activeId);
        else if (act === 'minimize-all') WM.minimizeAll();
        else if (act === 'restore-all') WM.restoreAll();
        else if (act === 'tile-workspace') WM.cascadeWindows();
        else if (act === 'toggle-theme') setTheme(document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
        else if (act.startsWith('wallpaper-')) setWallpaper(act.replace('wallpaper-', ''));
        else if (act === 'new-folder') {
          const name = await prompt({ title: 'New Folder', description: 'Create folder in /home/tower/Desktop' });
          if (name) {
            await api('/api/files/mkdir', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path: `/home/tower/Desktop/${name}` }) });
            toast(`Created ${name}`);
          }
        } else if (act === 'disconnect') {
          await api('/api/auth/logout', { method: 'POST' });
          window.location.href = '/';
        }
      });
    });

    // Desktop right-click context menu
    document.getElementById('desktop').addEventListener('contextmenu', (e) => {
      if (e.target.closest('.mt-window') || e.target.closest('.desktop-icon')) return;
      e.preventDefault();
      contextMenu(e.clientX, e.clientY, [
        { label: 'Open Files', action: () => WM.openApp('files') },
        { label: 'Open Terminal', action: () => WM.openApp('terminal') },
        { label: 'Open Browser', action: () => WM.openApp('browser') },
        { sep: true },
        { label: 'Toggle Dark / Light', action: () => setTheme(document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark') },
        { label: 'System Settings', action: () => WM.openApp('settings') }
      ]);
    });

    // Global click dismisses popovers/context menus
    document.addEventListener('click', (e) => {
      if (!e.target.closest('.mb-menu-wrap')) {
        document.querySelectorAll('.mb-dropdown').forEach(d => d.classList.remove('open'));
      }
      if (!e.target.closest('#context-menu')) {
        document.getElementById('context-menu').hidden = true;
      }
      if (!e.target.closest('#control-center') && !e.target.closest('#mb-control-btn')) {
        document.getElementById('control-center').hidden = true;
      }
      if (!e.target.closest('#notification-center') && !e.target.closest('#mb-notif-btn')) {
        document.getElementById('notification-center').hidden = true;
      }
    });

    document.getElementById('mb-brand-btn').onclick = () => WM.openApp('about');
    document.getElementById('mb-runtime-badge').onclick = () => WM.openApp('settings');
    document.getElementById('mb-theme-btn').onclick = () => setTheme(document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
    document.getElementById('mb-control-btn').onclick = (e) => {
      e.stopPropagation();
      const cc = document.getElementById('control-center');
      cc.hidden = !cc.hidden;
      document.getElementById('notification-center').hidden = true;
    };
    document.getElementById('mb-notif-btn').onclick = (e) => {
      e.stopPropagation();
      const nc = document.getElementById('notification-center');
      nc.hidden = !nc.hidden;
      document.getElementById('control-center').hidden = true;
    };
    document.getElementById('notif-clear-btn').onclick = async () => {
      await api('/api/notifications/clear', { method: 'POST' });
      pollSystemStatus();
    };

    // Control Center controls
    document.querySelectorAll('[data-set-theme]').forEach(b => b.onclick = () => setTheme(b.dataset.setTheme));
    document.querySelectorAll('[data-set-wall]').forEach(b => b.onclick = () => setWallpaper(b.dataset.setWall));
    document.getElementById('cc-settings-btn').onclick = () => {
      document.getElementById('control-center').hidden = true;
      WM.openApp('settings');
    };
    document.getElementById('cc-selftest-btn').onclick = async () => {
      try {
        const r = await api('/api/runtime/selftest', { method: 'POST' });
        toast(r.passed ? `Self-test passed (${r.modeLabel})` : `Self-test failed (${r.exitCode})`);
      } catch (err) { toast(err.message); }
    };

    // Spotlight
    const spotBackdrop = document.getElementById('spotlight-backdrop');
    const spotInput = document.getElementById('spotlight-input');
    const spotResults = document.getElementById('spotlight-results');

    function openSpotlight() {
      spotBackdrop.hidden = false;
      spotInput.value = '';
      renderSpotlight('');
      spotInput.focus();
    }

    async function renderSpotlight(q) {
      const apps = [
        { id: 'files', icon: '📁', name: 'Files', meta: 'Linux File Manager' },
        { id: 'terminal', icon: '⌘', name: 'Terminal', meta: 'PowerShell-Inspired Linux Shell' },
        { id: 'browser', icon: '🌐', name: 'Browser', meta: 'Chromium WebView Engine' },
        { id: 'notes', icon: '📝', name: 'Notes', meta: 'Text & Markdown Editor' },
        { id: 'settings', icon: '⚙️', name: 'System Settings', meta: 'Appearance & Runtime Diagnostics' },
        { id: 'about', icon: '🗼', name: 'About Mobile Tower', meta: 'Host Info' }
      ].filter(a => !q || a.name.toLowerCase().includes(q.toLowerCase()) || a.meta.toLowerCase().includes(q.toLowerCase()));

      let files = [];
      if (q.trim().length >= 2) {
        try {
          const data = await api(`/api/files/search?path=%2Fhome%2Ftower&q=${encodeURIComponent(q.trim())}`);
          files = (data.results || []).slice(0, 8);
        } catch (_) {}
      }

      spotResults.innerHTML = '';
      apps.forEach(a => {
        const row = document.createElement('button');
        row.className = 'spot-row';
        row.innerHTML = `<span>${a.icon}</span><strong>${escapeHtml(a.name)}</strong><span class="spot-meta">${escapeHtml(a.meta)}</span>`;
        row.onclick = () => { spotBackdrop.hidden = true; WM.openApp(a.id); };
        spotResults.appendChild(row);
      });
      files.forEach(f => {
        const row = document.createElement('button');
        row.className = 'spot-row';
        row.innerHTML = `<span>${f.isDir ? '📁' : '📄'}</span><strong>${escapeHtml(f.name)}</strong><span class="spot-meta">${escapeHtml(f.path)}</span>`;
        row.onclick = () => {
          spotBackdrop.hidden = true;
          if (f.isDir) WM.openApp('files', { path: f.path });
          else WM.openApp('notes', { openFile: f.path });
        };
        spotResults.appendChild(row);
      });
    }

    document.getElementById('mb-spotlight-btn').onclick = openSpotlight;
    spotBackdrop.addEventListener('click', (e) => { if (e.target === spotBackdrop) spotBackdrop.hidden = true; });
    spotInput.addEventListener('input', () => renderSpotlight(spotInput.value));

    // Keyboard shortcuts
    window.addEventListener('keydown', (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        if (spotBackdrop.hidden) openSpotlight();
        else spotBackdrop.hidden = true;
      } else if (e.key === 'Escape') {
        spotBackdrop.hidden = true;
        document.getElementById('control-center').hidden = true;
        document.getElementById('notification-center').hidden = true;
        document.getElementById('context-menu').hidden = true;
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'w' && WM.activeId) {
        e.preventDefault();
        WM.closeWindow(WM.activeId);
      }
    });

    // Clock
    function updateClock() {
      const now = new Date();
      document.getElementById('mb-clock').textContent = now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    }
    updateClock();
    setInterval(updateClock, 15000);

    // Poll system status & notifications
    async function pollSystemStatus() {
      try {
        const st = await api('/api/system/status');
        latestSystemStatus = st;
        const rt = st.runtime || {};
        document.getElementById('mb-runtime-text').textContent = rt.modeLabel || 'Online';
        document.getElementById('mb-runtime-dot').classList.toggle('good', rt.mode !== 'UNAVAILABLE');
        document.getElementById('cc-host-name').textContent = st.hostName || 'Android Phone Host';
        document.getElementById('cc-host-addr').textContent = st.address || 'Connected';
        document.getElementById('cc-runtime-mode').textContent = rt.modeLabel || 'Active';
        document.getElementById('cc-mem').textContent = formatBytes(st.memoryAvailBytes);
        document.getElementById('cc-storage').textContent = formatBytes(st.storageFreeBytes);

        const notifs = st.notifications || [];
        const badge = document.getElementById('notif-badge');
        badge.hidden = notifs.length === 0;
        badge.textContent = String(notifs.length);

        const list = document.getElementById('notif-list');
        list.innerHTML = notifs.length === 0
          ? '<p class="cc-sub">No notifications.</p>'
          : notifs.map(n => `<div class="notif-card"><b>${escapeHtml(n.title)}</b><p>${escapeHtml(n.message)}</p></div>`).join('');
      } catch (_) {}
    }

    pollSystemStatus();
    setInterval(pollSystemStatus, 4000);

    // Launch initial Files & Terminal workspace cleanly on first load
    WM.openApp('files');
  }

  initDesktopShell();
})();
