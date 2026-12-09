(function () {
  const { WM, api, escapeHtml, formatBytes, toast, Icons } = window.MT;

  function formatSpeed(bps) {
    if (!bps || bps <= 0) return '—';
    return `${formatBytes(bps)}/s`;
  }

  function formatEta(sec) {
    if (sec == null || sec < 0) return '—';
    if (sec < 60) return `${sec}s`;
    const m = Math.floor(sec / 60);
    const s = sec % 60;
    return `${m}m ${s}s`;
  }

  WM.registerApp('downloads', {
    title: 'Download Manager',
    width: 820,
    height: 520,
    mount(container) {
      let timer = null;
      let destroyed = false;

      container.innerHTML = `
        <div class="dl-app">
          <form class="dl-form">
            <input class="search-input dl-url" style="flex:2" placeholder="Paste HTTP/HTTPS URL (.zip, .tar.gz, .pdf, .exe, media…)" required>
            <select class="search-input dl-dir">
              <option value="/home/tower/Downloads">/home/tower/Downloads</option>
              <option value="/home/tower/Apps">/home/tower/Apps</option>
              <option value="/home/tower/Documents">/home/tower/Documents</option>
            </select>
            <input class="search-input dl-sha" style="flex:1" placeholder="Optional SHA-256 checksum">
            <button class="btn-primary" type="submit">${Icons.icon('download', 14)} Download</button>
          </form>
          <div class="dl-list"></div>
        </div>
      `;

      const form = container.querySelector('.dl-form');
      const urlInput = container.querySelector('.dl-url');
      const dirSelect = container.querySelector('.dl-dir');
      const shaInput = container.querySelector('.dl-sha');
      const listEl = container.querySelector('.dl-list');

      async function refresh() {
        if (destroyed) return;
        const winObj = WM.windows.get('downloads');
        if (winObj && winObj.minimized) return;
        try {
          const data = await api('/api/downloads/list');
          renderList(data.downloads || []);
        } catch (_) {}
      }

      function renderList(items) {
        if (!items.length) {
          listEl.innerHTML = `<div style="padding:32px;text-align:center;color:var(--text-muted)">No downloads yet. Paste any file or installer URL above to save it directly to Linux storage.</div>`;
          return;
        }
        listEl.innerHTML = items.map(d => {
          const pct = d.percent >= 0 ? Math.round(d.percent) : (d.status === 'completed' ? 100 : 0);
          const isExe = d.filename.toLowerCase().endsWith('.exe') || d.filename.toLowerCase().endsWith('.msi');
          return `
            <div class="dl-card">
              <div class="dl-row">
                <strong>${escapeHtml(d.filename)}</strong>
                <span class="pkg-badge ${d.status === 'completed' ? 'ok' : ''}">${escapeHtml(d.status)}</span>
              </div>
              <div class="cc-sub" style="word-break:break-all;margin:3px 0">${escapeHtml(d.url)} → ${escapeHtml(d.virtualFilePath)}</div>
              <div class="dl-progress-track"><div class="dl-progress-bar" style="width:${pct}%"></div></div>
              <div class="dl-meta">
                <span>${formatBytes(d.bytesDownloaded)}${d.totalBytes > 0 ? ` / ${formatBytes(d.totalBytes)} (${pct}%)` : ''}</span>
                <span>Speed: ${formatSpeed(d.speedBytesPerSec)} · ETA: ${formatEta(d.etaSeconds)}</span>
                ${d.actualSha256 ? `<span title="${escapeHtml(d.actualSha256)}">SHA-256: ${escapeHtml(d.actualSha256.slice(0, 12))}… ${d.checksumVerified === true ? '(Verified)' : d.checksumVerified === false ? '(MISMATCH)' : ''}</span>` : ''}
              </div>
              ${d.errorMessage ? `<div class="pkg-note" style="color:var(--bad)">${escapeHtml(d.errorMessage)}</div>` : ''}
              <div class="dl-actions">
                ${d.status === 'downloading' ? `<button class="btn-secondary" data-op="pause" data-id="${escapeHtml(d.id)}">${Icons.icon('pause', 13)} Pause</button>` : ''}
                ${(d.status === 'paused' || d.status === 'failed') ? `<button class="btn-primary" data-op="resume" data-id="${escapeHtml(d.id)}">${Icons.icon('play', 13)} Resume</button>` : ''}
                ${d.status === 'failed' ? `<button class="btn-secondary" data-op="retry" data-id="${escapeHtml(d.id)}">${Icons.icon('refresh', 13)} Retry</button>` : ''}
                ${(d.status === 'downloading' || d.status === 'paused' || d.status === 'queued') ? `<button class="btn-danger" data-op="cancel" data-id="${escapeHtml(d.id)}">${Icons.icon('stop', 13)} Cancel</button>` : ''}
                ${d.status === 'completed' ? `<button class="btn-secondary" data-open-dir="${escapeHtml(d.destinationDir)}">Open Folder</button>` : ''}
                ${(d.status === 'completed' && isExe) ? `<button class="btn-primary" data-inspect="${escapeHtml(d.virtualFilePath)}">${Icons.icon('exe', 13)} Inspect .exe</button>` : ''}
                <button class="btn-ghost" data-op="remove" data-id="${escapeHtml(d.id)}">Remove</button>
              </div>
            </div>
          `;
        }).join('');

        listEl.querySelectorAll('[data-op]').forEach(btn => {
          btn.onclick = async () => {
            try {
              await api(`/api/downloads/${btn.dataset.op}`, {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ id: btn.dataset.id })
              });
              refresh();
            } catch (err) { toast(err.message); }
          };
        });
        listEl.querySelectorAll('[data-open-dir]').forEach(btn => {
          btn.onclick = () => WM.openApp('files', { path: btn.dataset.openDir });
        });
        listEl.querySelectorAll('[data-inspect]').forEach(btn => {
          btn.onclick = () => window.MT.Preview?.open(btn.dataset.inspect);
        });
      }

      form.onsubmit = async (e) => {
        e.preventDefault();
        try {
          await api('/api/downloads/start', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              url: urlInput.value.trim(),
              destinationDir: dirSelect.value,
              sha256: shaInput.value.trim()
            })
          });
          urlInput.value = '';
          shaInput.value = '';
          toast('Download queued');
          refresh();
        } catch (err) { toast(err.message); }
      };

      refresh();
      timer = setInterval(refresh, 1000);
      return {
        onOpen() { refresh(); },
        onDestroy() {
          destroyed = true;
          clearInterval(timer);
        }
      };
    }
  });
})();
