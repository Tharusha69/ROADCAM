/* Pro Road Cam — STANDALONE mode (Android app, no server needed).
   Re-implements the /api/* endpoints of server.js on the phone:
   metadata -> IndexedDB, photo files -> app storage (served at /uploads/<name> by the app). */
(function () {
  var A = window.AndroidApp;
  if (!A || !A.standalone || !A.standalone()) return;     // normal browser => talk to the real server
  window.RC_LOCAL = true;

  var realFetch = window.fetch.bind(window);

  // ---------- IndexedDB ----------
  var dbp = null;
  function db() {
    if (dbp) return dbp;
    dbp = new Promise(function (res, rej) {
      var rq = indexedDB.open('roadcam', 1);
      rq.onupgradeneeded = function () {
        var d = rq.result;
        d.createObjectStore('photos', { keyPath: 'id', autoIncrement: true });
        var r = d.createObjectStore('routes', { keyPath: 'id', autoIncrement: true });
        r.createIndex('name', 'name', { unique: true });
      };
      rq.onsuccess = function () { res(rq.result); };
      rq.onerror = function () { rej(rq.error); };
    });
    return dbp;
  }
  function req(r) { return new Promise(function (res, rej) { r.onsuccess = function () { res(r.result); }; r.onerror = function () { rej(r.error); }; }); }
  async function store(name, mode) { return (await db()).transaction(name, mode || 'readonly').objectStore(name); }
  async function all(name) { return req((await store(name)).getAll()); }
  async function get(name, id) { return req((await store(name)).get(id)); }
  async function put(name, v) { return req((await store(name, 'readwrite')).put(v)); }
  async function add(name, v) { return req((await store(name, 'readwrite')).add(v)); }
  async function del(name, id) { return req((await store(name, 'readwrite')).delete(id)); }

  // ---------- helpers ----------
  function json(obj, status) {
    return new Response(JSON.stringify(obj), { status: status || 200, headers: { 'Content-Type': 'application/json' } });
  }
  function mins(t) {                       // "02:30 PM" | "14:30" -> minutes
    var m = /^(\d{1,2}):(\d{2})\s*(AM|PM)?$/i.exec(String(t || '').trim());
    if (!m) return 0;
    var h = +m[1], mi = +m[2], ap = (m[3] || '').toUpperCase();
    if (ap === 'PM' && h < 12) h += 12;
    if (ap === 'AM' && h === 12) h = 0;
    return h * 60 + mi;
  }
  function uniqueName() { return 'photo_' + Date.now() + '_' + Math.random().toString(36).slice(2, 11) + '.jpg'; }
  function baseName(p) { return String(p || '').split('/').pop(); }
  async function saveFile(blob) {
    var name = uniqueName();
    await RCNative.sendFile(blob, name, 'store:' + name);
    return name;
  }
  function removeFile(path) { try { if (path) A.deleteStored(baseName(path)); } catch (e) {} }

  // ---------- API ----------
  async function handle(method, path, url, body) {
    var m;

    if (path === '/api/health') return json({ status: 'OK', mode: 'local', timestamp: new Date().toISOString() });

    // upload
    if (method === 'POST' && path === '/api/upload') {
      var file = body.get('photo');
      if (!file) return json({ error: 'No file uploaded' }, 400);
      var type = body.get('type'), date = body.get('date'), time = body.get('time'),
          ts = body.get('timestamp'), device = body.get('device');
      if (!type || !date || !time || !ts || !device) return json({ error: 'Missing fields' }, 400);
      var name = await saveFile(file);
      var fp = '/uploads/' + name;
      var rec = {
        filename: name, type: type, date: date, time: time, timestamp: ts,
        location: body.get('location') || '', route: body.get('route') || '', device: device,
        filepath: fp, original_filepath: fp, created_at: new Date().toISOString()
      };
      var id = await add('photos', rec);
      return json({ success: true, message: 'Photo uploaded successfully', filepath: fp, id: id });
    }

    // list
    if (method === 'GET' && path === '/api/photos') {
      var rows = await all('photos');
      var d = url.searchParams.get('date'), r = (url.searchParams.get('route') || '').toLowerCase();
      if (d) rows = rows.filter(function (p) { return p.date === d; });
      if (r) rows = rows.filter(function (p) { return (p.route || '').toLowerCase().indexOf(r) >= 0; });
      rows.sort(function (a, b) {
        if (a.date !== b.date) return a.date < b.date ? 1 : -1;
        return mins(b.time) - mins(a.time);
      });
      return json(rows);
    }

    // bulk route
    if (method === 'PATCH' && path === '/api/photos/bulk/route') {
      var b = JSON.parse(await bodyText(body));
      if (!Array.isArray(b.ids) || !b.ids.length) return json({ error: 'ids required' }, 400);
      var n = 0;
      for (var i = 0; i < b.ids.length; i++) {
        var p = await get('photos', b.ids[i]);
        if (p) { p.route = b.route || ''; await put('photos', p); n++; }
      }
      return json({ success: true, updated: n });
    }

    // delete by date
    if (method === 'DELETE' && (m = /^\/api\/photos\/delete\/date\/(.+)$/.exec(path))) {
      var dd = decodeURIComponent(m[1]);
      var list = (await all('photos')).filter(function (p) { return p.date === dd; });
      for (var j = 0; j < list.length; j++) {
        removeFile(list[j].filepath);
        if (list[j].original_filepath !== list[j].filepath) removeFile(list[j].original_filepath);
        await del('photos', list[j].id);
      }
      return json({ success: true, deleted: list.length });
    }

    // delete one
    if (method === 'DELETE' && (m = /^\/api\/photos\/(\d+)$/.exec(path))) {
      var ph = await get('photos', +m[1]);
      if (!ph) return json({ error: 'Photo not found' }, 404);
      removeFile(ph.filepath);
      if (ph.original_filepath !== ph.filepath) removeFile(ph.original_filepath);
      await del('photos', ph.id);
      return json({ success: true, message: 'Photo deleted' });
    }

    // re-stamp
    if (method === 'PUT' && (m = /^\/api\/restamp\/(\d+)$/.exec(path))) {
      var old = await get('photos', +m[1]);
      if (!old) return json({ error: 'Photo not found' }, 404);
      var nf = body.get('photo');
      ['type', 'date', 'time', 'timestamp', 'location', 'device'].forEach(function (k) {
        if (body.get(k) != null) old[k] = body.get(k);
      });
      old.route = body.get('route') || '';
      if (nf) {
        if (old.filepath !== old.original_filepath) removeFile(old.filepath);   // keep the untouched original
        var nn = await saveFile(nf);
        old.filename = nn;
        old.filepath = '/uploads/' + nn;
      }
      await put('photos', old);
      return json({ success: true, id: old.id, filepath: old.filepath, original_filepath: old.original_filepath });
    }

    // routes
    if (path === '/api/routes') {
      if (method === 'GET') {
        var rs = await all('routes');
        rs.sort(function (a, b) { return a.name < b.name ? -1 : 1; });
        return json(rs);
      }
      if (method === 'POST') {
        var nm = (JSON.parse(await bodyText(body)).name || '').trim().toUpperCase();
        if (!nm) return json({ error: 'Route name required' }, 400);
        try {
          var rid = await add('routes', { name: nm, created_at: new Date().toISOString() });
          return json({ success: true, id: rid, name: nm });
        } catch (e) { return json({ error: 'Route already exists' }, 400); }
      }
    }
    if (method === 'DELETE' && (m = /^\/api\/routes\/(\d+)$/.exec(path))) {
      await del('routes', +m[1]);
      return json({ success: true });
    }

    return json({ error: 'Not found: ' + path }, 404);
  }

  async function bodyText(b) {
    if (typeof b === 'string') return b;
    if (b instanceof Blob) return b.text();
    return String(b || '{}');
  }

  window.fetch = function (input, init) {
    try {
      var u = new URL(typeof input === 'string' ? input : input.url, location.href);
      if (u.origin === location.origin && u.pathname.indexOf('/api/') === 0) {
        var method = ((init && init.method) || (typeof input !== 'string' && input.method) || 'GET').toUpperCase();
        return handle(method, u.pathname, u, init && init.body).catch(function (e) {
          console.error('local api error', e);
          return json({ error: String(e && e.message || e) }, 500);
        });
      }
    } catch (e) {}
    return realFetch(input, init);
  };

  // JSON backup of the album details (photos themselves live in the app's storage)
  window.exportDB = async function () {
    var rows = await all('photos');
    var blob = new Blob([JSON.stringify(rows, null, 2)], { type: 'application/json' });
    RCNative.saveBlob(blob, 'RoadCam_DB_' + new Date().toISOString().split('T')[0] + '.json');
  };
})();
