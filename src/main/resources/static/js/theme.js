// The theme button beside the name at the top of the sidebar, so it is there on every page. One click moves to the next theme (the list and how a theme is applied are in js/theme-init.js);
// the button shows an icon for the theme it is on, its tooltip names the theme and the one a click brings, and the sidebar shows the
// name under the version.
(function () {
  var btn = document.getElementById('themeBtn');
  var nameEl = document.getElementById('themeName');
  var api = window.cochallThemes;
  if (!btn || !api) return;

  // One outline icon per theme, drawn on a 24 by 24 grid like the app's other icons.
  var ICONS = {
    midnight: ['M21 12.8A9 9 0 1 1 11.2 3a7 7 0 0 0 9.8 9.8z'],
    graphite: ['M12 3c1 4 5 5.5 5 10a5 5 0 0 1-10 0c0-2 1-3 2-4 .5 1 1 1.5 2 1.5 0-3-1-5 1-7.5z'],
    forest:   ['M12 3l6 8h-3l4 6H5l4-6H6z', 'M12 17v4'],
    mocha:    ['M5 8h11v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4z', 'M16 9h2a2 2 0 0 1 0 5h-2', 'M8 3v2M12 3v2'],
    kanagawa: ['M3 9c2-3 4-3 6 0s4 3 6 0 4-3 6 0', 'M3 15c2-3 4-3 6 0s4 3 6 0 4-3 6 0'],
    'macos-dark': ['M4 5h16v11H4z', 'M2 20h20', 'M10 10.5h4'],
    macos:    ['M4 5h16v11H4z', 'M2 20h20'],
    slate:    ['M6 3h12v18H6z', 'M9.5 7h1M13.5 7h1M9.5 11h1M13.5 11h1M10 21v-4h4v4'],
    paper:    ['M7 3h7l5 5v13H7z', 'M14 3v5h5M10 13h6M10 17h6'],
    teal:     ['M12 3s6 6.5 6 11a6 6 0 0 1-12 0c0-4.5 6-11 6-11z'],
    latte:    ['M5 8h11v6a4 4 0 0 1-4 4H9a4 4 0 0 1-4-4z', 'M16 9h2a2 2 0 0 1 0 5h-2', 'M3 21h15']
  };
  var NS = 'http://www.w3.org/2000/svg';
  function icon(id) {
    var svg = document.createElementNS(NS, 'svg');
    [['viewBox', '0 0 24 24'], ['width', '16'], ['height', '16'], ['aria-hidden', 'true'], ['fill', 'none'], ['stroke', 'currentColor'],
     ['stroke-width', '2'], ['stroke-linecap', 'round'], ['stroke-linejoin', 'round']].forEach(function (a) { svg.setAttribute(a[0], a[1]); });
    (ICONS[id] || ICONS.midnight).forEach(function (d) {
      var p = document.createElementNS(NS, 'path');
      p.setAttribute('d', d);
      svg.appendChild(p);
    });
    return svg;
  }
  function index() {
    for (var i = 0; i < api.list.length; i++) if (api.list[i].id === api.current()) return i;
    return 0;
  }
  function show() {
    var now = api.list[index()], next = api.list[(index() + 1) % api.list.length];
    btn.replaceChildren(icon(now.id));
    btn.title = 'Theme: ' + now.label + ' — click for ' + next.label;
    btn.setAttribute('aria-label', btn.title);
    if (nameEl) nameEl.textContent = now.label;
  }

  btn.addEventListener('click', function () { api.set(api.list[(index() + 1) % api.list.length].id); });
  // A change made in another page (a terminal, another tab) moves this one too.
  window.addEventListener('cochall-theme', show);
  show();
})();
