// CI/local fixture only. Uses Node crypto independently of the JDK sender; no production imports.
import assert from 'node:assert/strict';
import { createECDH, createHmac, createDecipheriv, createPublicKey, randomBytes, verify } from 'node:crypto';
import { createServer } from 'node:https';
import { readFileSync, writeFileSync, renameSync, mkdirSync, realpathSync } from 'node:fs';
import { resolve, join } from 'node:path';
import { pathToFileURL } from 'node:url';

export const HOST = 'push-ci.smartcare.test';
const encoded = bytes => Buffer.from(bytes).toString('base64url');
const decoded = text => Buffer.from(text, 'base64url');
const hmac = (key, data) => createHmac('sha256', key).update(data).digest();

export function decryptPush(body, receiver) {
  assert.ok(body.length >= 103 && body.length <= 4096);
  assert.equal(body.readUInt32BE(16), 4096); assert.equal(body[20], 65);
  const senderPublic = body.subarray(21, 86);
  assert.equal(senderPublic[0], 4);
  const ecdh = createECDH('prime256v1'); ecdh.setPrivateKey(decoded(receiver.privateKey));
  const info = Buffer.concat([Buffer.from('WebPush: info\0'), ecdh.getPublicKey(), senderPublic, Buffer.from([1])]);
  const ikm = hmac(hmac(decoded(receiver.auth), ecdh.computeSecret(senderPublic)), info);
  const prk = hmac(body.subarray(0, 16), ikm);
  const cek = hmac(prk, Buffer.from('Content-Encoding: aes128gcm\0\x01')).subarray(0, 16);
  const nonce = hmac(prk, Buffer.from('Content-Encoding: nonce\0\x01')).subarray(0, 12);
  const cipher = createDecipheriv('aes-128-gcm', cek, nonce);
  cipher.setAuthTag(body.subarray(-16));
  const padded = Buffer.concat([cipher.update(body.subarray(86, -16)), cipher.final()]);
  let delimiter = padded.length - 1;
  while (delimiter >= 0 && padded[delimiter] === 0) delimiter--;
  assert.equal(padded[delimiter], 2);
  return padded.subarray(0, delimiter);
}

export function verifyVapid(authorization, publicKey, origin, subject, now = Date.now() / 1000) {
  const match = /^vapid t=([^, ]+), k=([A-Za-z0-9_-]+)$/.exec(authorization || '');
  assert.ok(match); assert.equal(match[2], publicKey);
  const [header, body, signature, extra] = match[1].split('.'); assert.equal(extra, undefined);
  assert.equal(JSON.parse(decoded(header)).alg, 'ES256');
  const claims = JSON.parse(decoded(body));
  assert.equal(claims.aud, origin); assert.equal(claims.sub, subject);
  assert.ok(Number.isInteger(claims.exp) && claims.exp > now && claims.exp <= now + 86400);
  const raw = decoded(publicKey); assert.equal(raw.length, 65); assert.equal(raw[0], 4);
  const key = createPublicKey({ format: 'jwk', key: { kty: 'EC', crv: 'P-256',
    x: encoded(raw.subarray(1, 33)), y: encoded(raw.subarray(33, 65)) } });
  assert.equal(decoded(signature).length, 64);
  assert.ok(verify('sha256', Buffer.from(header + '.' + body), { key, dsaEncoding: 'ieee-p1363' }, decoded(signature)));
}

function writePrivate(path, value) { writeFileSync(path, value, { mode: 0o600 }); }

export function prepare(directory, envFile) {
  mkdirSync(directory, { recursive: true, mode: 0o700 });
  const env = Object.fromEntries(readFileSync(envFile, 'utf8').split(/\r?\n/).filter(line => /^[A-Z_]+=/.test(line)).map(line => {
    const index = line.indexOf('='); return [line.slice(0, index), line.slice(index + 1)];
  }));
  const ecdh = createECDH('prime256v1'); ecdh.generateKeys(); const auth = encoded(randomBytes(16));
  const endpoint = 'https://' + HOST + '/push/' + encoded(randomBytes(24));
  writePrivate(join(directory, 'receiver.json'), JSON.stringify({ privateKey: encoded(ecdh.getPrivateKey()), auth,
    publicKey: env.VAPID_PUBLIC_KEY, subject: env.VAPID_SUBJECT, endpoint }));
  writePrivate(join(directory, 'subscription.json'), JSON.stringify({ endpoint, keys: { p256dh: encoded(ecdh.getPublicKey()), auth } }));
}

export function serve(directory, port = 443) {
  const receiver = JSON.parse(readFileSync(join(directory, 'receiver.json')));
  const state = { requests: 0, accepted: 0, invalid: 0 };
  const report = () => {
    writePrivate(join(directory, 'result.partial'), JSON.stringify(state));
    renameSync(join(directory, 'result.partial'), join(directory, 'result.json'));
  };
  report();
  const server = createServer({ key: readFileSync(join(directory, 'server.key')), cert: readFileSync(join(directory, 'server.crt')) }, (request, response) => {
    if (request.method === 'GET' && request.url === '/health') { response.writeHead(200); response.end('ready'); return; }
    if (request.method !== 'POST') { response.writeHead(405); response.end(); return; }
    state.requests++;
    const chunks = []; let size = 0;
    request.on('data', chunk => { size += chunk.length; if (size <= 4096) chunks.push(chunk); });
    request.on('end', () => {
      try {
        assert.ok(size <= 4096); assert.equal(request.url, new URL(receiver.endpoint).pathname);
        assert.equal(request.headers['content-encoding'], 'aes128gcm');
        assert.equal(request.headers.ttl, '3600'); assert.equal(request.headers.urgency, 'high');
        assert.match(request.headers.topic, /^[A-Za-z0-9_-]{1,32}$/);
        verifyVapid(request.headers.authorization, receiver.publicKey, 'https://' + HOST, receiver.subject);
        const plaintext = decryptPush(Buffer.concat(chunks), receiver);
        const payload = JSON.parse(plaintext);
        assert.deepEqual(Object.keys(payload), ['alertId']);
        assert.match(payload.alertId, /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/);
        assert.equal(request.headers.topic, payload.alertId.replaceAll('-', ''));
        state.accepted++;
        state.payload = encoded(plaintext); state.vapid = true; state.encoding = 'aes128gcm';
        report(); response.writeHead(201); response.end();
      } catch {
        // Never log request headers, encrypted material, endpoints or exception details.
        state.invalid++; report(); response.writeHead(400); response.end();
      }
    });
  });
  server.requestTimeout = 10000;
  return server.listen(port, '0.0.0.0');
}

export function assertResult(directory, alertId) {
  assert.match(alertId, /^[0-9a-f-]{36}$/);
  const result = JSON.parse(readFileSync(join(directory, 'result.json')));
  assert.equal(result.requests, 1); assert.equal(result.accepted, 1); assert.equal(result.invalid, 0);
  assert.equal(result.vapid, true); assert.equal(result.encoding, 'aes128gcm');
  assert.deepEqual(decoded(result.payload), Buffer.from(JSON.stringify({ alertId })));
  return { requests: 1, vapid: true, aes128gcm: true, exactStoredAlertPayload: true };
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(resolve(process.argv[1]))).href) {
  const [command, directory, argument] = process.argv.slice(2);
  try {
    if (command === 'prepare') prepare(directory, argument);
    else if (command === 'serve') serve(directory);
    else if (command === 'assert') console.log(JSON.stringify(assertResult(directory, argument)));
    else throw new Error('unknown command');
  } catch { console.error('push-ci: fixture verification failed'); process.exitCode = 1; }
}
