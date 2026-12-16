(function () {
  'use strict';

  var KEY = { ENTER: 13, LEFT: 37, UP: 38, RIGHT: 39, DOWN: 40, ESC: 27, BKSP: 8, PGUP: 33, PGDN: 34,
    BACK: 461, BACK2: 166, RED: 403, PLAY: 415, PAUSE: 19, STOP: 413, RW: 412, FF: 417, YELLOW: 405, SPACE: 32 };

  var DICT = {
    de: {
      settings: 'Einstellungen', search_hint: 'Serie suchen…', series_count: '%1 Serien', season: 'Staffel %1',
      specials: 'Specials', choose_hoster: 'Hoster wählen:', no_hosters: 'Keine Hoster (%1) für diese Episode gefunden.',
      language: 'Sprache', binge: 'Binge-Modus', on: 'An', off: 'Aus', binge_badge: 'BINGE', binge_end: 'Keine weiteren Episoden',
      extracting: 'Stream wird geladen…', error: 'Fehler: %1', dub_de: 'Deutsch', dub_en: 'Englisch',
      play_failed: 'Wiedergabe fehlgeschlagen',
      gate_hint: 'Zurück = Schließen',
      account: 'Konto', not_logged_in: 'Nicht angemeldet', logged_in: 'Angemeldet',
      login_title: 'Anmelden', login_email: 'E-Mail', login_pass: 'Passwort', login_btn: 'Anmelden', login_ok: 'Erfolgreich angemeldet!', login_fail: 'Anmeldung fehlgeschlagen',
      no_results: 'Keine Serien gefunden', server_error: 'Serienliste nicht ladbar – OK zum Wiederholen',
      episode: 'Episode %1',
      tab_all: 'Alle', tab_recent: 'Kürzlich gesehen', tab_fav: 'Favoriten',
      empty_recent: 'Noch nichts gesehen', empty_favs: 'Noch keine Favoriten',
      resume_title: 'Wiedergabe fortsetzen?', resume_at: 'Fortsetzen bei %1', restart: 'Von vorne',
      hint_list: '◄ ► Buchstabe   ▲ ▼ Serie   OK Öffnen   Zurück Beenden',
      hint_series: '◄ ► Staffel   ▲ ▼ Episode   OK Abspielen   OK halten: Gesehen   Rot: Favorit   Zurück',
      hint_hosters: '▲ ▼ Hoster   OK Abspielen   Zurück',
      hint_settings: '▲ ▼ Auswahl   OK / ◄ ► Ändern   Zurück',
      tab_movies: 'Filme', movie_search_hint: 'Film suchen…', movies_count: '%1 Filme',
      no_movies: 'Keine Filme gefunden', movies_error: 'Filmliste nicht ladbar',
      no_movie_hosters: 'Keine Hoster für diesen Film gefunden.'
    },
    en: {
      settings: 'Settings', search_hint: 'Search series…', series_count: '%1 series', season: 'Season %1',
      specials: 'Specials', choose_hoster: 'Choose a hoster:', no_hosters: 'No %1 hosters found for this episode.',
      language: 'Language', binge: 'Binge mode', on: 'On', off: 'Off', binge_badge: 'BINGE', binge_end: 'No more episodes',
      extracting: 'Loading stream…', error: 'Error: %1', dub_de: 'German', dub_en: 'English',
      play_failed: 'Playback failed',
      gate_hint: 'Back = Close',
      account: 'Account', not_logged_in: 'Not logged in', logged_in: 'Logged in',
      login_title: 'Log in', login_email: 'Email', login_pass: 'Password', login_btn: 'Log in', login_ok: 'Login successful!', login_fail: 'Login failed',
      no_results: 'No series found', server_error: 'Could not load series list – press OK to retry',
      episode: 'Episode %1',
      tab_all: 'All', tab_recent: 'Recently watched', tab_fav: 'Favorites',
      empty_recent: 'Nothing watched yet', empty_favs: 'No favorites yet',
      resume_title: 'Resume playback?', resume_at: 'Resume at %1', restart: 'Start over',
      hint_list: '◄ ► Letter   ▲ ▼ Series   OK Open   Back Exit',
      hint_series: '◄ ► Season   ▲ ▼ Episode   OK Play   Hold OK: mark as seen   Red: favorite   Back',
      hint_hosters: '▲ ▼ Hoster   OK Play   Back',
      hint_settings: '▲ ▼ Select   OK / ◄ ► Change   Back',
      tab_movies: 'Movies', movie_search_hint: 'Search movies…', movies_count: '%1 movies',
      no_movies: 'No movies found', movies_error: 'Could not load movie list',
      no_movie_hosters: 'No hosters found for this movie.'
    }
  };

  // ------------------------------------------------------------------ helpers
  var $ = function (id) { return document.getElementById(id); };
  function el(tag, cls, text) {
    var e = document.createElement(tag);
    if (cls) e.className = cls;
    if (text !== undefined) e.textContent = text;
    return e;
  }
  function clamp(v, a, b) { return Math.max(a, Math.min(b, v)); }
  function load(k, d) {
    try { var v = JSON.parse(localStorage.getItem(k)); return v === null || v === undefined ? d : v; } catch (e) { return d; }
  }
  function save(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) { /* storage unavailable */ } }
  function sortKey(title) {
    var s = title.toLowerCase();
    try { s = s.normalize('NFD').replace(/[̀-ͯ]/g, ''); } catch (e) { /* no ICU */ }
    return s;
  }
  function groupOf(key) {
    var c = key.charAt(0);
    return (c >= 'a' && c <= 'z') ? c.toUpperCase() : '#';
  }

  var defaultLang = String(navigator.language || 'de').toLowerCase().indexOf('de') === 0 ? 'de' : 'en';
  var settings = Object.assign({ lang: defaultLang, binge: false }, load('ss.settings', {}));
  var seen = load('ss.seen', {});

  function t(key, a) {
    var s = (DICT[settings.lang] || DICT.de)[key];
    if (s === undefined) s = key;
    return a === undefined ? s : s.replace('%1', a);
  }
  function applyI18n() {
    document.documentElement.lang = settings.lang;
    Array.prototype.forEach.call(document.querySelectorAll('[data-i18n]'), function (n) { n.textContent = t(n.getAttribute('data-i18n')); });
    Array.prototype.forEach.call(document.querySelectorAll('[data-i18n-ph]'), function (n) { n.placeholder = t(n.getAttribute('data-i18n-ph')); });
    $('badge').classList.toggle('hidden', !settings.binge);
    updateModeUI();
    updateHint();
  }
  function updateModeUI() {
    var isMovie = L.mode === 3;
    $('btn-series').classList.toggle('on', !isMovie);
    $('btn-movies').classList.toggle('on', isMovie);
    $('q').placeholder = t(isMovie ? 'movie_search_hint' : 'search_hint');
    ['btn-all', 'btn-recent', 'btn-fav'].forEach(function (id) { $(id).style.display = isMovie ? 'none' : ''; });
    if (isMovie) {
      if (M.all.length) $('count').textContent = t('movies_count', M.all.length);
      else $('count').textContent = '';
    } else {
      if (L.all.length) $('count').textContent = t('series_count', L.all.length);
    }
  }
  function saveSettings() { save('ss.settings', settings); }

  function seenKey(slug, s, e) { return slug + '|' + s + '|' + e; }
  function isSeen(slug, s, e) { return !!seen[seenKey(slug, s, e)]; }
  function setSeen(slug, s, e, on) {
    if (on) seen[seenKey(slug, s, e)] = 1; else delete seen[seenKey(slug, s, e)];
    save('ss.seen', seen);
  }

  // resume positions, recently watched (last 10), favorites - all in localStorage on the device
  var progress = load('ss.progress', {});
  var recent = load('ss.recent', []);
  var favs = load('ss.favs', {});

  function getProgress(slug, s, e) { return progress[seenKey(slug, s, e)] || null; }
  function setProgress(slug, s, e, pos, dur) {
    var k = seenKey(slug, s, e);
    if (pos < 15 || !(dur > 0)) return;
    if (pos > dur * 0.95) delete progress[k]; else progress[k] = [Math.floor(pos), Math.floor(dur)];
    save('ss.progress', progress);
  }
  function clearProgress(slug, s, e) { delete progress[seenKey(slug, s, e)]; save('ss.progress', progress); }
  function addRecent(slug, title) {
    recent = recent.filter(function (r) { return r[0] !== slug; });
    recent.unshift([slug, title]);
    recent = recent.slice(0, 10);
    save('ss.recent', recent);
  }
  function isFav(slug) { return Object.prototype.hasOwnProperty.call(favs, slug); }
  function toggleFav() {
    if (!V.slug) return;
    if (isFav(V.slug)) delete favs[V.slug]; else favs[V.slug] = V.title;
    save('ss.favs', favs);
    setVTitle();
  }
  function setVTitle() { $('v-title').textContent = (isFav(V.slug) ? '\u2605 ' : '') + V.title; }

  function api(path) {
    return fetch(path).then(function (r) {
      return r.json().then(function (j) {
        if (!r.ok) {
          var e = new Error(j.error || ('HTTP ' + r.status));
          e.gate = !!j.gate;
          throw e;
        }
        return j;
      });
    });
  }

  var toastTimer = null;
  function toast(msg, ms) {
    var n = $('toast');
    n.textContent = msg;
    n.classList.remove('hidden');
    clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { n.classList.add('hidden'); }, ms || 3500);
  }
  function busy(on) { $('spinner').classList.toggle('hidden', !on); }
  function fail(err) { busy(false); toast(t('error', err && err.message ? err.message : String(err))); }

  function langId() { return settings.lang === 'de' ? 1 : 2; }
  function dubName() { return t(settings.lang === 'de' ? 'dub_de' : 'dub_en'); }
  function epTitle(ep) {
    var a = settings.lang === 'de' ? ep.de : ep.en;
    var b = settings.lang === 'de' ? ep.en : ep.de;
    return a || b || t('episode', ep.n);
  }
  function epSub(ep) {
    var main = epTitle(ep);
    var other = settings.lang === 'de' ? ep.en : ep.de;
    return other && other !== main ? other : '';
  }

  // ------------------------------------------------------------ screen stack
  var SCREENS = ['list', 'series', 'hosters', 'settings', 'player'];
  var stack = ['list'];
  function cur() { return stack[stack.length - 1]; }
  function go(name) { stack.push(name); showScreen(); }
  function pop() { if (stack.length > 1) stack.pop(); showScreen(); }
  function showScreen() {
    var c = cur();
    SCREENS.forEach(function (s) { $('s-' + s).classList.toggle('hidden', s !== c); });
    document.body.classList.toggle('playing', c === 'player');
    document.body.classList.toggle('sub', c !== 'list');
    updateHint();
    if (c === 'list') { if (L.mode !== 0 && !$('q').value) listFilter(''); else listRender(); }
  }
  function updateHint() {
    var s = cur();
    if (s === 'player') s = 'list';
    $('hint').textContent = t('hint_' + s);
  }

  // --------------------------------------------------------------------- list
  var L = { all: [], view: [], groups: [], sel: 0, top: 0, rowH: 64, n: 12, rows: [], zone: 'list', topSel: 0, mode: 0 };
  var TOP_SERIES = ['q', 'btn-all', 'btn-recent', 'btn-fav', 'btn-settings'];
  var TOP_MOVIES = ['q', 'btn-settings'];
  var BRAND = ['btn-series', 'btn-movies'];
  function TOP() { return L.mode === 3 ? TOP_MOVIES : TOP_SERIES; }
  var pendingResume = null;

  function initList() {
    var rem = parseFloat(getComputedStyle(document.documentElement).fontSize) || 16;
    L.rowH = Math.round(rem * 4.2);
    L.n = Math.max(5, Math.floor($('list').clientHeight / L.rowH));
    var box = $('list');
    box.innerHTML = '';
    L.rows = [];
    for (var i = 0; i < L.n; i++) {
      var r = el('div', 'row');
      r.style.top = (i * L.rowH) + 'px';
      r.style.height = L.rowH + 'px';
      r.setAttribute('data-i', i);
      box.appendChild(r);
      L.rows.push(r);
    }
  }

  function computeGroups() {
    L.groups = [];
    var last = null;
    for (var i = 0; i < L.view.length; i++) {
      var g = L.view[i][3];
      if (g !== last) { L.groups.push({ g: g, idx: i }); last = g; }
    }
  }
  function groupAt(idx) {
    var gi = 0;
    for (var i = 0; i < L.groups.length; i++) { if (L.groups[i].idx <= idx) gi = i; else break; }
    return gi;
  }

  function listFilter(q) {
    q = (q || '').toLowerCase().trim();
    if (L.mode === 3) {
      if (q) L.view = M.all.filter(function (it) { return it[2].indexOf(q) >= 0 || it[1].toLowerCase().indexOf(q) >= 0; });
      else L.view = M.all;
      L.sel = 0; L.top = 0;
      computeGroups();
      $('list-empty').classList.toggle('hidden', L.view.length > 0 || !M.loaded);
      $('list-empty').textContent = t('no_movies');
      listRender();
      return;
    }
    if (q) L.view = L.all.filter(function (it) { return it[2].indexOf(q) >= 0 || it[1].toLowerCase().indexOf(q) >= 0; });
    else if (L.mode === 0) L.view = L.all;
    else {
      var by = {};
      L.all.forEach(function (it) { by[it[0]] = it; });
      var icon = L.mode === 1 ? '\u23F1' : '\u2605';
      var src = L.mode === 1 ? recent.filter(function (r) { return r[0].indexOf('fp:') !== 0; }) : Object.keys(favs).filter(function (k) { return k.indexOf('fp:') !== 0; }).map(function (k) { return [k, favs[k]]; })
        .sort(function (a, b) { return a[1].toLowerCase() < b[1].toLowerCase() ? -1 : 1; });
      L.view = src.map(function (r) {
        var it = by[r[0]];
        return [r[0], it ? it[1] : r[1], it ? it[2] : r[1].toLowerCase(), icon];
      });
    }
    L.sel = 0;
    L.top = 0;
    computeGroups();
    var showEmpty = L.view.length === 0 && (L.all.length > 0 || (L.mode !== 0 && !q));
    $('list-empty').classList.toggle('hidden', !showEmpty);
    $('list-empty').textContent = t(q || L.mode === 0 ? 'no_results' : L.mode === 1 ? 'empty_recent' : 'empty_favs');
    listRender();
  }

  function listRender() {
    for (var i = 0; i < L.rows.length; i++) {
      var idx = L.top + i;
      var r = L.rows[i];
      if (idx < L.view.length) {
        r.style.display = '';
        r.textContent = L.view[idx][1];
        r.className = 'row' + (idx === L.sel ? (L.zone === 'list' ? ' sel' : ' sel dim') : '');
      } else {
        r.style.display = 'none';
      }
    }
    $('big-letter').textContent = L.view.length ? L.view[L.sel][3] : '–';
    $('pos').textContent = L.view.length ? (L.sel + 1) + ' / ' + L.view.length : '';
    TOP().forEach(function (id, i) { $(id).classList.toggle('sel', L.zone === 'top' && L.topSel === i); });
    BRAND.forEach(function (id, i) { $(id).classList.toggle('sel', L.zone === 'brand' && L.topSel === i); });
    ['btn-all', 'btn-recent', 'btn-fav'].forEach(function (id, i) { $(id).classList.toggle('on', L.mode === i && L.mode !== 3); });
  }

  function listSet(idx, align) {
    if (!L.view.length) return;
    L.sel = clamp(idx, 0, L.view.length - 1);
    if (align) L.top = clamp(L.sel, 0, Math.max(0, L.view.length - L.n));
    else if (L.sel < L.top) L.top = L.sel;
    else if (L.sel >= L.top + L.n) L.top = L.sel - L.n + 1;
    listRender();
    if (L.mode === 3 && L.sel >= L.view.length - L.n * 2) loadMoreMovies();
  }

  function listKey(e) {
    var c = e.keyCode;
    if (L.zone === 'brand') {
      if (c === KEY.LEFT) L.topSel = Math.max(0, L.topSel - 1);
      else if (c === KEY.RIGHT) {
        if (L.topSel < BRAND.length - 1) L.topSel++;
        else { L.zone = 'top'; L.topSel = 0; }
      }
      else if (c === KEY.DOWN) L.zone = 'list';
      else if (c === KEY.ENTER) {
        setMode(L.topSel === 0 ? 0 : 3);
      } else return false;
      listRender();
      return true;
    }
    if (L.zone === 'top') {
      if (c === KEY.LEFT) {
        if (L.topSel > 0) L.topSel--;
        else { L.zone = 'brand'; L.topSel = BRAND.length - 1; }
      }
      else if (c === KEY.RIGHT) L.topSel = Math.min(TOP().length - 1, L.topSel + 1);
      else if (c === KEY.DOWN) L.zone = 'list';
      else if (c === KEY.ENTER) {
        var tid = TOP()[L.topSel];
        if (tid === 'q') { $('q').focus(); }
        else if (tid === 'btn-settings') { openSettings(); }
        else if (tid === 'btn-all') setMode(0);
        else if (tid === 'btn-recent') setMode(1);
        else if (tid === 'btn-fav') setMode(2);
      } else return false;
      listRender();
      return true;
    }
    if (!L.all.length && L.mode === 0 && c === KEY.ENTER) { loadSeriesList(); return true; }
    if (c === KEY.DOWN) listSet(L.sel + 1);
    else if (c === KEY.UP) { if (L.sel === 0) { L.zone = 'top'; listRender(); } else listSet(L.sel - 1); }
    else if (c === KEY.PGDN) listSet(L.sel + L.n - 1, true);
    else if (c === KEY.PGUP) listSet(L.sel - L.n + 1, true);
    else if (c === KEY.RIGHT) {
      var gi = groupAt(L.sel);
      if (gi + 1 < L.groups.length) listSet(L.groups[gi + 1].idx, true);
    } else if (c === KEY.LEFT) {
      var g = groupAt(L.sel);
      if (L.groups.length) {
        if (L.sel > L.groups[g].idx) listSet(L.groups[g].idx, true);
        else if (g > 0) listSet(L.groups[g - 1].idx, true);
      }
    } else if (c === KEY.ENTER) { listOpenSelected(); }
    else return false;
    return true;
  }

  function setMode(m) {
    L.mode = m;
    $('q').value = '';
    if (L.zone === 'top') L.topSel = clamp(L.topSel, 0, TOP().length - 1);
    updateModeUI();
    if (m === 3 && !M.loaded) loadMovies();
    else listFilter('');
  }

  function listOpenSelected() {
    var it = L.view[L.sel];
    if (!it) return;
    if (L.mode === 3 || it[0].indexOf('fp:') === 0) openMovie(it[0]);
    else openSeries(it[0], it[1]);
  }

  function loadSeriesList() {
    busy(true);
    $('list-empty').classList.add('hidden');
    api('/api/series').then(function (d) {
      L.all = d.items;
      busy(false);
      $('count').textContent = t('series_count', L.all.length);
      listFilter($('q').value);
      if (pendingResume) {
        var r = pendingResume;
        pendingResume = null;
        openSeries(r.slug, r.title, { season: r.season, ep: r.ep });
      }
    }).catch(function (err) {
      busy(false);
      var n = $('list-empty');
      n.textContent = t('server_error') + ' (' + err.message + ')';
      n.classList.remove('hidden');
    });
  }

  // ------------------------------------------------------------------- movies
  var M = { all: [], loaded: false, page: 0, loading: false, done: false };
  var movieSearchTimer = null;

  function loadMovies() {
    if (M.loading || M.done) return;
    M.loading = true;
    if (!M.all.length) busy(true);
    var page = M.page + 1;
    api('/api/fp/movies?page=' + page).then(function (movies) {
      M.loading = false;
      busy(false);
      M.page = page;
      if (!movies.length) { M.done = true; M.loaded = true; }
      else {
        movies.forEach(function (m) {
          var label = m.title + (m.year ? ' (' + m.year + ')' : '');
          var key = sortKey(m.title);
          M.all.push(['fp:' + m.slug, label, key, groupOf(key)]);
        });
        M.loaded = true;
      }
      $('count').textContent = t('movies_count', M.all.length);
      if (L.mode === 3) listFilter($('q').value);
      if (!M.done && M.page < 5) loadMovies();
    }).catch(function (err) {
      M.loading = false;
      busy(false);
      if (!M.all.length) {
        $('list-empty').textContent = t('movies_error') + ' (' + err.message + ')';
        $('list-empty').classList.remove('hidden');
      }
    });
  }

  function loadMoreMovies() {
    if (M.done || M.loading || L.mode !== 3 || $('q').value.trim()) return;
    loadMovies();
  }

  function movieSearchApi(q) {
    clearTimeout(movieSearchTimer);
    q = (q || '').trim();
    if (!q) { listFilter(''); return; }
    movieSearchTimer = setTimeout(function () {
      api('/api/fp/search?q=' + encodeURIComponent(q)).then(function (movies) {
        if (L.mode !== 3 || $('q').value.trim() !== q) return;
        L.view = movies.map(function (m) {
          var label = m.title + (m.year ? ' (' + m.year + ')' : '');
          var key = sortKey(m.title);
          return ['fp:' + m.slug, label, key, groupOf(key)];
        });
        L.sel = 0; L.top = 0;
        computeGroups();
        $('list-empty').classList.toggle('hidden', L.view.length > 0);
        $('list-empty').textContent = t('no_movies');
        listRender();
      }).catch(function () {});
    }, 400);
  }

  function openMovie(fpSlug) {
    var slug = fpSlug.replace(/^fp:/, '');
    busy(true);
    api('/api/fp/movie?slug=' + encodeURIComponent(slug)).then(function (info) {
      busy(false);
      if (!info.hosters || !info.hosters.length) { toast(t('no_movie_hosters')); return; }
      var label = info.title + (info.year ? ' (' + info.year + ')' : '');
      H.fpMode = true;
      H.fpSlug = slug;
      H.fpTitle = label;
      H.items = info.hosters.map(function (h) { return { provider: h.provider, fpUrl: h.url }; });
      H.sel = 0;
      H.resumeAt = 0;
      var pr = getProgress('fp:' + slug, 0, 0);
      var show = function () {
        $('h-title').textContent = H.fpTitle;
        $('h-empty').classList.add('hidden');
        renderHosters();
        go('hosters');
      };
      if (pr) {
        askResume(pr[0], function (at) {
          if (at === 0) clearProgress('fp:' + slug, 0, 0);
          H.resumeAt = at;
          show();
        });
      } else show();
    }).catch(fail);
  }

  function beginMoviePlay(hosters, startIdx, resumeAt) {
    P.tok++;
    P.resume = resumeAt || 0;
    P.lastSave = 0;
    P.ctx = { slug: 'fp:' + H.fpSlug, season: 0, n: 0, movie: true };
    P.hosters = hosters;
    P.marked = false;
    P.active = true;
    P.started = false;
    $('osd-title').textContent = H.fpTitle;
    $('osd').classList.add('hidden');
    if (cur() !== 'player') go('player');
    tryHoster(startIdx, P.tok);
  }

  // ------------------------------------------------------------------- series
  var V = { slug: '', title: '', seasons: [], season: null, eps: [], zone: 'eps', tabSel: 0, epSel: 0, tok: 0 };

  function openSeries(slug, title, opts) {
    V.slug = slug; V.title = title; V.seasons = []; V.season = null; V.eps = []; V.zone = 'eps'; V.epSel = 0; V.tabSel = 0;
    var tok = ++V.tok;
    setVTitle();
    $('v-desc').textContent = '';
    $('v-tabs').innerHTML = '';
    $('v-eps').innerHTML = '';
    go('series');
    busy(true);
    api('/api/serie?slug=' + encodeURIComponent(slug)).then(function (info) {
      if (tok !== V.tok) return null;
      V.seasons = info.seasons;
      if (info.title) { V.title = info.title; setVTitle(); }
      $('v-desc').textContent = info.description || '';
      renderTabs();
      var first = opts && V.seasons.indexOf(opts.season) >= 0 ? opts.season : V.seasons[0];
      return selectSeason(first, tok);
    }).then(function () {
      busy(false);
      if (opts && opts.ep && tok === V.tok) {
        for (var i = 0; i < V.eps.length; i++) {
          if (V.eps[i].n === opts.ep) { V.epSel = i; renderEps(); startEpisode(i, (getProgress(V.slug, V.season, opts.ep) || [0])[0]); break; }
        }
      }
    }).catch(fail);
  }

  function seasonLabel(s) { return s === 0 ? t('specials') : t('season', s); }

  function renderTabs() {
    var box = $('v-tabs');
    box.innerHTML = '';
    V.seasons.forEach(function (s, i) {
      var b = el('div', 'tab' + (s === V.season ? ' active' : '') + (V.zone === 'tabs' && i === V.tabSel ? ' sel' : ''), seasonLabel(s));
      b.setAttribute('data-i', i);
      box.appendChild(b);
    });
    var active = box.children[V.tabSel];
    if (active) {
      var left = active.offsetLeft - box.offsetLeft;
      box.scrollLeft = Math.max(0, left - box.clientWidth / 2 + active.offsetWidth / 2);
    }
  }

  function firstUnseen() {
    for (var i = 0; i < V.eps.length; i++) if (!isSeen(V.slug, V.season, V.eps[i].n)) return i;
    return 0;
  }

  function selectSeason(s, tok) {
    V.season = s;
    V.tabSel = Math.max(0, V.seasons.indexOf(s));
    renderTabs();
    var myTok = tok || V.tok;
    return api('/api/episodes?slug=' + encodeURIComponent(V.slug) + '&season=' + s).then(function (eps) {
      if (myTok !== V.tok || s !== V.season) return;
      V.eps = eps;
      V.epSel = firstUnseen();
      renderEps();
    });
  }

  function renderEps() {
    var box = $('v-eps');
    box.innerHTML = '';
    V.eps.forEach(function (ep, i) {
      var row = el('div', 'ep' + (isSeen(V.slug, V.season, ep.n) ? ' seen' : '') + (V.zone === 'eps' && i === V.epSel ? ' sel' : ''));
      row.setAttribute('data-i', i);
      row.appendChild(el('div', 'ep-num', 'E' + ep.n));
      var txt = el('div', 'ep-text');
      txt.appendChild(el('div', 'ep-title', epTitle(ep)));
      var pr = isSeen(V.slug, V.season, ep.n) ? null : getProgress(V.slug, V.season, ep.n);
      if (pr) txt.appendChild(el('div', 'ep-resume', '\u25B6 ' + fmt(pr[0]) + ' / ' + fmt(pr[1])));
      var sub = epSub(ep);
      if (sub) txt.appendChild(el('div', 'ep-sub', sub));
      row.appendChild(txt);
      var chk = el('div', 'chk', isSeen(V.slug, V.season, ep.n) ? '✓' : '');
      chk.setAttribute('data-chk', i);
      row.appendChild(chk);
      box.appendChild(row);
    });
    scrollToSelected();
  }

  function scrollToSelected() {
    var sel = $('v-eps').querySelector('.ep.sel');
    if (sel) sel.scrollIntoView({ block: 'nearest' });
  }

  function moveEpSel(d) {
    var rows = $('v-eps').children;
    if (V.epSel >= 0 && rows[V.epSel]) rows[V.epSel].classList.remove('sel');
    V.epSel = clamp(V.epSel + d, 0, Math.max(0, V.eps.length - 1));
    if (rows[V.epSel]) rows[V.epSel].classList.add('sel');
    scrollToSelected();
  }

  function toggleSeenSelected() {
    var ep = V.eps[V.epSel];
    if (!ep) return;
    setSeen(V.slug, V.season, ep.n, !isSeen(V.slug, V.season, ep.n));
    renderEps();
  }

  function seriesKey(e) {
    var c = e.keyCode;
    if (c === KEY.LEFT || c === KEY.RIGHT) {
      var i = V.seasons.indexOf(V.season) + (c === KEY.RIGHT ? 1 : -1);
      if (i >= 0 && i < V.seasons.length) { busy(true); selectSeason(V.seasons[i]).then(function () { busy(false); }).catch(fail); }
      return true;
    }
    if (V.zone === 'tabs') {
      if (c === KEY.DOWN) { V.zone = 'eps'; renderTabs(); renderEps(); return true; }
      return c === KEY.UP || c === KEY.ENTER;
    }
    if (c === KEY.DOWN) moveEpSel(1);
    else if (c === KEY.UP) {
      if (V.epSel === 0) { V.zone = 'tabs'; renderTabs(); renderEps(); } else moveEpSel(-1);
    } else if (c === KEY.PGDN) moveEpSel(8);
    else if (c === KEY.PGUP) moveEpSel(-8);
    else if (c === KEY.YELLOW) toggleSeenSelected();
    else if (c === KEY.RED) toggleFav();
    else if (c === KEY.ENTER) {
      if (!e.repeat) {
        V.enterArmed = true;
        clearTimeout(V.enterTimer);
        V.enterTimer = setTimeout(function () { V.enterTimer = null; toggleSeenSelected(); }, 650);
      }
    } else return false;
    return true;
  }

  document.addEventListener('keyup', function (e) {
    if (e.keyCode !== KEY.ENTER || cur() !== 'series' || !V.enterArmed) return;
    V.enterArmed = false;
    if (V.enterTimer) { clearTimeout(V.enterTimer); V.enterTimer = null; activateEpisode(); }
  });

  function activateEpisode() {
    var ep = V.eps[V.epSel];
    if (!ep) return;
    var idx = V.epSel;
    var pr = getProgress(V.slug, V.season, ep.n);
    var go2 = function (at) {
      if (settings.binge) { startEpisode(idx, at); } else { openHosters(idx, at); }
    };
    if (!pr) { go2(0); return; }
    askResume(pr[0], function (at) {
      if (at === 0) clearProgress(V.slug, V.season, ep.n);
      go2(at);
    });
  }

  // resume / restart dialog
  var D = { open: false, sel: 0, cb: null, pos: 0 };
  function askResume(pos, cb) {
    D.open = true; D.sel = 0; D.cb = cb; D.pos = pos;
    $('dlg-title').textContent = t('resume_title');
    renderDlg();
    $('dlg').classList.remove('hidden');
  }
  function renderDlg() {
    var box = $('dlg-btns');
    box.innerHTML = '';
    [t('resume_at', fmt(D.pos)), t('restart')].forEach(function (label, i) {
      var b = el('div', 'dbtn' + (i === D.sel ? ' sel' : ''), label);
      b.setAttribute('data-i', i);
      box.appendChild(b);
    });
  }
  function closeDlg(choice) {
    D.open = false;
    $('dlg').classList.add('hidden');
    var cb = D.cb; D.cb = null;
    if (choice !== null && cb) cb(choice === 0 ? D.pos : 0);
  }
  function dlgKey(c) {
    if (c === KEY.LEFT || c === KEY.UP) D.sel = 0;
    else if (c === KEY.RIGHT || c === KEY.DOWN) D.sel = 1;
    else if (c === KEY.ENTER) { closeDlg(D.sel); return; }
    renderDlg();
  }

  // ------------------------------------------------------------------ hosters
  var H = { items: [], sel: 0, epIdx: 0, fpMode: false, fpSlug: '', fpTitle: '' };

  function filterLang(list) { return list.filter(function (h) { return h.langId === langId(); }); }

  function openHosters(epIdx, resumeAt) {
    var ep = V.eps[epIdx];
    H.fpMode = false;
    H.resumeAt = resumeAt || 0;
    H.epIdx = epIdx; H.items = []; H.sel = 0;
    $('h-title').textContent = epTitle(ep);
    $('h-list').innerHTML = '';
    $('h-empty').classList.add('hidden');
    busy(true);
    api('/api/hosters?slug=' + encodeURIComponent(V.slug) + '&season=' + V.season + '&ep=' + ep.n).then(function (list) {
      busy(false);
      H.items = filterLang(list);
      renderHosters();
      go('hosters');
    }).catch(fail);
  }

  function renderHosters() {
    var box = $('h-list');
    box.innerHTML = '';
    H.items.forEach(function (h, i) {
      var row = el('div', 'hrow' + (i === H.sel ? ' sel' : ''));
      row.setAttribute('data-i', i);
      row.appendChild(el('span', '', h.provider));
      if (!H.fpMode) row.appendChild(el('span', 'lang', h.langId === 1 ? t('dub_de') : (h.langId === 2 ? t('dub_en') : h.lang)));
      box.appendChild(row);
    });
    var empty = $('h-empty');
    empty.textContent = H.fpMode ? t('no_movie_hosters') : t('no_hosters', dubName());
    empty.classList.toggle('hidden', H.items.length > 0);
  }

  function hostersKey(e) {
    var c = e.keyCode;
    if (c === KEY.DOWN) H.sel = clamp(H.sel + 1, 0, Math.max(0, H.items.length - 1));
    else if (c === KEY.UP) H.sel = clamp(H.sel - 1, 0, Math.max(0, H.items.length - 1));
    else if (c === KEY.ENTER) {
      if (!H.items.length) return true;
      stack.pop();
      if (H.fpMode) beginMoviePlay(H.items, H.sel, H.resumeAt);
      else beginPlay(H.epIdx, H.items, H.sel, H.resumeAt);
      return true;
    } else return false;
    renderHosters();
    return true;
  }

  // ----------------------------------------------------------------- settings
  var T = { sel: 0, login: false };
  var accountStatus = '';

  function checkAccount() {
    api('/api/status').then(function (s) { accountStatus = s.loggedIn ? t('logged_in') : t('not_logged_in'); }).catch(function () { accountStatus = '?'; });
  }

  function settingRows() {
    return [
      { label: t('language'), value: settings.lang === 'de' ? 'Deutsch' : 'English', toggle: function () { settings.lang = settings.lang === 'de' ? 'en' : 'de'; saveSettings(); applyI18n(); refreshLang(); } },
      { label: t('binge'), value: settings.binge ? t('on') : t('off'), toggle: function () { settings.binge = !settings.binge; saveSettings(); applyI18n(); } },
      { label: t('account'), value: accountStatus || '…', toggle: function () { openLogin(); } }
    ];
  }
  function renderSettings() {
    var box = $('set-list');
    box.innerHTML = '';
    settingRows().forEach(function (r, i) {
      var row = el('div', 'hrow srow' + (i === T.sel ? ' sel' : ''));
      row.setAttribute('data-i', i);
      row.appendChild(el('span', '', r.label));
      row.appendChild(el('span', 'lang', r.value));
      box.appendChild(row);
    });
  }
  function refreshLang() {
    renderSettings();
    if (V.eps.length) { renderTabs(); renderEps(); }
    if (L.all.length) listFilter($('q').value);
  }
  function openSettings() { T.sel = 0; T.login = false; checkAccount(); renderSettings(); go('settings'); }
  function settingsKey(e) {
    if (T.login) return false; // login form: keys belong to the inputs, never to the hidden settings rows
    var c = e.keyCode;
    var rows = settingRows();
    if (c === KEY.DOWN) T.sel = clamp(T.sel + 1, 0, rows.length - 1);
    else if (c === KEY.UP) T.sel = clamp(T.sel - 1, 0, rows.length - 1);
    else if (c === KEY.ENTER || c === KEY.LEFT || c === KEY.RIGHT) rows[T.sel].toggle();
    else return false;
    if (!T.login) renderSettings();
    return true;
  }

  // -------------------------------------------------------------------- login
  var LG = { sel: 0 };

  function openLogin() {
    LG.sel = 0;
    T.login = true;
    var box = $('set-list');
    box.innerHTML = '';
    var title = el('h2', '', t('login_title'));
    title.style.cssText = 'margin:0 0 2rem 0;font-size:2.2rem';
    box.appendChild(title);

    var emailRow = el('div', 'login-row');
    emailRow.appendChild(el('label', '', t('login_email')));
    var emailIn = el('input', 'login-input');
    emailIn.type = 'email'; emailIn.id = 'lg-email'; emailIn.autocomplete = 'off';
    emailRow.appendChild(emailIn);
    box.appendChild(emailRow);

    var passRow = el('div', 'login-row');
    passRow.appendChild(el('label', '', t('login_pass')));
    var passIn = el('input', 'login-input');
    passIn.type = 'password'; passIn.id = 'lg-pass'; passIn.autocomplete = 'off';
    passRow.appendChild(passIn);
    box.appendChild(passRow);

    var btn = el('div', 'hrow srow sel', t('login_btn'));
    btn.id = 'lg-btn';
    btn.style.cssText = 'margin-top:2rem;justify-content:center;cursor:pointer';
    box.appendChild(btn);

    btn.addEventListener('click', doAppLogin);
    emailIn.focus();
  }

  function doAppLogin() {
    var email = $('lg-email').value.trim();
    var pass = $('lg-pass').value;
    if (!email || !pass) return;
    busy(true);
    fetch('/api/login', {
      method: 'POST', headers: { 'Content-Type': 'application/json' },
      body: JSON.stringify({ email: email, password: pass })
    }).then(function (r) { return r.json(); }).then(function (j) {
      busy(false);
      if (j.loggedIn) { toast(t('login_ok')); accountStatus = t('logged_in'); pop(); }
      else { toast(t('login_fail')); }
    }).catch(function (e) { busy(false); toast(t('error', e.message)); });
  }

  // ------------------------------------------------------------------- player
  var P = { tok: 0, ctx: null, hosters: [], cands: [], ci: 0, hi: 0, timer: null, started: false, marked: false, resume: 0, active: false, osdTimer: null };
  var video = $('video');

  /** Playback timings go to the server log (/tmp/serienstream.log on the TV). */
  function diag(msg) {
    var at = video.currentTime ? ' @' + video.currentTime.toFixed(1) + 's' : '';
    fetch('/api/log?m=' + encodeURIComponent(msg + at)).catch(function () { /* logging only */ });
  }

  function showLoading(msg) { $('loading').classList.remove('hidden'); $('loading-text').textContent = msg || ''; }
  function hideLoading() { $('loading').classList.add('hidden'); }

  function fmt(sec) {
    if (!isFinite(sec)) return '0:00';
    sec = Math.floor(sec);
    var h = Math.floor(sec / 3600), m = Math.floor((sec % 3600) / 60), s = sec % 60;
    return (h ? h + ':' + (m < 10 ? '0' : '') : '') + m + ':' + (s < 10 ? '0' : '') + s;
  }

  function showOsd() {
    $('osd').classList.remove('hidden');
    clearTimeout(P.osdTimer);
    P.osdTimer = setTimeout(function () { if (!video.paused) $('osd').classList.add('hidden'); }, 4000);
  }

  function updateOsd() {
    var d = video.duration, c = video.currentTime;
    $('osd-fill').style.width = (isFinite(d) && d > 0 ? (c / d * 100) : 0) + '%';
    $('osd-time').textContent = fmt(c) + ' / ' + fmt(d);
  }

  function beginPlay(epIdx, hosters, startIdx, resumeAt) {
    var ep = V.eps[epIdx];
    P.tok++;
    P.resume = resumeAt || 0;
    P.lastSave = 0;
    P.ctx = { slug: V.slug, season: V.season, epIdx: epIdx, n: ep.n };
    addRecent(V.slug, V.title);
    P.hosters = hosters;
    P.marked = false;
    P.active = true;
    P.started = false;
    $('osd-title').textContent = V.title + ' — S' + V.season + ' E' + ep.n + ' — ' + epTitle(ep);
    $('osd').classList.add('hidden');
    if (cur() !== 'player') go('player');
    tryHoster(startIdx, P.tok);
  }

  function startEpisode(epIdx, resumeAt, pre) {
    var ep = V.eps[epIdx];
    P.tok++;
    var tok = P.tok;
    P.started = false;
    P.resume = resumeAt || 0;
    P.lastSave = 0;
    P.ctx = { slug: V.slug, season: V.season, epIdx: epIdx, n: ep.n };
    addRecent(V.slug, V.title);
    P.active = true;
    $('osd-title').textContent = V.title + ' — S' + V.season + ' E' + ep.n + ' — ' + epTitle(ep);
    $('osd').classList.add('hidden');
    if (cur() !== 'player') go('player');
    showLoading(t('extracting'));
    P.pre = null;
    if (pre) { // binge: resolved while the previous episode was playing
      P.hosters = pre.hosters;
      P.marked = false;
      P.hi = 0;
      if (pre.stream) { P.preUsed = true; useStream(pre.stream, tok); } else tryHoster(0, tok);
      return;
    }
    api('/api/hosters?slug=' + encodeURIComponent(V.slug) + '&season=' + V.season + '&ep=' + ep.n).then(function (list) {
      if (tok !== P.tok) return;
      var hs = filterLang(list);
      if (!hs.length) { toast(t('no_hosters', dubName())); exitPlayer(); return; }
      P.hosters = hs;
      P.marked = false;
      tryHoster(0, tok);
    }).catch(function (err) {
      if (tok !== P.tok) return;
      toast(t('error', err.message));
      exitPlayer();
    });
  }

  function tryHoster(i, tok) {
    if (tok !== P.tok) return;
    if (i >= P.hosters.length) { toast(t('play_failed')); exitPlayer(); return; }
    P.hi = i;
    var h = P.hosters[i];
    showLoading(t('extracting') + ' (' + h.provider + ')');
    var streamUrl = hosterPath(h);
    P.preUsed = false;
    api(streamUrl).then(function (s) {
      if (tok !== P.tok) return;
      useStream(s, tok);
    }).catch(function (err) {
      if (tok !== P.tok) return;
      if (err && err.gate) { showGate(); return; }
      tryHoster(i + 1, tok);
    });
  }

  function useStream(s, tok) {
    var cands = [];
    s.candidates.forEach(function (c) {
      if (c.type === 'hls') { cands.push(c.url); cands.push(c.proxy); } else { cands.push(c.proxy); }
    });
    P.cands = cands;
    P.ci = 0;
    tryCand(tok);
  }

  function hosterPath(h) {
    return h.fpUrl ? '/api/fp/stream?url=' + encodeURIComponent(h.fpUrl) : '/api/stream?play=' + encodeURIComponent(h.play);
  }

  function tryCand(tok) {
    if (tok !== P.tok) return;
    clearTimeout(P.timer);
    if (P.ci >= P.cands.length) {
      // a pre-resolved link may have expired: resolve the same hoster again before moving on
      if (P.preUsed) tryHoster(P.hi, tok); else tryHoster(P.hi + 1, tok);
      return;
    }
    P.started = false;
    P.loadAt = Date.now();
    P.stallAt = 0;
    P.tickAt = 0;
    diag('load candidate ' + (P.ci + 1) + '/' + P.cands.length + (P.cands[P.ci].indexOf('/p?u=') >= 0 ? ' proxy' : ' direct') + (P.preUsed ? ' preloaded' : ''));
    video.src = P.cands[P.ci];
    video.load();
    var p = video.play();
    if (p && p.catch) p.catch(function () { /* autoplay or abort, handled by events */ });
    P.timer = setTimeout(function () { if (!P.started) { diag('candidate timed out'); P.ci++; tryCand(tok); } }, 25000);
  }

  video.addEventListener('playing', function () {
    if (!P.active) return;
    if (!P.started) diag('playing, ' + (Date.now() - P.loadAt) + 'ms after load');
    else if (P.stallAt) diag('resumed after ' + (Date.now() - P.stallAt) + 'ms');
    P.stallAt = 0;
    P.started = true;
    P.resume = 0;
    clearTimeout(P.timer);
    hideLoading();
    showOsd();
  });
  video.addEventListener('loadedmetadata', function () {
    if (P.resume > 0) video.currentTime = P.resume; // kept until 'playing' so a failover candidate seeks too
  });
  video.addEventListener('waiting', function () {
    if (!P.active || !P.started) return;
    P.stallAt = Date.now();
    diag('buffering');
    showLoading('');
  });
  video.addEventListener('canplay', function () { if (P.active && P.started) hideLoading(); });
  function saveProgressNow() {
    var c = P.ctx;
    if (!c || !P.active || !P.started || P.resume > 0) return;
    setProgress(c.slug, c.season, c.n, video.currentTime, video.duration);
  }
  document.addEventListener('visibilitychange', function () { if (document.hidden) saveProgressNow(); });
  window.addEventListener('pagehide', saveProgressNow);

  video.addEventListener('timeupdate', function () {
    if (!P.active) return;
    updateOsd();
    // a gap without a 'waiting' event is a stall the player did not report
    var now = Date.now();
    if (P.started && P.tickAt && now - P.tickAt > 1500 && !video.seeking) diag('no timeupdate for ' + (now - P.tickAt) + 'ms');
    P.tickAt = video.paused ? 0 : now;
    if (Date.now() - (P.lastSave || 0) > 5000) { P.lastSave = Date.now(); saveProgressNow(); }
    if (!P.marked && video.duration > 60 && video.currentTime / video.duration >= 0.8) {
      P.marked = true;
      markWatched();
      if (settings.binge) preloadNext();
    }
  });
  video.addEventListener('pause', function () { P.tickAt = 0; });
  video.addEventListener('error', function () {
    if (!P.active || !video.getAttribute('src')) return;
    diag('video error ' + (video.error ? video.error.code : '?'));
    clearTimeout(P.timer);
    if (P.started) P.resume = video.currentTime;
    P.ci++;
    tryCand(P.tok);
  });
  video.addEventListener('ended', function () {
    if (!P.active) return;
    diag('ended, next stream ' + (P.pre && P.pre.stream ? 'preloaded' : 'not preloaded'));
    if (P.ctx) clearProgress(P.ctx.slug, P.ctx.season, P.ctx.n);
    markWatched();
    if (P.ctx && P.ctx.movie) exitPlayer();
    else if (settings.binge) playNext();
    else exitPlayer();
  });

  function markWatched() {
    var c = P.ctx;
    if (!c) return;
    if (c.movie) { setSeen(c.slug, 0, 0, true); return; }
    var ep = (c.season === V.season) ? V.eps[c.epIdx] : null;
    if (ep) setSeen(c.slug, c.season, ep.n, true);
  }

  /** Where binge goes after ctx: {season, epIdx, eps (null = V.eps)} or null at the end of the series. */
  function nextOf(c) {
    if (c.season === V.season && c.epIdx + 1 < V.eps.length) return Promise.resolve({ season: c.season, epIdx: c.epIdx + 1, eps: null });
    var si = V.seasons.indexOf(c.season);
    if (si < 0 || si + 1 >= V.seasons.length) return Promise.resolve(null);
    var ns = V.seasons[si + 1];
    return api('/api/episodes?slug=' + encodeURIComponent(c.slug) + '&season=' + ns).then(function (eps) {
      return eps.length ? { season: ns, epIdx: 0, eps: eps } : null;
    });
  }

  // pause between the two preload requests, so the TV does not get all the work at once
  var PRELOAD_GAP_MS = 5000;

  /** Binge, at 80%: resolve the next episode's hosters and stream so it starts right away. */
  function preloadNext() {
    var c = P.ctx, tok = P.tok;
    if (!c || c.movie) return;
    diag('preload start');
    nextOf(c).then(function (nx) {
      if (!nx || tok !== P.tok) return;
      var ep = (nx.eps || V.eps)[nx.epIdx];
      return api('/api/hosters?slug=' + encodeURIComponent(c.slug) + '&season=' + nx.season + '&ep=' + ep.n).then(function (list) {
        var hs = filterLang(list);
        if (!hs.length || tok !== P.tok) return;
        var pre = { from: c, next: nx, hosters: hs, stream: null };
        P.pre = pre;
        diag('preload hosters ready');
        setTimeout(function () {
          if (tok !== P.tok) return;
          api(hosterPath(hs[0])).then(function (st) { pre.stream = st; diag('preload stream ready'); })
            .catch(function (err) { diag('preload stream failed: ' + err.message); });
        }, PRELOAD_GAP_MS);
      });
    }).catch(function (err) { diag('preload failed: ' + err.message); }); // playNext falls back to the normal path
  }

  function playNext() {
    var c = P.ctx;
    var pre = P.pre;
    P.pre = null;
    if (pre && pre.from === c) {
      var nx = pre.next;
      if (nx.eps) {
        V.season = nx.season; V.tabSel = V.seasons.indexOf(nx.season); V.eps = nx.eps;
        renderTabs();
      }
      V.epSel = nx.epIdx;
      startEpisode(nx.epIdx, 0, pre);
      return;
    }
    var next = c.epIdx + 1;
    if (c.season === V.season && next < V.eps.length) { V.epSel = next; startEpisode(next); return; }
    var si = V.seasons.indexOf(c.season);
    if (si >= 0 && si + 1 < V.seasons.length) {
      var ns = V.seasons[si + 1];
      var tok = ++P.tok;
      showLoading(t('extracting'));
      api('/api/episodes?slug=' + encodeURIComponent(V.slug) + '&season=' + ns).then(function (eps) {
        if (tok !== P.tok) return;
        if (!eps.length) { toast(t('binge_end')); exitPlayer(); return; }
        V.season = ns; V.tabSel = si + 1; V.eps = eps; V.epSel = 0;
        renderTabs();
        startEpisode(0);
      }).catch(function (err) { toast(t('error', err.message)); exitPlayer(); });
      return;
    }
    toast(t('binge_end'));
    exitPlayer();
  }

  function exitPlayer() {
    saveProgressNow();
    P.resume = 0;
    P.tok++;
    P.active = false;
    if (P.gate) closeGate();
    clearTimeout(P.timer);
    clearTimeout(P.osdTimer);
    try { video.pause(); } catch (e) { /* ignore */ }
    video.removeAttribute('src');
    video.load();
    hideLoading();
    if (cur() === 'player') pop();
    if (V.eps.length) { renderTabs(); renderEps(); }
  }

  function seekBy(sec) {
    if (!isFinite(video.duration)) return;
    video.currentTime = clamp(video.currentTime + sec, 0, video.duration);
    showOsd();
    updateOsd();
  }

  function togglePause() {
    if (video.paused) video.play(); else video.pause();
    showOsd();
  }

  function playerKey(e) {
    if (P.gate) return false;
    var c = e.keyCode;
    if (c === KEY.ENTER || c === KEY.PLAY || c === KEY.PAUSE || c === KEY.SPACE) togglePause();
    else if (c === KEY.LEFT) seekBy(-10);
    else if (c === KEY.RIGHT) seekBy(10);
    else if (c === KEY.RW) seekBy(-30);
    else if (c === KEY.FF) seekBy(30);
    else if (c === KEY.UP || c === KEY.DOWN) showOsd();
    else if (c === KEY.STOP) exitPlayer();
    else return false;
    return true;
  }

  // ------------------------------------------------------------- global input
  function isBack(c) { return c === KEY.BACK || c === KEY.ESC || c === KEY.BACK2; }

  function goBack() {
    var s = cur();
    if (D.open) { closeDlg(null); return true; }
    if (s === 'player' && P.gate) { closeGate(); exitPlayer(); return true; }
    if (s === 'player') { exitPlayer(); return true; }
    if (s === 'list') {
      if ($('q').value) { $('q').value = ''; L.zone = 'list'; if (L.mode === 3) movieSearchApi(''); else listFilter(''); return true; }
      if (L.zone === 'top' || L.zone === 'brand') { L.zone = 'list'; listRender(); return true; }
      if (L.mode !== 0) { setMode(0); return true; }
      return false; // main menu: let the system show its exit dialog
    }
    pop();
    return true;
  }

  var backHandled = false, lastBackAt = 0;
  function backDone(e) { backHandled = true; lastBackAt = Date.now(); e.preventDefault(); e.stopPropagation(); }
  // webOS can act on the Back key at keyup / via history, so swallow those too while we handled it
  window.addEventListener('keyup', function (e) {
    if (isBack(e.keyCode) && backHandled) { e.preventDefault(); e.stopPropagation(); backHandled = false; }
  }, true);
  try {
    history.pushState({ a: 1 }, '');
    window.addEventListener('popstate', function () {
      // history-based Back: if the keydown path already handled this press, just restore the entry
      if (Date.now() - lastBackAt < 600) { history.pushState({ a: 1 }, ''); return; }
      if (goBack()) history.pushState({ a: 1 }, '');
    });
  } catch (err) { /* ignore */ }

  document.addEventListener('keydown', function (e) {
    var c = e.keyCode;
    var q = $('q');

    if (D.open) {
      e.preventDefault(); e.stopPropagation();
      if (isBack(c)) { closeDlg(null); lastBackAt = Date.now(); backHandled = true; } else dlgKey(c);
      return;
    }

    if (document.activeElement === q) {
      if (isBack(c)) { q.blur(); L.zone = 'top'; listRender(); backDone(e); return; }
      if (c === KEY.DOWN || c === KEY.ENTER) { q.blur(); L.zone = 'list'; listRender(); e.preventDefault(); return; }
      return;
    }

    if (document.activeElement && document.activeElement.tagName === 'INPUT' && document.activeElement !== q) {
      if (isBack(c)) { document.activeElement.blur(); backDone(e); return; }
      if (c === KEY.ENTER) {
        var next = document.activeElement.parentElement.nextElementSibling;
        if (next) { var ni = next.querySelector('input'); if (ni) { ni.focus(); e.preventDefault(); return; } }
        doAppLogin(); e.preventDefault(); return;
      }
      return;
    }

    var s = cur();
    if (isBack(c) || c === KEY.BKSP) {
      if (goBack()) backDone(e);
      return;
    }

    var handled = false;
    if (s === 'list') handled = listKey(e);
    else if (s === 'series') handled = seriesKey(e);
    else if (s === 'hosters') handled = hostersKey(e);
    else if (s === 'settings') handled = settingsKey(e);
    else if (s === 'player') { showOsd(); handled = playerKey(e); }
    if (handled) e.preventDefault();
  });

  $('q').addEventListener('input', function () {
    if (L.mode === 3) movieSearchApi($('q').value);
    else listFilter($('q').value);
  });
  $('q').addEventListener('focus', function () { L.zone = 'top'; L.topSel = 0; listRender(); });

  // ------------------------------------------------------------ pointer input
  function indexOf(target, cls) {
    var n = target.closest ? target.closest(cls) : null;
    return n ? parseInt(n.getAttribute('data-i'), 10) : -1;
  }

  $('list').addEventListener('click', function (e) {
    var i = indexOf(e.target, '.row');
    if (i < 0) return;
    L.zone = 'list';
    listSet(L.top + i);
    listOpenSelected();
  });
  $('list').addEventListener('wheel', function (e) { e.preventDefault(); listSet(L.sel + (e.deltaY > 0 ? 3 : -3)); });
  $('btn-settings').addEventListener('click', openSettings);
  $('btn-all').addEventListener('click', function () { setMode(0); });
  $('btn-recent').addEventListener('click', function () { setMode(1); });
  $('btn-fav').addEventListener('click', function () { setMode(2); });
  $('btn-series').addEventListener('click', function () { setMode(0); });
  $('btn-movies').addEventListener('click', function () { setMode(3); });
  $('v-title').addEventListener('click', toggleFav);
  $('v-tabs').addEventListener('click', function (e) {
    var i = indexOf(e.target, '.tab');
    if (i < 0) return;
    busy(true);
    selectSeason(V.seasons[i]).then(function () { busy(false); }).catch(fail);
  });
  $('v-eps').addEventListener('click', function (e) {
    var chk = e.target.closest ? e.target.closest('.chk') : null;
    var i = indexOf(e.target, '.ep');
    if (i < 0) return;
    V.zone = 'eps';
    V.epSel = i;
    if (chk) { toggleSeenSelected(); return; }
    renderEps();
    activateEpisode();
  });
  $('h-list').addEventListener('click', function (e) {
    var i = indexOf(e.target, '.hrow');
    if (i < 0) return;
    H.sel = i;
    stack.pop();
    if (H.fpMode) beginMoviePlay(H.items, H.sel, H.resumeAt);
    else beginPlay(H.epIdx, H.items, H.sel, H.resumeAt);
  });
  $('set-list').addEventListener('click', function (e) {
    var i = indexOf(e.target, '.hrow');
    if (T.login || !(i >= 0)) return;
    T.sel = i;
    settingRows()[i].toggle();
    if (!T.login) renderSettings();
  });
  $('dlg-btns').addEventListener('click', function (e) {
    var i = indexOf(e.target, '.dbtn');
    if (i >= 0) closeDlg(i);
  });
  $('s-player').addEventListener('click', function () { if (P.active && P.started) togglePause(); });

  // ------------------------------------------------- captcha gate (iframe)

  function showGate() {
    P.gate = true;
    P.tok++;
    clearTimeout(P.timer);
    hideLoading();
    var c = P.ctx;
    var ep = V.eps[c.epIdx];
    var src = 'https://serienstream.to/serie/' + encodeURIComponent(c.slug) + '/staffel-' + c.season + '/episode-' + ep.n;
    var frame = $('gate-frame');
    frame.src = src;
    $('gate').classList.remove('hidden');
  }

  function closeGate() {
    P.gate = false;
    var frame = $('gate-frame');
    frame.src = 'about:blank';
    $('gate').classList.add('hidden');
  }

  // -------------------------------------------------------------------- start
  applyI18n();
  showScreen();
  initList();
  loadSeriesList();
})();
