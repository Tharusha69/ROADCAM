/* Pro Road Cam — theme manager (auto / dark / light) */
(function () {
  var KEY = 'rc_theme';
  var mq = window.matchMedia ? window.matchMedia('(prefers-color-scheme: dark)') : null;

  function mode() {
    try { var m = localStorage.getItem(KEY); return (m === 'dark' || m === 'light') ? m : 'auto'; }
    catch (e) { return 'auto'; }
  }
  function systemDark() {
    try { if (window.AndroidApp && AndroidApp.systemIsDark) return !!AndroidApp.systemIsDark(); } catch (e) {}
    return mq ? mq.matches : true;
  }
  function resolved() { var m = mode(); return m === 'auto' ? (systemDark() ? 'dark' : 'light') : m; }

  function apply() {
    var m = mode(), r = resolved();
    document.documentElement.setAttribute('data-theme', r);
    var meta = document.querySelector('meta[name=theme-color]');
    if (meta) meta.setAttribute('content', r === 'dark' ? '#0b0b0b' : '#f2f4f3');
    var sel = document.getElementById('themeModeSelect'); if (sel) sel.value = m;
    var btn = document.getElementById('themeBtn');
    if (btn) btn.textContent = m === 'auto' ? '🌓' : (m === 'dark' ? '🌙' : '☀️');
    try { if (window.AndroidApp && AndroidApp.setTheme) AndroidApp.setTheme(r); } catch (e) {}
  }
  function set(m) {
    try { localStorage.setItem(KEY, m); } catch (e) {}
    apply();
    if (window.showStatus) showStatus(m === 'auto' ? '🌓 Theme: Auto' : m === 'dark' ? '🌙 Dark mode' : '☀️ Light mode', 'info', 1400);
  }
  function cycle() { var order = ['auto', 'dark', 'light']; set(order[(order.indexOf(mode()) + 1) % 3]); }

  window.RCTheme = { set: set, cycle: cycle, get: mode, refresh: apply };
  apply();
  document.addEventListener('DOMContentLoaded', apply);
  if (mq) { (mq.addEventListener ? mq.addEventListener.bind(mq, 'change') : mq.addListener.bind(mq))(apply); }
})();
