// Only an opaque subscription ID is retained per PWA scope. Never persist an endpoint,
// encryption key, account identity, CSRF token, session, reading or alert here.
const memoryIds = new Map();
const unavailable = 'Push notifications are unavailable on this device or server.';

export function createPush({ api, scope, environment = globalThis } = {}) {
  const navigator = environment.navigator;
  const notifications = environment.Notification;
  const window = environment.window || environment;
  const storageKey = 'smartcare-push-id:' + scope;
  let storage;
  try { storage = environment.localStorage; } catch { /* Private browsing can refuse storage. */ }
  let id = memoryIds.get(storageKey) || null;
  try { if (storage) id = storage.getItem(storageKey) || null; } catch { }
  let message = '';
  let pending = null;
  let disabling = false;
  let registrationFailed = false;
  let disposed = false;
  let currentState = 'off';
  let retryable = true;
  let lastAttempt = null;
  const attemptTrace = [];
  const traceListeners = new Set();
  const errorNames = new Set(['Error', 'AbortError', 'InvalidStateError', 'NotAllowedError', 'NotSupportedError',
    'NetworkError', 'SecurityError', 'TypeError', 'TimeoutError', 'OperationError']);
  const permissionName = value => ['granted', 'denied', 'default'].includes(value) ? value : 'unknown';

  // In-memory diagnostics contain fixed stages and allowlisted error names only.
  // Never retain an exception, subscription object, endpoint, key, identity or URL.
  function trace(stage, error = null) {
    const errorName = error ? (errorNames.has(error.name) ? error.name : 'Error') : null;
    const previous = attemptTrace.at(-1);
    if (stage.startsWith('refresh-') && previous?.stage.startsWith('refresh-')) attemptTrace.pop();
    attemptTrace.push({ stage, errorName });
    if (attemptTrace.length > 24) attemptTrace.shift();
    for (const listener of traceListeners) { try { listener(); } catch { } }
  }
  function rememberAttempt() {
    lastAttempt = { permission: notifications?.permission, state: currentState, message };
  }
  function refreshed(state) {
    if (attemptTrace.length) trace('refresh-' + state);
    return state;
  }

  function report(state, text, canRetry = true) {
    currentState = state; message = text; retryable = canRetry;
    return state;
  }

  function blocked() {
    return report('blocked', 'Your browser reports notifications are blocked for this site (permission denied). Choose How to unblock.', false);
  }

  // Only browser permission establishes "blocked". Exception text can contain
  // subscription endpoints or key material, so display only our own messages.
  function failure(error, stage) {
    if (notifications?.permission === 'denied') return blocked();
    const http = Number.isInteger(error?.status) && error.status >= 400 && error.status <= 599
      ? ' (HTTP ' + error.status + ')' : '';
    if (error?.code === 'SESSION_EXPIRED') {
      return report('off', 'Your SmartCare session expired. Sign in again, then enable notifications.');
    }
    if (stage === 'public-key' && error?.status === 404) {
      return report('unsupported', 'Push notifications are unavailable because SmartCare Web Push is not configured on this server (HTTP 404). Ask the deployment owner to check VAPID settings, then retry.');
    }
    if (error?.code === 'PUSH_KEY_INVALID') {
      return report('off', 'SmartCare returned an invalid Web Push public key. Ask the deployment owner to check VAPID settings, then retry.');
    }
    const messages = {
      permission: 'The browser could not open the notification permission request. Click Enable notifications again; check the site notification setting in Edge if no prompt appears.',
      'public-key': 'SmartCare could not load notification settings' + http + '. Please retry.',
      subscriptions: 'SmartCare could not check your registered notifications' + http + '. Please retry.',
      worker: 'SmartCare\'s service worker is not ready for this app. Reload the page and try Enable notifications again.',
      'get-subscription': 'The browser push service could not read this app\'s subscription. Please retry.',
      subscribe: 'Notifications were not enabled: the browser push service could not create a subscription. Please retry.',
      'subscription-data': 'The browser push service returned an invalid subscription. Please retry.',
      register: 'Notifications were not enabled: SmartCare could not register this browser' + http + '. Please retry.'
    };
    if (stage === 'subscribe' && error?.name === 'NotAllowedError') {
      return report('off', 'Notifications were not enabled: the browser push service refused the subscription although notification permission is allowed. Retry, or check browser push settings.');
    }
    if (stage === 'register' && error?.status === 409) {
      return report('off', 'Notifications were not enabled: this account has reached its subscription limit. Disable notifications on another device and retry.');
    }
    return report('off', messages[stage] || 'Could not update notifications. Please retry.');
  }

  function remember(value) {
    id = value;
    if (value) memoryIds.set(storageKey, value); else memoryIds.delete(storageKey);
    try {
      if (value) storage?.setItem(storageKey, value); else storage?.removeItem(storageKey);
    } catch { }
  }

  function capability() {
    const ios = /iPad|iPhone|iPod/.test(navigator?.userAgent || '') ||
      (navigator?.platform === 'MacIntel' && navigator?.maxTouchPoints > 1);
    const installed = navigator?.standalone === true || window.matchMedia?.('(display-mode: standalone)').matches;
    if (ios && !installed) {
      return report('unsupported', 'On iPhone or iPad, add SmartCare to the Home Screen, then open it there to enable notifications.', false);
    }
    if (!window.isSecureContext || !navigator?.serviceWorker || !environment.PushManager ||
        !notifications?.requestPermission) {
      return report('unsupported', unavailable, false);
    }
    if (notifications.permission === 'denied') {
      return blocked();
    }
    return null;
  }

  async function registration(wait = false, observe = () => {}) {
    const workers = navigator?.serviceWorker;
    if (!workers) return null;
    observe('worker-lookup');
    let registered = await workers.getRegistration(scope);
    if (wait && !registered?.active) {
      observe('worker-wait');
      let timeout;
      try {
        registered = await Promise.race([workers.ready, new Promise((_, reject) => {
          timeout = setTimeout(() => reject(new Error('SmartCare is still preparing notifications. Reload and try again.')), 10000);
        })]);
      } finally { clearTimeout(timeout); }
    }
    observe(registered?.active?.state === 'activating' ? 'worker-activating' : registered?.active ? 'worker-active' : 'worker-inactive');
    observe(registered?.scope === scope ? 'worker-scope-match' : 'worker-scope-mismatch');
    // Do not use another app's broader service worker registration on the same origin.
    return registered?.scope === scope ? registered : null;
  }

  async function state() {
    if (pending) await pending.catch(() => {});
    const unsupported = capability();
    if (unsupported) return unsupported;
    let stage = 'public-key';
    try {
      const key = await api.pushPublicKey();
      decodePublicKey(key?.publicKey);
      stage = 'worker';
      const registered = await registration();
      const subscription = await registered?.pushManager?.getSubscription();
      stage = 'subscriptions';
      const own = await api.pushSubscriptions();
      if (disposed) return 'off';
      if (notifications.permission === 'granted' && subscription && id && own.some(row => row.id === id) && !registrationFailed) {
        return refreshed(report('on', 'Notifications are on for this SmartCare app.'));
      }
      // A shared device must not retain a previous account's browser subscription.
      stage = 'worker';
      if (subscription && (!id || !own.some(row => row.id === id))) await subscription.unsubscribe();
      if (id && !own.some(row => row.id === id)) remember(null);
      const notice = lastAttempt && lastAttempt.state !== 'on' && lastAttempt.state !== 'blocked' &&
        lastAttempt.permission === notifications.permission ? lastAttempt.message :
        'Notifications are off. Choose Enable notifications to turn them on.';
      return refreshed(report('off', notice));
    } catch (error) {
      return failure(error, stage);
    }
  }

  // Called directly from a click handler: requestPermission precedes the first await.
  async function enable() {
    if (pending || disabling) throw new Error('Notification settings are busy. Please wait.');
    if (disposed) throw new Error('Sign in again to change notifications.');
    attemptTrace.length = 0; lastAttempt = null;
    trace('enable-start');
    const initialPermission = notifications?.permission;
    trace('permission-' + permissionName(initialPermission));
    const unsupported = capability();
    if (unsupported) { rememberAttempt(); trace('enable-' + unsupported); throw new Error(message); }
    pending = (async () => {
      let subscription;
      let stage = 'permission';
      try {
        // Invoked synchronously within the click, before the first await.
        let permission = initialPermission;
        if (permission !== 'granted') {
          trace('permission-request');
          permission = await notifications.requestPermission();
          trace('permission-result-' + permissionName(permission));
        }
        trace('permission-observed-' + permissionName(notifications.permission));
        // Honor this request's result even if the synchronous getter updates later.
        // An actual denied getter still prevents subscription and is the only blocked state.
        if (notifications.permission === 'denied' || (permission !== 'granted' && notifications.permission !== 'granted')) {
          const result = notifications.permission === 'denied' ? blocked() :
            report('off', 'Permission was not granted; notifications remain off. Choose Enable notifications to try again. If no prompt appears, check Edge\'s notification indicator beside the address bar.');
          rememberAttempt(); trace('enable-' + result); return result;
        }
        stage = 'public-key';
        trace('public-key');
        const { publicKey } = await api.pushPublicKey();
        if (disposed) throw new Error('Session ended');
        const applicationServerKey = decodePublicKey(publicKey);
        trace('public-key-ok');
        stage = 'worker';
        const registered = await registration(true, trace);
        if (!registered?.pushManager) throw new Error(unavailable);
        stage = 'get-subscription'; trace('get-subscription');
        subscription = await registered.pushManager.getSubscription();
        trace(subscription ? 'subscription-present' : 'subscription-absent');
        if (!subscription && id) {
          stage = 'register';
          await api.removePushSubscription(id);
          remember(null);
        }
        stage = 'subscribe';
        if (!subscription) {
          trace('subscribe-start');
          subscription = await registered.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey });
          trace('subscribe-ok');
        }
        if (disposed) throw new Error('Session ended');
        stage = 'subscription-data';
        const value = subscription.toJSON();
        stage = 'register';
        trace('register-start');
        const saved = await api.registerPushSubscription({ endpoint: value.endpoint, keys: {
          p256dh: value.keys?.p256dh, auth: value.keys?.auth
        } });
        if (disposed) throw new Error('Session ended');
        if (typeof saved?.id !== 'string' || !saved.id || saved.id.length > 200) throw new Error('SmartCare did not confirm the notification subscription.');
        trace('register-ok');
        remember(saved.id);
        registrationFailed = false;
        const result = report('on', 'Notifications are on for this SmartCare app.');
        rememberAttempt(); trace('enable-on'); return result;
      } catch (error) {
        registrationFailed = true;
        // A browser subscription alone must never turn the switch on after a failed POST.
        try { await subscription?.unsubscribe(); } catch { }
        failure(error, stage);
        trace(stage, error);
        const name = attemptTrace.at(-1).errorName;
        message += ' Stage: ' + stage + '; error: ' + name + '.';
        rememberAttempt();
        throw new Error(message);
      }
    })();
    try { return await pending; } finally { pending = null; }
  }

  async function disable() {
    disabling = true;
    try {
      // Sign out waits for a pending enable, so no POST can finish after IAM logout.
      if (pending) await pending.catch(() => {});
      let failure;
      if (id) {
        try { await api.removePushSubscription(id); remember(null); }
        catch (error) { failure = error; }
      }
      try {
        const registered = await registration();
        const subscription = await registered?.pushManager?.getSubscription();
        if (subscription) {
          const removed = await subscription.unsubscribe();
          if (!removed && await registered.pushManager.getSubscription()) throw new Error('Browser unsubscribe failed');
        }
        for (const notification of await registered?.getNotifications?.() || []) notification.close();
      } catch (error) { failure ||= error; }
      registrationFailed = false;
      if (failure) {
        report('off', 'Could not finish turning notifications off. Please retry before signing out.');
        throw new Error(message);
      }
      lastAttempt = null;
      return report('off', 'Notifications are off. Choose Enable notifications to turn them on.');
    } finally { disabling = false; }
  }

  return { state, enable, disable, dispose() { disposed = true; traceListeners.clear(); }, get message() { return message; },
    get currentState() { return currentState; }, get retryable() { return retryable; },
    get trace() { return attemptTrace.map(entry => ({ ...entry })); },
    onTrace(listener) { traceListeners.add(listener); return () => traceListeners.delete(listener); } };
}

function decodePublicKey(value) {
  try {
    if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{87}$/.test(value)) throw new Error();
    const raw = atob(value.replace(/-/g, '+').replace(/_/g, '/') + '=');
    const bytes = Uint8Array.from(raw, character => character.charCodeAt(0));
    if (bytes.length !== 65 || bytes[0] !== 4) throw new Error();
    return bytes;
  } catch {
    const error = new Error('Invalid Web Push public key'); error.code = 'PUSH_KEY_INVALID'; throw error;
  }
}

export async function signOutWithPush(push, signOut) {
  await push.disable();
  await signOut();
}

/** Same controls for the shared session panel and each clinical desktop/mobile sign-out. */
export function mountPushSwitches(push, signOutButtons, { document = globalThis.document, window = globalThis.window } = {}) {
  let disposed = false, busy = false, refreshing = false, current = 'off', helpOpen = false;
  const controls = signOutButtons.map((logout, index) => {
    const group = document.createElement('div');
    group.className = 'push-controls';
    const button = document.createElement('button');
    button.type = 'button'; button.className = 'button button-outline push-switch';
    button.setAttribute('role', 'switch'); button.setAttribute('aria-checked', 'false');
    button.setAttribute('aria-label', 'Alert notifications'); button.disabled = true;
    const status = document.createElement('p');
    status.id = 'push-status-' + index; status.className = 'push-message';
    status.setAttribute('role', 'status');
    button.setAttribute('aria-describedby', status.id);
    const help = document.createElement('button');
    help.type = 'button'; help.className = 'text-link push-help'; help.textContent = 'How to unblock'; help.hidden = true;
    const instructions = document.createElement('p');
    instructions.id = 'push-unblock-' + index; instructions.className = 'push-message'; instructions.hidden = true;
    instructions.textContent = 'In Edge, select View site information to the left of the address bar, then Site settings > Notifications > Allow. Reload SmartCare, then click Enable notifications. If the setting is managed by your organization, contact your administrator.';
    help.setAttribute('aria-controls', instructions.id); help.setAttribute('aria-expanded', 'false');
    const showHelp = () => { helpOpen = !helpOpen; render(); };
    help.addEventListener('click', showHelp);
    const diagnostic = document.createElement('details'); diagnostic.hidden = true;
    const summary = document.createElement('summary'); summary.textContent = 'Notification details';
    const traceText = document.createElement('pre'); traceText.className = 'push-message push-trace';
    diagnostic.append(summary, traceText);
    group.append(button, status, help, instructions, diagnostic); logout.before(group);
    const click = async () => {
      if (busy || button.disabled) return;
      busy = true; refreshing = false;
      try {
        // Start the browser permission request in this event while its source button
        // is still enabled; rendering and every network/worker await follow it.
        const operation = current === 'on' ? push.disable() : push.enable();
        render();
        current = await operation;
      }
      catch { current = push.currentState || 'off'; }
      finally { busy = false; render(); }
    };
    button.addEventListener('click', click);
    return { group, button, status, click, help, instructions, showHelp, diagnostic, traceText };
  });
  function renderTrace() {
    if (disposed) return;
    const entries = push.trace || [];
    for (const { diagnostic, traceText } of controls) {
      diagnostic.hidden = !entries.length;
      traceText.textContent = entries.map(({ stage, errorName }) => stage + (errorName ? ': ' + errorName : '')).join('\n');
    }
  }
  const stopTrace = push.onTrace?.(renderTrace);
  renderTrace();
  function render() {
    if (disposed) return;
    if (current !== 'blocked') helpOpen = false;
    for (const { button, status, help, instructions } of controls) {
      button.setAttribute('aria-checked', String(current === 'on'));
      button.textContent = busy ? 'Updating notifications…' : current === 'on' ? 'Notifications: on' :
        current === 'blocked' ? 'Notifications: blocked' :
          current === 'unsupported' && push.retryable === false ? 'Notifications: unavailable' : 'Enable notifications';
      button.setAttribute('aria-label', current === 'on' ? 'Notifications: on. Turn notifications off' : button.textContent);
      button.disabled = busy || current === 'blocked' || (current === 'unsupported' && push.retryable === false);
      status.textContent = busy && !refreshing ? 'Updating notifications…' : push.message;
      help.hidden = current !== 'blocked'; help.disabled = busy;
      help.setAttribute('aria-expanded', String(helpOpen)); instructions.hidden = !helpOpen;
    }
  }
  async function refresh() {
    if (busy || disposed) return;
    busy = true; refreshing = true; render();
    try { current = await push.state(); } catch { current = push.currentState || 'off'; }
    finally { busy = false; refreshing = false; render(); }
  }
  window?.addEventListener?.('focus', refresh);
  const ready = refresh();
  return { ready, dispose() {
    disposed = true;
    stopTrace?.();
    window?.removeEventListener?.('focus', refresh);
    for (const { group, button, click, help, showHelp } of controls) {
      button.removeEventListener('click', click); help.removeEventListener('click', showHelp); group.remove();
    }
  } };
}
