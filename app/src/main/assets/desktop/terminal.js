(function () {
  const { WM, api, escapeHtml, toast, Icons } = window.MT;

  function highlightCommand(cmd) {
    return cmd.split(/(\s+)/).map((tok, idx) => {
      if (/^\s+$/.test(tok)) return tok;
      if (idx === 0) return `<span class="term-cmd-hl">${escapeHtml(tok)}</span>`;
      if (tok.startsWith('-')) return `<span class="term-flag-hl">${escapeHtml(tok)}</span>`;
      return escapeHtml(tok);
    }).join('');
  }

  WM.registerApp('terminal', {
    title: 'Terminal',
    width: 820,
    height: 520,
    mount(container, win, opts) {
      const state = {
        sessions: [],
        activeId: null,
        histIndex: -1,
        running: false,
        powerShellInstalled: false,
        defaultShellName: 'sh',
        logsBySession: new Map(),
        streamOffsets: new Map(),
        streamTimer: null,
        destroyed: false
      };

      container.innerHTML = `
        <div class="term-app">
          <div class="term-tabs">
            <div class="term-tab-list" style="display:flex;gap:6px"></div>
            <button class="btn-ghost" data-act="new-tab" title="New Shell Tab">+ Tab</button>
            <button class="btn-ghost" data-act="new-pwsh-tab" hidden>+ pwsh</button>
            <span style="flex:1"></span>
            <button class="btn-ghost" data-act="toggle-stream" title="Toggle Persistent Interactive Stream">Stream: Off</button>
            <button class="btn-ghost" data-act="copy-log">Copy</button>
            <button class="btn-ghost" data-act="clear">Clear</button>
            <button class="btn-danger" data-act="stop" hidden>Ctrl+C</button>
          </div>
          <div class="term-banner">
            <span class="term-banner-label">Checking Linux runtime…</span>
            <span style="opacity:.75">Tab: autocomplete · Up/Down: history · Ctrl+C: interrupt</span>
          </div>
          <div class="term-output"></div>
          <div class="term-suggestions" hidden></div>
          <div class="term-input-row">
            <span class="term-cwd-tag">sh:/home/tower$</span>
            <input class="term-input" placeholder="Enter Linux command (ls -la, uname -m, apk info, wine app.exe)…" autocomplete="off" spellcheck="false">
            <button class="btn-primary" data-act="run">${Icons.icon('play', 14)} Run</button>
          </div>
        </div>
      `;

      const tabListEl = container.querySelector('.term-tab-list');
      const pwshTabBtn = container.querySelector('[data-act="new-pwsh-tab"]');
      const streamToggleBtn = container.querySelector('[data-act="toggle-stream"]');
      const outputEl = container.querySelector('.term-output');
      const bannerLabel = container.querySelector('.term-banner-label');
      const cwdTag = container.querySelector('.term-cwd-tag');
      const inputEl = container.querySelector('.term-input');
      const suggEl = container.querySelector('.term-suggestions');
      const stopBtn = container.querySelector('[data-act="stop"]');

      function activeSession() {
        return state.sessions.find(x => x.id === state.activeId) || null;
      }

      function appendLog(sessionId, html) {
        const list = state.logsBySession.get(sessionId) || [];
        list.push(html);
        if (list.length > 400) list.shift();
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
        const s = activeSession();
        if (!s) return;
        const sh = s.shellName || state.defaultShellName;
        cwdTag.textContent = `${sh}:${s.cwd}$`;
        streamToggleBtn.textContent = s.interactiveMode ? 'Stream: Live' : 'Stream: Off';
        stopBtn.hidden = !(state.running || s.interactiveMode);
        win.titleEl.textContent = `Terminal (${sh}) — ${s.cwd}`;

        outputEl.innerHTML = '';
        (state.logsBySession.get(s.id) || []).forEach(html => {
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
          const closeHtml = state.sessions.length > 1
            ? `<button class="close-t" aria-label="Close tab" style="font-size:12px;opacity:.7">x</button>`
            : '';
          btn.innerHTML = `<span>${escapeHtml(s.title)} (${escapeHtml(s.shellName || state.defaultShellName)})</span>${closeHtml}`;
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

      async function pollInteractiveStreams() {
        if (state.destroyed) return;
        const winObj = WM.windows.get('terminal');
        if (winObj && winObj.minimized) return;
        for (const s of state.sessions) {
          if (!s.interactiveMode) continue;
          const off = state.streamOffsets.get(s.id) || 0;
          try {
            const chunk = await api(`/api/terminal/read?sessionId=${encodeURIComponent(s.id)}&offset=${off}`);
            if (chunk.nextOffset > off) {
              state.streamOffsets.set(s.id, chunk.nextOffset);
            }
            if (chunk.data) {
              appendLog(s.id, `<div class="term-stdout">${escapeHtml(chunk.data)}</div>`);
            }
          } catch (_) {}
        }
      }

      async function initSessions() {
        try {
          const status = await api('/api/system/status');
          const rt = status.runtime || {};
          state.powerShellInstalled = Boolean(rt.powerShellInstalled);
          state.defaultShellName = rt.defaultShellName || 'sh';
          pwshTabBtn.hidden = !state.powerShellInstalled;

          const psText = rt.powerShellInstalled ? 'pwsh installed' : 'pwsh not installed';
          bannerLabel.textContent = `${rt.modeLabel || 'Linux Shell'} · Shell: ${state.defaultShellName} · ${psText}`;

          const data = await api('/api/terminal/sessions');
          state.sessions = (data.sessions || []).map(s => ({ ...s, interactiveMode: Boolean(s.interactiveAlive) }));
          if (opts.cwd || opts.command) {
            await createSession(opts.cwd || '/home/tower', 'auto', opts.command || null);
            return;
          }
          if (state.sessions.length > 0) {
            state.activeId = state.sessions[0].id;
            if (!state.logsBySession.has(state.activeId)) {
              appendLog(
                state.activeId,
                `<div class="term-stdout">MOBILE TOWER Terminal ready (${escapeHtml(rt.modeLabel || '')}, shell: ${escapeHtml(state.defaultShellName)}).</div>`
              );
            }
            renderActiveSession();
          }
        } catch (err) {
          toast(`Terminal init failed: ${err.message}`);
        }
      }

      async function createSession(initialCwd = '/home/tower', shellPreference = 'auto', initialCmd = null, interactive = false) {
        try {
          const s = await api('/api/terminal/sessions', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({
              action: 'create',
              cwd: initialCwd,
              shellPreference,
              startInteractive: interactive
            })
          });
          s.history = [];
          s.interactiveMode = Boolean(interactive || s.interactiveAlive);
          state.sessions.push(s);
          state.activeId = s.id;
          appendLog(s.id, `<div class="term-stdout">Started ${escapeHtml(s.shellName)} session in ${escapeHtml(s.cwd)}</div>`);
          renderActiveSession();
          inputEl.focus();
          if (initialCmd) {
            await runCommand(initialCmd);
          }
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
        const session = activeSession();
        if (!session) return;

        if (cmd === 'clear') {
          state.logsBySession.set(session.id, []);
          outputEl.innerHTML = '';
          inputEl.value = '';
          return;
        }
        if (!cmd && !session.interactiveMode) return;

        session.history = session.history || [];
        if (cmd && session.history[session.history.length - 1] !== cmd) session.history.push(cmd);
        state.histIndex = -1;
        inputEl.value = '';
        suggEl.hidden = true;

        if (session.interactiveMode) {
          appendLog(session.id, `<div><span class="term-prompt-line">&gt; </span>${highlightCommand(cmd)}</div>`);
          try {
            await api('/api/terminal/write', {
              method: 'POST',
              headers: { 'Content-Type': 'application/json' },
              body: JSON.stringify({ sessionId: session.id, data: `${cmd}\n` })
            });
            setTimeout(pollInteractiveStreams, 120);
          } catch (err) {
            appendLog(session.id, `<div class="term-stderr">${escapeHtml(err.message)}</div>`);
          }
          return;
        }

        if (state.running) return;
        const promptCopy = `${session.shellName || state.defaultShellName}:${session.cwd}$ `;
        state.running = true;
        stopBtn.hidden = false;

        try {
          const res = await api('/api/terminal/exec', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ sessionId: session.id, command: cmd, timeoutMs: 30000 })
          });
          session.cwd = res.cwd;
          session.shellName = res.shellName || session.shellName;
          cwdTag.textContent = `${session.shellName}:${session.cwd}$`;
          win.titleEl.textContent = `Terminal (${session.shellName}) — ${session.cwd}`;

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
          stopBtn.hidden = !(session.interactiveMode);
          inputEl.focus();
        }
      }

      async function requestAutocomplete() {
        const val = inputEl.value;
        try {
          const data = await api(`/api/terminal/complete?sessionId=${encodeURIComponent(state.activeId)}&prefix=${encodeURIComponent(val)}`);
          const list = data.suggestions || [];
          if (list.length === 0) { suggEl.hidden = true; return; }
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
        const s = activeSession();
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
        } else if (e.ctrlKey && e.key.toLowerCase() === 'c') {
          e.preventDefault();
          stopBtn.click();
        }
      });

      container.querySelector('[data-act="run"]').onclick = () => runCommand(inputEl.value);
      container.querySelector('[data-act="new-tab"]').onclick = () => createSession('/home/tower', 'auto');
      pwshTabBtn.onclick = () => createSession('/home/tower', 'pwsh', null, true);
      streamToggleBtn.onclick = async () => {
        const s = activeSession();
        if (!s) return;
        s.interactiveMode = !s.interactiveMode;
        if (s.interactiveMode) {
          await api('/api/terminal/write', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ sessionId: s.id, data: `cd "${s.cwd}" 2>/dev/null || true\n` })
          });
        }
        renderActiveSession();
      };
      container.querySelector('[data-act="clear"]').onclick = () => runCommand('clear');
      container.querySelector('[data-act="copy-log"]').onclick = async () => {
        try {
          await navigator.clipboard.writeText(outputEl.innerText);
          toast('Terminal output copied');
        } catch (_) { toast('Clipboard unavailable'); }
      };
      stopBtn.onclick = async () => {
        if (!state.activeId) return;
        await api('/api/terminal/signal', {
          method: 'POST',
          headers: { 'Content-Type': 'application/json' },
          body: JSON.stringify({ sessionId: state.activeId, signal: 'SIGINT' })
        });
      };

      initSessions();
      state.streamTimer = setInterval(pollInteractiveStreams, 350);
      return {
        onOpen(o) {
          if (o?.cwd || o?.command) createSession(o.cwd || '/home/tower', 'auto', o.command || null);
          else inputEl.focus();
        },
        onDestroy() {
          state.destroyed = true;
          clearInterval(state.streamTimer);
        }
      };
    }
  });
})();
