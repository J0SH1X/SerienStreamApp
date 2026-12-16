'use strict';
// SerienStream TV server. Zero dependencies, runs on the TV's Node 8.
var http = require('http');
var https = require('https');
var fs = require('fs');
var path = require('path');
var url = require('url');
var dns = require('dns');

var PORT = parseInt(process.env.PORT || '8787', 10);
var HOST = process.env.HOST || '127.0.0.1';
var BASE = 'https://serienstream.to';
var FP_BASE = 'https://filmpalast.to';
var UA = 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36';
var UI_DIR = path.join(__dirname, 'ui');
var DATA_DIR = path.join(__dirname, 'data');
var SERIES_TTL = 24 * 3600 * 1000;
var VOE_PATTERNS = ['@$', '^^', '~@', '%?', '*~', '!!', '#&'];

try { fs.mkdirSync(DATA_DIR); } catch (e) { /* exists or read-only */ }

// ------------------------------------------------------------------- session
var CREDS_FILE = path.join(DATA_DIR, 'creds.json');
var cookies = {};
var loggedIn = false;

function loadCreds() {
  try { return JSON.parse(fs.readFileSync(CREDS_FILE, 'utf8')); } catch (e) { return null; }
}
function saveCreds(email, password) {
  try { fs.writeFileSync(CREDS_FILE, JSON.stringify({ email: email, password: password })); } catch (e) { /* */ }
}

function cookieHeader() {
  var parts = [];
  Object.keys(cookies).forEach(function (k) { parts.push(k + '=' + cookies[k]); });
  return parts.join('; ');
}

function parseCookies(res) {
  var sc = res.headers['set-cookie'];
  if (!sc) return;
  if (!Array.isArray(sc)) sc = [sc];
  sc.forEach(function (s) {
    var m = s.match(/^([^=]+)=([^;]*)/);
    if (m) cookies[m[1].trim()] = m[2].trim();
  });
}

function doLogin(email, password) {
  cookies = {}; // with an old session the site redirects away from the form and the login fails
  return fetchRaw(BASE + '/login', { redirects: 0 }).then(function (r) {
    parseCookies(r);
    var html = r.body.toString('utf8');
    var tm = html.match(/name="csrf-token"\s+content="([^"]*)"/);
    if (!tm) tm = html.match(/name="_token"\s+value="([^"]*)"/);
    var token = tm ? tm[1] : '';
    var body = '_token=' + encodeURIComponent(token) + '&email=' + encodeURIComponent(email) + '&password=' + encodeURIComponent(password);
    return postRaw(BASE + '/login', body);
  }).then(function (r) {
    parseCookies(r);
    if (r.statusCode === 302 && r.headers.location && r.headers.location.indexOf('/account') >= 0) {
      loggedIn = true;
      console.log('logged in as ' + email);
      return true;
    }
    loggedIn = false;
    console.log('login failed (HTTP ' + r.statusCode + (r.headers.location ? ' to ' + r.headers.location : '') + ')');
    return false;
  });
}

function postRaw(target, body) {
  return new Promise(function (resolve, reject) {
    var u = url.parse(target);
    var req = https.request({
      host: u.hostname, port: u.port, path: u.path, method: 'POST', lookup: siteLookup,
      headers: {
        'User-Agent': UA, 'Content-Type': 'application/x-www-form-urlencoded',
        'Content-Length': Buffer.byteLength(body), 'Cookie': cookieHeader(),
        'Referer': BASE + '/login'
      }
    }, function (res) {
      var chunks = [];
      res.on('data', function (c) { chunks.push(c); });
      res.on('end', function () { res.body = Buffer.concat(chunks); resolve(res); });
    });
    req.setTimeout(15000, function () { req.abort(); reject(new Error('login timeout')); });
    req.on('error', reject);
    req.end(body);
  });
}

// ------------------------------------------------------------ DNS over HTTPS
// ISPs hijack the DNS answers for the sites we scrape (e.g. the German CUII block), so those names
// are resolved over HTTPS. Other names, and everything if no resolver answers, use the system's DNS.

var DOH_HOSTS = /(^|\.)(serienstream|filmpalast)\.to$/i;
var DOH_URLS = ['https://1.1.1.1/dns-query', 'https://1.0.0.1/dns-query', 'https://8.8.8.8/resolve', 'https://8.8.4.4/resolve'];
var DOH_TTL = 5 * 60 * 1000;
var dohCache = {};
var dohPending = {};

function dohQuery(endpoint, host) {
  return new Promise(function (resolve, reject) {
    var u = url.parse(endpoint + '?type=A&name=' + encodeURIComponent(host));
    var timer;
    function fail(e) { clearTimeout(timer); reject(e); }
    var req = https.get({ host: u.hostname, path: u.path, headers: { Accept: 'application/dns-json' } }, function (res) {
      var chunks = [];
      res.on('data', function (c) { chunks.push(c); });
      res.on('error', fail);
      res.on('end', function () {
        clearTimeout(timer);
        try {
          if (res.statusCode !== 200) throw new Error('HTTP ' + res.statusCode);
          var ips = (JSON.parse(Buffer.concat(chunks).toString('utf8')).Answer || [])
            .filter(function (a) { return a.type === 1; }).map(function (a) { return a.data; });
          if (!ips.length) throw new Error('no A records');
          resolve(ips);
        } catch (e) { reject(e); }
      });
    });
    timer = setTimeout(function () { req.abort(); reject(new Error('timeout')); }, 4000);
    req.on('error', fail);
  });
}

function dohResolve(host) {
  var hit = dohCache[host];
  if (hit && Date.now() - hit.at < DOH_TTL) return Promise.resolve(hit.ips);
  if (dohPending[host]) return dohPending[host];
  var i = 0;
  function next(err) {
    if (i >= DOH_URLS.length) {
      if (hit) return hit.ips;
      throw err;
    }
    return dohQuery(DOH_URLS[i++], host).then(function (ips) {
      dohCache[host] = { ips: ips, at: Date.now() };
      return ips;
    }, next);
  }
  var p = Promise.resolve().then(next);
  dohPending[host] = p;
  function done() { delete dohPending[host]; }
  p.then(done, done);
  return p;
}

/** Drop-in for dns.lookup, for the `lookup` option of http(s).request. */
function siteLookup(host, opts, cb) {
  if (typeof opts === 'function') { cb = opts; opts = {}; }
  if (!DOH_HOSTS.test(host) || opts.family === 6) return dns.lookup(host, opts, cb);
  dohResolve(host).then(function (ips) {
    process.nextTick(function () {
      if (opts.all) cb(null, ips.map(function (ip) { return { address: ip, family: 4 }; }));
      else cb(null, ips[0], 4);
    });
  }, function (err) {
    console.log('DoH failed for ' + host + ' (' + err.message + '), using system DNS');
    dns.lookup(host, opts, cb);
  });
}

// ---------------------------------------------------------------- http client

function isSiteHost(h) {
  h = String(h || '').toLowerCase();
  return h === 'serienstream.to' || /\.serienstream\.to$/.test(h);
}

function fetchRaw(target, opts) {
  opts = opts || {};
  var left = opts.redirects === undefined ? 5 : opts.redirects;
  return new Promise(function (resolve, reject) {
    var u = url.parse(target);
    var lib = u.protocol === 'http:' ? http : https;
    var headers = Object.assign({ 'User-Agent': UA, 'Accept': '*/*', 'Accept-Encoding': 'identity' }, opts.headers || {});
    if (isSiteHost(u.hostname) && cookieHeader()) {
      headers.Cookie = cookieHeader();
    }
    var req = lib.request({ host: u.hostname, port: u.port, path: u.path, method: 'GET', headers: headers, lookup: siteLookup }, function (res) {
      var st = res.statusCode;
      if (isSiteHost(u.hostname)) parseCookies(res);
      if (st >= 300 && st < 400 && res.headers.location && left > 0) {
        res.resume();
        var next = url.resolve(target, res.headers.location);
        resolve(fetchRaw(next, Object.assign({}, opts, { redirects: left - 1 })));
        return;
      }
      var chunks = [];
      res.on('data', function (c) { chunks.push(c); });
      res.on('end', function () { resolve({ status: st, headers: res.headers, body: Buffer.concat(chunks), url: target }); });
      res.on('error', reject);
    });
    req.setTimeout(opts.timeout || 25000, function () { req.abort(); reject(new Error('timeout: ' + target)); });
    req.on('error', reject);
    req.end();
  });
}

function fetchText(target, opts) {
  return fetchRaw(target, opts).then(function (r) {
    if (r.status >= 400) throw new Error('HTTP ' + r.status + ' for ' + target);
    return r.body.toString('utf8');
  });
}

// -------------------------------------------------------------------- helpers

function decodeEntities(s) {
  return String(s)
    .replace(/&#x([0-9a-f]+);/gi, function (m, h) { return String.fromCharCode(parseInt(h, 16)); })
    .replace(/&#(\d+);/g, function (m, d) { return String.fromCharCode(parseInt(d, 10)); })
    .replace(/&nbsp;/g, ' ').replace(/&quot;/g, '"').replace(/&apos;/g, "'")
    .replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&bull;/g, '•')
    .replace(/&ndash;/g, '–').replace(/&mdash;/g, '—').replace(/&hellip;/g, '…')
    .replace(/&amp;/g, '&');
}

function stripTags(s) {
  return decodeEntities(String(s).replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' ').trim();
}

function sortKey(title) {
  var t = title.toLowerCase();
  try { t = t.normalize('NFD').replace(/[̀-ͯ]/g, ''); } catch (e) { /* no ICU */ }
  return t;
}

function groupOf(key) {
  var c = key.charAt(0);
  return (c >= 'a' && c <= 'z') ? c.toUpperCase() : '#';
}

function b64url(s) {
  return Buffer.from(s, 'utf8').toString('base64').replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
}

function unb64url(s) {
  s = s.replace(/-/g, '+').replace(/_/g, '/');
  while (s.length % 4) s += '=';
  return Buffer.from(s, 'base64').toString('utf8');
}

function parseAttrs(tag) {
  var attrs = {};
  var re = /([\w:-]+)="([^"]*)"/g;
  var m;
  while ((m = re.exec(tag))) attrs[m[1]] = decodeEntities(m[2]);
  return attrs;
}

// ------------------------------------------------------------------ scraping

var seriesCache = null;
var smallCache = {};

function cached(key, ttl, producer) {
  var hit = smallCache[key];
  if (hit && Date.now() - hit.t < ttl) return Promise.resolve(hit.v);
  return producer().then(function (v) { smallCache[key] = { t: Date.now(), v: v }; return v; });
}

function loadSeries() {
  if (seriesCache && Date.now() - seriesCache.t < SERIES_TTL) return Promise.resolve(seriesCache.items);
  var file = path.join(DATA_DIR, 'series.json');
  try {
    var st = fs.statSync(file);
    if (Date.now() - st.mtime.getTime() < SERIES_TTL) {
      var items = JSON.parse(fs.readFileSync(file, 'utf8'));
      if (items.length) { seriesCache = { t: Date.now(), items: items }; return Promise.resolve(items); }
    }
  } catch (e) { /* no cache yet */ }

  return fetchText(BASE + '/serien', { timeout: 60000 }).then(function (html) {
    var re = /<li class="series-item"\s+data-search="([^"]*)"\s*>\s*<a href="\/serie\/([^"]+)"[^>]*>([^<]*)<\/a>/g;
    var out = [];
    var m;
    while ((m = re.exec(html))) {
      var title = decodeEntities(m[3]).trim();
      if (!title) continue;
      var key = sortKey(title);
      out.push([m[2], title, decodeEntities(m[1]).toLowerCase(), groupOf(key), key]);
    }
    if (!out.length) throw new Error('series list empty (site layout changed?)');
    out.sort(function (a, b) {
      if (a[3] !== b[3]) return a[3] < b[3] ? -1 : 1;
      return a[4] < b[4] ? -1 : (a[4] > b[4] ? 1 : 0);
    });
    var items = out.map(function (r) { return [r[0], r[1], r[2], r[3]]; });
    seriesCache = { t: Date.now(), items: items };
    try { fs.writeFileSync(file, JSON.stringify(items)); } catch (e) { /* read-only */ }
    return items;
  }).catch(function (err) {
    try { return JSON.parse(fs.readFileSync(file, 'utf8')); } catch (e) { throw err; }
  });
}

function getSeries(slug) {
  return cached('s:' + slug, 3600 * 1000, function () {
    return fetchText(BASE + '/serie/' + encodeURIComponent(slug)).then(function (html) {
      var h1 = html.match(/<h1[^>]*>([\s\S]*?)<\/h1>/);
      var desc = html.match(/<span class="description-text">([\s\S]*?)<\/span>/);
      var seasons = [];
      var re = /data-season-pill="(\d+)"/g;
      var m;
      while ((m = re.exec(html))) {
        var n = parseInt(m[1], 10);
        if (seasons.indexOf(n) < 0) seasons.push(n);
      }
      if (!seasons.length) seasons.push(1);
      seasons.sort(function (a, b) { return a - b; });
      return { slug: slug, title: h1 ? stripTags(h1[1]) : slug, description: desc ? stripTags(desc[1]) : '', seasons: seasons };
    });
  });
}

function getEpisodes(slug, season) {
  return cached('e:' + slug + ':' + season, 1800 * 1000, function () {
    return fetchText(BASE + '/serie/' + encodeURIComponent(slug) + '/staffel-' + season).then(function (html) {
      var starts = [];
      var re = /<tr[^>]*class="episode-row[^"]*"[^>]*>/g;
      var m;
      while ((m = re.exec(html))) starts.push(m.index);
      var eps = [];
      for (var i = 0; i < starts.length; i++) {
        var chunk = html.slice(starts[i], i + 1 < starts.length ? starts[i + 1] : starts[i] + 6000);
        var n = chunk.match(/episode-number-cell"[^>]*>\s*(\d+)/);
        if (!n) continue;
        var de = chunk.match(/episode-title-ger"[^>]*title="([^"]*)"/);
        var en = chunk.match(/episode-title-eng"[^>]*title="([^"]*)"/);
        eps.push({ n: parseInt(n[1], 10), de: de ? decodeEntities(de[1]).trim() : '', en: en ? decodeEntities(en[1]).trim() : '' });
      }
      if (!eps.length) {
        var seen = {};
        var re2 = new RegExp('/staffel-' + season + '/episode-(\\d+)', 'g');
        while ((m = re2.exec(html))) seen[m[1]] = true;
        Object.keys(seen).map(Number).sort(function (a, b) { return a - b; }).forEach(function (k) { eps.push({ n: k, de: '', en: '' }); });
      }
      return eps;
    });
  });
}

function getHosters(slug, season, ep) {
  return cached('h:' + slug + ':' + season + ':' + ep, 600 * 1000, function () {
  var target = BASE + '/serie/' + encodeURIComponent(slug) + '/staffel-' + season + '/episode-' + ep;
  return fetchText(target).then(function (html) {
    var out = [];
    var re = /<button[^>]*data-link-id="[^"]*"[^>]*>/g;
    var m;
    while ((m = re.exec(html))) {
      var a = parseAttrs(m[0]);
      if (a['data-auto-embed'] !== '1' || !a['data-play-url']) continue;
      out.push({
        provider: a['data-provider-name'] || '?',
        lang: a['data-language-label'] || '',
        langId: parseInt(a['data-language-id'], 10) || 0,
        play: a['data-play-url']
      });
    }
    return out;
  });
  });
}

// --------------------------------------------------------------- filmpalast.to

function fpSearch(term) {
  return fetchText(FP_BASE + '/autocomplete.php?term=' + encodeURIComponent(term)).then(function (body) {
    var data = JSON.parse(body);
    return (data.movies || []).map(function (m) {
      return { slug: m.url.replace(/^\/stream\//, ''), title: m.title, year: m.year || '', genres: m.genres || '' };
    });
  });
}

function fpMovies(page) {
  var target = FP_BASE + '/movies/new' + (page > 1 ? '/page/' + page : '');
  return fetchText(target).then(function (html) {
    var out = [];
    var re = /<article class="liste[^"]*">([\s\S]*?)<\/article>/g;
    var m;
    while ((m = re.exec(html))) {
      var block = m[1];
      var link = block.match(/\/stream\/([^"]+)/);
      var title = block.match(/<a[^>]*title="([^"]*)"/);
      if (!link || !title) continue;
      var slug = link[1];
      var name = decodeEntities(title[1]).trim();
      var year = '';
      var ym = block.match(/class="addmark"[^>]*>(\d{4})/);
      if (ym) year = ym[1];
      out.push({ slug: slug, title: name, year: year });
    }
    return out;
  });
}

function fpMovie(slug) {
  return cached('fp:' + slug, 3600 * 1000, function () {
    return fetchText(FP_BASE + '/stream/' + encodeURIComponent(slug)).then(function (html) {
      var h2 = html.match(/<h2 class="bgDark[^"]*">([\s\S]*?)<\/h2>/);
      var title = h2 ? stripTags(h2[1]) : slug;
      var desc = '';
      var dm = html.match(/<span id="TextFullContent">([\s\S]*?)<\/span>/);
      if (dm) desc = stripTags(dm[1]);
      else { dm = html.match(/<p class="descriptionCut">([\s\S]*?)<\/p>/); if (dm) desc = stripTags(dm[1]); }
      var year = '';
      var ym = html.match(/<span class="addmark">(\d{4})<\/span>/);
      if (ym) year = ym[1];
      var hosters = [];
      var re = /<ul class="currentStreamLinks">([\s\S]*?)<\/ul>/g;
      var m;
      while ((m = re.exec(html))) {
        var block = m[1];
        var nm = block.match(/<p class="hostName">([\s\S]*?)<\/p>/);
        var provider = nm ? stripTags(nm[1]).trim() : 'Unknown';
        var link = block.match(/data-player-url="(https?:\/\/[^"]+)"/);
        if (!link) link = block.match(/<a[^>]*class="[^"]*iconPlay[^"]*"[^>]*href="(https?:\/\/[^"]+)"/);
        if (!link) continue;
        var embedUrl = link[1];
        hosters.push({ provider: provider, url: embedUrl });
      }
      return { slug: slug, title: title, description: desc, year: year, hosters: hosters };
    });
  });
}

function extractFirestream(embedUrl) {
  return fetchRaw(embedUrl, { redirects: 5, headers: { Referer: FP_BASE + '/' } }).then(function (r) {
    var html = r.body.toString('utf8');
    var tb = html.match(/<script id="token-blob" type="text\/plain">([\s\S]*?)<\/script>/);
    if (!tb) throw new Error('Firestream: token-blob not found');
    var blob = tb[1].trim();
    var slug = embedUrl.match(/\/e\/([^?#/]+)/);
    if (!slug) throw new Error('Firestream: slug not found');
    var realUrl = r.url || embedUrl;
    var origin = url.parse(realUrl);
    var resolveUrl = origin.protocol + '//' + origin.host + '/api/videos/' + encodeURIComponent(slug[1]) + '/resolve';
    var body = JSON.stringify({ blob: blob });
    return new Promise(function (resolve, reject) {
      var u = url.parse(resolveUrl);
      var req = https.request({
        host: u.hostname, port: u.port, path: u.path, method: 'POST',
        headers: { 'User-Agent': UA, 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body), 'Referer': realUrl }
      }, function (res) {
        var chunks = [];
        res.on('data', function (c) { chunks.push(c); });
        res.on('end', function () {
          var data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
          var sUrl = data.signedVideoUrl || data.signedVideoMp4Url;
          if (!sUrl) { reject(new Error('Firestream: no signed URL')); return; }
          var type = /\.m3u8/.test(sUrl) ? 'hls' : 'mp4';
          resolve({ title: '', candidates: [{ type: type, url: sUrl }], referer: origin.protocol + '//' + origin.host + '/' });
        });
      });
      req.setTimeout(15000, function () { req.abort(); reject(new Error('Firestream resolve timeout')); });
      req.on('error', reject);
      req.end(body);
    });
  });
}

function extractVidara(embedUrl) {
  var u = url.parse(embedUrl);
  var slug = embedUrl.match(/\/e\/([^?#/]+)/);
  if (!slug) return Promise.reject(new Error('Vidara: slug not found'));
  var body = JSON.stringify({ filecode: slug[1], device: 'desktop', codecs: {} });
  var origin = u.protocol + '//' + u.host;
  return new Promise(function (resolve, reject) {
    var req = https.request({
      host: u.hostname, port: u.port, path: '/api/stream', method: 'POST',
      headers: { 'User-Agent': UA, 'Content-Type': 'application/json', 'Content-Length': Buffer.byteLength(body), 'Referer': embedUrl }
    }, function (res) {
      var chunks = [];
      res.on('data', function (c) { chunks.push(c); });
      res.on('end', function () {
        var data = JSON.parse(Buffer.concat(chunks).toString('utf8'));
        if (!data.streaming_url) { reject(new Error('Vidara: no streaming_url')); return; }
        var type = /\.m3u8/.test(data.streaming_url) ? 'hls' : 'mp4';
        resolve({ title: data.title || '', candidates: [{ type: type, url: data.streaming_url }], referer: origin + '/' });
      });
    });
    req.setTimeout(15000, function () { req.abort(); reject(new Error('Vidara resolve timeout')); });
    req.on('error', reject);
    req.end(body);
  });
}

function resolveFpStream(embedUrl) {
  var host = (url.parse(embedUrl).hostname || '').toLowerCase();
  if (/firestream|frstream/.test(host)) return extractFirestream(embedUrl);
  if (/vidaraa|vidara/.test(host)) return extractVidara(embedUrl);
  return extractVoe(embedUrl, 3, FP_BASE + '/');
}

// ------------------------------------------------------------ stream resolving

function decodeVoe(blob) {
  var t = '';
  for (var i = 0; i < blob.length; i++) {
    var x = blob.charCodeAt(i);
    if (x > 64 && x < 91) x = (x - 52) % 26 + 65;
    else if (x > 96 && x < 123) x = (x - 84) % 26 + 97;
    t += String.fromCharCode(x);
  }
  VOE_PATTERNS.forEach(function (p) { t = t.split(p).join(''); });
  var s1 = Buffer.from(t, 'base64').toString('utf8');
  var s2 = '';
  for (var j = 0; j < s1.length; j++) s2 += String.fromCharCode(s1.charCodeAt(j) - 3);
  s2 = s2.split('').reverse().join('');
  return JSON.parse(Buffer.from(s2, 'base64').toString('utf8'));
}

function extractVoe(embedUrl, hops, referer) {
  hops = hops === undefined ? 3 : hops;
  referer = referer || BASE + '/';
  return fetchText(embedUrl, { headers: { Referer: referer } }).then(function (html) {
    var blob = html.match(/<script type="application\/json">\s*\["([\s\S]*?)"\]\s*<\/script>/);
    if (blob) {
      var cfg = decodeVoe(blob[1]);
      var origin = url.parse(embedUrl);
      var alts = [];
      (cfg.fallback || []).forEach(function (f) { if (f && f.file) alts.push({ type: f.type || 'mp4', url: f.file }); });
      if (!cfg.source && !alts.length) throw new Error('VOE: no source in config');
      return {
        title: cfg.title || '',
        candidates: (cfg.source ? [{ type: /\.m3u8/.test(cfg.source) ? 'hls' : 'mp4', url: cfg.source }] : []).concat(alts),
        referer: origin.protocol + '//' + origin.host + '/'
      };
    }
    var redirect = html.match(/window\.location\.href\s*=\s*'(https?:\/\/[^']+)'/);
    if (redirect && hops > 0) return extractVoe(redirect[1], hops - 1, referer);
    throw new Error('VOE: player config not found');
  });
}

function extractDood(embedUrl) {
  embedUrl = embedUrl.replace('/d/', '/e/');
  var u = url.parse(embedUrl);
  var origin = u.protocol + '//' + u.host;
  return fetchText(embedUrl, { headers: { Referer: BASE + '/' } }).then(function (html) {
    var m = html.match(/\/pass_md5\/[^'"]+/);
    if (!m) throw new Error('Doodstream: pass_md5 not found');
    var token = m[0].split('/').pop();
    return fetchText(origin + m[0], { headers: { Referer: embedUrl } }).then(function (base) {
      var rnd = '';
      var chars = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789';
      for (var i = 0; i < 10; i++) rnd += chars.charAt(Math.floor(Math.random() * chars.length));
      var title = html.match(/<title>([^<]*)<\/title>/);
      return {
        title: title ? stripTags(title[1]) : '',
        candidates: [{ type: 'mp4', url: base.trim() + rnd + '?token=' + token + '&expiry=' + Date.now() }],
        referer: origin + '/'
      };
    });
  });
}

function resolveStream(playPath) {
  if (playPath.indexOf('/r?') !== 0) return Promise.reject(new Error('bad play url'));
  return fetchRaw(BASE + playPath, { redirects: 0, headers: { Referer: BASE + '/' } }).then(function (r) {
    var loc = r.headers.location;
    if (!loc) {
      if (r.status === 200 && r.body.toString('utf8').indexOf('frameBridge') >= 0) {
        var gate = new Error('hoster gate: the site requires a Turnstile check before streams');
        gate.gate = true;
        throw gate;
      }
      throw new Error('hoster redirect missing (HTTP ' + r.status + ')');
    }
    var host = url.parse(loc).hostname || '';
    if (/dood|d0o0d|ds2play|doply|dsvplay/.test(host)) return extractDood(loc);
    return extractVoe(loc);
  });
}

// ---------------------------------------------------------------- HLS proxy

function proxyBase(req) {
  return 'http://' + (req.headers.host || (HOST + ':' + PORT));
}

var issued = new Map(); // LRU: insertion order = recency
function touchIssued(target) {
  issued.delete(target);
  issued.set(target, 1);
  if (issued.size > 20000) issued.delete(issued.keys().next().value);
}
function proxyUrl(req, target, referer) {
  touchIssued(target);
  return proxyBase(req) + '/p?u=' + b64url(target) + (referer ? '&r=' + b64url(referer) : '');
}

function rewritePlaylist(req, text, baseUrl, referer) {
  function wrap(u) { return proxyUrl(req, url.resolve(baseUrl, u), referer); }
  return text.split(/\r?\n/).map(function (line) {
    if (!line.trim()) return line;
    if (line.charAt(0) === '#') return line.replace(/URI="([^"]+)"/g, function (m, u) { return 'URI="' + wrap(u) + '"'; });
    return wrap(line.trim());
  }).join('\n');
}

function handleProxy(req, res, q) {
  if (!q.u) return sendJson(res, 400, { error: 'missing u' });
  var target = unb64url(q.u);
  if (!issued.has(target)) return sendJson(res, 403, { error: 'url not issued by this server' });
  touchIssued(target);
  var referer = q.r ? unb64url(q.r) : '';
  var hops = 0;

  function go(current) {
    var u = url.parse(current);
    var lib = u.protocol === 'http:' ? http : https;
    var headers = { 'User-Agent': UA, 'Accept': '*/*', 'Accept-Encoding': 'identity' };
    if (referer) { headers.Referer = referer; headers.Origin = referer.replace(/\/$/, ''); }
    if (req.headers.range) headers.Range = req.headers.range;
    var headersIn = false;
    var up = lib.request({ host: u.hostname, port: u.port, path: u.path, method: 'GET', headers: headers, lookup: siteLookup }, function (r) {
      headersIn = true;
      if (r.statusCode >= 300 && r.statusCode < 400 && r.headers.location && hops++ < 5) {
        r.resume();
        return go(url.resolve(current, r.headers.location));
      }
      var ctype = String(r.headers['content-type'] || '');
      var isPlaylist = /mpegurl/i.test(ctype) || /\.m3u8(\?|$)/.test(current);
      if (isPlaylist && r.statusCode < 300) {
        var chunks = [];
        r.on('data', function (c) { chunks.push(c); });
        r.on('end', function () {
          var body = Buffer.concat(chunks).toString('utf8');
          var out = body.indexOf('#EXTM3U') === 0 ? rewritePlaylist(req, body, current, referer) : body;
          res.writeHead(200, { 'Content-Type': 'application/vnd.apple.mpegurl', 'Cache-Control': 'no-cache' });
          res.end(out);
        });
        return;
      }
      var h = { 'Content-Type': ctype || 'application/octet-stream' };
      ['content-length', 'content-range', 'accept-ranges'].forEach(function (k) { if (r.headers[k]) h[k] = r.headers[k]; });
      res.writeHead(r.statusCode, h);
      // stall guard: abort when upstream goes silent, but not while we are paused (viewer paused playback)
      var onIdle = function () { if (r.isPaused()) up.setTimeout(30000, onIdle); else up.abort(); };
      up.setTimeout(30000, onIdle);
      r.pipe(res);
    });
    up.setTimeout(30000, function () { if (!headersIn) up.abort(); });
    up.on('error', function (e) { if (!res.headersSent) sendJson(res, 502, { error: e.message }); else res.end(); });
    req.on('close', function () { up.abort(); });
    up.end();
  }
  go(target);
}

// ------------------------------------------------------------------- routing

var MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'application/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json', '.png': 'image/png',
  '.svg': 'image/svg+xml', '.ico': 'image/x-icon'
};

function sendJson(res, status, obj, cors) {
  var body = JSON.stringify(obj);
  var h = { 'Content-Type': 'application/json; charset=utf-8', 'Cache-Control': 'no-cache' };
  if (cors) h['Access-Control-Allow-Origin'] = '*'; // only for the launcher's /api/ping probe
  res.writeHead(status, h);
  res.end(body);
}

function serveStatic(res, pathname) {
  if (pathname === '/favicon.ico') { res.writeHead(204); return res.end(); }
  if (pathname === '/') pathname = '/index.html';
  var file = path.normalize(path.join(UI_DIR, pathname));
  if (file.indexOf(UI_DIR) !== 0) { res.writeHead(403); return res.end(); }
  fs.readFile(file, function (err, data) {
    if (err) { res.writeHead(404); return res.end('not found'); }
    res.writeHead(200, { 'Content-Type': MIME[path.extname(file)] || 'application/octet-stream', 'Cache-Control': 'no-cache' });
    res.end(data);
  });
}

function readBody(req) {
  return new Promise(function (resolve) {
    var chunks = [];
    req.on('data', function (c) { chunks.push(c); });
    req.on('end', function () { resolve(Buffer.concat(chunks).toString('utf8')); });
  });
}

function parseForm(body) {
  var o = {};
  body.split('&').forEach(function (p) {
    var kv = p.split('=');
    o[decodeURIComponent(kv[0])] = decodeURIComponent(kv[1] || '');
  });
  return o;
}

function log(msg) { console.log(new Date().toISOString().slice(11, 23) + ' ' + msg); }

function api(req, res, pathname, q) {
  var p;
  var started = Date.now();
  if (pathname === '/api/ping') return sendJson(res, 200, { ok: true }, true);
  if (pathname === '/api/log') { // playback timings from the UI
    log('ui: ' + String(q.m || '').replace(/[\r\n]+/g, ' ').slice(0, 200));
    res.writeHead(204);
    return res.end();
  }
  if (pathname === '/api/status') return sendJson(res, 200, { loggedIn: loggedIn, hasCreds: !!loadCreds() });
  if (pathname === '/api/login' && req.method === 'POST') {
    readBody(req).then(function (body) {
      var f = JSON.parse(body);
      saveCreds(f.email, f.password);
      return doLogin(f.email, f.password);
    }).then(function (ok) {
      sendJson(res, ok ? 200 : 401, { loggedIn: ok });
    }).catch(function (err) {
      sendJson(res, 500, { error: err.message });
    });
    return;
  }
  if (pathname === '/api/series') p = loadSeries().then(function (items) { return { items: items }; });
  else if (pathname === '/api/serie') p = getSeries(q.slug);
  else if (pathname === '/api/episodes') p = getEpisodes(q.slug, parseInt(q.season, 10));
  else if (pathname === '/api/hosters') p = getHosters(q.slug, parseInt(q.season, 10), parseInt(q.ep, 10));
  else if (pathname === '/api/stream') {
    p = resolveStream(q.play || '').then(function (s) {
      var list = [];
      s.candidates.forEach(function (c) {
        list.push({ type: c.type, url: c.url, proxy: proxyUrl(req, c.url, s.referer) });
      });
      return { title: s.title, candidates: list };
    });
  }
  // filmpalast endpoints
  else if (pathname === '/api/fp/search') p = fpSearch(q.q || '');
  else if (pathname === '/api/fp/movies') p = fpMovies(parseInt(q.page, 10) || 1);
  else if (pathname === '/api/fp/movie') p = fpMovie(q.slug || '');
  else if (pathname === '/api/fp/stream') {
    p = resolveFpStream(q.url || '').then(function (s) {
      var list = [];
      s.candidates.forEach(function (c) {
        list.push({ type: c.type, url: c.url, proxy: proxyUrl(req, c.url, s.referer) });
      });
      return { title: s.title, candidates: list };
    });
  }
  else return sendJson(res, 404, { error: 'unknown endpoint' });

  p.then(function (data) {
    log(pathname + ' ' + (Date.now() - started) + 'ms');
    sendJson(res, 200, data);
  }).catch(function (err) {
    log('[' + pathname + '] ' + err.message + ' after ' + (Date.now() - started) + 'ms');
    sendJson(res, err.gate ? 503 : 502, { error: err.message, gate: !!err.gate });
  });
}

// Only the local UI may talk to this server: blocks other web pages (CSRF) and DNS rebinding.
function allowedHost(h) {
  h = String(h || '').toLowerCase();
  var own = String(HOST).toLowerCase();
  return h === '127.0.0.1:' + PORT || h === 'localhost:' + PORT || h === '127.0.0.1' || h === 'localhost' ||
    h === own + ':' + PORT || h === own;
}
function requestAllowed(req) {
  if (!allowedHost(req.headers.host)) return false;
  var o = req.headers.origin;
  if (o && o !== 'null' && !allowedHost(String(o).replace(/^https?:\/\//i, ''))) return false;
  if (o === 'null') return false;
  return true;
}

var server = http.createServer(function (req, res) {
  var u = url.parse(req.url, true);
  try {
    if (u.pathname !== '/api/ping' && !requestAllowed(req)) { res.writeHead(403); return res.end('forbidden'); }
    if (u.pathname.indexOf('/api/') === 0) return api(req, res, u.pathname, u.query);
    if (u.pathname === '/p') return handleProxy(req, res, u.query);
    return serveStatic(res, decodeURIComponent(u.pathname));
  } catch (e) {
    console.log('error: ' + e.stack);
    if (!res.headersSent) sendJson(res, 500, { error: e.message });
  }
});

server.on('error', function (e) {
  if (e.code === 'EADDRINUSE') { console.log('already running on port ' + PORT); process.exit(0); }
  console.log('server error: ' + e.message);
  process.exit(1);
});

process.on('uncaughtException', function (e) { console.log('uncaught: ' + e.stack); });

// a late timer means this process (or the whole TV) was too busy to run it
var lastTick = Date.now();
setInterval(function () {
  var late = Date.now() - lastTick - 500;
  lastTick = Date.now();
  if (late > 200) log('server lag ' + late + 'ms');
}, 500);

server.listen(PORT, HOST, function () {
  console.log('SerienStream server on http://' + HOST + ':' + PORT);
  var creds = loadCreds();
  if (creds && creds.email && creds.password) {
    doLogin(creds.email, creds.password).catch(function (e) { console.log('auto-login failed: ' + e.message); });
  }
});
