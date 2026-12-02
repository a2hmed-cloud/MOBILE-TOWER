(function () {
  const { WM, api, escapeHtml, formatBytes, toast, prompt, contextMenu } = window.MT;

  const ICONS = {
    folder: '📁',
    text: '📄',
    image: '🖼️',
    audio: '🎵',
    video: '🎬',
    archive: '🗜️',
    file: '📦'
  };

  WM.registerApp('files', {
    title: 'Files',
    width: 860,
    height: 540,
    mount(container, win, opts) {
      const state = {
        cwd: opts.path || '/home/tower',
        history: [opts.path || '/home/tower'],
        histIndex: 0,
        viewMode: 'list',
        entries: [],
        clipboard: null, // { mode: 'copy'|'cut', path, name }
        searchQuery: ''
      };

      container.innerHTML = `
        <div class="files-app">
          <div class="files-toolbar">
            <button class="btn-secondary" data-act="back" title="Back">◀</button>
            <button class="btn-secondary" data-act="fwd" title="Forward">▶</button>
            <button class="btn-secondary" data-act="up" title="Up">▲</button>
            <button class="btn-secondary" data-act="refresh" title="Refresh">↻</button>
            <button class="btn-secondary" data-act="mkdir">+ Folder</button>
            <button class="btn-secondary" data-act="touch">+ File</button>
            <button class="btn-secondary" data-act="upload">Upload</button>
            <button class="btn-secondary" data-act="paste" hidden>Paste</button>
            <input type="file" class="files-upload-input" multiple hidden>
            <span style="flex:1"></span>
            <input class="search-input" placeholder="Search Linux files…" aria-label="Search files">
            <button class="btn-secondary" data-act="view-toggle" title="Toggle List/Grid">⊞</button>
          </div>
          <div class="files-breadcrumbs"></div>
          <div class="files-main">
            <aside class="files-sidebar">
              <div class="side-heading">FAVORITES</div>
              <button class="side-btn" data-nav="/home/tower">🏠 Home</button>
              <button class="side-btn" data-nav="/home/tower/Desktop">🖥️ Desktop</button>
              <button class="side-btn" data-nav="/home/tower/Documents">📄 Documents</button>
              <button class="side-btn" data-nav="/home/tower/Downloads">⬇️ Downloads</button>
              <button class="side-btn" data-nav="/home/tower/Notes">📝 Notes</button>
              <div class="side-heading">LINUX SYSTEM</div>
              <button class="side-btn" data-nav="/">💽 Root (/)</button>
              <button class="side-btn" data-nav="/etc">⚙️ /etc</button>
              <button class="side-btn" data-nav="/usr">📦 /usr</button>
              <button class="side-btn" data-nav="/tmp">⏱️ /tmp</button>
            </aside>
            <div class="files-content"></div>
          </div>
          <div class="files-statusbar">
            <span class="files-count">Loading…</span>
            <span class="files-storage"></span>
          </div>
        </div>
      `;

      const crumbsEl = container.querySelector('.files-breadcrumbs');
      const contentEl = container.querySelector('.files-content');
      const countEl = container.querySelector('.files-count');
      const storageEl = container.querySelector('.files-storage');
      const searchEl = container.querySelector('.search-input');
      const uploadInput = container.querySelector('.files-upload-input');
      const pasteBtn = container.querySelector('[data-act="paste"]');

      async function navigate(path, pushHistory = true) {
        try {
          state.searchQuery = '';
          searchEl.value = '';
          const data = await api(`/api/files/list?path=${encodeURIComponent(path)}`);
          state.cwd = data.path;
          state.entries = data.entries || [];
          if (pushHistory && state.history[state.histIndex] !== data.path) {
            state.history = state.history.slice(0, state.histIndex + 1);
            state.history.push(data.path);
            state.histIndex = state.history.length - 1;
          }
          renderBreadcrumbs(data.breadcrumbs || []);
          renderEntries(state.entries);
          renderStatus(data.storage);
          highlightSidebar();
          win.titleEl.textContent = `Files — ${state.cwd}`;
        } catch (err) {
          toast(`Files: ${err.message}`);
        }
      }

      async function runSearch(query) {
        if (!query.trim()) {
          navigate(state.cwd, false);
          return;
        }
        try {
          const data = await api(`/api/files/search?path=${encodeURIComponent(state.cwd)}&q=${encodeURIComponent(query)}`);
          state.entries = data.results || [];
          renderEntries(state.entries, true);
          countEl.textContent = `${state.entries.length} search match(es) in ${state.cwd}`;
        } catch (err) {
          toast(err.message);
        }
      }

      function highlightSidebar() {
        container.querySelectorAll('.side-btn[data-nav]').forEach(b => {
          b.classList.toggle('active', b.dataset.nav === state.cwd);
        });
      }

      function renderBreadcrumbs(crumbs) {
        crumbsEl.innerHTML = '';
        crumbs.forEach((c, idx) => {
          const btn = document.createElement('button');
          btn.className = 'crumb-btn' + (idx === crumbs.length - 1 ? ' current' : '');
          btn.textContent = c.name;
          btn.onclick = () => navigate(c.path);
          crumbsEl.appendChild(btn);
          if (idx < crumbs.length - 1) {
            const sep = document.createElement('span');
            sep.textContent = '›';
            sep.style.opacity = '0.5';
            crumbsEl.appendChild(sep);
          }
        });
      }

      function renderStatus(storage) {
        countEl.textContent = `${state.entries.length} item(s)`;
        if (storage) {
          storageEl.textContent = `Workspace: ${formatBytes(storage.workspaceBytes)} · Free: ${formatBytes(storage.freeBytes)}`;
        }
      }

      function openEntry(entry) {
        if (entry.isDir) {
          navigate(entry.path);
        } else if (entry.category === 'text' || entry.size < 131072) {
          WM.openApp('notes', { openFile: entry.path });
        } else {
          window.open(`/api/files/download?path=${encodeURIComponent(entry.path)}`, '_blank');
        }
      }

      function showEntryMenu(x, y, entry) {
        const items = [
          { label: entry.isDir ? 'Open Folder' : 'Open / Edit', action: () => openEntry(entry) },
          { label: 'Copy', action: () => { state.clipboard = { mode: 'copy', path: entry.path, name: entry.name }; pasteBtn.hidden = false; toast(`Copied ${entry.name}`); } },
          { label: 'Cut (Move)', action: () => { state.clipboard = { mode: 'cut', path: entry.path, name: entry.name }; pasteBtn.hidden = false; toast(`Ready to move ${entry.name}`); } },
          { label: 'Rename', action: () => renameEntry(entry) },
          ...(entry.isDir ? [{ label: 'Open in Terminal', action: () => WM.openApp('terminal', { cwd: entry.path }) }] : [{ label: 'Download', action: () => { window.open(`/api/files/download?path=${encodeURIComponent(entry.path)}`, '_blank'); } }]),
          { sep: true },
          { label: 'Delete', action: () => deleteEntry(entry) }
        ];
        contextMenu(x, y, items);
      }

      function renderEntries(entries, isSearch = false) {
        if (entries.length === 0) {
          contentEl.innerHTML = `<div style="padding:36px;text-align:center;color:var(--text-muted)">${isSearch ? 'No matching files found.' : 'Empty directory.'}</div>`;
          return;
        }
        if (state.viewMode === 'grid') {
          const grid = document.createElement('div');
          grid.className = 'files-grid';
          entries.forEach(entry => {
            const card = document.createElement('div');
            card.className = 'file-card';
            card.innerHTML = `
              <div class="file-card-icon">${ICONS[entry.category] || ICONS.file}</div>
              <div class="file-card-name">${escapeHtml(entry.name)}</div>
            `;
            card.ondblclick = () => openEntry(entry);
            card.onclick = (e) => { if (e.detail === 1 && window.innerWidth < 720 && entry.isDir) openEntry(entry); };
            card.oncontextmenu = (e) => { e.preventDefault(); showEntryMenu(e.clientX, e.clientY, entry); };
            grid.appendChild(card);
          });
          contentEl.innerHTML = '';
          contentEl.appendChild(grid);
        } else {
          const table = document.createElement('table');
          table.className = 'files-list-table';
          table.innerHTML = `<thead><tr><th>Name</th><th>Size</th><th>Perms</th><th>Modified</th><th></th></tr></thead><tbody></tbody>`;
          const tbody = table.querySelector('tbody');
          entries.forEach(entry => {
            const tr = document.createElement('tr');
            tr.className = 'file-row';
            const dateStr = entry.modifiedAt ? new Date(entry.modifiedAt).toLocaleString() : '—';
            tr.innerHTML = `
              <td><div class="file-name-cell"><span>${ICONS[entry.category] || ICONS.file}</span><span>${escapeHtml(entry.name)}</span></div></td>
              <td>${entry.isDir ? '—' : formatBytes(entry.size)}</td>
              <td style="font-family:var(--font-mono);font-size:11px;opacity:.75">${escapeHtml(entry.permissions || '')}</td>
              <td style="color:var(--text-muted);font-size:11.5px">${escapeHtml(dateStr)}</td>
              <td><button class="btn-ghost row-more" title="Actions">⋯</button></td>
            `;
            tr.ondblclick = () => openEntry(entry);
            tr.oncontextmenu = (e) => { e.preventDefault(); showEntryMenu(e.clientX, e.clientY, entry); };
            tr.querySelector('.row-more').onclick = (e) => {
              e.stopPropagation();
              const r = e.target.getBoundingClientRect();
              showEntryMenu(r.left, r.bottom + 4, entry);
            };
            tbody.appendChild(tr);
          });
          contentEl.innerHTML = '';
          contentEl.appendChild(table);
        }
      }

      async function renameEntry(entry) {
        const newName = await prompt({ title: 'Rename', description: `Enter new name for ${entry.name}`, defaultValue: entry.name });
        if (!newName || newName === entry.name) return;
        try {
          await api('/api/files/rename', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: entry.path, newName })
          });
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      }

      async function deleteEntry(entry) {
        if (!confirm(`Delete "${entry.name}" from ${state.cwd}?`)) return;
        try {
          await api('/api/files/delete', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: entry.path })
          });
          toast(`Deleted ${entry.name}`);
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      }

      container.querySelector('[data-act="back"]').onclick = () => {
        if (state.histIndex > 0) {
          state.histIndex--;
          navigate(state.history[state.histIndex], false);
        }
      };
      container.querySelector('[data-act="fwd"]').onclick = () => {
        if (state.histIndex < state.history.length - 1) {
          state.histIndex++;
          navigate(state.history[state.histIndex], false);
        }
      };
      container.querySelector('[data-act="up"]').onclick = () => {
        if (state.cwd === '/') return;
        const parent = state.cwd.substring(0, state.cwd.lastIndexOf('/')) || '/';
        navigate(parent);
      };
      container.querySelector('[data-act="refresh"]').onclick = () => navigate(state.cwd, false);
      container.querySelector('[data-act="view-toggle"]').onclick = () => {
        state.viewMode = state.viewMode === 'list' ? 'grid' : 'list';
        renderEntries(state.entries);
      };
      container.querySelector('[data-act="mkdir"]').onclick = async () => {
        const name = await prompt({ title: 'New Folder', description: `Create folder in ${state.cwd}`, placeholder: 'Projects' });
        if (!name) return;
        try {
          const full = state.cwd === '/' ? `/${name}` : `${state.cwd}/${name}`;
          await api('/api/files/mkdir', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path: full }) });
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      };
      container.querySelector('[data-act="touch"]').onclick = async () => {
        const name = await prompt({ title: 'New File', description: `Create file in ${state.cwd}`, placeholder: 'readme.txt' });
        if (!name) return;
        try {
          const full = state.cwd === '/' ? `/${name}` : `${state.cwd}/${name}`;
          await api('/api/files/touch', { method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ path: full, content: '' }) });
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      };
      container.querySelector('[data-act="upload"]').onclick = () => uploadInput.click();
      uploadInput.onchange = async () => {
        for (const file of uploadInput.files) {
          try {
            const buf = await file.arrayBuffer();
            await api(`/api/files/upload?path=${encodeURIComponent(state.cwd)}&filename=${encodeURIComponent(file.name)}`, {
              method: 'POST',
              body: buf
            });
            toast(`Uploaded ${file.name}`);
          } catch (err) { toast(`Upload failed: ${err.message}`); }
        }
        uploadInput.value = '';
        navigate(state.cwd, false);
      };
      pasteBtn.onclick = async () => {
        if (!state.clipboard) return;
        try {
          const endpoint = state.clipboard.mode === 'cut' ? '/api/files/move' : '/api/files/copy';
          await api(endpoint, {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ source: state.clipboard.path, destination: state.cwd })
          });
          toast(`${state.clipboard.mode === 'cut' ? 'Moved' : 'Copied'} ${state.clipboard.name}`);
          if (state.clipboard.mode === 'cut') {
            state.clipboard = null;
            pasteBtn.hidden = true;
          }
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      };

      let searchTimer = null;
      searchEl.addEventListener('input', () => {
        clearTimeout(searchTimer);
        searchTimer = setTimeout(() => runSearch(searchEl.value), 250);
      });

      container.querySelectorAll('.side-btn[data-nav]').forEach(btn => {
        btn.onclick = () => navigate(btn.dataset.nav);
      });

      navigate(state.cwd, false);
      return {
        onOpen(o) { if (o?.path) navigate(o.path); }
      };
    }
  });
})();
