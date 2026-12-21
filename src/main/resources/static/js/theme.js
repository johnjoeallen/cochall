// The theme picker in the sidebar. The themes and how one is applied are in js/theme-init.js.
(function () {
  var select = document.getElementById('themeSelect');
  var api = window.cochallThemes;
  if (!select || !api) return;
  api.list.forEach(function (t) {
    var o = document.createElement('option');
    o.value = t.id;
    o.textContent = t.label;
    select.appendChild(o);
  });
  select.value = api.current();
  select.addEventListener('change', function () { api.set(select.value); });
  // A change made in another page (a terminal, another tab) moves this one too.
  window.addEventListener('cochall-theme', function () { select.value = api.current(); });
})();
