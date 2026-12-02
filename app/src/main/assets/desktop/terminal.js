(function () {
  const { WM, api, escapeHtml, toast } = window.MT;

  const PS_CMDLETS = new Set([
    'get-location', 'get-childitem', 'set-location', 'new-item',
    'copy-item', 'move-item', 'remove-item', 'get-content',
    'select-string', 'get-process', 'get-help'
  ]);

  function highlightCommand(cmd) {
    return cmd.split(/(\s+)/).map((tok, idx) => {
      if (/^\s+$/.test(tok)) return tok;
      if (idx === 0) {
        const cls = PS_CMDLETS.has(tok.toLowerCase()) ? 'term-ps-hl' : 'term-cmd-hl';
        return `<span class="${cls}">${escapeHtml(tok)}</span>`;
      }
      if (tok.startsWith('-')) return `<span class="term-flag-hl">${escapeHtml(tok)}</span>`;
      return escapeHtml(tok);
    }).join('');
  }

  WM.registerApp('terminal', {
    title: 'Terminal · PowerShell-Inspired Linux Shell',
    width: 780,
    height: 500,
    mount(container, win, opts) {
      const state = {
        sessions: [],
        activeId: null,
        histIndex: -1,
        running: false,
        logsBySession: new Map()
      };

      container.innerHTML = `
        <div class="term-app">
          <div class="term-tabs">
            <div class="term-tab-list" style="display:flex;gap:6px"></div>
            <button class="btn-ghost" data-act="new-tab" title="New Terminal Tab">+ Tab</button>
            <span style="flex:1"></span>
            <button class="btn-ghost" data-act="copy-log">Copy Output</button>
            <button class="btn-ghost" data-act="clear">Clear</button>
            <button class="btn-danger" data-act="stop" hidden>Stop (Ctrl+C)</button>
          </div>
          <div class="term-banner">
            <span class="term-banner-label">PowerShell-Inspired Linux Shell · Checking runtime…</span>
            <span style="opacity:.75">Type <code>help</code> · Tab for autocomplete</span>
          </div>
          <div class="term-output"></div>
          <div class="term-suggestions" hidden></div>
          <div class="term-input-row">
            <span class="term-cwd-tag">PS MT:/home/tower&gt;</span>
            <input class="term-input" placeholder="Enter Linux command (ls, pwd, uname -m) or PowerShell alias (Get-ChildItem)…" autocomplete="off" spellcheck="false">
            <button class="btn-primary" data-act="run">Run</button>
          </div>
        </div>
      `;

      const tabListEl = container.querySelector('.term-tab-list');
      const outputEl = container.querySelector('.term-output');
      const bannerLabel = container.querySelector('.term-banner-label');
      const cwdTag = container.querySelector('.term-cwd-tag');
      const inputEl = container.querySelector('.term-input');
      const suggEl = container.querySelector('.term-suggestions');
      const stopBtn = container.querySelector('[data-act="stop"]');

      function appendLog(sessionId, html) {
        const list = state.logsBySession.get(sessionId) || [];
        list.push(html);
        state.logsBySession.set(sessionId, list);
        if (sessionId === state.activeId) {
          const div = document.createElement('div');
          div.className = 'term-entry';
          div.innerHTML = html;
          outputEl.appendChild(div);
          outputEl.scrollTop = outputEl.scrollHeight;
        }
      }

      function renderActiveSession() {
        const s = state.sessions.find(x => x.id === state.activeId);
        if (!s) return;
        cwdTag.textContent = `PS MT:${s.cwd}>`;
        outputEl.innerHTML = '';
        const list = state.logsBySession.get(s.id) || [];
        list.forEach(html => {
          const div = document.createElement('div');
          div.className = 'term-entry';
          div.innerHTML = html;
          outputEl.appendChild(div);
        });
        outputEl.scrollTop = outputEl.scrollHeight;
        renderTabs();
      }

      function renderTabs() {
        tabListEl.innerHTML = '';
        state.sessions.forEach(s => {
          const btn = document.createElement('div');
          btn.className = 'term-tab' + (s.id === state.activeId ? ' active' : '');
          btn.innerHTML = `<span>${escapeHtml(s.title)}</span>${state.sessions.length > 1 ? '<button class="close-t" style="font-size:12px;opacity:.7">×</button>' : ''}`;
          btn.onclick = (e) => {
            if (e.target.classList.contains('close-t')) {
              closeSession(s.id);
            } else {
              state.activeId = s.id;
              state.histIndex = -1;
              renderActiveSession();
              inputEl.focus();
            }
          };
          tabListEl.appendChild(btn);
        });
      }

      async function initSessions() {
        try {
          const status = await api('/api/system/status');
          const rt = status.runtime || {};
          const psNote = rt.powerShellInstalled ? 'pwsh detected' : 'pwsh not installed · Linux POSIX backend';
          bannerLabel.textContent = `${rt.modeLabel || 'Linux Shell'} · ${psNote}`;

          const data = await api('/api/terminal/sessions');
          state.sessions = data.sessions || [];
          if (opts.cwd) {
            await createSession(opts.cwd);
            return;
          }
          if (state.sessions.length > 0) {
            state.activeId = state.sessions[0].id;
            if (!state.logsBySession.has(state.activeId)) {
              appendLog(state.activeId, `<div class="term-stdout">MOBILE TOWER Terminal ready (${escapeHtml(rt.modeLabel || '')}).\nAll commands execute on the Android host in real time.</div>`);
            }
            renderActiveSession();
          }
        } catch (err) {
          toast(`Terminal init failed: ${err.message}`);
        }
      }

      async function createSession(initialCwd = '/home/tower') {
        try {
          const s = await api('/api/terminal/sessions', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ action: 'create', cwd: initialCwd })
          });
          s.history = [];
          state.sessions.push(s);
          state.activeId = s.id;
          appendLog(s.id, `<div class="term-stdout">Started session ${escapeHtml(s.title)} in ${escapeHtml(s.cwd)}</div>`);
          renderActiveSession();
          inputEl.focus();
        } catch (err) { toast(err.message); }
      }

      async function closeSession(id) {
        try {
          await api('/api/terminal/sessions', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ action: 'close', sessionId: id })
          });
          state.sessions = state.sessions.filter(s => s.id !== id);
          if (state.activeId === id && state.sessions.length > 0) {
            state.activeId = state.sessions[0].id;
          }
          renderActiveSession();
        } catch (err) { toast(err.message); }
      }

      async function runCommand(cmdText) {
        const cmd = cmdText.trim();
        if (!cmd || state.running) return;
        const session = state.sessions.find(s => s.id === state.activeId);
        if (!session) return;

        if (cmd === 'clear' || cmd === 'Clear-Host' || cmd === 'cls') {
          state.logsBySession.set(session.id, []);
          outputEl.innerHTML = '';
          inputEl.value = '';
          return;
        }

        session.history = session.history || [];
        if (session.history[session.history.length - 1] !== cmd) session.history.push(cmd);
        state.histIndex = -1;
        inputEl.value = '';
        suggEl.hidden = true;

        const promptCopy = `PS MT:${session.cwd}> `;
        state.running = true;
        stopBtn.hidden = false;

        try {
          const res = await api('/api/terminal/exec', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ sessionId: session.id, command: cmd, timeoutMs: 25000 })
          });
          session.cwd = res.cwd;
          cwdTag.textContent = `PS MT:${session.cwd}>`;

          let html = `<div><span class="term-prompt-line">${escapeHtml(promptCopy)}</span>${highlightCommand(cmd)}</div>`;
          if (res.stdout) html += `<div class="term-stdout">${escapeHtml(res.stdout)}</div>`;
          if (res.stderr) html += `<div class="term-stderr">${escapeHtml(res.stderr)}</div>`;
          if (res.exitCode !== 0 || res.timedOut || res.cancelled) {
            html += `<div class="term-meta">exit ${res.exitCode} · ${res.durationMs}ms</div>`;
          }
          appendLog(session.id, html);
        } catch (err) {
          appendLog(session.id, `<div class="term-stderr">Request failed: ${escapeHtml(err.message)}</div>`);
        } finally {
          state.running = false;
          stopBtn.hidden = true;
          inputEl.focus();
        }
      }

      async function requestAutocomplete() {
        const val = inputEl.value;
        try {
          const data = await api(`/api/terminal/complete?sessionId=${encodeURIComponent(state.activeId)}&prefix=${encodeURIComponent(val)}`);
          const list = data.suggestions || [];
          if (list.length === 0) {
            suggEl.hidden = true;
            return;
          }
          if (list.length === 1) {
            applyCompletion(list[0]);
            suggEl.hidden = true;
            return;
          }
          suggEl.innerHTML = '';
          list.forEach(item => {
            const chip = document.createElement('button');
            chip.className = 'term-chip';
            chip.textContent = item;
            chip.onclick = () => { applyCompletion(item); suggEl.hidden = true; inputEl.focus(); };
            suggEl.appendChild(chip);
          });
          suggEl.hidden = false;
        } catch (_) {}
      }

      function applyCompletion(choice) {
        const val = inputEl.value;
        const lastSpace = val.lastIndexOf(' ');
        inputEl.value = lastSpace < 0 ? choice : `${val.slice(0, lastSpace + 1)}${choice}`;
      }

      inputEl.addEventListener('keydown', (e) => {
        const s = state.sessions.find(x => x.id === state.activeId);
        const hist = s?.history || [];
        if (e.key === 'Enter') {
          e.preventDefault();
          runCommand(inputEl.value);
        } else if (e.key === 'Tab') {
          e.preventDefault();
          requestAutocomplete();
        } else if (e.key === 'ArrowUp') {
          e.preventDefault();
          if (hist.length === 0) return;
          if (state.histIndex < 0) state.histIndex = hist.length - 1;
          else if (state.histIndex > 0) state.histIndex--;
          inputEl.value = hist[state.histIndex] || '';
        } else if (e.key === 'ArrowDown') {
          e.preventDefault();
          if (state.histIndex < 0) return;
          if (state.histIndex < hist.length - 1) {
            state.histIndex++;
            inputEl.value = hist[state.histIndex] || '';
          } else {
            state.histIndex = -1;
            inputEl.value = '';
          }
        } else if (e.ctrlKey && e.key.toLowerCase() === 'l') {
          e.preventDefault();
          runCommand('clear');
        } else if (e.ctrlKey && e.key.toLowerCase() === 'c' && state.running) {
          e.preventDefault();
          stopBtn.click();
        }
      });

      container.querySelector('[data-act="run"]').onclick = () => runCommand(inputEl.value);
      container.querySelector('[data-act="new-tab"]').onclick = () => createSession('/home/tower');
      container.querySelector('[data-act="clear"]').onclick = () => runCommand('clear');
      container.querySelector('[data-act="copy-log"]').onclick = async () => {
        try {
          await navigator.clipboard.writeText(outputEl.innerText);
          toast('Terminal output copied');
        } catch (_) { toast('Clipboard unavailable'); }
      };
      stopBtn.onclick = async () => {
        if (!state.activeId) return;
        await api('/api/terminal/terminate', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ sessionId: state.activeId })
        });
      };

      initSessions();
      return {
        onOpen(o) { if (o?.cwd) createSession(o.cwd); else inputEl.focus(); }
      };
    }
  });
})();
