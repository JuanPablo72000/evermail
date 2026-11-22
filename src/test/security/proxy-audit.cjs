/* Local security regressions for the sibling proxy. No Azure calls or real DNS/HTTPS.
 * Usage: node --test src/test/security/proxy-audit.cjs [uses EVERMAIL_PROXY_SOURCE if set].
 * Uses the real sharp decoder; requires the proxy's installed dependencies. */
const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');
const { createRequire } = require('node:module');
const { EventEmitter } = require('node:events');
const crypto = require('node:crypto');
const sourcePath = process.env.EVERMAIL_PROXY_SOURCE || path.resolve(__dirname, '../../../../evermail-image-proxy/src/image.js');
const proxyRequire = createRequire(sourcePath);
const source = fs.readFileSync(sourcePath, 'utf8');
const pngSignature = Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]);
const sharp = proxyRequire('sharp');
let safePng;
test.before(async () => { safePng = await sharp({ create: { width: 2, height: 2, channels: 4, background: '#ffffff' } }).png().toBuffer(); });
console.log('Proxy source SHA256:', crypto.createHash('sha256').update(source).digest('hex'));

function harness({ addresses = ['93.184.215.14'], status = 200, headers = {}, bytes = safePng, hold = false } = {}) {
  let registration;
  const calls = [], timers = new Set(), completions = [];
  let dnsCalls = 0;
  const https = { get(url, options, receive) {
    calls.push({ url, options });
    const req = new EventEmitter();
    const complete = () => {
      const res = new EventEmitter();
      res.statusCode = status; res.headers = headers;
      let destroyed = false;
      res.destroy = () => { destroyed = true; };
      receive(res);
      if (!destroyed) { res.emit('data', bytes); if (!destroyed) res.emit('end'); }
    };
    if (hold) completions.push(complete); else queueMicrotask(complete);
    return req;
  }};
  const context = {
    Buffer, URL, AbortController,
    Date: class extends Date { static now() { return 10_000; } },
    setTimeout(fn, ms) { const timer = { fn, ms }; timers.add(timer); return timer; },
    clearTimeout(timer) { timers.delete(timer); },
    require(name) {
      if (name === '@azure/functions') return { app: { setup(options) { assert.equal(options.enableHttpStream, true); }, http(name, config) { registration = config; } } };
      if (name === 'sharp') return sharp;
      if (name === 'node:https') return https;
      if (name === 'node:dns') return { promises: { async resolve4() { dnsCalls++; return addresses; } } };
      if (name === 'ipaddr.js') return proxyRequire(name);
      throw new Error('Unexpected import: ' + name);
    }
  };
  vm.runInNewContext(source, context, { filename: sourcePath });
  return { registration, calls, timers, completions, dnsCalls: () => dnsCalls,
    request(input) { return registration.handler(new Request('https://proxy.invalid/api/image', {
      method: 'POST', body: typeof input === 'string' ? input : JSON.stringify(input),
      headers: { 'content-type': 'application/json', 'authorization': 'Bearer AUDIT-TOKEN',
        'x-functions-key': 'AUDIT-KEY', 'x-forwarded-for': '192.0.2.55', cookie: 'AUDIT-COOKIE' }
    })); }
  };
}
test('Function host is instructed to require a key', () => {
  assert.equal(harness().registration.authLevel, 'function');
});
for (const url of ['http://example.com/x', 'https://user:password@example.com/x', 'https://example.com:8443/x',
  'https://127.0.0.1/x', 'https://2130706433/x', 'https://0x7f000001/x', 'https://[::1]/x',
  'https://localhost/x', 'https://test.local/x', 'file:///etc/passwd']) {
  test('Rejects unsafe URL: ' + url, async () => {
    const h = harness(); assert.equal((await h.request({ url })).status, 400); assert.equal(h.calls.length, 0);
  });
}
for (const address of ['127.0.0.1', '10.0.0.1', '172.16.0.1', '192.168.1.1', '169.254.169.254',
  '168.63.129.16', '100.64.0.1', '0.0.0.0', '224.0.0.1']) {
  test('Rejects forbidden DNS address: ' + address, async () => {
    const h = harness({ addresses: [address] });
    assert.equal((await h.request({ url: 'https://images.example.com/a' })).status, 400);
    assert.equal(h.calls.length, 0);
  });
}
test('Rejects a mixed public/private DNS answer', async () => {
  const h = harness({ addresses: ['93.184.215.14', '10.0.0.1'] });
  assert.equal((await h.request({ url: 'https://images.example.com/a' })).status, 400);
});
test('Pins checked IP and forwards neither credentials nor client IP', async () => {
  const h = harness(); await h.request({ url: 'https://images.example.com/a' });
  const { options } = h.calls[0];
  options.lookup('images.example.com', {}, (error, address, family) => {
    assert.equal(error, null); assert.equal(address, '93.184.215.14'); assert.equal(family, 4);
  });
  assert.equal(h.dnsCalls(), 1);
  assert.deepEqual(Object.keys(options.headers).sort(), ['Accept', 'Accept-Encoding', 'User-Agent']);
  assert.equal(options.rejectUnauthorized, undefined); // Node's TLS verification default remains enabled.
});
test('Rejects redirects without making a second request', async () => {
  const h = harness({ status: 302, headers: { location: 'https://internal.invalid/' } });
  assert.equal((await h.request({ url: 'https://images.example.com/a' })).status, 502);
  assert.equal(h.calls.length, 1);
});
test('Enforces streamed image byte limit', async () => {
  const h = harness({ bytes: Buffer.alloc(2 * 1024 * 1024 + 1) });
  assert.equal((await h.request({ url: 'https://images.example.com/a' })).status, 413);
});
test('Enforces request byte limit and invalid JSON rejection', async () => {
  const h = harness();
  assert.equal((await h.request('x'.repeat(8193))).status, 413);
  assert.equal((await h.request('{')).status, 400);
  assert.equal(h.calls.length, 0);
});
test('Rejects compressed upstream content', async () => {
  const h = harness({ headers: { 'content-encoding': 'gzip' } });
  assert.equal((await h.request({ url: 'https://images.example.com/a' })).status, 415);
});
test('Rejects signature-only PNGs before returning image content', async () => {
  const h = harness({ bytes: pngSignature }); const response = await h.request({ url: 'https://images.example.com/a' });
  assert.equal(response.status, 415);
});
test('Limits application concurrency to four and rejects the excess', async () => {
  const h = harness({ hold: true });
  const pending = Array.from({ length: 12 }, () => h.request({ url: 'https://images.example.com/a' }));
  for (let i = 0; i < 20; i++) await new Promise(resolve => setImmediate(resolve));
  assert.equal(h.calls.length, 4);
  assert.equal(h.completions.length, 4);
  h.completions.forEach(fn => fn());
  const results = await Promise.all(pending);
  assert.equal(results.filter(r => r.status === 200).length, 4);
  assert.equal(results.filter(r => r.status === 429).length, 8);
});
test('Deadline covers an unfinished input body and cancels its stream', async () => {
  const h = harness();
  let streamController;
  const body = new ReadableStream({ start(controller) { streamController = controller; } });
  const pending = h.registration.handler({ body });
  for (let i = 0; i < 5; i++) await new Promise(resolve => setImmediate(resolve));
  assert.equal(h.timers.size, 1); assert.equal(h.calls.length, 0);
  [...h.timers][0].fn();
  assert.equal((await pending).status, 504);
  assert.equal(h.calls.length, 0);
  assert.throws(() => streamController.enqueue(Buffer.from('x')));
});

test('Decodes and re-encodes actual images, rejects oversized pixel counts', async () => {
  let h = harness();
  let response = await h.request({ url: 'https://images.example.com/a' });
  assert.equal(response.status, 200);
  assert.equal((await sharp(response.body).metadata()).width, 2);
  const large = await sharp({ create: { width: 3000, height: 3000, channels: 3, background: '#ffffff' } }).png().toBuffer();
  h = harness({ bytes: large });
  response = await h.request({ url: 'https://images.example.com/a' });
  assert.equal(response.status, 415);
});

test('Rate limit also bounds sequential requests', async () => {
  const h = harness();
  const results = [];
  for (let i = 0; i < 40; i++) results.push((await h.request({ url: 'https://images.example.com/a' })).status);
  assert.ok(results.includes(429));
  assert.ok(h.calls.length < 40);
});
