// The recovery code pages. The secret follows the # in the scanned address, which the browser never sends: put it in the form.
const token = document.getElementById('codeToken');
if (token && location.hash.length > 1) token.value = location.hash.slice(1);

const print = document.getElementById('codePrint');
if (print) print.addEventListener('click', () => window.print());

const saved = document.getElementById('codeSaved');
if (saved) saved.addEventListener('change', () => { document.getElementById('codeDone').hidden = !saved.checked; });
