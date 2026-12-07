import test from 'node:test';
import assert from 'node:assert/strict';
import { createECDH, createHmac, createCipheriv, createPrivateKey, randomBytes, sign } from 'node:crypto';
import { request } from 'node:https';
import { once } from 'node:events';
import { mkdtempSync, writeFileSync, readFileSync, rmSync, symlinkSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve, dirname, basename } from 'node:path';
import { spawnSync } from 'node:child_process';
import { HOST, serve, assertResult, decryptPush, verifyVapid } from './fake-push.mjs';

const b64 = bytes => Buffer.from(bytes).toString('base64url');
const hmac = (key, value) => createHmac('sha256', key).update(value).digest();
const subject = 'https://www.rfc-editor.org/rfc/rfc8292';
const alertId = 'f18d8b32-5c0c-4ef8-8d23-32bbf26f9217';

function signingPair() { const key = createECDH('prime256v1'); key.generateKeys(); return key; }
function authorization(pair, origin = 'https://' + HOST) {
  const publicKey = pair.getPublicKey();
  const key = createPrivateKey({ format: 'jwk', key: { kty: 'EC', crv: 'P-256', d: b64(pair.getPrivateKey()),
    x: b64(publicKey.subarray(1, 33)), y: b64(publicKey.subarray(33)) } });
  const input = b64(Buffer.from('{"alg":"ES256","typ":"JWT"}')) + '.' + b64(Buffer.from(JSON.stringify({ aud: origin, sub: subject, exp: Math.floor(Date.now() / 1000) + 3600 })));
  return 'vapid t=' + input + '.' + b64(sign('sha256', Buffer.from(input), { key, dsaEncoding: 'ieee-p1363' })) + ', k=' + b64(publicKey);
}
function encrypt(payload, receiver) {
  const sender = signingPair(), salt = randomBytes(16);
  const own = createECDH('prime256v1'); own.setPrivateKey(Buffer.from(receiver.privateKey, 'base64url'));
  const ikm = hmac(hmac(Buffer.from(receiver.auth, 'base64url'), sender.computeSecret(own.getPublicKey())),
    Buffer.concat([Buffer.from('WebPush: info\0'), own.getPublicKey(), sender.getPublicKey(), Buffer.from([1])]));
  const prk = hmac(salt, ikm);
  const cipher = createCipheriv('aes-128-gcm', hmac(prk, Buffer.from('Content-Encoding: aes128gcm\0\x01')).subarray(0, 16), hmac(prk, Buffer.from('Content-Encoding: nonce\0\x01')).subarray(0, 12));
  const header = Buffer.alloc(86); salt.copy(header); header.writeUInt32BE(4096, 16); header[20] = 65; sender.getPublicKey().copy(header, 21);
  return Buffer.concat([header, cipher.update(Buffer.concat([payload, Buffer.from([2])])), cipher.final(), cipher.getAuthTag()]);
}

test('independent receiver decrypts the published RFC 8291 example byte for byte', () => {
  // Public RFC Appendix A example material, never deployment credentials.
  const body = Buffer.from('DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN', 'base64url');
  assert.equal(decryptPush(body, { privateKey: 'q1dXpw3UpT5VOmu_cf_v6ih07Aems3njxI-JWgLcM94', auth: 'BTBZMqHH6r4Tts7J_aSIgg' }).toString(), 'When I grow up, I want to be a watermelon');
});

test('VAPID fixture verifies signatures and rejects a different origin', () => {
  const pair = signingPair();
  verifyVapid(authorization(pair), b64(pair.getPublicKey()), 'https://' + HOST, subject);
  assert.throws(() => verifyVapid(authorization(pair, 'https://wrong.test'), b64(pair.getPublicKey()), 'https://' + HOST, subject));
});

test('real local HTTPS fixture requires its certificate, decrypts exact payload, and rejects duplicate requests', async t => {
  const directory = mkdtempSync(join(tmpdir(), 'smartcare-push-https-'));
  t.after(() => {
    assert.equal(dirname(resolve(directory)), resolve(tmpdir()));
    assert.ok(basename(directory).startsWith('smartcare-push-https-'));
    rmSync(directory, { recursive: true, force: true });
  });
  const pair = signingPair(), env = join(directory, 'test.env');
  writeFileSync(env, 'VAPID_PUBLIC_KEY=' + b64(pair.getPublicKey()) + '\nVAPID_SUBJECT=' + subject + '\n', { mode: 0o600 });
  // Windows local smoke links the checkout into a disposable working directory.
  // ESM resolves that link; the executable guard must resolve argv[1] too.
  const scripts = join(directory, 'scripts');
  symlinkSync(resolve('deploy/tests/push'), scripts, 'junction');
  const prepared = spawnSync(process.execPath, [join(scripts, 'fake-push.mjs'), 'prepare', directory, env], { encoding: 'utf8' });
  assert.equal(prepared.status, 0, 'CLI preparation through a directory link must succeed');
  const openssl = spawnSync('openssl', ['req', '-x509', '-newkey', 'ec', '-pkeyopt', 'ec_paramgen_curve:prime256v1',
    '-nodes', '-sha256', '-days', '1', '-subj', '/CN=' + HOST, '-addext', 'subjectAltName=DNS:' + HOST,
    '-keyout', join(directory, 'server.key'), '-out', join(directory, 'server.crt')], { stdio: 'ignore' });
  assert.equal(openssl.status, 0, 'throwaway certificate generation must succeed');
  const server = serve(directory, 0); await once(server, 'listening');
  t.after(() => new Promise(resolve => server.close(resolve)));
  const port = server.address().port;
  const receiver = JSON.parse(readFileSync(join(directory, 'receiver.json')));
  const plaintext = Buffer.from(JSON.stringify({ alertId }));
  const body = encrypt(plaintext, receiver);
  const send = (ca, method = 'POST') => new Promise((resolve, reject) => {
    const req = request({ host: '127.0.0.1', servername: HOST, port, path: method === 'GET' ? '/health' : new URL(receiver.endpoint).pathname,
      method, ca, headers: { Authorization: authorization(pair), 'Content-Encoding': 'aes128gcm', TTL: '3600', Urgency: 'high', Topic: alertId.replaceAll('-', '') } }, response => {
      response.resume(); response.on('end', () => resolve(response.statusCode));
    });
    req.on('error', reject); req.end(method === 'POST' ? body : undefined);
  });
  await assert.rejects(send(undefined, 'GET'));
  const ca = readFileSync(join(directory, 'server.crt'));
  assert.equal(await send(ca), 201);
  assert.deepEqual(assertResult(directory, alertId), { requests: 1, vapid: true, aes128gcm: true, exactStoredAlertPayload: true });
  assert.equal(await send(ca), 201);
  assert.throws(() => assertResult(directory, alertId), 'a duplicate must fail the exactly-one-request gate');
});
