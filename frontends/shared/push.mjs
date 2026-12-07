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
      message = 'On iPhone or iPad, add SmartCare to the Home Screen, then open it there to enable notifications.';
      return 'unsupported';
    }
    if (!window.isSecureContext || !navigator?.serviceWorker || !environment.PushManager ||
        !notifications?.requestPermission) {
      message = unavailable;
      return 'unsupported';
    }
    if (notifications.permission === 'denied') {
      message = 'Notifications are blocked. Allow notifications for SmartCare in your browser or device settings.';
      return 'blocked';
    }
    return null;
  }

  async function registration(wait = false) {
    const workers = navigator?.serviceWorker;
    if (!workers) return null;
    let registered = await workers.getRegistration(scope);
    if (wait && !registered?.active) {
      let timeout;
      try {
        registered = await Promise.race([workers.ready, new Promise((_, reject) => {
          timeout = setTimeout(() => reject(new Error('SmartCare is still preparing notifications. Reload and try again.')), 10000);
        })]);
      } finally { clearTimeout(timeout); }
    }
    // Do not use another app's broader service worker registration on the same origin.
    return registered?.scope === scope ? registered : null;
  }

  async function state() {
    if (pending) await pending.catch(() => {});
    const unsupported = capability();
    if (unsupported) return unsupported;
    try {
      const key = await api.pushPublicKey();
      decodePublicKey(key?.publicKey);
      const registered = await registration();
      const subscription = await registered?.pushManager?.getSubscription();
      const own = await api.pushSubscriptions();
      if (disposed) return 'off';
      if (notifications.permission === 'granted' && subscription && id && own.some(row => row.id === id) && !registrationFailed) {
        message = 'Notifications are on for this SmartCare app.';
        return 'on';
      }
      // A shared device must not retain a previous account's browser subscription.
      if (subscription && (!id || !own.some(row => row.id === id))) await subscription.unsubscribe();
      if (id && !own.some(row => row.id === id)) remember(null);
      message = 'Notifications are off for this SmartCare app.';
      return 'off';
    } catch (error) {
      message = error.status === 404 ? unavailable : 'Could not check notifications. Check your connection and reload to retry.';
      return 'unsupported';
    }
  }

  // Called directly from a click handler: requestPermission precedes the first await.
  async function enable() {
    if (pending || disabling) throw new Error('Notification settings are busy. Please wait.');
    if (disposed) throw new Error('Sign in again to change notifications.');
    const unsupported = capability();
    if (unsupported) throw new Error(message);
    const permission = notifications.permission === 'granted'
      ? Promise.resolve('granted') : notifications.requestPermission();
    pending = (async () => {
      let subscription;
      try {
        if (await permission !== 'granted') {
          message = notifications.permission === 'denied' ?
            'Notifications are blocked. Allow notifications for SmartCare in your browser or device settings.' :
            'Notifications remain off. You can enable them when you are ready.';
          return notifications.permission === 'denied' ? 'blocked' : 'off';
        }
        const { publicKey } = await api.pushPublicKey();
        if (disposed) throw new Error('Session ended');
        const applicationServerKey = decodePublicKey(publicKey);
        const registered = await registration(true);
        if (!registered?.pushManager) throw new Error(unavailable);
        subscription = await registered.pushManager.getSubscription();
        if (!subscription && id) {
          await api.removePushSubscription(id);
          remember(null);
        }
        subscription ||= await registered.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey });
        if (disposed) throw new Error('Session ended');
        const value = subscription.toJSON();
        const saved = await api.registerPushSubscription({ endpoint: value.endpoint, keys: {
          p256dh: value.keys?.p256dh, auth: value.keys?.auth
        } });
        if (disposed) throw new Error('Session ended');
        if (typeof saved?.id !== 'string' || !saved.id || saved.id.length > 200) throw new Error('SmartCare did not confirm the notification subscription.');
        remember(saved.id);
        registrationFailed = false;
        message = 'Notifications are on for this SmartCare app.';
        return 'on';
      } catch (error) {
        registrationFailed = true;
        // A browser subscription alone must never turn the switch on after a failed POST.
        try { await subscription?.unsubscribe(); } catch { }
        message = error.status === 404 ? unavailable : 'Notifications were not enabled. Please retry.';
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
        message = 'Could not finish turning notifications off. Please retry before signing out.';
        throw new Error(message);
      }
      message = 'Notifications are off for this SmartCare app.';
      return 'off';
    } finally { disabling = false; }
  }

  return { state, enable, disable, dispose() { disposed = true; }, get message() { return message; } };
}

function decodePublicKey(value) {
  if (typeof value !== 'string' || !/^[A-Za-z0-9_-]{87}$/.test(value)) throw new Error(unavailable);
  const raw = atob(value.replace(/-/g, '+').replace(/_/g, '/') + '=');
  const bytes = Uint8Array.from(raw, character => character.charCodeAt(0));
  if (bytes.length !== 65 || bytes[0] !== 4) throw new Error(unavailable);
  return bytes;
}

export async function signOutWithPush(push, signOut) {
  await push.disable();
  await signOut();
}

/** Same controls for the shared session panel and each clinical desktop/mobile sign-out. */
export function mountPushSwitches(push, signOutButtons, { document = globalThis.document, window = globalThis.window } = {}) {
  let disposed = false, busy = false, current = 'off';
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
    group.append(button, status); logout.before(group);
    const click = async () => {
      if (busy || button.disabled) return;
      busy = true; render();
      try { current = await (current === 'on' ? push.disable() : push.enable()); }
      catch { current = 'off'; }
      finally { busy = false; render(); }
    };
    button.addEventListener('click', click);
    return { group, button, status, click };
  });
  function render() {
    if (disposed) return;
    for (const { button, status } of controls) {
      button.setAttribute('aria-checked', String(current === 'on'));
      button.textContent = 'Notifications: ' + (current === 'on' ? 'on' : 'off');
      button.disabled = busy || current === 'unsupported' || current === 'blocked';
      status.textContent = busy ? 'Updating notifications…' : push.message;
    }
  }
  async function refresh() {
    if (busy || disposed) return;
    busy = true; render();
    try { current = await push.state(); } finally { busy = false; render(); }
  }
  window?.addEventListener?.('focus', refresh);
  const ready = refresh();
  return { ready, dispose() {
    disposed = true;
    window?.removeEventListener?.('focus', refresh);
    for (const { group, button, click } of controls) { button.removeEventListener('click', click); group.remove(); }
  } };
}
