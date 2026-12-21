// The theme: which of the colour sets in css/theme.css is on <html>. This file is loaded, as a plain script, in the <head> of
// every page, so the saved theme is on before the first paint and the page never flashes the wrong colours. It also keeps
// pages that are open at the same time (a terminal in its frame, an administration page in the app) in step: the browser
// tells the others about a change made in one (the "storage" event), and each one announces it as "cochall-theme".
// The picker in the sidebar is js/theme.js. To add a theme, add it here and a [data-theme] block in css/theme.css.
(function () {
  var KEY = 'cochall-theme';
  var themes = [
    { id: 'midnight', label: 'Midnight indigo',  scheme: 'dark',  bar: '#0f1424' },
    { id: 'graphite', label: 'Graphite ember',   scheme: 'dark',  bar: '#16181c' },
    { id: 'forest',   label: 'Forest ops',       scheme: 'dark',  bar: '#0e1a17' },
    { id: 'mocha',    label: 'Catppuccin Mocha', scheme: 'dark',  bar: '#181825' },
    { id: 'kanagawa', label: 'Kanagawa wave',    scheme: 'dark',  bar: '#1f1f28' },
    { id: 'macos-dark', label: 'macOS dark',     scheme: 'dark',  bar: '#1e1e1e' },
    { id: 'macos',    label: 'macOS light',      scheme: 'light', bar: '#f5f5f7' },
    { id: 'slate',    label: 'Slate enterprise', scheme: 'light', bar: '#f5f7fa' },
    { id: 'paper',    label: 'Paper mono',       scheme: 'light', bar: '#f6f4ef' },
    { id: 'teal',     label: 'Teal glass',       scheme: 'light', bar: '#f2f8f8' },
    { id: 'latte',    label: 'Catppuccin Latte', scheme: 'light', bar: '#e6e9ef' }
  ];
  var byId = {};
  themes.forEach(function (t) { byId[t.id] = t; });
  var root = document.documentElement;

  function saved() { try { return localStorage.getItem(KEY); } catch (e) { return null; } }
  // What was chosen, or else a dark or light one to match the browser.
  function pick() {
    var id = saved();
    if (byId[id]) return id;
    return window.matchMedia && window.matchMedia('(prefers-color-scheme: light)').matches ? 'slate' : 'midnight';
  }
  function bar(t) {
    var m = document.querySelector('meta[name="theme-color"]');
    if (m) m.setAttribute('content', t.bar);
  }
  function apply(id) {
    var t = byId[id];
    if (root.getAttribute('data-theme') !== id) {
      root.setAttribute('data-theme', id);
      try { window.dispatchEvent(new CustomEvent('cochall-theme', { detail: id })); } catch (e) { /* an old browser: nothing is listening anyway */ }
    }
    bar(t);
  }

  apply(pick());
  document.addEventListener('DOMContentLoaded', function () { bar(byId[root.getAttribute('data-theme')]); });
  window.addEventListener('storage', function (e) { if (e.key === KEY || e.key === null) apply(pick()); });

  window.cochallThemes = {
    list: themes,
    current: function () { return root.getAttribute('data-theme'); },
    set: function (id) {
      if (!byId[id]) return;
      try { localStorage.setItem(KEY, id); } catch (e) { /* storage blocked: the choice lasts until the page is closed */ }
      apply(id);
    }
  };
})();
