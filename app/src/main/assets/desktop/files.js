(function () {
  const { WM, api, escapeHtml, formatBytes, toast, prompt, contextMenu, Icons } = window.MT;

  WM.registerApp('files', {
    title: 'Files',
    width: 900,
    height: 560,
    mount(container, win, opts) {
      const state = {
        cwd: opts.path || '/home/tower',
        history: [opts.path || '/home/tower'],
        histIndex: 0,
        viewMode: 'list',
        sortBy: 'name', // 'name' | 'size' | 'modifiedAt'
        sortAsc: true,
        entries: [],
        selected: new Set(),
        clipboard: null, // { mode: 'copy'|'cut', paths: [] }
        searchQuery: ''
      };

      container.innerHTML = `
        <div class="files-app">
          <div class="files-toolbar">
            <button class="btn-secondary" data-act="back" title="Back">${Icons.icon('back', 14)}</button>
            <button class="btn-secondary" data-act="fwd" title="Forward">${Icons.icon('forward', 14)}</button>
            <button class="btn-secondary" data-act="up" title="Up">${Icons.icon('up', 14)}</button>
            <button class="btn-secondary" data-act="refresh" title="Refresh">${Icons.icon('refresh', 14)}</button>
            <button class="btn-secondary" data-act="mkdir">${Icons.icon('plus', 14)} Folder</button>
            <button class="btn-secondary" data-act="touch">${Icons.icon('plus', 14)} File</button>
            <button class="btn-secondary" data-act="upload">${Icons.icon('upload', 14)} Upload</button>
            <button class="btn-secondary" data-act="paste" hidden>Paste</button>
            <input type="file" class="files-upload-input" multiple hidden>
            <span style="flex:1"></span>
            <select class="search-input files-sort-select" style="min-width:110px" aria-label="Sort by">
              <option value="name">Sort: Name</option>
              <option value="size">Sort: Size</option>
              <option value="modifiedAt">Sort: Modified</option>
            </select>
            <input class="search-input" placeholder="Search Linux files…" aria-label="Search files">
            <button class="btn-secondary" data-act="view-toggle" title="Toggle List/Grid">${Icons.icon('grid', 14)}</button>
          </div>
          <div class="files-bulkbar" hidden>
            <span class="bulk-label">0 selected</span>
            <span style="flex:1"></span>
            <button class="btn-secondary" data-bulk="copy">${Icons.icon('copy', 13)} Copy</button>
            <button class="btn-secondary" data-bulk="cut">Cut</button>
            <button class="btn-danger" data-bulk="delete">${Icons.icon('trash', 13)} Delete</button>
            <button class="btn-ghost" data-bulk="clear">Clear</button>
          </div>
          <div class="files-breadcrumbs"></div>
          <div class="files-main">
            <aside class="files-sidebar">
              <div class="side-heading">FAVORITES</div>
              <button class="side-btn" data-nav="/home/tower">${Icons.icon('home', 14)} Home</button>
              <button class="side-btn" data-nav="/home/tower/Desktop">${Icons.icon('desktop', 14)} Desktop</button>
              <button class="side-btn" data-nav="/home/tower/Documents">${Icons.icon('text', 14)} Documents</button>
              <button class="side-btn" data-nav="/home/tower/Downloads">${Icons.icon('downloads', 14)} Downloads</button>
              <button class="side-btn" data-nav="/home/tower/Apps">${Icons.icon('exe', 14)} Apps</button>
              <button class="side-btn" data-nav="/home/tower/Notes">${Icons.icon('notes', 14)} Notes</button>
              <div class="side-heading">LINUX SYSTEM</div>
              <button class="side-btn" data-nav="/">${Icons.icon('harddrive', 14)} Root (/)</button>
              <button class="side-btn" data-nav="/etc">${Icons.icon('settings', 14)} /etc</button>
              <button class="side-btn" data-nav="/usr">${Icons.icon('packages', 14)} /usr</button>
              <button class="side-btn" data-nav="/tmp">${Icons.icon('folder', 14)} /tmp</button>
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
      const searchEl = container.querySelector('input.search-input');
      const sortSel = container.querySelector('.files-sort-select');
      const uploadInput = container.querySelector('.files-upload-input');
      const pasteBtn = container.querySelector('[data-act="paste"]');
      const bulkBar = container.querySelector('.files-bulkbar');
      const bulkLabel = container.querySelector('.bulk-label');

      function updateBulkBar() {
        const count = state.selected.size;
        bulkBar.hidden = count === 0;
        bulkLabel.textContent = `${count} selected`;
      }

      function sortEntries(list) {
        return [...list].sort((a, b) => {
          if (a.isDir !== b.isDir) return a.isDir ? -1 : 1;
          let cmp = 0;
          if (state.sortBy === 'size') cmp = (a.size || 0) - (b.size || 0);
          else if (state.sortBy === 'modifiedAt') cmp = (a.modifiedAt || 0) - (b.modifiedAt || 0);
          else cmp = a.name.localeCompare(b.name, undefined, { sensitivity: 'base' });
          return state.sortAsc ? cmp : -cmp;
        });
      }

      async function navigate(path, pushHistory = true) {
        try {
          state.searchQuery = '';
          searchEl.value = '';
          state.selected.clear();
          updateBulkBar();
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
            sep.textContent = '/';
            sep.style.opacity = '0.45';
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
        } else if (window.MT.Preview) {
          window.MT.Preview.open(entry.path);
        } else {
          window.open(`/api/files/download?path=${encodeURIComponent(entry.path)}`, '_blank');
        }
      }

      async function showDetails(entry) {
        try {
          const info = await api(`/api/files/info?path=${encodeURIComponent(entry.path)}`);
          toast(`${info.name} · ${info.mimeType} · ${formatBytes(info.size)}`);
          if (!entry.isDir && window.MT.Preview) {
            WM.openApp('preview', { path: entry.path });
          }
        } catch (err) { toast(err.message); }
      }

      function showEntryMenu(x, y, entry) {
        const lowerName = (entry.name || '').toLowerCase();
        const isWinRun = !entry.isDir && (lowerName.endsWith('.exe') || lowerName.endsWith('.msi') || lowerName.endsWith('.bat'));
        const items = [
          { label: entry.isDir ? 'Open Folder' : 'Preview / Open', action: () => openEntry(entry) },
          ...(isWinRun ? [{ label: 'Run in Desktop Display (Box64/Wine)', action: () => WM.openApp('display', { launchTarget: entry.path }) }] : []),
          { label: 'Details & Checksum', action: () => showDetails(entry) },
          { label: 'Copy', action: () => { state.clipboard = { mode: 'copy', paths: [entry.path] }; pasteBtn.hidden = false; toast(`Copied ${entry.name}`); } },
          { label: 'Cut (Move)', action: () => { state.clipboard = { mode: 'cut', paths: [entry.path] }; pasteBtn.hidden = false; toast(`Ready to move ${entry.name}`); } },
          { label: 'Rename', action: () => renameEntry(entry) },
          ...(entry.isDir
            ? [{ label: 'Open in Terminal', action: () => WM.openApp('terminal', { cwd: entry.path }) }]
            : [{ label: 'Download', action: () => { window.open(`/api/files/download?path=${encodeURIComponent(entry.path)}`, '_blank'); } }]),
          { sep: true },
          { label: 'Delete', action: () => deleteEntry(entry) }
        ];
        contextMenu(x, y, items);
      }

      function renderEntries(rawEntries, isSearch = false) {
        const entries = sortEntries(rawEntries);
        if (entries.length === 0) {
          contentEl.innerHTML = `<div style="padding:36px;text-align:center;color:var(--text-muted)">${isSearch ? 'No matching files found.' : 'Empty directory. Drop files here to upload.'}</div>`;
          return;
        }
        if (state.viewMode === 'grid') {
          const grid = document.createElement('div');
          grid.className = 'files-grid';
          entries.forEach(entry => {
            const card = document.createElement('div');
            card.className = 'file-card' + (state.selected.has(entry.path) ? ' selected' : '');
            card.innerHTML = `
              <input type="checkbox" class="file-check" ${state.selected.has(entry.path) ? 'checked' : ''} aria-label="Select ${escapeHtml(entry.name)}">
              <div class="file-card-icon">${Icons.fileIcon(entry.category, 28)}</div>
              <div class="file-card-name">${escapeHtml(entry.name)}</div>
            `;
            const cb = card.querySelector('.file-check');
            cb.onclick = (e) => {
              e.stopPropagation();
              if (cb.checked) state.selected.add(entry.path);
              else state.selected.delete(entry.path);
              card.classList.toggle('selected', cb.checked);
              updateBulkBar();
            };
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
          table.innerHTML = `<thead><tr><th style="width:28px"><input type="checkbox" class="select-all-cb" aria-label="Select all"></th><th>Name</th><th>Size</th><th>Perms</th><th>Modified</th><th></th></tr></thead><tbody></tbody>`;
          const tbody = table.querySelector('tbody');
          const allCb = table.querySelector('.select-all-cb');
          allCb.checked = entries.length > 0 && entries.every(e => state.selected.has(e.path));
          allCb.onchange = () => {
            if (allCb.checked) entries.forEach(e => state.selected.add(e.path));
            else state.selected.clear();
            updateBulkBar();
            renderEntries(state.entries, isSearch);
          };

          entries.forEach(entry => {
            const tr = document.createElement('tr');
            tr.className = 'file-row' + (state.selected.has(entry.path) ? ' selected' : '');
            const dateStr = entry.modifiedAt ? new Date(entry.modifiedAt).toLocaleString() : '—';
            tr.innerHTML = `
              <td><input type="checkbox" class="file-check" ${state.selected.has(entry.path) ? 'checked' : ''} aria-label="Select ${escapeHtml(entry.name)}"></td>
              <td><div class="file-name-cell">${Icons.fileIcon(entry.category, 16)}<span>${escapeHtml(entry.name)}</span></div></td>
              <td>${entry.isDir ? '—' : formatBytes(entry.size)}</td>
              <td style="font-family:var(--font-mono);font-size:11px;opacity:.75">${escapeHtml(entry.permissions || '')}</td>
              <td style="color:var(--text-muted);font-size:11.5px">${escapeHtml(dateStr)}</td>
              <td><button class="btn-ghost row-more" title="Actions">${Icons.icon('more', 14)}</button></td>
            `;
            const cb = tr.querySelector('.file-check');
            cb.onclick = (e) => {
              e.stopPropagation();
              if (cb.checked) state.selected.add(entry.path);
              else state.selected.delete(entry.path);
              tr.classList.toggle('selected', cb.checked);
              updateBulkBar();
            };
            tr.ondblclick = () => openEntry(entry);
            tr.oncontextmenu = (e) => { e.preventDefault(); showEntryMenu(e.clientX, e.clientY, entry); };
            tr.querySelector('.row-more').onclick = (e) => {
              e.stopPropagation();
              const r = e.currentTarget.getBoundingClientRect();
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
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: entry.path, newName })
          });
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      }

      async function deleteEntry(entry) {
        if (!confirm(`Delete "${entry.name}" from ${state.cwd}?`)) return;
        try {
          await api('/api/files/delete', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ path: entry.path })
          });
          toast(`Deleted ${entry.name}`);
          navigate(state.cwd, false);
        } catch (err) { toast(err.message); }
      }

      async function uploadFileList(fileList) {
        for (const file of fileList) {
          try {
            const buf = await file.arrayBuffer();
            await api(`/api/files/upload?path=${encodeURIComponent(state.cwd)}&filename=${encodeURIComponent(file.name)}`, {
              method: 'POST',
              body: buf
            });
            toast(`Uploaded ${file.name}`);
          } catch (err) { toast(`Upload failed: ${err.message}`); }
        }
        navigate(state.cwd, false);
      }

      // Drag & drop upload
      contentEl.addEventListener('dragover', (e) => { e.preventDefault(); contentEl.classList.add('drop-active'); });
      contentEl.addEventListener('dragleave', () => contentEl.classList.remove('drop-active'));
      contentEl.addEventListener('drop', (e) => {
        e.preventDefault();
        contentEl.classList.remove('drop-active');
        if (e.dataTransfer?.files?.length) uploadFileList(e.dataTransfer.files);
      });

      container.querySelector('[data-act="back"]').onclick = () => {
        if (state.histIndex > 0) { state.histIndex--; navigate(state.history[state.histIndex], false); }
      };
      container.querySelector('[data-act="fwd"]').onclick = () => {
        if (state.histIndex < state.history.length - 1) { state.histIndex++; navigate(state.history[state.histIndex], false); }
      };
      container.querySelector('[data-act="up"]').onclick = () => {
        if (state.cwd === '/') return;
        const parent = state.cwd.substring(0, state.cwd.lastIndexOf('/')) || '/';
        navigate(parent);
      };
      container.querySelector('[data-act="refresh"]').onclick = () => navigate(state.cwd, false);
      container.querySelector('[data-act="view-toggle"]').onclick = (e) => {
        state.viewMode = state.viewMode === 'list' ? 'grid' : 'list';
        e.currentTarget.innerHTML = Icons.icon(state.viewMode === 'list' ? 'grid' : 'list', 14);
        renderEntries(state.entries);
      };
      sortSel.onchange = () => {
        state.sortBy = sortSel.value;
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
        await uploadFileList(uploadInput.files);
        uploadInput.value = '';
      };
      pasteBtn.onclick = async () => {
        if (!state.clipboard?.paths?.length) return;
        const endpoint = state.clipboard.mode === 'cut' ? '/api/files/move' : '/api/files/copy';
        for (const p of state.clipboard.paths) {
          try {
            await api(endpoint, {
              method: 'POST', headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ source: p, destination: state.cwd })
            });
          } catch (err) { toast(err.message); }
        }
        toast(`${state.clipboard.mode === 'cut' ? 'Moved' : 'Copied'} ${state.clipboard.paths.length} item(s)`);
        if (state.clipboard.mode === 'cut') {
          state.clipboard = null;
          pasteBtn.hidden = true;
        }
        navigate(state.cwd, false);
      };

      container.querySelector('[data-bulk="copy"]').onclick = () => {
        state.clipboard = { mode: 'copy', paths: Array.from(state.selected) };
        pasteBtn.hidden = false;
        toast(`Copied ${state.selected.size} item(s)`);
      };
      container.querySelector('[data-bulk="cut"]').onclick = () => {
        state.clipboard = { mode: 'cut', paths: Array.from(state.selected) };
        pasteBtn.hidden = false;
        toast(`Ready to move ${state.selected.size} item(s)`);
      };
      container.querySelector('[data-bulk="delete"]').onclick = async () => {
        const list = Array.from(state.selected);
        if (!list.length || !confirm(`Delete ${list.length} selected item(s)?`)) return;
        for (const p of list) {
          try {
            await api('/api/files/delete', {
              method: 'POST', headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ path: p })
            });
          } catch (err) { toast(err.message); }
        }
        toast(`Deleted ${list.length} item(s)`);
        navigate(state.cwd, false);
      };
      container.querySelector('[data-bulk="clear"]').onclick = () => {
        state.selected.clear();
        updateBulkBar();
        renderEntries(state.entries);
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
