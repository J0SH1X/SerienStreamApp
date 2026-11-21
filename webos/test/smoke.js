'use strict';
// Starts the server on a spare port and checks the basics. No dependencies; runs on Node 8+.
var http = require('http');
var assert = require('assert');
var spawn = require('child_process').spawn;
var path = require('path');

var PORT = 18787;
var srv = spawn(process.execPath, [path.join(__dirname, '..', 'server.js')], { env: Object.assign({}, process.env, { PORT: String(PORT) }), stdio: 'ignore' });

function get(p, headers) {
  return new Promise(function (resolve, reject) {
    var req = http.request({ host: '127.0.0.1', port: PORT, path: p, headers: headers || {} }, function (res) {
      var chunks = [];
      res.on('data', function (c) { chunks.push(c); });
      res.on('end', function () { resolve({ status: res.statusCode, body: Buffer.concat(chunks).toString('utf8'), headers: res.headers }); });
    });
    req.on('error', reject);
    req.end();
  });
}
function sleep(ms) { return new Promise(function (r) { setTimeout(r, ms); }); }

async function main() {
  for (var i = 0; i < 30; i++) {
    try { await get('/api/ping'); break; } catch (e) { await sleep(200); }
  }
  var r = await get('/api/ping');
  assert.strictEqual(r.status, 200);
  assert.strictEqual(JSON.parse(r.body).ok, true);

  r = await get('/');
  assert.strictEqual(r.status, 200);
  assert.ok(r.body.indexOf('SerienStream') >= 0, 'index served');

  r = await get('/api/status', { Host: 'evil.example' });
  assert.strictEqual(r.status, 403, 'foreign Host rejected');

  r = await get('/api/status', { Origin: 'http://evil.example' });
  assert.strictEqual(r.status, 403, 'foreign Origin rejected');

  r = await get('/p?u=' + Buffer.from('http://192.168.0.1/').toString('base64'));
  assert.strictEqual(r.status, 403, 'proxy only serves issued URLs');

  r = await get('/api/status');
  assert.strictEqual(r.status, 200);
  assert.ok(!r.headers['access-control-allow-origin'], 'no CORS on regular endpoints');
  console.log('webos smoke tests passed');
}

main().then(function () { srv.kill(); process.exit(0); }, function (e) { console.error(e); srv.kill(); process.exit(1); });
