import test from 'node:test';
import assert from 'node:assert/strict';
import { createECDH } from 'node:crypto';
import { mkdtempSync, writeFileSync, readFileSync, rmSync, statSync, mkdirSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { resolve, join, dirname, basename } from 'node:path';
import { spawnSync } from 'node:child_process';

export const bash = process.env.BASH_EXE || (process.platform === 'win32' ? join(process.env.ProgramFiles, 'Git/bin/bash.exe') : 'bash');
const script = resolve('deploy/scripts/vapid-keys.sh').replaceAll('\\', '/');
const invoke = (path, trace = false) => spawnSync(bash, [...(trace ? ['-x'] : []), script, path.replaceAll('\\', '/')], { encoding: 'utf8' });
function cleanup(directory) {
  assert.equal(dirname(resolve(directory)), resolve(tmpdir()));
  assert.ok(basename(directory).startsWith('smartcare-vapid-'));
  rmSync(directory, { recursive: true, force: true });
}

test('OpenSSL script appends backend-format matching P-256 keys without printing them, and refuses replacement', t => {
  const directory = mkdtempSync(join(tmpdir(), 'smartcare-vapid-test-'));
  t.after(() => cleanup(directory));
  const path = join(directory, 'smartcare.env');
  const initial = '# test-only environment\nUNCHANGED=yes\nVAPID_PUBLIC_KEY=\nVAPID_PRIVATE_KEY=\n';
  writeFileSync(path, initial);
  const result = invoke(path, true);
  assert.equal(result.status, 0, 'key generation must succeed');
  const content = readFileSync(path, 'utf8'); assert.ok(content.startsWith(initial));
  const pairs = Object.fromEntries(content.trim().split(/\r?\n/).filter(line => line.startsWith('VAPID_')).map(line => line.split('=')));
  assert.equal(pairs.VAPID_PUBLIC_KEY.length, 87); assert.equal(pairs.VAPID_PRIVATE_KEY.length, 43);
  const privateBytes = Buffer.from(pairs.VAPID_PRIVATE_KEY, 'base64url');
  const publicBytes = Buffer.from(pairs.VAPID_PUBLIC_KEY, 'base64url');
  assert.equal(privateBytes.length, 32); assert.equal(publicBytes.length, 65); assert.equal(publicBytes[0], 4);
  const ecdh = createECDH('prime256v1'); ecdh.setPrivateKey(privateBytes);
  assert.ok(ecdh.getPublicKey().equals(publicBytes), 'public point must match private scalar');
  for (const secret of Object.values(pairs)) assert.ok(!(result.stdout + result.stderr).includes(secret), 'neither key may reach output, even under bash -x');
  if (process.platform !== 'win32') assert.equal(statSync(path).mode & 0o777, 0o600);
  else t.diagnostic('POSIX 0600 mode is asserted in Linux CI; Windows ACL semantics differ.');
  const again = invoke(path);
  assert.notEqual(again.status, 0); assert.ok(readFileSync(path, 'utf8') === content, 'existing keys must be unchanged');
  for (const secret of Object.values(pairs)) assert.ok(!(again.stdout + again.stderr).includes(secret));
});

test('partial pairs, quoted nonempty keys and a held generation lock are refused without content changes', t => {
  const directory = mkdtempSync(join(tmpdir(), 'smartcare-vapid-refuse-'));
  t.after(() => cleanup(directory));
  const path = join(directory, 'smartcare.env');
  for (const content of ['VAPID_PUBLIC_KEY=existing\n', 'VAPID_PRIVATE_KEY=existing\nVAPID_PUBLIC_KEY=\n',
    'export VAPID_PRIVATE_KEY="existing"\n']) {
    writeFileSync(path, content);
    assert.notEqual(invoke(path).status, 0);
    assert.ok(readFileSync(path, 'utf8') === content);
  }
  writeFileSync(path, 'OTHER=yes\n'); mkdirSync(path + '.vapid-lock');
  assert.notEqual(invoke(path).status, 0); assert.equal(readFileSync(path, 'utf8'), 'OTHER=yes\n');
});
