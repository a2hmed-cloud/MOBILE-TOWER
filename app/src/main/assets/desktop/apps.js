(function () {
  const { WM, api, escapeHtml, formatBytes, toast, prompt, contextMenu, setTheme, setWallpaper, initDockMagnification, Icons } = window.MT;

  let latestSystemStatus = null;
  let wizardAutoOpened = false;

  // Hydrate all static [data-svg] placeholders cleanly with vector SVG icons
  function hydrateSvgIcons() {
    document.querySelectorAll('[data-svg]').forEach(el => {
      const name = el.getAttribute('data-svg');
      const size = Number(el.getAttribute('data-size') || '16');
      el.innerHTML = Icons.icon(name, size);
    });
  }

  // Notes & Text Editor
  WM.registerApp('notes', {
    title: 'Notes',
    width: 740,
    height: 490,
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
            btn.innerHTML = `${Icons.icon('notes', 14)}<span>${escapeHtml(entry.name)}</span>`;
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
            method: 'POST', headers: { 'Content-Type': 'application/json' },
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
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ path: target, content: `# ${name}\n\n` })
        });
        openFile(target);
      };

      if (opts?.openFile) openFile(opts.openFile);
      else loadNotesList();

      return { onOpen(o) { if (o?.openFile) openFile(o.openFile); } };
    }
  });

  // System Settings
  WM.registerApp('settings', {
    title: 'System Settings',
    width: 760,
    height: 540,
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
            <div style="display:flex;gap:10px;flex-wrap:wrap;align-items:center">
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
              <div class="kv-box"><small>PROOT BINARY</small><strong>${rt.prootBundled ? 'Bundled (libproot.so)' : 'Not Bundled in this APK'}</strong></div>
              <div class="kv-box"><small>DEFAULT SHELL</small><strong>${escapeHtml(rt.defaultShellName || 'sh')}</strong></div>
              <div class="kv-box"><small>POWERSHELL (pwsh)</small><strong>${rt.powerShellInstalled ? 'Installed' : 'Not Installed'}</strong></div>
              <div class="kv-box"><small>WINE / QEMU x64</small><strong>${rt.wineInstalled ? 'Wine Ready' : (rt.qemuX64Installed ? 'QEMU x64 Installed' : 'Not Installed')}</strong></div>
            </div>
            <div style="display:flex;gap:10px;flex-wrap:wrap;margin-top:12px">
              <button class="btn-primary" id="st-run-selftest">Run Runtime Self-Test</button>
              <button class="btn-secondary" id="st-open-packages">Open Package Manager</button>
              ${!rt.alpineInstalled ? '<button class="btn-secondary" id="st-install-alpine">Install Alpine ARM64 Base</button>' : ''}
            </div>
            <div class="code-box" id="st-selftest-out">Click "Run Runtime Self-Test" to execute: /bin/sh -c "uname -m &amp;&amp; echo MOBILE_TOWER_READY"</div>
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
        root.querySelector('#st-open-packages').onclick = () => WM.openApp('packages');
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
    width: 540,
    height: 430,
    mount(container) {
      const rt = latestSystemStatus?.runtime || {};
      container.innerHTML = `
        <div class="settings-app" style="text-align:center;align-items:center">
          <div class="glyph glyph-purple" style="width:72px;height:72px;border-radius:20px">${Icons.icon('tower', 34)}</div>
          <h2 style="margin:6px 0 0">MOBILE TOWER</h2>
          <p class="cc-sub" style="max-width:420px">
            Phone-powered ARM64 Linux desktop workspace hosted natively on Android and accessed over your local network.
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

  function renderCalendarPopover() {
    const now = new Date();
    const y = now.getFullYear();
    const m = now.getMonth();
    const today = now.getDate();
    document.getElementById('cal-month-title').textContent = now.toLocaleDateString([], { month: 'long', year: 'numeric' });
    document.getElementById('cal-full-date').textContent = now.toLocaleDateString([], { weekday: 'short', month: 'short', day: 'numeric' });

    const firstDay = new Date(y, m, 1).getDay();
    const daysInMonth = new Date(y, m + 1, 0).getDate();
    const grid = document.getElementById('cal-grid');
    const headers = ['Su', 'Mo', 'Tu', 'We', 'Th', 'Fr', 'Sa'].map(d => `<div class="cal-head">${d}</div>`).join('');
    const blanks = Array.from({ length: firstDay }, () => '<div></div>').join('');
    const days = Array.from({ length: daysInMonth }, (_, i) => {
      const d = i + 1;
      return `<div class="cal-day${d === today ? ' today' : ''}">${d}</div>`;
    }).join('');
    grid.innerHTML = headers + blanks + days;
  }

  function initDesktopShell() {
    hydrateSvgIcons();
    const savedTheme = localStorage.getItem('mt_theme') || 'dark';
    const savedWall = localStorage.getItem('mt_wallpaper') || 'dusk';
    setTheme(savedTheme);
    setWallpaper(savedWall);
    initDockMagnification();

    const baseIconsEl = document.getElementById('desktop-icons');
    const baseIconsHtml = baseIconsEl ? baseIconsEl.innerHTML : '';
    let latestDisplayStatus = null;
    let lastDesktopSig = '';

    function bindStaticDesktopIcons() {
      document.querySelectorAll('[data-open]').forEach(el => {
        el.onclick = () => WM.openApp(el.getAttribute('data-open'));
      });
    }
    bindStaticDesktopIcons();

    function desktopFileGlyph(entry) {
      const lower = (entry.name || '').toLowerCase();
      if (entry.isDir) return { cls: 'glyph-blue', svg: Icons.icon('folder', 24) };
      if (lower.endsWith('.exe') || lower.endsWith('.msi') || lower.endsWith('.bat') || lower.endsWith('.cmd')) {
        return { cls: 'glyph-green', svg: Icons.icon('exe', 24) };
      }
      return { cls: 'glyph-slate', svg: Icons.fileIcon(entry.category || 'file', 24) };
    }

    async function syncDesktopApps(force = false) {
      try {
        const [dispSt, filesRes] = await Promise.all([
          api('/api/display/status').catch(() => null),
          api('/api/files/list?path=%2Fhome%2Ftower%2FDesktop').catch(() => ({ entries: [] }))
        ]);
        if (dispSt) latestDisplayStatus = dispSt;
        const entries = (filesRes && Array.isArray(filesRes.entries)) ? filesRes.entries : [];

        const sig = JSON.stringify({
          ff: Boolean(latestDisplayStatus?.firefoxInstalled),
          vnc: Boolean(latestDisplayStatus?.vncInstalled),
          wine: Boolean(latestDisplayStatus?.wineInstalled && latestDisplayStatus?.box64Installed),
          files: entries.map(e => `${e.name}:${e.size}:${e.isDir}`)
        });
        if (!force && sig === lastDesktopSig) return;
        lastDesktopSig = sig;
        if (!baseIconsEl) return;

        baseIconsEl.innerHTML = baseIconsHtml;
        bindStaticDesktopIcons();

        const appendIcon = ({ label, glyphCls, svgHtml, onClick, onContext }) => {
          const btn = document.createElement('button');
          btn.className = 'desktop-icon desktop-icon-dynamic';
          btn.title = label;
          btn.innerHTML = `<span class="glyph ${glyphCls}">${svgHtml}</span><span>${escapeHtml(label)}</span>`;
          btn.onclick = onClick;
          if (onContext) btn.oncontextmenu = onContext;
          baseIconsEl.appendChild(btn);
        };

        if (latestDisplayStatus?.firefoxInstalled) {
          appendIcon({
            label: 'Firefox',
            glyphCls: 'glyph-orange',
            svgHtml: Icons.icon('browser', 24),
            onClick: () => WM.openSeamlessApp('firefox', { appTitle: 'Firefox' })
          });
        }
        if (latestDisplayStatus?.vncInstalled) {
          appendIcon({
            label: 'X11 Term',
            glyphCls: 'glyph-dark',
            svgHtml: Icons.icon('terminal', 22),
            onClick: () => WM.openSeamlessApp('xfce4-terminal', { appTitle: 'X11 Terminal' })
          });
        }
        if (latestDisplayStatus?.wineInstalled && latestDisplayStatus?.box64Installed) {
          appendIcon({
            label: 'Wine (.exe)',
            glyphCls: 'glyph-green',
            svgHtml: Icons.icon('exe', 24),
            onClick: () => WM.openSeamlessApp('winefile', { appTitle: 'Wine File (.exe)' })
          });
        }

        entries.slice(0, 12).forEach(entry => {
          const g = desktopFileGlyph(entry);
          const lower = entry.name.toLowerCase();
          const isWinRun = !entry.isDir && (lower.endsWith('.exe') || lower.endsWith('.msi') || lower.endsWith('.bat') || lower.endsWith('.cmd'));
          appendIcon({
            label: entry.name,
            glyphCls: g.cls,
            svgHtml: g.svg,
            onClick: () => {
              if (entry.isDir) WM.openApp('files', { path: entry.path });
              else if (isWinRun) WM.openSeamlessApp(entry.path, { appTitle: entry.name });
              else if (window.MT.Preview) window.MT.Preview.open(entry.path);
              else WM.openApp('files', { path: '/home/tower/Desktop' });
            },
            onContext: (e) => {
              e.preventDefault();
              e.stopPropagation();
              contextMenu(e.clientX, e.clientY, [
                ...(isWinRun ? [
                  { label: 'Open App Window (Box64 + Wine)', action: () => WM.openSeamlessApp(entry.path, { appTitle: entry.name }) },
                  { label: 'Run inside XFCE Desktop', action: () => WM.openApp('display', { launchTarget: entry.path, appTitle: entry.name }) }
                ] : []),
                { label: entry.isDir ? 'Open Folder' : 'Open / Preview', action: () => entry.isDir ? WM.openApp('files', { path: entry.path }) : window.MT.Preview?.open(entry.path) },
                { label: 'Show in Files', action: () => WM.openApp('files', { path: '/home/tower/Desktop' }) },
                { sep: true },
                { label: 'Delete', danger: true, action: async () => {
                  await api('/api/files/delete', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path: entry.path }) });
                  syncDesktopApps(true);
                  toast(`Deleted ${entry.name}`);
                } }
              ]);
            }
          });
        });
      } catch (_) {}
    }
    window.MT.refreshDesktopApps = () => syncDesktopApps(true);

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
        else if (act === 'open-display') WM.openApp('display');
        else if (act === 'open-files') WM.openApp('files');
        else if (act === 'open-browser') WM.openApp('browser');
        else if (act === 'open-packages') WM.openApp('packages');
        else if (act === 'open-downloads') WM.openApp('downloads');
        else if (act === 'open-wizard') WM.openApp('wizard');
        else if (act === 'open-monitor') WM.openApp('monitor');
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

    document.getElementById('desktop').addEventListener('contextmenu', (e) => {
      if (e.target.closest('.mt-window') || e.target.closest('.desktop-icon')) return;
      e.preventDefault();
      contextMenu(e.clientX, e.clientY, [
        { label: 'Open Linux Display (Full Computer)', action: () => WM.openApp('display') },
        { label: 'Open Files', action: () => WM.openApp('files') },
        { label: 'Open Terminal', action: () => WM.openApp('terminal') },
        { label: 'Open Browser', action: () => WM.openApp('browser') },
        { label: 'Package Manager', action: () => WM.openApp('packages') },
        { label: 'Download Manager', action: () => WM.openApp('downloads') },
        { sep: true },
        { label: 'Toggle Dark / Light', action: () => setTheme(document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark') },
        { label: 'System Monitor', action: () => WM.openApp('monitor') },
        { label: 'System Settings', action: () => WM.openApp('settings') }
      ]);
    });

    document.addEventListener('click', (e) => {
      if (!e.target.closest('.mb-menu-wrap')) document.querySelectorAll('.mb-dropdown').forEach(d => d.classList.remove('open'));
      if (!e.target.closest('#context-menu')) document.getElementById('context-menu').hidden = true;
      if (!e.target.closest('#control-center') && !e.target.closest('#mb-control-btn')) document.getElementById('control-center').hidden = true;
      if (!e.target.closest('#notification-center') && !e.target.closest('#mb-notif-btn')) document.getElementById('notification-center').hidden = true;
      if (!e.target.closest('#calendar-popover') && !e.target.closest('#mb-clock')) document.getElementById('calendar-popover').hidden = true;
    });

    document.getElementById('mb-brand-btn').onclick = () => WM.openApp('about');
    document.getElementById('mb-runtime-badge').onclick = () => WM.openApp('settings');
    document.getElementById('mb-theme-btn').onclick = () => setTheme(document.documentElement.getAttribute('data-theme') === 'dark' ? 'light' : 'dark');
    document.getElementById('mb-control-btn').onclick = (e) => {
      e.stopPropagation();
      const cc = document.getElementById('control-center');
      cc.hidden = !cc.hidden;
      document.getElementById('notification-center').hidden = true;
      document.getElementById('calendar-popover').hidden = true;
    };
    document.getElementById('mb-notif-btn').onclick = (e) => {
      e.stopPropagation();
      const nc = document.getElementById('notification-center');
      nc.hidden = !nc.hidden;
      document.getElementById('control-center').hidden = true;
      document.getElementById('calendar-popover').hidden = true;
    };
    document.getElementById('mb-clock').onclick = (e) => {
      e.stopPropagation();
      const cal = document.getElementById('calendar-popover');
      if (cal.hidden) renderCalendarPopover();
      cal.hidden = !cal.hidden;
      document.getElementById('control-center').hidden = true;
      document.getElementById('notification-center').hidden = true;
    };
    document.getElementById('notif-clear-btn').onclick = async () => {
      await api('/api/notifications/clear', { method: 'POST' });
      pollSystemStatus();
    };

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
        { id: 'display', icon: Icons.icon('desktop', 16), name: 'Linux Display', meta: 'Full X11/XFCE Desktop & Box64+Wine' },
        ...(latestDisplayStatus?.firefoxInstalled ? [{ seamless: 'firefox', appTitle: 'Firefox', icon: Icons.icon('browser', 16), name: 'Firefox', meta: 'Standalone Firefox ARM64 Window' }] : []),
        ...(latestDisplayStatus?.vncInstalled ? [{ seamless: 'xfce4-terminal', appTitle: 'X11 Terminal', icon: Icons.icon('terminal', 16), name: 'X11 Terminal', meta: 'Standalone Linux X11 Terminal' }] : []),
        ...(latestDisplayStatus?.wineInstalled && latestDisplayStatus?.box64Installed ? [{ seamless: 'winefile', appTitle: 'Wine File (.exe)', icon: Icons.icon('exe', 16), name: 'Wine (.exe Runner)', meta: 'Run Windows .exe apps directly in MOBILE TOWER' }] : []),
        { id: 'files', icon: Icons.icon('folder', 16), name: 'Files', meta: 'Linux File Manager & Preview' },
        { id: 'terminal', icon: Icons.icon('terminal', 16), name: 'Terminal', meta: 'Interactive Linux Shell' },
        { id: 'browser', icon: Icons.icon('browser', 16), name: 'Browser', meta: 'Chromium WebView Engine' },
        { id: 'packages', icon: Icons.icon('packages', 16), name: 'Package Manager', meta: 'Install & Update Software' },
        { id: 'downloads', icon: Icons.icon('downloads', 16), name: 'Download Manager', meta: 'Resumable File Downloads' },
        { id: 'monitor', icon: Icons.icon('monitor', 16), name: 'System Monitor', meta: 'CPU, Memory & Processes' },
        { id: 'notes', icon: Icons.icon('notes', 16), name: 'Notes', meta: 'Text & Markdown Editor' },
        { id: 'settings', icon: Icons.icon('settings', 16), name: 'System Settings', meta: 'Appearance & Runtime Diagnostics' },
        { id: 'about', icon: Icons.icon('tower', 16), name: 'About Mobile Tower', meta: 'Host Info' }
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
        row.onclick = () => {
          spotBackdrop.hidden = true;
          if (a.seamless) WM.openSeamlessApp(a.seamless, { appTitle: a.appTitle });
          else WM.openApp(a.id, a.opts || {});
        };
        spotResults.appendChild(row);
      });
      files.forEach(f => {
        const row = document.createElement('button');
        row.className = 'spot-row';
        row.innerHTML = `<span>${Icons.fileIcon(f.category, 16)}</span><strong>${escapeHtml(f.name)}</strong><span class="spot-meta">${escapeHtml(f.path)}</span>`;
        row.onclick = () => {
          spotBackdrop.hidden = true;
          if (f.isDir) WM.openApp('files', { path: f.path });
          else if (window.MT.Preview) window.MT.Preview.open(f.path);
          else WM.openApp('notes', { openFile: f.path });
        };
        spotResults.appendChild(row);
      });
    }

    document.getElementById('mb-spotlight-btn').onclick = openSpotlight;
    spotBackdrop.addEventListener('click', (e) => { if (e.target === spotBackdrop) spotBackdrop.hidden = true; });
    spotInput.addEventListener('input', () => renderSpotlight(spotInput.value));

    window.addEventListener('keydown', (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'k') {
        e.preventDefault();
        if (spotBackdrop.hidden) openSpotlight();
        else spotBackdrop.hidden = true;
      } else if (e.key === 'Escape') {
        spotBackdrop.hidden = true;
        document.getElementById('control-center').hidden = true;
        document.getElementById('notification-center').hidden = true;
        document.getElementById('calendar-popover').hidden = true;
        document.getElementById('context-menu').hidden = true;
      } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'w' && WM.activeId) {
        e.preventDefault();
        WM.closeWindow(WM.activeId);
      }
    });

    function updateClock() {
      const now = new Date();
      document.getElementById('mb-clock').textContent = now.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit' });
    }
    updateClock();
    setInterval(updateClock, 15000);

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

        if (!wizardAutoOpened && st.wizardCompleted === false) {
          wizardAutoOpened = true;
          WM.openApp('wizard');
        }
      } catch (_) {}
    }

    pollSystemStatus();
    syncDesktopApps(true);
    setInterval(() => { pollSystemStatus(); syncDesktopApps(false); }, 4500);
    WM.openApp('files');
  }

  initDesktopShell();
})();
