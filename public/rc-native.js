/* Pro Road Cam — Android app bridge (no-op in a normal browser) */
(function () {
  var A = window.AndroidApp || null;
  var CHUNK = 3 * 128 * 1024;          // 384 KB raw -> clean base64 pieces
  var info = null;
  var latest = null;

  function $(id) { return document.getElementById(id); }
  function toast(m, t) { if (window.showStatus) window.showStatus(m, t || 'success', 3200); }

  function blobChunkToB64(blob) {
    return new Promise(function (res, rej) {
      var r = new FileReader();
      r.onload = function () { res(String(r.result).split(',')[1] || ''); };
      r.onerror = function () { rej(r.error); };
      r.readAsDataURL(blob);
    });
  }

  async function sendFile(blob, name, mode) {
    var mime = blob.type || 'application/octet-stream';
    var storeName = null;
    if (String(mode).indexOf('store:') === 0) { storeName = mode.slice(6); mode = 'store'; }
    var tok = A.fileBegin(storeName || name, mime);
    if (!tok || String(tok).indexOf('ERR') === 0) throw new Error(tok || 'begin failed');
    for (var i = 0; i < blob.size; i += CHUNK) {
      A.fileChunk(tok, await blobChunkToB64(blob.slice(i, i + CHUNK)));
    }
    var res = String(await A.fileEnd(tok, mode));
    if (res.indexOf('ERR') === 0) throw new Error(res);
    return res;
  }

  var saveChain = Promise.resolve();
  var saveCount = 0;

  var RC = {
    isApp: function () { return !!A; },
    sendFile: sendFile,

    saveBlob: function (blob, name) {
      saveChain = saveChain.then(async function () {
        try {
          await sendFile(blob, name, 'save');
          saveCount++;
          toast('✅ Saved to gallery (' + saveCount + ')');
        } catch (e) { toast('❌ Save failed: ' + e.message, 'error'); }
      });
      return saveChain;
    },

    shareBlobs: async function (files, title) {
      try {
        A.clearQueue();
        for (var i = 0; i < files.length; i++) await sendFile(files[i], files[i].name || ('RoadCam_' + i + '.jpg'), 'queue');
        A.shareQueued(title || 'Road Cam Photos');
        return true;
      } catch (e) { toast('❌ Share failed: ' + e.message, 'error'); return false; }
    },

    // ---- updates / reinstall ----
    refreshUi: function () {
      if (!A) return;
      var s = $('appSection'); if (s) s.style.display = 'block';
      if (!info) { try { info = JSON.parse(A.info()); } catch (e) { info = {}; } }
      if ($('appVer')) $('appVer').textContent = (info.versionName || '?') + ' (' + (info.versionCode || '?') + ')';
      if ($('appLatest')) $('appLatest').textContent = latest ? (latest.versionName || latest.tag || '?') : '-';
      var b = $('btnInstallUpd');
      if (b) b.style.display = latest && latest.newer ? '' : 'none';
    },
    msg: function (t, cls) {
      var m = $('appUpdMsg'); if (!m) return;
      m.textContent = t; m.className = 'app-card-msg' + (cls ? ' ' + cls : '');
    },
    checkUpdate: function () {
      if (!A) return;
      RC.msg('Checking GitHub for updates…');
      A.checkUpdate();
    },
    install: function (force) {
      if (!A) return;
      if (force && !confirm('Re-install the app from the latest build?\nYour photos on the server and your settings are kept.')) return;
      RC.msg('Downloading…');
      A.installUpdate(!!force);
    },
    clearCache: function () {
      if (!A) return;
      A.clearCache();
      toast('🧹 Cache cleared', 'info');
    },

    // ---- native callbacks ----
    _onUpdate: function (json) {
      var r; try { r = JSON.parse(json); } catch (e) { r = { error: 'bad response' }; }
      if (r.error) { RC.msg('⚠ ' + r.error, 'err'); return; }
      latest = r;
      RC.refreshUi();
      if (r.newer) RC.msg('🆕 New version ' + (r.versionName || r.tag) + ' available', 'ok');
      else RC.msg('✅ You are on the latest version', 'ok');
    },
    _onProgress: function (pct, text) {
      RC.msg((text || 'Downloading') + ' ' + (pct >= 0 ? pct + '%' : ''));
    },
    _onInstall: function (json) {
      var r; try { r = JSON.parse(json); } catch (e) { r = {}; }
      if (r.ok) RC.msg('Installer opened — tap Install', 'ok');
      else RC.msg('⚠ ' + (r.error || 'Install failed'), 'err');
    }
  };
  window.RCNative = RC;

  if (A) {
    document.documentElement.classList.add('is-app');
    document.addEventListener('DOMContentLoaded', function () {
      RC.refreshUi();
      // quiet daily update check
      try {
        var last = +localStorage.getItem('rc_last_upd_check') || 0;
        if (Date.now() - last > 6 * 3600 * 1000) {
          localStorage.setItem('rc_last_upd_check', String(Date.now()));
          A.checkUpdate();
        }
      } catch (e) {}
    });
  }
})();

/* Re-acquire the camera when the app comes back from background (WebView stops the stream) */
document.addEventListener('visibilitychange', async function () {
  if (document.hidden) return;
  var v = document.getElementById('video');
  if (!v || !v.srcObject) return;
  var alive = v.srcObject.getVideoTracks().some(function (t) { return t.readyState === 'live'; });
  if (alive) return;
  try {
    v.srcObject = await navigator.mediaDevices.getUserMedia({ video: { facingMode: 'environment', width: { ideal: 4032 } } });
  } catch (e) { /* user can reload */ }
});
