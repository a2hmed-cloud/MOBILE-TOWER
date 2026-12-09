(function () {
  const { WM, api, escapeHtml, toast, Icons } = window.MT;

  WM.registerApp('browser', {
    title: 'Browser · Chromium Engine',
    width: 940,
    height: 620,
    mount(container, win, opts) {
      const state = {
        browserState: null,
        drawer: null, // 'history' | 'bookmarks' | null
        pollTimer: null,
        frameTimer: null,
        destroyed: false,
        vpWidth: 1024,
        vpHeight: 640
      };

      container.innerHTML = `
        <div class="browser-app">
          <div class="browser-tabs">
            <div class="b-tab-list" style="display:flex;gap:4px"></div>
            <button class="btn-ghost" data-act="new-tab" title="New Tab">${Icons.icon('plus', 14)}</button>
            <span style="flex:1"></span>
            <button class="btn-secondary" data-act="open-linux-ff" hidden style="padding:3px 9px;font-size:11.5px">${Icons.icon('browser', 13)} Firefox X11</button>
            <span class="browser-engine-tag" style="font-size:11px;color:var(--text-muted);padding-right:8px">Chromium WebView</span>
          </div>
          <div class="browser-toolbar">
            <button class="btn-secondary" data-op="back" title="Back">${Icons.icon('back', 14)}</button>
            <button class="btn-secondary" data-op="forward" title="Forward">${Icons.icon('forward', 14)}</button>
            <button class="btn-secondary" data-op="reload" title="Reload">${Icons.icon('refresh', 14)}</button>
            <button class="btn-secondary" data-op="home" title="Home">${Icons.icon('home', 14)}</button>
            <input class="browser-url" placeholder="Enter URL or search the web…" autocomplete="off" spellcheck="false">
            <button class="btn-secondary" data-act="bookmark" title="Bookmark Page">${Icons.icon('star', 14)}</button>
            <button class="btn-secondary" data-act="history" title="History">${Icons.icon('history', 14)}</button>
            <button class="btn-secondary" data-act="downloads" title="Download Manager">${Icons.icon('download', 14)}</button>
            <button class="btn-secondary" data-act="fullscreen" title="Toggle Fullscreen">${Icons.icon('maximize', 14)}</button>
          </div>
          <div class="browser-bookmarks"></div>
          <div class="browser-viewport" tabindex="0">
            <img class="browser-frame-img" alt="Chromium WebView Live Stream" draggable="false">
            <div class="browser-drawer" hidden></div>
          </div>
          <div class="browser-input-bar">
            <span style="font-size:11.5px;color:var(--text-muted);white-space:nowrap">Page Input:</span>
            <input class="browser-page-text search-input" style="flex:1" placeholder="Type text into focused web page input…">
            <button class="btn-secondary" data-act="send-text">Send</button>
            <button class="btn-primary" data-act="send-submit">Send + Enter</button>
          </div>
        </div>
      `;

      const tabListEl = container.querySelector('.b-tab-list');
      const engineTagEl = container.querySelector('.browser-engine-tag');
      const urlInput = container.querySelector('.browser-url');
      const bmBar = container.querySelector('.browser-bookmarks');
      const viewportEl = container.querySelector('.browser-viewport');
      const frameImg = container.querySelector('.browser-frame-img');
      const drawerEl = container.querySelector('.browser-drawer');
      const pageTextEl = container.querySelector('.browser-page-text');

      function activeTab() {
        const bs = state.browserState;
        if (!bs || !bs.tabs) return null;
        return bs.tabs.find(t => t.id === bs.activeTabId) || bs.tabs[0] || null;
      }

      function renderState(bs) {
        state.browserState = bs;
        state.vpWidth = bs.viewportWidth || 1024;
        state.vpHeight = bs.viewportHeight || 640;

        const linuxBrowsers = [];
        if (bs.linuxChromiumInstalled) linuxBrowsers.push('Alpine Chromium');
        if (bs.linuxFirefoxInstalled) linuxBrowsers.push('Alpine Firefox');
        engineTagEl.textContent = linuxBrowsers.length
          ? `${bs.engine} · ${linuxBrowsers.join(', ')}`
          : bs.engine;

        tabListEl.innerHTML = '';
        (bs.tabs || []).forEach(tab => {
          const el = document.createElement('button');
          el.className = 'browser-tab' + (tab.id === bs.activeTabId ? ' active' : '');
          el.innerHTML = `<span>${escapeHtml(tab.title || tab.url)}</span>${bs.tabs.length > 1 ? '<span class="b-close" style="opacity:.6">x</span>' : ''}`;
          el.onclick = async (e) => {
            if (e.target.classList.contains('b-close')) {
              const next = await api('/api/browser/tab', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ action: 'close', tabId: tab.id })
              });
              renderState(next);
            } else {
              const next = await api('/api/browser/tab', {
                method: 'POST', headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ action: 'select', tabId: tab.id })
              });
              renderState(next);
              fetchFrame();
            }
          };
          tabListEl.appendChild(el);
        });

        const cur = activeTab();
        if (cur && document.activeElement !== urlInput) {
          urlInput.value = cur.url || '';
        }
        container.querySelector('[data-op="back"]').disabled = !cur?.canGoBack;
        container.querySelector('[data-op="forward"]').disabled = !cur?.canGoForward;
        win.titleEl.textContent = cur ? `Browser — ${cur.title || cur.url}` : 'Browser · Chromium';

        bmBar.innerHTML = '';
        (bs.bookmarks || []).forEach(bm => {
          const pill = document.createElement('button');
          pill.className = 'bm-pill';
          pill.textContent = bm.title;
          pill.title = bm.url;
          pill.onclick = () => navigateTo(bm.url);
          pill.oncontextmenu = async (e) => {
            e.preventDefault();
            const next = await api('/api/browser/bookmark', {
              method: 'POST', headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ action: 'remove', id: bm.id })
            });
            renderState(next);
            toast(`Removed bookmark "${bm.title}"`);
          };
          bmBar.appendChild(pill);
        });

        if (state.drawer) renderDrawer();
      }

      function renderDrawer() {
        const bs = state.browserState;
        if (!bs || !state.drawer) { drawerEl.hidden = true; return; }
        drawerEl.hidden = false;
        if (state.drawer === 'history') {
          const items = bs.history || [];
          drawerEl.innerHTML = `
            <div style="display:flex;justify-content:space-between;align-items:center;margin-bottom:10px">
              <strong>Browsing History</strong>
              <button class="btn-ghost" data-close-drawer>Close</button>
            </div>
            ${items.length === 0 ? '<p class="cc-sub">No pages visited yet.</p>' : ''}
            ${items.map(h => `
              <button class="side-btn" style="width:100%;flex-direction:column;align-items:flex-start;gap:2px" data-go="${escapeHtml(h.url)}">
                <strong style="font-size:12px">${escapeHtml(h.title || h.url)}</strong>
                <span style="font-size:10.5px;color:var(--text-muted);word-break:break-all">${escapeHtml(h.url)}</span>
              </button>
            `).join('')}
          `;
          drawerEl.querySelectorAll('[data-go]').forEach(b => {
            b.onclick = () => { state.drawer = null; drawerEl.hidden = true; navigateTo(b.dataset.go); };
          });
        }
        drawerEl.querySelector('[data-close-drawer]').onclick = () => { state.drawer = null; drawerEl.hidden = true; };
      }

      async function syncViewportSize() {
        const w = Math.max(420, Math.round(viewportEl.clientWidth));
        const h = Math.max(320, Math.round(viewportEl.clientHeight));
        try {
          const bs = await api('/api/browser/input', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ type: 'resize', width: w, height: h })
          });
          renderState(bs);
        } catch (_) {}
      }

      async function navigateTo(url) {
        const cur = activeTab();
        try {
          const bs = await api('/api/browser/navigate', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ tabId: cur?.id, url })
          });
          renderState(bs);
          setTimeout(fetchFrame, 250);
        } catch (err) { toast(err.message); }
      }

      async function fetchState() {
        if (state.destroyed) return;
        const winObj = WM.windows.get('browser');
        if (winObj && winObj.minimized) return;
        try {
          const bs = await api('/api/browser/state');
          renderState(bs);
        } catch (_) {}
      }

      async function fetchFrame() {
        if (state.destroyed) return;
        const winObj = WM.windows.get('browser');
        if (winObj && winObj.minimized) return;
        const cur = activeTab();
        if (!cur) return;
        try {
          const res = await fetch(`/api/browser/frame?tabId=${encodeURIComponent(cur.id)}&t=${Date.now()}`);
          if (!res.ok) return;
          const blob = await res.blob();
          const url = URL.createObjectURL(blob);
          const oldUrl = frameImg.dataset.objUrl;
          frameImg.src = url;
          frameImg.dataset.objUrl = url;
          if (oldUrl) URL.revokeObjectURL(oldUrl);
        } catch (_) {}
      }

      frameImg.addEventListener('click', async (e) => {
        viewportEl.focus();
        const rect = frameImg.getBoundingClientRect();
        if (!rect.width || !rect.height) return;
        const x = ((e.clientX - rect.left) / rect.width) * state.vpWidth;
        const y = ((e.clientY - rect.top) / rect.height) * state.vpHeight;
        const cur = activeTab();
        await api('/api/browser/input', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ type: 'click', tabId: cur?.id, x, y })
        });
        setTimeout(fetchFrame, 200);
        setTimeout(fetchState, 320);
      });

      // Keyboard forwarding directly when browser viewport has focus
      viewportEl.addEventListener('keydown', async (e) => {
        if (e.ctrlKey || e.metaKey || e.altKey) return;
        if (e.key.length === 1 || ['Enter', 'Backspace', 'Tab', 'Escape', 'ArrowUp', 'ArrowDown', 'ArrowLeft', 'ArrowRight'].includes(e.key)) {
          e.preventDefault();
          const cur = activeTab();
          await api('/api/browser/input', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ type: 'key', tabId: cur?.id, key: e.key })
          });
          setTimeout(fetchFrame, 150);
        }
      });

      let scrollAccum = 0;
      let scrollTimer = null;
      viewportEl.addEventListener('wheel', (e) => {
        e.preventDefault();
        scrollAccum += Math.round(e.deltaY);
        if (scrollTimer) return;
        scrollTimer = setTimeout(async () => {
          const dy = scrollAccum;
          scrollAccum = 0;
          scrollTimer = null;
          const cur = activeTab();
          await api('/api/browser/input', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ type: 'scroll', tabId: cur?.id, dx: 0, dy })
          });
          setTimeout(fetchFrame, 120);
        }, 70);
      }, { passive: false });

      urlInput.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') {
          e.preventDefault();
          navigateTo(urlInput.value);
          urlInput.blur();
        }
      });

      container.querySelectorAll('[data-op]').forEach(btn => {
        btn.onclick = async () => {
          const cur = activeTab();
          const bs = await api('/api/browser/action', {
            method: 'POST', headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ tabId: cur?.id, op: btn.dataset.op })
          });
          renderState(bs);
          setTimeout(fetchFrame, 250);
        };
      });

      container.querySelector('[data-act="new-tab"]').onclick = async () => {
        const bs = await api('/api/browser/tab', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ action: 'create' })
        });
        renderState(bs);
        setTimeout(fetchFrame, 300);
      };

      container.querySelector('[data-act="bookmark"]').onclick = async () => {
        const cur = activeTab();
        if (!cur) return;
        const bs = await api('/api/browser/bookmark', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ action: 'add', title: cur.title, url: cur.url })
        });
        renderState(bs);
        toast('Bookmark saved');
      };

      container.querySelector('[data-act="history"]').onclick = () => {
        state.drawer = state.drawer === 'history' ? null : 'history';
        renderDrawer();
      };
      container.querySelector('[data-act="downloads"]').onclick = () => WM.openApp('downloads');
      container.querySelector('[data-act="fullscreen"]').onclick = (e) => {
        WM.toggleMaximize('browser');
        e.currentTarget.innerHTML = Icons.icon(win.maximized ? 'minimize' : 'maximize', 14);
        setTimeout(syncViewportSize, 160);
      };

      async function sendPageText(submit) {
        const cur = activeTab();
        await api('/api/browser/input', {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ type: 'text', tabId: cur?.id, text: pageTextEl.value, submit })
        });
        if (submit) pageTextEl.value = '';
        setTimeout(fetchFrame, 260);
      }
      container.querySelector('[data-act="send-text"]').onclick = () => sendPageText(false);
      container.querySelector('[data-act="send-submit"]').onclick = () => sendPageText(true);
      pageTextEl.addEventListener('keydown', (e) => {
        if (e.key === 'Enter') { e.preventDefault(); sendPageText(true); }
      });

      const linuxFfBtn = container.querySelector('[data-act="open-linux-ff"]');
      if (linuxFfBtn) {
        linuxFfBtn.onclick = () => WM.openApp('display', { launchTarget: 'firefox', appTitle: 'Firefox — Linux Desktop' });
      }
      (async () => {
        try {
          const disp = await api('/api/display/status');
          if (linuxFfBtn && disp?.firefoxInstalled) linuxFfBtn.hidden = false;
        } catch (_) {}
        await fetchState();
        await syncViewportSize();
        if (opts?.url) await navigateTo(opts.url);
        await fetchFrame();
        state.frameTimer = setInterval(fetchFrame, 650);
        state.pollTimer = setInterval(fetchState, 2200);
      })();

      return {
        onResize() { syncViewportSize(); },
        onDestroy() {
          state.destroyed = true;
          clearInterval(state.frameTimer);
          clearInterval(state.pollTimer);
          if (frameImg.dataset.objUrl) URL.revokeObjectURL(frameImg.dataset.objUrl);
        }
      };
    }
  });
})();
