// The terminal page: xterm.js drawing a real pseudo-terminal on the server, over /ws/terminal. It runs in a frame inside
// the app and talks to the app only through postMessage, same origin. The app says which conversation to open, and
// either starts a new terminal or names one that is already running (then this page shows its recent output and carries
// on). It tells the app the terminal's id when it is ready, and why it ended: closed, connection lost, or taken over by
// another window. The frame is never moved or reloaded while it is in use, because that would drop the connection.
(() => {
  'use strict';
  const ORIGIN = location.origin;
  const app = window.parent;
  const MAX_INPUT = 16 * 1024; // characters per message, well under what the server accepts

  function colours() {
    const css = getComputedStyle(document.documentElement);
    const v = (name, fallback) => css.getPropertyValue(name).trim() || fallback;
    return { background: v('--term-bg', '#05080d'), foreground: v('--term-fg', '#dbe4ef'), cursor: v('--term-cursor', '#6a9be8'), selectionBackground: v('--term-select', '#31507c') };
  }

  const term = new Terminal({
    cursorBlink: true,
    fontFamily: '"JetBrains Mono", ui-monospace, SFMono-Regular, Menlo, Consolas, "Liberation Mono", monospace',
    fontSize: 14,
    scrollback: 5000,
    macOptionIsMeta: true,
    theme: colours(),
  });
  // Terminals are dark in every theme, tinted to suit it. A change of theme (in the app, or in another tab) recolours this one too.
  window.addEventListener('cochall-theme', () => { term.options.theme = colours(); });
  const fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(document.getElementById('term'));
  fit.fit();
  // The terminal font is a file the browser loads on first use: measure the cells again once it has, or they stay sized for the fallback.
  if (document.fonts && document.fonts.load) document.fonts.load('14px "JetBrains Mono"').then(() => { term.options.fontFamily = term.options.fontFamily; fit.fit(); }, () => {});

  let ws = null;
  let ended = false;
  let known = false; // the server has told us which terminal this is, so losing the connection is recoverable
  const tell = (m) => app.postMessage(m, ORIGIN);
  const send = (m) => { if (ws && ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify(m)); };
  const note = (text, colour = '2') => term.write(`\r\n\x1b[${colour}m[${text}]\x1b[0m\r\n`);

  // why: 'closed' (it ended), 'lost' (the connection dropped: the terminal may still be running), 'moved' (another window took it)
  // exited: its shell ended on its own (a program that ran to the end and quit), not because it was closed from outside
  function end(reason, failed, why = 'closed', exited = false) {
    if (ended) return;
    ended = true;
    term.options.disableStdin = true;
    note(reason, failed ? '31' : '2');
    tell({ t: 'terminal-closed', reason, failed: !!failed, why, exited: !!exited });
  }

  function open(conv, command, id, autoExit) {
    ws = new WebSocket(`${location.protocol === 'https:' ? 'wss' : 'ws'}://${location.host}/ws/terminal`);
    ws.onopen = () => send(id
      ? { t: 'attach', conv, id, cols: term.cols, rows: term.rows }
      : { t: 'open', conv, cols: term.cols, rows: term.rows, command, autoExit: !!autoExit });
    ws.onmessage = (e) => {
      let m;
      try { m = JSON.parse(e.data); } catch { return; }
      if (m.t === 'out') term.write(Uint8Array.from(atob(m.data), (c) => c.charCodeAt(0)));
      else if (m.t === 'opened') { known = true; tell({ t: 'terminal-opened', id: m.id, n: m.n }); term.focus(); }
      else if (m.t === 'closed') end(m.reason || 'The terminal was closed.', false, 'closed', m.exited === true);
      else if (m.t === 'detached') end(m.reason || 'This terminal was opened in another window.', false, 'moved');
      else if (m.t === 'error') end(m.message || 'The terminal could not be opened.', true);
    };
    ws.onerror = () => end('Could not reach the Cochall server.', true, known ? 'lost' : 'closed');
    ws.onclose = () => end('The connection to Cochall was lost. Click the tab to reconnect.', true, known ? 'lost' : 'closed');
  }

  // Alt+Left / Alt+Right and Alt+PageUp / Alt+PageDown move to the neighbouring tab instead of being keys for the shell; the app owns the
  // tabs, so it is told. They are also the browser's Back and Forward, which must not fire from in here.
  const TAB_KEYS = { ArrowLeft: -1, PageUp: -1, ArrowRight: 1, PageDown: 1 };
  term.attachCustomKeyEventHandler((e) => {
    if (e.altKey && !e.ctrlKey && !e.shiftKey && !e.metaKey && TAB_KEYS[e.key]) {
      e.preventDefault();
      if (e.type === 'keydown') tell({ t: 'terminal-tab', dir: TAB_KEYS[e.key] });
      return false;
    }
    return true;
  });

  term.onData((data) => {
    for (let i = 0; i < data.length; ) {
      let j = Math.min(data.length, i + MAX_INPUT);
      // Do not cut a character in half.
      if (j < data.length && data.charCodeAt(j - 1) >= 0xd800 && data.charCodeAt(j - 1) <= 0xdbff) j--;
      send({ t: 'in', data: data.slice(i, j) });
      i = j;
    }
  });
  term.onResize(({ cols, rows }) => send({ t: 'resize', cols, rows }));
  new ResizeObserver(() => { try { fit.fit(); } catch { /* not laid out yet */ } }).observe(document.getElementById('term'));
  window.addEventListener('focus', () => term.focus());

  window.addEventListener('message', (e) => {
    if (e.origin !== ORIGIN || e.source !== app) return; // only the app that framed this page
    const m = e.data;
    if (!m) return;
    if (m.t === 'terminal-open' && typeof m.conv === 'string' && !ws) open(m.conv, typeof m.command === 'string' ? m.command : '', typeof m.id === 'string' ? m.id : '', m.autoExit === true);
    else if (m.t === 'terminal-close') send({ t: 'close' }); // ends the program, unlike a lost connection
  });
  tell({ t: 'terminal-ready' });
})();
