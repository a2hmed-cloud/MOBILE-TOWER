(function () {
  const { WM, api, escapeHtml, formatBytes, toast, Icons } = window.MT;

  const CODE_EXTS = new Set(['js', 'mjs', 'cjs', 'ts', 'tsx', 'jsx', 'py', 'kt', 'kts', 'java', 'dart', 'css', 'json', 'xml', 'yaml', 'yml', 'toml', 'sh', 'bash', 'conf', 'ini']);
  const IMAGE_EXTS = new Set(['png', 'jpg', 'jpeg', 'webp', 'gif', 'svg', 'bmp', 'tif', 'tiff']);
  const VIDEO_EXTS = new Set(['mp4', 'webm', 'mov', 'mkv']);
  const AUDIO_EXTS = new Set(['mp3', 'wav', 'ogg', 'flac', 'm4a']);
  const ARCHIVE_EXTS = new Set(['zip', 'tar', 'gz', 'tgz', '7z']);
  const DOC_EXTS = new Set(['pdf', 'txt', 'log', 'md', 'markdown', 'html', 'htm', 'csv']);
  const EXE_EXTS = new Set(['exe', 'msi', 'dll']);

  const plugins = [
    {
      id: 'image',
      modulePkg: 'image-preview',
      matches: (ext) => IMAGE_EXTS.has(ext),
      async render(body, info) {
        let zoom = 1;
        body.innerHTML = `
          <div class="preview-toolbar">
            <span>${escapeHtml(info.mimeType || 'image')} · ${formatBytes(info.size)}</span>
            <span style="flex:1"></span>
            <button class="btn-secondary" data-z="out">-</button>
            <button class="btn-secondary" data-z="reset">100%</button>
            <button class="btn-secondary" data-z="in">+</button>
            <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download</a>
          </div>
          <div class="preview-stage preview-checker">
            <img class="preview-img" src="/api/files/raw?path=${encodeURIComponent(info.path)}&t=${Date.now()}" alt="${escapeHtml(info.name)}">
          </div>
        `;
        const img = body.querySelector('.preview-img');
        const apply = () => { img.style.transform = `scale(${zoom})`; };
        body.querySelector('[data-z="in"]').onclick = () => { zoom = Math.min(4, zoom + 0.25); apply(); };
        body.querySelector('[data-z="out"]').onclick = () => { zoom = Math.max(0.25, zoom - 0.25); apply(); };
        body.querySelector('[data-z="reset"]').onclick = () => { zoom = 1; apply(); };
      }
    },
    {
      id: 'video',
      modulePkg: 'video-preview',
      matches: (ext) => VIDEO_EXTS.has(ext),
      async render(body, info) {
        body.innerHTML = `
          <div class="preview-toolbar">
            <span>${escapeHtml(info.mimeType || 'video')} · ${formatBytes(info.size)}</span>
            <span style="flex:1"></span>
            <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download</a>
          </div>
          <div class="preview-stage" style="background:#000">
            <video controls playsinline style="max-width:100%;max-height:100%;outline:none" src="/api/files/raw?path=${encodeURIComponent(info.path)}"></video>
          </div>
        `;
      }
    },
    {
      id: 'audio',
      modulePkg: 'audio-player',
      matches: (ext) => AUDIO_EXTS.has(ext),
      async render(body, info) {
        body.innerHTML = `
          <div class="preview-stage" style="flex-direction:column;gap:18px;padding:28px">
            <div class="glyph glyph-cyan" style="width:72px;height:72px;border-radius:20px">${Icons.icon('audio', 34)}</div>
            <div style="text-align:center">
              <h3 style="margin:0 0 4px">${escapeHtml(info.name)}</h3>
              <p class="cc-sub" style="margin:0">${escapeHtml(info.mimeType || 'audio')} · ${formatBytes(info.size)}</p>
            </div>
            <audio controls autoplay style="width:min(440px, 95%)" src="/api/files/raw?path=${encodeURIComponent(info.path)}"></audio>
          </div>
        `;
      }
    },
    {
      id: 'archive',
      modulePkg: 'archive-manager',
      matches: (ext, name) => ARCHIVE_EXTS.has(ext) || name.toLowerCase().endsWith('.tar.gz'),
      async render(body, info) {
        body.innerHTML = `<div style="padding:18px">Loading archive contents…</div>`;
        try {
          const data = await api(`/api/files/archive-list?path=${encodeURIComponent(info.path)}`);
          const rows = data.entries || [];
          body.innerHTML = `
            <div class="preview-toolbar">
              <span>${rows.length} entries · ${formatBytes(data.totalUncompressedBytes)} uncompressed</span>
              <span style="flex:1"></span>
              <button class="btn-primary" data-act="extract">${Icons.icon('archive', 14)} Extract Here</button>
              <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download</a>
            </div>
            <div style="flex:1;overflow:auto;padding:12px">
              <table class="files-list-table">
                <thead><tr><th>Archive Entry</th><th>Size</th><th>Type</th></tr></thead>
                <tbody>
                  ${rows.map(r => `<tr><td>${escapeHtml(r.name)}</td><td>${r.isDir ? '—' : formatBytes(r.size)}</td><td>${r.isDir ? 'Directory' : 'File'}</td></tr>`).join('')}
                </tbody>
              </table>
            </div>
          `;
          body.querySelector('[data-act="extract"]').onclick = async () => {
            try {
              const res = await api('/api/files/archive-extract', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ path: info.path })
              });
              toast(`Extracted ${res.extractedEntries} items to ${res.destination}`);
              WM.openApp('files', { path: res.destination });
            } catch (err) { toast(err.message); }
          };
        } catch (err) {
          body.innerHTML = `<div style="padding:20px;color:var(--bad)">${escapeHtml(err.message)}</div>`;
        }
      }
    },
    {
      id: 'exe',
      modulePkg: null,
      matches: (ext) => EXE_EXTS.has(ext),
      async render(body, info) {
        const pe = info.peInfo || {};
        const canRunDisplay = Boolean(info.prootBundled && info.ubuntuInstalled && info.vncInstalled && info.wineInstalled && info.box64Installed);
        const canRunWineTerm = Boolean(info.prootActive && info.wineInstalled);
        body.innerHTML = `
          <div class="settings-app">
            <div class="settings-card">
              <div style="display:flex;align-items:center;gap:14px">
                <div class="glyph glyph-purple" style="width:52px;height:52px;border-radius:14px">${Icons.icon('exe', 26)}</div>
                <div>
                  <h3 style="margin:0 0 4px">${escapeHtml(info.name)}</h3>
                  <p class="cc-sub" style="margin:0">${escapeHtml(info.path)} · ${formatBytes(info.size)}</p>
                </div>
              </div>
              <div class="kv-grid" style="margin-top:14px">
                <div class="kv-box"><small>PE SIGNATURE</small><strong>${pe.validPe ? escapeHtml(pe.format || 'Valid PE') : 'Not a standard PE binary'}</strong></div>
                <div class="kv-box"><small>CPU ARCHITECTURE</small><strong>${escapeHtml(pe.architecture || 'Unknown')}</strong></div>
                <div class="kv-box"><small>SUBSYSTEM</small><strong>${escapeHtml(pe.subsystem || 'Unknown')}</strong></div>
                <div class="kv-box"><small>SHA-256</small><strong style="font-family:var(--font-mono);font-size:11px;word-break:break-all">${escapeHtml(info.sha256 || 'Unavailable')}</strong></div>
              </div>
            </div>
            <div class="settings-card">
              <h3>Windows Runtime Compatibility on Host</h3>
              <div class="kv-grid">
                <div class="kv-box"><small>PROOT BINARY</small><strong>${info.prootBundled ? 'Bundled (libproot.so)' : 'Not Bundled'}</strong></div>
                <div class="kv-box"><small>UBUNTU + X11 VNC</small><strong>${info.ubuntuInstalled && info.vncInstalled ? 'Ready' : (info.ubuntuInstalled ? 'Need X11/XFCE' : 'Not Installed')}</strong></div>
                <div class="kv-box"><small>BOX64 + WINE WOW64</small><strong>${info.box64Installed && info.wineInstalled ? 'Ready' : (info.wineInstalled ? 'Wine Only' : 'Not Installed')}</strong></div>
              </div>
              <p class="cc-sub" style="margin-top:12px;line-height:1.5">
                ${canRunDisplay
                  ? 'Ubuntu ARM64 + X11 Display + Box64 + Wine WoW64 are installed. Launch this Windows app or game directly on the live Linux Desktop Display.'
                  : 'Running Windows .exe apps and games requires libproot.so, Ubuntu 24.04 ARM64 Desktop Base, X11 + XFCE4 Desktop, and Box64 + Wine WoW64.'}
              </p>
              <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:12px">
                ${canRunDisplay ? `<button class="btn-primary" data-act="run-display">${Icons.icon('play', 14)} Run in Desktop Display</button>` : ''}
                ${canRunWineTerm ? `<button class="btn-secondary" data-act="run-wine">${Icons.icon('terminal', 14)} Run in Terminal</button>` : ''}
                <button class="btn-secondary" data-act="open-display">${Icons.icon('desktop', 14)} Open Linux Display</button>
                <button class="btn-secondary" data-act="open-pkg">${Icons.icon('packages', 14)} Package Manager</button>
                <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download .exe</a>
              </div>
            </div>
          </div>
        `;
        body.querySelector('[data-act="open-pkg"]').onclick = () => WM.openApp('packages');
        body.querySelector('[data-act="open-display"]').onclick = () => WM.openApp('display');
        body.querySelector('[data-act="run-display"]')?.addEventListener('click', () => {
          WM.openSeamlessApp(info.path, { appTitle: info.name });
        });
        body.querySelector('[data-act="run-wine"]')?.addEventListener('click', () => {
          const dir = info.path.substring(0, info.path.lastIndexOf('/')) || '/home/tower';
          WM.openApp('terminal', { cwd: dir, command: `wine "${info.path}"` });
        });
      }
    },
    {
      id: 'document-code',
      modulePkg: null,
      matches: (ext) => DOC_EXTS.has(ext) || CODE_EXTS.has(ext),
      async render(body, info, ext) {
        if (ext === 'pdf') {
          body.innerHTML = `
            <div class="preview-toolbar">
              <span>PDF Document · ${formatBytes(info.size)}</span>
              <span style="flex:1"></span>
              <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download PDF</a>
            </div>
            <iframe class="preview-frame" src="/api/files/raw?path=${encodeURIComponent(info.path)}" title="${escapeHtml(info.name)}"></iframe>
          `;
          return;
        }
        if (ext === 'html' || ext === 'htm') {
          const data = await api(`/api/files/read?path=${encodeURIComponent(info.path)}`);
          body.innerHTML = `
            <div class="preview-toolbar">
              <span>HTML Preview (Sandboxed) · ${formatBytes(info.size)}</span>
              <span style="flex:1"></span>
              <button class="btn-secondary" data-act="source">View / Edit Source</button>
            </div>
            <iframe class="preview-frame" sandbox="" src="/api/files/raw?path=${encodeURIComponent(info.path)}" title="${escapeHtml(info.name)}"></iframe>
          `;
          body.querySelector('[data-act="source"]').onclick = () => renderCodeEditor(body, info, data.content || '', ext);
          return;
        }
        const data = await api(`/api/files/read?path=${encodeURIComponent(info.path)}`);
        if (data.isBinary) {
          renderUnsupported(body, info);
          return;
        }
        if (ext === 'md' || ext === 'markdown') {
          renderMarkdownPreview(body, info, data.content || '', ext);
        } else if (ext === 'csv') {
          renderCsvPreview(body, info, data.content || '', ext);
        } else {
          renderCodeEditor(body, info, data.content || '', ext);
        }
      }
    }
  ];

  function renderMarkdownPreview(body, info, text, ext) {
    const html = renderSafeMarkdown(text);
    body.innerHTML = `
      <div class="preview-toolbar">
        <span>Markdown · ${formatBytes(info.size)}</span>
        <span style="flex:1"></span>
        <button class="btn-secondary" data-act="edit">Edit Source</button>
      </div>
      <div class="preview-doc">${html}</div>
    `;
    body.querySelector('[data-act="edit"]').onclick = () => renderCodeEditor(body, info, text, ext);
  }

  function renderCsvPreview(body, info, text, ext) {
    const lines = text.split(/\r?\n/).filter(l => l.trim().length > 0).slice(0, 500);
    const rows = lines.map(line => line.split(','));
    body.innerHTML = `
      <div class="preview-toolbar">
        <span>CSV (${rows.length} rows) · ${formatBytes(info.size)}</span>
        <span style="flex:1"></span>
        <button class="btn-secondary" data-act="edit">Edit Raw</button>
      </div>
      <div style="flex:1;overflow:auto;padding:12px">
        <table class="files-list-table">
          <tbody>
            ${rows.map((r, ri) => `<tr>${r.map(c => ri === 0 ? `<th>${escapeHtml(c)}</th>` : `<td>${escapeHtml(c)}</td>`).join('')}</tr>`).join('')}
          </tbody>
        </table>
      </div>
    `;
    body.querySelector('[data-act="edit"]').onclick = () => renderCodeEditor(body, info, text, ext);
  }

  function renderCodeEditor(body, info, text, ext) {
    let pretty = text;
    if (ext === 'json') {
      try { pretty = JSON.stringify(JSON.parse(text), null, 2); } catch (_) {}
    }
    body.innerHTML = `
      <div class="preview-toolbar">
        <span>${escapeHtml(info.path)} · ${formatBytes(info.size)} (${escapeHtml(ext || 'text')})</span>
        <span style="flex:1"></span>
        <button class="btn-primary" data-act="save">Save Changes</button>
      </div>
      <div class="code-wrap">
        <pre class="code-highlight"><code>${highlightCode(pretty)}</code></pre>
        <textarea class="code-textarea" spellcheck="false"></textarea>
      </div>
    `;
    const ta = body.querySelector('.code-textarea');
    const pre = body.querySelector('.code-highlight code');
    ta.value = pretty;
    ta.addEventListener('input', () => {
      pre.innerHTML = highlightCode(ta.value);
    });
    body.querySelector('[data-act="save"]').onclick = async () => {
      try {
        await api('/api/files/write', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ path: info.path, content: ta.value })
        });
        toast(`Saved ${info.name}`);
      } catch (err) { toast(err.message); }
    };
  }

  function renderUnsupported(body, info) {
    body.innerHTML = `
      <div class="settings-app">
        <div class="settings-card">
          <h3>File Details & Preview Fallback</h3>
          <p class="cc-sub">No interactive preview plugin handles "${escapeHtml(info.extension || info.mimeType || 'binary')}" files directly.</p>
          <div class="kv-grid">
            <div class="kv-box"><small>PATH</small><strong>${escapeHtml(info.path)}</strong></div>
            <div class="kv-box"><small>MIME TYPE</small><strong>${escapeHtml(info.mimeType || 'application/octet-stream')}</strong></div>
            <div class="kv-box"><small>SIZE</small><strong>${formatBytes(info.size)}</strong></div>
            <div class="kv-box"><small>PERMISSIONS</small><strong>${escapeHtml(info.permissions || '')}</strong></div>
            <div class="kv-box" style="grid-column:1/-1"><small>SHA-256</small><strong style="font-family:var(--font-mono);font-size:11px;word-break:break-all">${escapeHtml(info.sha256 || 'Not calculated')}</strong></div>
          </div>
          <div style="display:flex;gap:8px;flex-wrap:wrap;margin-top:14px">
            <a class="btn-primary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">${Icons.icon('download', 14)} Download File</a>
            <button class="btn-secondary" data-act="pkg">${Icons.icon('packages', 14)} Package Manager</button>
          </div>
        </div>
      </div>
    `;
    body.querySelector('[data-act="pkg"]').onclick = () => WM.openApp('packages');
  }

  function highlightCode(src) {
    return escapeHtml(src)
      .replace(/(\/\/[^\n]*|#[^\n]*)/g, '<span class="hl-com">$1</span>')
      .replace(/(&quot;[^&]*?&quot;|&#39;[^&#]*?&#39;)/g, '<span class="hl-str">$1</span>')
      .replace(/\b(function|const|let|var|return|if|else|for|while|class|fun|val|import|from|def|async|await|public|private|true|false|null)\b/g, '<span class="hl-kw">$1</span>')
      .replace(/\b(\d+)\b/g, '<span class="hl-num">$1</span>');
  }

  function renderSafeMarkdown(md) {
    return md.split(/\r?\n/).map(line => {
      const esc = escapeHtml(line);
      if (esc.startsWith('### ')) return `<h3>${esc.slice(4)}</h3>`;
      if (esc.startsWith('## ')) return `<h2>${esc.slice(3)}</h2>`;
      if (esc.startsWith('# ')) return `<h1>${esc.slice(2)}</h1>`;
      if (esc.startsWith('- ')) return `<li>${esc.slice(2)}</li>`;
      return esc.trim() ? `<p>${esc.replace(/`([^`]+)`/g, '<code>$1</code>')}</p>` : '<br>';
    }).join('');
  }

  WM.registerApp('preview', {
    title: 'Preview',
    width: 820,
    height: 560,
    mount(container, win, opts) {
      async function loadPath(path) {
        if (!path) {
          container.innerHTML = `<div style="padding:24px;color:var(--text-muted)">Select a file in Files to preview.</div>`;
          return;
        }
        container.innerHTML = `<div style="padding:24px;color:var(--text-muted)">Inspecting ${escapeHtml(path)}…</div>`;
        try {
          const info = await api(`/api/files/info?path=${encodeURIComponent(path)}`);
          win.titleEl.textContent = `Preview — ${info.name}`;
          const ext = (info.extension || '').toLowerCase();
          const plugin = plugins.find(p => p.matches(ext, info.name));
          if (!plugin) {
            renderUnsupported(container, info);
            return;
          }
          if (plugin.modulePkg) {
            const cat = await api('/api/packages/catalog');
            const pkg = (cat.packages || []).find(x => x.id === plugin.modulePkg);
            if (pkg && !pkg.installed) {
              container.innerHTML = `
                <div class="settings-app">
                  <div class="settings-card">
                    <h3>${escapeHtml(pkg.name)} Required</h3>
                    <p class="cc-sub">${escapeHtml(pkg.name)} is currently disabled. Install/enable it to preview ${escapeHtml(info.name)}.</p>
                    <div style="display:flex;gap:8px;margin-top:12px">
                      <button class="btn-primary" data-enable>Enable ${escapeHtml(pkg.name)}</button>
                      <a class="btn-secondary" href="/api/files/download?path=${encodeURIComponent(info.path)}" target="_blank">Download Instead</a>
                    </div>
                  </div>
                </div>
              `;
              container.querySelector('[data-enable]').onclick = async () => {
                await api('/api/packages/install', {
                  method: 'POST', headers: { 'Content-Type': 'application/json' },
                  body: JSON.stringify({ packageId: pkg.id })
                });
                loadPath(path);
              };
              return;
            }
          }
          await plugin.render(container, info, ext);
        } catch (err) {
          container.innerHTML = `<div style="padding:24px;color:var(--bad)">Preview failed: ${escapeHtml(err.message)}</div>`;
        }
      }

      loadPath(opts?.path);
      return {
        onOpen(o) { if (o?.path) loadPath(o.path); }
      };
    }
  });

  window.MT.Preview = {
    open(path) {
      WM.openApp('preview', { path });
    }
  };
})();
