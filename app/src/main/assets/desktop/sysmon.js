(function () {
  const { WM, api, escapeHtml, formatBytes, toast, Icons } = window.MT;

  WM.registerApp('monitor', {
    title: 'System Monitor',
    width: 780,
    height: 520,
    mount(container) {
      let timer = null;
      let destroyed = false;

      container.innerHTML = `<div class="settings-app">Loading host telemetry…</div>`;
      const root = container.querySelector('.settings-app');

      async function refresh() {
        if (destroyed) return;
        const winObj = WM.windows.get('monitor');
        if (winObj && winObj.minimized) return;
        try {
          const m = await api('/api/system/metrics');
          const memPct = m.memoryTotalBytes > 0 ? Math.round((m.memoryUsedBytes * 100) / m.memoryTotalBytes) : 0;
          const storUsed = Math.max(0, (m.storageTotalBytes || 0) - (m.storageFreeBytes || 0));
          const storPct = m.storageTotalBytes > 0 ? Math.round((storUsed * 100) / m.storageTotalBytes) : 0;

          root.innerHTML = `
            <div class="settings-card">
              <h3>Host Compute & Memory</h3>
              <div class="kv-grid">
                <div class="kv-box"><small>CPU CORES</small><strong>${m.cpuCores} cores</strong></div>
                <div class="kv-box"><small>LOAD AVERAGE</small><strong>${escapeHtml(m.loadAvg)}</strong></div>
                <div class="kv-box"><small>RUNTIME</small><strong>${escapeHtml(m.runtimeMode)}</strong></div>
                <div class="kv-box"><small>BROWSER TABS</small><strong>${m.browserTabsCount} open</strong></div>
              </div>
              <div style="margin-top:12px">
                <div style="display:flex;justify-content:space-between;font-size:12px"><span>Host RAM Used</span><span>${formatBytes(m.memoryUsedBytes)} / ${formatBytes(m.memoryTotalBytes)} (${memPct}%)</span></div>
                <div class="dl-progress-track"><div class="dl-progress-bar" style="width:${memPct}%"></div></div>
              </div>
              <div style="margin-top:10px">
                <div style="display:flex;justify-content:space-between;font-size:12px"><span>Device Storage Used</span><span>${formatBytes(storUsed)} / ${formatBytes(m.storageTotalBytes)} (${storPct}%)</span></div>
                <div class="dl-progress-track"><div class="dl-progress-bar" style="width:${storPct}%"></div></div>
              </div>
            </div>

            <div class="settings-card">
              <h3>Active Terminal Processes (${(m.terminalSessions || []).length})</h3>
              ${(m.terminalSessions || []).length === 0 ? '<p class="cc-sub">No active terminal sessions.</p>' : `
                <table class="files-list-table">
                  <thead><tr><th>Session</th><th>Shell</th><th>Directory</th><th>Status</th><th></th></tr></thead>
                  <tbody>
                    ${(m.terminalSessions || []).map(s => `
                      <tr>
                        <td>${escapeHtml(s.title)}</td>
                        <td>${escapeHtml(s.shellName)}</td>
                        <td style="font-family:var(--font-mono);font-size:11px">${escapeHtml(s.cwd)}</td>
                        <td>${s.shellAlive || s.commandRunning ? 'Running' : 'Idle'}</td>
                        <td><button class="btn-danger" data-kill-term="${escapeHtml(s.id)}">${Icons.icon('stop', 12)} Stop</button></td>
                      </tr>
                    `).join('')}
                  </tbody>
                </table>
              `}
            </div>
          `;

          root.querySelectorAll('[data-kill-term]').forEach(btn => {
            btn.onclick = async () => {
              await api('/api/terminal/signal', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ sessionId: btn.dataset.killTerm, signal: 'SIGKILL' })
              });
              toast('Terminated process in session');
              refresh();
            };
          });
        } catch (_) {}
      }

      refresh();
      timer = setInterval(refresh, 2500);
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
