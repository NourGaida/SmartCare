import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import vm from 'node:vm';
import { createCareApi } from '../shared/care-api.mjs';
import { createPush, mountPushSwitches, signOutWithPush } from '../shared/push.mjs';
import { mountServerPortal } from '../shared/server-portal.mjs';
import { assignedAlertsView, loadAssignedAlertBoards, mountServerCare } from '../backoffice/server-care.mjs';

const subscriptionId = '3ad9885b-59df-4080-b0ac-834cd64a6b44';
const alertId = 'f18d8b32-5c0c-4ef8-8d23-32bbf26f9217';
const publicKey = 'BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8';
let scopes = 0;

function harness({ permission = 'default', grant = 'granted', existing = false, saved = false,
  owned = saved, registerStatus = 200, deleteStatus = 204, publicKeyStatus = 200, unsubscribeResult = true, storage } = {}) {
  const scope = `https://smartcare.test/test-${++scopes}/frontoffice/`;
  const events = [], calls = [], writes = [];
  const values = storage || new Map();
  if (saved) values.set('smartcare-push-id:' + scope, subscriptionId);
  let subscription = existing ? makeSubscription() : null;
  let own = owned ? [{ id: subscriptionId, createdAt: '2026-12-07T10:00:00Z', lastSuccessAt: null }] : [];
  let result = registerStatus;
  const Notification = { permission, requestPermission() {
    events.push('permission'); Notification.permission = grant; return Promise.resolve(grant);
  } };
  function makeSubscription() {
    return { toJSON: () => ({ endpoint: 'https://fcm.googleapis.com/private-endpoint', expirationTime: null,
      keys: { p256dh: 'browser-public-key', auth: 'browser-auth-secret' } }),
    async unsubscribe() { events.push('unsubscribe'); subscription = null; return unsubscribeResult; } };
  }
  const registration = { scope, active: {}, pushManager: {
    async getSubscription() { return subscription; },
    async subscribe(options) { events.push('subscribe'); registration.options = options; subscription = makeSubscription(); return subscription; }
  }, async getNotifications() { return [{ close() { events.push('close-notification'); } }]; } };
  const environment = { Notification, PushManager: class {},
    navigator: { userAgent: 'test browser', platform: 'Linux', serviceWorker: {
      async getRegistration(url) { assert.equal(url, scope); return registration; }, ready: Promise.resolve(registration)
    } }, window: { isSecureContext: true, matchMedia: () => ({ matches: false }) },
    localStorage: { getItem: key => values.get(key) || null, setItem(key, value) { writes.push([key, value]); values.set(key, value); },
      removeItem: key => values.delete(key) }
  };
  const api = createCareApi(new URL('https://smartcare.test/smartcare/api/'), { userId: 'current-user', csrfToken: 'session-csrf' },
    async (url, options) => {
      calls.push({ url, options });
      if (url.pathname.endsWith('/push/public-key')) {
        events.push('public-key'); return Response.json({ publicKey }, { status: publicKeyStatus });
      }
      if (options.method === 'POST') {
        events.push('register');
        if (result !== 200) return Response.json({ error: 'push_unavailable' }, { status: result });
        own = [{ id: subscriptionId }]; return Response.json({ id: subscriptionId, createdAt: '2026-12-07T10:00:00Z', lastSuccessAt: null });
      }
      if (options.method === 'DELETE') {
        events.push('delete');
        if ([204, 404].includes(deleteStatus)) own = [];
        return new Response(null, { status: deleteStatus });
      }
      events.push('list'); return Response.json({ subscriptions: own });
    });
  const makePush = () => createPush({ api, scope, environment });
  return { push: makePush(), makePush, api, scope, environment, events, calls, writes, values, registration,
    get subscription() { return subscription; }, set registrationStatus(value) { result = value; } };
}

test('state distinguishes unsupported, blocked, off and confirmed on, without prompting or subscribing on load', async () => {
  const off = harness();
  assert.equal(await off.push.state(), 'off');
  const blocked = harness({ permission: 'denied' });
  assert.equal(await blocked.push.state(), 'blocked'); assert.match(blocked.push.message, /blocked/);
  const unsupported = harness(); delete unsupported.environment.PushManager;
  assert.equal(await unsupported.push.state(), 'unsupported'); assert.match(unsupported.push.message, /unavailable/);
  const on = harness({ permission: 'granted', existing: true, saved: true });
  assert.equal(await on.push.state(), 'on');
  for (const fixture of [off, blocked, unsupported, on]) {
    assert.ok(!fixture.events.includes('permission')); assert.ok(!fixture.events.includes('subscribe'));
    assert.ok(fixture.calls.every(({ options }) => options.method === 'GET'));
  }
});

test('iPhone and desktop-mode iPad require Home Screen installation and never prompt outside it', async () => {
  for (const device of [{ userAgent: 'iPhone', platform: 'iPhone' }, { userAgent: 'Macintosh', platform: 'MacIntel', maxTouchPoints: 5 }]) {
    const fixture = harness(); Object.assign(fixture.environment.navigator, device);
    assert.equal(await fixture.push.state(), 'unsupported'); assert.match(fixture.push.message, /Home Screen/);
    await assert.rejects(fixture.push.enable(), /Home Screen/); assert.deepEqual(fixture.events, []);
    fixture.environment.navigator.standalone = true;
    assert.equal(await fixture.push.state(), 'off');
  }
});

test('enable requests permission before awaiting anything, then uses the decoded VAPID key and CSRF-aware POST', async () => {
  const fixture = harness();
  const enabling = fixture.push.enable();
  assert.deepEqual(fixture.events, ['permission']);
  assert.equal(await enabling, 'on');
  assert.deepEqual(fixture.events, ['permission', 'public-key', 'subscribe', 'register']);
  assert.equal(fixture.registration.options.userVisibleOnly, true);
  assert.deepEqual(Buffer.from(fixture.registration.options.applicationServerKey), Buffer.from(publicKey, 'base64url'));
  const call = fixture.calls.find(({ options }) => options.method === 'POST');
  assert.equal(call.url.pathname, '/smartcare/api/me/push-subscriptions');
  assert.equal(call.options.headers['X-CSRF-Token'], 'session-csrf');
  assert.equal(call.options.credentials, 'same-origin'); assert.equal(call.options.cache, 'no-store');
  assert.equal(call.options.redirect, 'error');
  assert.deepEqual(JSON.parse(call.options.body), { endpoint: 'https://fcm.googleapis.com/private-endpoint',
    keys: { p256dh: 'browser-public-key', auth: 'browser-auth-secret' } });
  assert.deepEqual(fixture.writes, [['smartcare-push-id:' + fixture.scope, subscriptionId]]);
  assert.equal(await fixture.makePush().state(), 'on', 'reload restores only a server-confirmed own ID');
});

test('denied or dismissed permission stays off without requesting the API or creating a subscription', async () => {
  for (const grant of ['denied', 'default']) {
    const fixture = harness({ grant });
    assert.equal(await fixture.push.enable(), grant === 'denied' ? 'blocked' : 'off');
    assert.deepEqual(fixture.events, ['permission']); assert.equal(fixture.subscription, null);
  }
});

test('missing server keys are unavailable and API registration failure rolls browser subscription back', async () => {
  const disabled = harness({ publicKeyStatus: 404 });
  assert.equal(await disabled.push.state(), 'unsupported'); assert.match(disabled.push.message, /unavailable/);
  assert.ok(!disabled.events.includes('permission'));
  const failed = harness({ registerStatus: 503 });
  await assert.rejects(failed.push.enable(), /not enabled/);
  assert.equal(failed.subscription, null); assert.equal(failed.writes.length, 0);
  assert.deepEqual(failed.events, ['permission', 'public-key', 'subscribe', 'register', 'unsubscribe']);
  assert.equal(await failed.push.state(), 'off');
});

test('disable deletes by the opaque ID with CSRF before browser unsubscribe and treats server 404 as already deleted', async () => {
  for (const deleteStatus of [204, 404]) {
    const fixture = harness({ permission: 'granted', existing: true, saved: true, deleteStatus });
    assert.equal(await fixture.push.disable(), 'off');
    assert.deepEqual(fixture.events, ['delete', 'unsubscribe', 'close-notification']);
    const call = fixture.calls[0];
    assert.equal(call.url.pathname, '/smartcare/api/me/push-subscriptions/' + subscriptionId);
    assert.equal(call.options.method, 'DELETE'); assert.equal(call.options.headers['X-CSRF-Token'], 'session-csrf');
    assert.equal(call.options.body, undefined); assert.equal(fixture.values.size, 0);
    await fixture.push.disable();
    assert.equal(fixture.events.filter(event => event === 'delete').length, 1);
  }
  const alreadyGone = harness({ saved: true });
  await alreadyGone.push.disable(); assert.deepEqual(alreadyGone.events, ['delete', 'close-notification']);
  const alreadyExpired = harness({ existing: true, saved: true, unsubscribeResult: false });
  assert.equal(await alreadyExpired.push.disable(), 'off'); assert.equal(alreadyExpired.subscription, null);
});

test('a session disposed during registration cannot persist an ID or claim notifications are on', async () => {
  const fixture = harness({ permission: 'granted' });
  let complete;
  fixture.api.registerPushSubscription = () => new Promise(resolve => { complete = resolve; });
  const pending = fixture.push.enable();
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(typeof complete, 'function');
  fixture.push.dispose(); complete({ id: subscriptionId });
  await assert.rejects(pending, /not enabled/);
  assert.equal(fixture.writes.length, 0); assert.equal(fixture.subscription, null);
});

test('a shared-device account mismatch cannot claim on or retain the previous account’s browser subscription', async () => {
  const fixture = harness({ permission: 'granted', existing: true, saved: true, owned: false });
  assert.equal(await fixture.push.state(), 'off'); assert.equal(fixture.subscription, null);
  assert.equal(fixture.values.size, 0); assert.ok(!fixture.events.includes('register'));
  await fixture.push.enable(); assert.equal(await fixture.push.state(), 'on');
});

test('sign out waits for an in-flight enable and finishes server/browser cleanup before ending authentication', async () => {
  const fixture = harness();
  const enabling = fixture.push.enable();
  const signingOut = signOutWithPush(fixture.push, async () => { fixture.events.push('iam-logout'); });
  await Promise.all([enabling, signingOut]);
  const relevant = fixture.events.filter(event => ['register', 'delete', 'unsubscribe', 'iam-logout'].includes(event));
  assert.deepEqual(relevant, ['register', 'delete', 'unsubscribe', 'iam-logout']);
  assert.equal(fixture.subscription, null); assert.equal(fixture.values.size, 0);
});

test('a cleanup failure invalidates browser push but holds the authenticated session for a server-delete retry', async () => {
  const fixture = harness({ permission: 'granted', existing: true, saved: true, deleteStatus: 503 });
  await assert.rejects(signOutWithPush(fixture.push, async () => { fixture.events.push('iam-logout'); }), /retry before signing out/);
  assert.ok(fixture.events.includes('unsubscribe')); assert.ok(!fixture.events.includes('iam-logout'));
  assert.equal(fixture.subscription, null); assert.equal(fixture.values.size, 1, 'retain the ID for server cleanup retry');
});

test('unsupported browsers with a caching worker but no PushManager can still sign out', async () => {
  const fixture = harness();
  delete fixture.environment.PushManager;
  delete fixture.registration.pushManager;
  assert.equal(await fixture.push.state(), 'unsupported');
  await signOutWithPush(fixture.push, async () => fixture.events.push('iam-logout'));
  assert.equal(fixture.events.at(-1), 'iam-logout');
  assert.ok(!fixture.events.includes('permission'));
});

class Element {
  constructor() { this.handlers = new Map(); this.attributes = {}; this.children = []; this.hidden = false; this.textContent = ''; this.firstChild = {}; }
  setAttribute(name, value) { this.attributes[name] = value; }
  append(...nodes) { this.children.push(...nodes); }
  before(node) { this.inserted = node; }
  remove() { this.removed = true; }
  removeAttribute(name) { delete this.attributes[name]; }
  replaceChildren(...nodes) { this.children = nodes; this.innerHTML = ''; }
  focus() {}
  addEventListener(type, callback) { this.handlers.set(type, callback); }
  removeEventListener(type) { this.handlers.delete(type); }
  async emit(type) { return this.handlers.get(type)?.({ preventDefault() {} }); }
}

test('accessible switches initialize silently, share state, and failed registration never renders checked', async () => {
  const fixture = harness({ registerStatus: 503 });
  const desktop = new Element(), mobile = new Element();
  const controls = mountPushSwitches(fixture.push, [desktop, mobile], { document: { createElement: () => new Element() }, window: {} });
  await controls.ready;
  const [button, status] = desktop.inserted.children;
  assert.equal(button.attributes.role, 'switch'); assert.equal(button.attributes['aria-checked'], 'false');
  assert.equal(button.attributes['aria-label'], 'Alert notifications'); assert.equal(status.attributes.role, 'status');
  assert.equal(button.attributes['aria-describedby'], status.id); assert.ok(!fixture.events.includes('permission'));
  await button.emit('click');
  assert.equal(button.attributes['aria-checked'], 'false'); assert.match(status.textContent, /not enabled/);
  fixture.registrationStatus = 200;
  await button.emit('click');
  assert.equal(button.attributes['aria-checked'], 'true'); assert.equal(mobile.inserted.children[0].attributes['aria-checked'], 'true');
  controls.dispose(); assert.equal(button.handlers.size, 0); assert.equal(desktop.inserted.removed, true);
});

test('blocked and unavailable switches explain why they cannot be enabled', async () => {
  for (const fixture of [harness({ permission: 'denied' }), harness({ publicKeyStatus: 404 })]) {
    const logout = new Element();
    const controls = mountPushSwitches(fixture.push, [logout], { document: { createElement: () => new Element() }, window: {} });
    await controls.ready;
    assert.equal(logout.inserted.children[0].disabled, true);
    assert.match(logout.inserted.children[1].textContent, /blocked|unavailable/);
    controls.dispose();
  }
});

test('the actual shared portal sign-out callback cleans push before IAM logout on a shared device', async () => {
  const fixture = harness({ permission: 'granted', existing: true, saved: true });
  const previous = { document: globalThis.document, window: globalThis.window };
  const card = new Element(), form = new Element(), submit = new Element(), message = new Element();
  const intro = new Element(), heading = new Element(), welcome = new Element(), skip = new Element(), desktop = new Element(), mobile = new Element();
  const password = new Element(); password.labels = [{ firstChild: {} }];
  form.elements = { namedItem: () => password }; form.querySelector = () => message; form.reset = () => {};
  card.querySelector = selector => ({ p: intro, h1: heading })[selector] || null; card.closest = () => welcome;
  globalThis.document = { createElement: () => new Element(), querySelectorAll: () => [desktop, mobile],
    querySelector: selector => ({ '.welcome-card': card, '#login-form': form, '#login-submit': submit, '.skip-link': skip })[selector] };
  globalThis.window = { location: { href: fixture.scope, hash: '#alerts' }, history: { replaceState() {} } };
  let workspaceOptions;
  try {
    const portal = mountServerPortal('frontoffice', { pushFactory: () => fixture.push,
      auth: { readSession: async () => ({ userId: 'a', role: 'patient', csrfToken: 'session-csrf' }),
        signOut: async () => fixture.events.push('iam-logout') },
      loadPatientHistory: async () => ({ mountServerHistory(options) { workspaceOptions = options; return { dispose() {} }; } }) });
    await portal.ready; fixture.events.length = 0;
    await workspaceOptions.onSignOut();
    assert.deepEqual(fixture.events, ['delete', 'unsubscribe', 'close-notification', 'iam-logout']);
    assert.equal(message.textContent, 'Signed out.'); assert.equal(desktop.inserted.removed, true);
  } finally {
    for (const [name, value] of Object.entries(previous)) {
      if (value === undefined) delete globalThis[name]; else globalThis[name] = value;
    }
  }
});

test('staff alerts route uses only currently assigned patients, skips newly unassigned patients, and escapes data', async () => {
  const calls = [], signal = new AbortController().signal;
  const api = { assignedPatients: async () => [{ id: 'p 1', name: '<Patient>' }, { id: 'removed', name: 'Removed' }],
    patientAlertBoard: async id => {
      calls.push(id);
      if (id === 'removed') { const error = new Error('Unassigned'); error.status = 403; throw error; }
      return { open: [{ id: alertId, deviceId: 'sensor', anomalyType: 'LOW_SPO2', confirmedAt: '2026-12-07T10:00:00Z' }], history: [] };
    } };
  const boards = await loadAssignedAlertBoards(api, signal);
  assert.deepEqual(calls, ['p 1', 'removed']); assert.equal(boards.length, 1);
  const html = assignedAlertsView(boards);
  assert.match(html, /&lt;Patient&gt;/); assert.doesNotMatch(html, /Removed|data-ack-alert/);
  assert.match(html, /href="#patient\/p%201"/); assert.match(html, new RegExp(alertId));
  const source = readFileSync(new URL('../backoffice/server-care.mjs', import.meta.url), 'utf8');
  assert.match(source, /\['alerts', 'Alerts'\]/); assert.match(source, /if \(route === 'alerts'\)/);
  assert.match(readFileSync(new URL('../frontoffice/server-history.mjs', import.meta.url), 'utf8'), /if \(route === 'alerts'\)/);
});

test('the real staff #alerts mount loads authenticated assigned alerts and stops polling on disposal', async () => {
  const names = ['document', 'window', 'location', 'navigator', 'fetch'];
  const original = new Map(names.map(name => [name, Object.getOwnPropertyDescriptor(globalThis, name)]));
  const nodes = new Map();
  const get = selector => { if (!nodes.has(selector)) nodes.set(selector, new Element()); return nodes.get(selector); };
  get('#workspace').querySelectorAll = () => [];
  const listeners = new Map();
  let calls = 0;
  Object.defineProperty(globalThis, 'document', { configurable: true, value: { querySelector: get } });
  Object.defineProperty(globalThis, 'navigator', { configurable: true, value: { onLine: true } });
  Object.defineProperty(globalThis, 'location', { configurable: true, value: { hash: '#alerts' } });
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    addEventListener: (type, callback) => listeners.set(type, callback), removeEventListener: type => listeners.delete(type),
    history: { replaceState() {} }
  } });
  Object.defineProperty(globalThis, 'fetch', { configurable: true, value: async (url, options) => {
    calls++;
    assert.equal(options.credentials, 'same-origin');
    if (url.pathname.endsWith('/patients')) return Response.json({ patients: [{ id: 'p1', name: 'Assigned Patient' }] });
    assert.equal(url.pathname, '/smartcare/api/patients/p1/alerts');
    return Response.json({ alerts: url.searchParams.has('status') ? [{ id: alertId, deviceId: 'sensor',
      anomalyType: 'LOW_SPO2', confirmedAt: '2026-12-07T10:00:00Z' }] : [] });
  } });
  let mounted;
  try {
    mounted = mountServerCare({ session: { userId: 'professional', role: 'professional' },
      apiBaseUrl: new URL('https://smartcare.test/smartcare/api/'), onSessionExpired: () => assert.fail('unexpected expiry') });
    await new Promise(resolve => setImmediate(resolve));
    assert.match(get('#navigation').innerHTML, /href="#alerts"/);
    assert.match(get('#view').innerHTML, /Assigned Patient/); assert.match(get('#view').innerHTML, new RegExp(alertId));
    assert.equal(calls, 3); mounted.dispose(); mounted = null;
    assert.equal(listeners.size, 0); assert.equal(get('#workspace').hidden, true);
  } finally {
    mounted?.dispose();
    for (const [name, descriptor] of original) {
      if (descriptor) Object.defineProperty(globalThis, name, descriptor); else delete globalThis[name];
    }
  }
});

function worker(app, windows = [], scope = `https://smartcare.test/smartcare/frontends/${app}/`) {
  const listeners = {}, shown = [], opened = [], queries = [];
  const self = { registration: { scope, async showNotification(title, options) { shown.push({ title, options }); } },
    addEventListener(name, handler) { listeners[name] = handler; },
    clients: { async matchAll(options) { queries.push(options); return windows; }, async openWindow(url) { opened.push(url); } } };
  vm.runInNewContext(readFileSync(new URL('../' + app + '/sw.js', import.meta.url), 'utf8'), { self, URL });
  async function emit(name, event) { let promise; listeners[name]({ ...event, waitUntil(value) { promise = value; } }); await promise; }
  return { shown, opened, queries, emit, scope };
}

for (const app of ['frontoffice', 'backoffice']) {
  test(`${app} push displays exactly the generic text and uses alertId as tag`, async () => {
    const runtime = worker(app);
    await runtime.emit('push', { data: { json: () => ({ alertId, title: 'untrusted', patientId: 'never shown' }) } });
    assert.equal(runtime.shown.length, 1);
    assert.equal(runtime.shown[0].title, 'SmartCare: a new alert needs your attention.');
    assert.equal(runtime.shown[0].options.tag, alertId); assert.equal(runtime.shown[0].options.body, undefined);
    assert.deepEqual(JSON.parse(JSON.stringify(runtime.shown[0].options.data)), { alertId });
    await runtime.emit('push', { data: { json() { throw new Error('bad JSON'); } } });
    assert.equal(runtime.shown[1].title, 'SmartCare: a new alert needs your attention.');
  });

  test(`${app} click navigates and focuses only a matching PWA window`, async () => {
    const navigations = [], other = app === 'frontoffice' ? 'backoffice' : 'frontoffice';
    const matching = { url: `https://smartcare.test/smartcare/frontends/${app}/#dashboard`,
      async navigate(url) { navigations.push(url); return this; }, async focus() { navigations.push('focus'); } };
    const runtime = worker(app, [
      { url: `https://smartcare.test/smartcare/frontends/${other}/`, navigate: () => assert.fail('wrong PWA') },
      { url: `https://smartcare.test/smartcare/frontends/${app}-other/`, navigate: () => assert.fail('wrong scope') }, matching]);
    let closed = false;
    await runtime.emit('notificationclick', { notification: { data: { url: 'https://evil.test/' }, close() { closed = true; } } });
    assert.equal(closed, true);
    assert.deepEqual(navigations, [runtime.scope + '#alerts', 'focus']); assert.deepEqual(runtime.opened, []);
    assert.equal(runtime.queries[0].type, 'window'); assert.equal(runtime.queries[0].includeUncontrolled, true);
  });

  test(`${app} click with no matching window opens that PWA's authenticated alerts route`, async () => {
    const runtime = worker(app, [{ url: 'https://evil.test/', navigate: () => assert.fail('wrong origin') }]);
    await runtime.emit('notificationclick', { notification: { close() {} } });
    assert.deepEqual(runtime.opened, [runtime.scope + '#alerts']);
    const source = readFileSync(new URL('../' + app + '/sw.js', import.meta.url), 'utf8');
    assert.match(source, /\.\.\/shared\/push\.mjs/);
    assert.match(source, app === 'frontoffice' ? /smartcare-patient-static-v11/ : /smartcare-supervision-static-v10/);
  });

  test(`${app} root-hosted PWA clicks keep their own origin and scope`, async () => {
    const scope = `https://${app === 'frontoffice' ? 'app' : 'staff'}.smartcare.local/`;
    const runtime = worker(app, [], scope);
    await runtime.emit('notificationclick', { notification: { close() {} } });
    assert.deepEqual(runtime.opened, [scope + '#alerts']);
  });
}
