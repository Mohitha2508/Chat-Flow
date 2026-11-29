// Loaded first (blocking) so the saved theme applies before paint. No inline scripts: strict CSP.
(function () {
  var saved = null;
  try { saved = localStorage.getItem('cf-theme'); } catch (e) { /* storage blocked */ }
  var theme = saved || (window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'light');
  document.documentElement.setAttribute('data-bs-theme', theme);
})();
