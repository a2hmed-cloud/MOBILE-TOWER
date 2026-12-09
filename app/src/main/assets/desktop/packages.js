(function () {
  const { WM, api, escapeHtml, formatBytes, toast, Icons } = window.MT;

  function categoryTitle(cat) {
    if (cat === 'essential') return 'Essential Environment';
    if (cat === 'desktop') return 'Full Linux Desktop (X11 + VNC)';
    if (cat === 'browsers') return 'Web Browsers';
    if (cat === 'utilities') return 'Utilities & Viewers';
    if (cat === 'compatibility') return 'Windows (.exe) & Games';
    return 'Packages';
  }

  WM.registerApp('packages', {
    title: 'Package Manager',
    width: 880,
    height: 600,
    mount(container, win) {
      const state = { catalog: null, filter: 'all', busy: false, pollTimer: null };

      container.innerHTML = `
        <div class="pkg-app">
          <div class="files-toolbar">
            <button class="btn-secondary" data-cat="all">All</button>
            <button class="btn-secondary" data-cat="essential">Essential</button>
            <button class="btn-secondary" data-cat="desktop">Full Desktop</button>
            <button class="btn-secondary" data-cat="browsers">Browsers</button>
            <button class="btn-secondary" data-cat="utilities">Utilities</button>
            <button class="btn-secondary" data-cat="compatibility">Windows .exe</button>
            <span style="flex:1"></span>
            <button class="btn-secondary" data-act="wizard">Setup Wizard</button>
            <button class="btn-secondary" data-act="check-updates">${Icons.icon('refresh', 14)} Check Updates</button>
            <button class="btn-primary" data-act="update-all">Update All</button>
          </div>
          <div class="pkg-summary"></div>
          <div class="pkg-list"></div>
        </div>
      `;

      const summaryEl = container.querySelector('.pkg-summary');
      const listEl = container.querySelector('.pkg-list');

      async function refresh() {
        try {
          state.catalog = await api('/api/packages/catalog');
          render();
        } catch (err) { toast(err.message); }
      }

      function render() {
        const cat = state.catalog;
        if (!cat) return;

        container.querySelectorAll('[data-cat]').forEach(b => {
          b.classList.toggle('btn-primary', b.dataset.cat === state.filter);
          b.classList.toggle('btn-secondary', b.dataset.cat !== state.filter);
        });

        const installedCount = (cat.packages || []).filter(p => p.installed).length;
        const totalCount = (cat.packages || []).length;
        const updCount = (cat.upgradablePackages || []).length;
        summaryEl.innerHTML = `
          <div><strong>${installedCount} / ${totalCount}</strong> packages active</div>
          <div>Rootfs used: <strong>${formatBytes(cat.rootfsUsedBytes)}</strong></div>
          <div>Free storage: <strong>${formatBytes(cat.storageFreeBytes)}</strong></div>
          <div>Runtime: <strong>${escapeHtml(cat.runtimeMode)}</strong>${updCount ? ` · <span style="color:var(--warn)">${updCount} updates</span>` : ''}</div>
        `;

        const visible = (cat.packages || []).filter(p => state.filter === 'all' || p.category === state.filter);
        const groups = ['desktop', 'compatibility', 'essential', 'browsers', 'utilities'];
        const anyRunning = (cat.packages || []).some(p => p.taskStatus === 'running');
        if (anyRunning && !state.pollTimer) {
          state.pollTimer = setInterval(refresh, 2500);
        } else if (!anyRunning && state.pollTimer) {
          clearInterval(state.pollTimer);
          state.pollTimer = null;
          window.MT.refreshDesktopApps?.();
        }

        listEl.innerHTML = groups.map(g => {
          const items = visible.filter(p => p.category === g);
          if (!items.length) return '';
          return `
            <div class="pkg-group">
              <h3>${categoryTitle(g)}</h3>
              <div class="pkg-grid">
                ${items.map(p => `
                  <div class="pkg-card">
                    <div class="pkg-card-head">
                      <strong>${escapeHtml(p.name)}</strong>
                      <span class="pkg-badge ${p.installed ? 'ok' : ''}">${p.installed ? 'Installed' : escapeHtml(p.approxSizeLabel)}</span>
                    </div>
                    <p class="cc-sub" style="margin:6px 0">${escapeHtml(p.description)}</p>
                    ${p.dependencies?.length ? `<div class="pkg-meta">Deps: ${escapeHtml(p.dependencies.join(', '))}</div>` : ''}
                    ${p.availabilityNote ? `<div class="pkg-note">${escapeHtml(p.availabilityNote)}</div>` : ''}
                    ${p.taskMessage ? `<div class="pkg-note">${escapeHtml(p.taskMessage)}</div>` : ''}
                    <div class="pkg-actions">
                      ${!p.installed
                        ? `<button class="btn-primary" data-install="${escapeHtml(p.id)}" ${state.busy || p.taskStatus === 'running' ? 'disabled' : ''}>${p.taskStatus === 'running' ? 'Installing…' : 'Install'}</button>`
                        : (p.removable
                            ? `<button class="btn-danger" data-remove="${escapeHtml(p.id)}" ${state.busy ? 'disabled' : ''}>Remove</button>`
                            : `<span class="pkg-meta">Core System</span>`)}
                    </div>
                  </div>
                `).join('')}
              </div>
            </div>
          `;
        }).join('');

        listEl.querySelectorAll('[data-install]').forEach(btn => {
          btn.onclick = async () => {
            if (btn.disabled) return;
            state.busy = true;
            btn.disabled = true;
            btn.textContent = 'Installing…';
            try {
              const res = await api('/api/packages/install', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ packageId: btn.dataset.install })
              });
              toast(res.message || 'Install updated');
              if (res.running && !state.pollTimer) {
                state.pollTimer = setInterval(refresh, 2000);
              }
            } catch (err) { toast(err.message); }
            state.busy = false;
            refresh();
          };
        });

        listEl.querySelectorAll('[data-remove]').forEach(btn => {
          btn.onclick = async () => {
            state.busy = true;
            try {
              const res = await api('/api/packages/remove', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ packageId: btn.dataset.remove })
              });
              toast(res.message || 'Package removed');
            } catch (err) { toast(err.message); }
            state.busy = false;
            refresh();
          };
        });
      }

      container.querySelectorAll('[data-cat]').forEach(b => {
        b.onclick = () => { state.filter = b.dataset.cat; render(); };
      });
      container.querySelector('[data-act="wizard"]').onclick = () => WM.openApp('wizard');
      container.querySelector('[data-act="check-updates"]').onclick = async () => {
        try {
          const res = await api('/api/packages/check-updates', { method: 'POST' });
          toast(res.message);
          refresh();
        } catch (err) { toast(err.message); }
      };
      container.querySelector('[data-act="update-all"]').onclick = async () => {
        try {
          const res = await api('/api/packages/update-all', { method: 'POST' });
          toast(res.message);
          refresh();
        } catch (err) { toast(err.message); }
      };

      refresh();
      return {
        onOpen() { refresh(); },
        onClose() { if (state.pollTimer) { clearInterval(state.pollTimer); state.pollTimer = null; } }
      };
    }
  });

  WM.registerApp('wizard', {
    title: 'Build Your Desktop',
    width: 780,
    height: 560,
    mount(container) {
      const selected = new Set();
      let catalog = null;

      async function load() {
        catalog = await api('/api/packages/catalog');
        (catalog.packages || []).forEach(p => {
          if (p.defaultSelected && !p.installed) selected.add(p.id);
        });
        render();
      }

      function render() {
        if (!catalog) return;
        const pkgs = catalog.packages || [];
        const totalEst = pkgs.filter(p => selected.has(p.id) && !p.installed).reduce((a, p) => a + (p.approxSizeBytes || 0), 0);

        container.innerHTML = `
          <div class="pkg-app">
            <div class="wizard-hero">
              <div class="glyph glyph-blue" style="width:48px;height:48px;border-radius:14px">${Icons.icon('packages', 24)}</div>
              <div>
                <h2 style="margin:0 0 4px;font-size:18px">Build Your Desktop</h2>
                <p class="cc-sub" style="margin:0">Choose optional software components and Linux packages to configure on your Android host. Storage free: ${formatBytes(catalog.storageFreeBytes)}.</p>
              </div>
            </div>
            <div class="pkg-list" style="flex:1">
              ${['essential', 'desktop', 'browsers', 'utilities', 'compatibility'].map(g => {
                const items = pkgs.filter(p => p.category === g);
                return `
                  <div class="pkg-group">
                    <h3>${categoryTitle(g)}</h3>
                    ${items.map(p => `
                      <label class="wizard-row">
                        <input type="checkbox" data-pkg="${escapeHtml(p.id)}" ${p.installed || selected.has(p.id) ? 'checked' : ''} ${p.installed || !p.removable ? 'disabled' : ''}>
                        <div style="flex:1">
                          <strong>${escapeHtml(p.name)}</strong>
                          <div class="cc-sub">${escapeHtml(p.description)}</div>
                          ${p.availabilityNote ? `<div class="pkg-note">${escapeHtml(p.availabilityNote)}</div>` : ''}
                        </div>
                        <span class="pkg-badge ${p.installed ? 'ok' : ''}">${p.installed ? 'Installed' : escapeHtml(p.approxSizeLabel)}</span>
                      </label>
                    `).join('')}
                  </div>
                `;
              }).join('')}
            </div>
            <div class="preview-toolbar" style="border-top:1px solid var(--border-subtle);border-bottom:0">
              <span>Estimated download: <strong>${formatBytes(totalEst)}</strong></span>
              <span style="flex:1"></span>
              <button class="btn-secondary" data-act="later">Install Later</button>
              <button class="btn-primary" data-act="install-selected">Install Selected Packages</button>
            </div>
          </div>
        `;

        container.querySelectorAll('input[data-pkg]').forEach(cb => {
          cb.onchange = () => {
            if (cb.checked) selected.add(cb.dataset.pkg);
            else selected.delete(cb.dataset.pkg);
            const sum = (catalog.packages || []).filter(p => selected.has(p.id) && !p.installed).reduce((a, p) => a + (p.approxSizeBytes || 0), 0);
            container.querySelector('.preview-toolbar strong').textContent = formatBytes(sum);
          };
        });

        container.querySelector('[data-act="later"]').onclick = async () => {
          await api('/api/packages/wizard', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ action: 'defer' })
          });
          WM.closeWindow('wizard');
          toast('You can install packages anytime from Package Manager');
        };

        container.querySelector('[data-act="install-selected"]').onclick = async () => {
          const ids = Array.from(selected);
          const btn = container.querySelector('[data-act="install-selected"]');
          btn.disabled = true;
          btn.textContent = 'Installing…';
          try {
            await api('/api/packages/install', {
              method: 'POST', headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ packageIds: ids, completeWizard: true })
            });
            toast('Selected packages processed');
            WM.closeWindow('wizard');
            WM.openApp('packages');
          } catch (err) {
            toast(err.message);
            btn.disabled = false;
            btn.textContent = 'Install Selected Packages';
          }
        };
      }

      load();
    }
  });
})();
