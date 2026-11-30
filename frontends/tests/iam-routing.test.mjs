import test from 'node:test';
import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { serverBaseUrls } from '../shared/server-portal.mjs';
import { createServerAuth } from '../shared/server-auth.mjs';

test('PWAs served by the API WAR send identity calls to the IAM WAR on the same origin', () => {
  const urls = serverBaseUrls('https://smart-care.example.org/smartcare/frontends/shared/server-portal.mjs');
  assert.equal(urls.apiBaseUrl.href, 'https://smart-care.example.org/smartcare/api/');
  assert.equal(urls.iamBaseUrl.href, 'https://smart-care.example.org/iam/api/');
  assert.equal(urls.apiBaseUrl.origin, urls.iamBaseUrl.origin);
});

test('the local Nginx profile resolves to /api/ and /iam/api/', () => {
  const urls = serverBaseUrls('https://app.smartcare.local/shared/server-portal.mjs');
  assert.equal(urls.apiBaseUrl.href, 'https://app.smartcare.local/api/');
  assert.equal(urls.iamBaseUrl.href, 'https://app.smartcare.local/iam/api/');
});

test('sign-in, session and sign-out hit the IAM context, never the care API', async () => {
  const { iamBaseUrl } = serverBaseUrls('http://localhost:8080/smartcare/frontends/shared/server-portal.mjs');
  const calls = [];
  const auth = createServerAuth(iamBaseUrl, async (url, options) => {
    calls.push([url.pathname, options.method]);
    if (url.pathname.endsWith('/session')) {
      return new Response(JSON.stringify({ userId: 'u1', role: 'PATIENT', csrfToken: 'c' }), { status: 200 });
    }
    return new Response(null, { status: url.pathname.endsWith('/logout') ? 204 : 200 });
  });
  const session = await auth.signIn({ email: 'a@b.c', password: 'secret-secret' }, ['patient']);
  await auth.signOut(session);
  assert.deepEqual(calls, [
    ['/iam/api/auth/login', 'POST'], ['/iam/api/session', 'GET'], ['/iam/api/auth/logout', 'POST']
  ]);
});

test('no module still points identity calls at the care API', async () => {
  const portal = await readFile(new URL('../shared/server-portal.mjs', import.meta.url), 'utf8');
  assert.match(portal, /createServerAuth\(iamBaseUrl\)/);
  assert.doesNotMatch(portal, /createServerAuth\(apiBaseUrl\)/);
});
