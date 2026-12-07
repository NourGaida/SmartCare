// Targeted pre-PR check. Reports paths/reasons only, never matching secret values.
import { execFileSync } from 'node:child_process';
import { readFileSync, realpathSync } from 'node:fs';
import { resolve, extname } from 'node:path';
import { pathToFileURL } from 'node:url';

export function problems(path, text) {
  const findings = [];
  if (/(^|\/)(?:\.env(?:\..*)?|smartcare\.env)$/.test(path) && !path.endsWith('.env.example')) findings.push('environment file');
  if (/\.(?:pem|key|crt|p12|pfx)$/i.test(path)) findings.push('key/certificate file');
  if (/-{5}BEGIN (?:[A-Z0-9 ]*PRIVATE KEY|CERTIFICATE)-{5}/.test(text)) findings.push('PEM material');
  if (/^[ \t]*(?:export[ \t]+)?VAPID_(?:PUBLIC|PRIVATE)_KEY=["']?[A-Za-z0-9_-]{43,87}["']?[ \t]*$/m.test(text)) findings.push('nonempty VAPID environment value');
  if (/\bAKIA[0-9A-Z]{16}\b/.test(text)) findings.push('AWS access-key pattern');
  if (/https:\/\/(?:fcm\.googleapis\.com|updates\.push\.services\.mozilla\.com|web\.push\.apple\.com)\/(?:fcm\/send|wpush\/v2|push)\/[A-Za-z0-9_-]{24,}/.test(text)) findings.push('push capability endpoint');
  return findings;
}

export function checkRepository() {
  // Full checkout includes untracked implementation files, but excludes ignored runtime fixtures.
  const paths = [...new Set(execFileSync('git', ['ls-files', '-z', '--cached', '--others', '--exclude-standard'], { maxBuffer: 8 * 1024 * 1024 }).toString().split('\0').filter(Boolean))];
  const failures = [];
  let scanned = 0;
  for (const path of paths) {
    if (!['.java', '.mjs', '.js', '.py', '.sh', '.yml', '.yaml', '.md', '.json', '.xml', '.txt', '.env', '.example', '.pem', '.key', '.crt', '.p12', '.pfx'].includes(extname(path))) continue;
    const bytes = readFileSync(path); if (bytes.includes(0)) {
      if (/\.(?:p12|pfx)$/.test(path)) failures.push([path, ['binary key store']]);
      continue;
    }
    scanned++;
    const findings = problems(path, bytes.toString('utf8'));
    if (findings.length) failures.push([path, findings]);
  }
  for (const [path, findings] of failures) console.error(path + ': ' + findings.join(', '));
  if (failures.length) throw new Error('targeted secret check failed');
  console.log('Targeted secret check passed: ' + scanned + ' text files; no values printed.');
}

if (process.argv[1] && import.meta.url === pathToFileURL(realpathSync(resolve(process.argv[1]))).href) {
  try { checkRepository(); } catch { console.error('secret-check: failed; review the reported paths'); process.exitCode = 1; }
}
