export function createCareApi(baseUrl, session, request = globalThis.fetch) {
  async function send(path, { signal, body, method = body === undefined ? 'GET' : 'POST',
    accept = 'application/json', allowNotFound = false } = {}) {
    const headers = { Accept: accept };
    if (body !== undefined) {
      headers['Content-Type'] = 'application/json';
    }
    if (!['GET', 'HEAD', 'OPTIONS'].includes(method)) headers['X-CSRF-Token'] = session.csrfToken;
    let response;
    try {
      response = await request(new URL(path, baseUrl), {
        method,
        credentials: 'same-origin', cache: 'no-store', redirect: 'error',
        headers, signal, body: body === undefined ? undefined : JSON.stringify(body)
      });
    } catch (error) {
      if (signal?.aborted) throw error;
      throw new Error('Could not reach SmartCare. Check your connection and retry.');
    }
    if (response.status === 401) {
      const error = new Error('Your session has expired. Sign in again.');
      error.code = 'SESSION_EXPIRED';
      throw error;
    }
    if (!response.ok && !(allowNotFound && response.status === 404)) {
      const data = await response.json().catch(() => null);
      const error = new Error(data?.message || `SmartCare returned HTTP ${response.status}. Please retry.`);
      error.status = response.status;
      error.code = data?.error;
      throw error;
    }
    return response;
  }

  async function call(path, options) {
    const data = await (await send(path, options)).json().catch(() => null);
    if (!data || typeof data !== 'object') throw new Error('SmartCare returned an invalid response.');
    return data;
  }

  async function list(path, key, signal) {
    const data = await call(path, { signal });
    if (!Array.isArray(data[key])) throw new Error('SmartCare returned an invalid list.');
    return data[key];
  }

  // Bounded list routes answer { [key]: rows, window, nextCursor }, newest first.
  async function page(path, key, params, signal) {
    const data = await call(withQuery(path, params), { signal });
    if (!Array.isArray(data[key])) throw new Error('SmartCare returned an invalid list.');
    return { rows: data[key], nextCursor: typeof data.nextCursor === 'string' ? data.nextCursor : null };
  }

  // Open alerts first (every one, however old), then the capped history without them.
  async function alertBoard(path, signal) {
    const [open, recent] = await Promise.all([
      page(path, 'alerts', { status: 'open' }, signal), page(path, 'alerts', {}, signal)]);
    const shown = new Set(open.rows.map(alert => alert.id));
    return { open: open.rows, history: recent.rows.filter(alert => !shown.has(alert.id)) };
  }

  async function csv(path, params, signal) {
    return (await send(withQuery(path, params), { signal, accept: 'text/csv' })).blob();
  }

  const item = value => encodeURIComponent(value);
  const patient = id => 'patients/' + item(id);
  return {
    pushPublicKey: () => call('push/public-key'),
    pushSubscriptions: () => list('me/push-subscriptions', 'subscriptions'),
    registerPushSubscription: subscription => call('me/push-subscriptions', { body: subscription }),
    removePushSubscription: id => send('me/push-subscriptions/' + item(id), { method: 'DELETE', allowNotFound: true }),
    assignedPatients: signal => list('patients', 'patients', signal),
    patientMeasurements: (id, signal, params) => page(patient(id) + '/measurements', 'measurements', params, signal),
    patientPredictions: (id, signal, params) => page(patient(id) + '/predictions', 'predictions', params, signal),
    exportPatientMeasurements: (id, params, signal) => csv(patient(id) + '/measurements/export', params, signal),
    patientAlertBoard: (id, signal) => alertBoard(patient(id) + '/alerts', signal),
    patientLatestSimulation: async (id, signal, deviceId) => {
      const query = deviceId ? '?' + new URLSearchParams({ deviceId }) : '';
      return (await call(patient(id) + '/latest-simulation' + query, { signal })).run;
    },
    myAlertBoard: signal => alertBoard('me/alerts', signal),
    myLatestSimulation: async signal => (await call('me/latest-simulation', { signal })).run,
    myDevices: signal => list('me/devices', 'devices', signal),
    myPredictions: (signal, params) => page('me/predictions', 'predictions', params, signal),
    modelStatus: signal => call('ml/model-status', { signal }),
    acknowledge: (id, alertId, note, signal) => call(
      patient(id) + '/alerts/' + item(alertId) + '/acknowledgements', { signal, body: { note } }),
    startSimulation: (id, deviceId, scenario, signal) => call(
      patient(id) + '/simulations', { signal, body: { deviceId, scenario } }),
    simulation: (id, runId, signal) => call(patient(id) + '/simulations/' + item(runId), { signal })
  };
}

/** Appends the defined query parameters; Date values are sent as ISO-8601 UTC. */
export function withQuery(path, params = {}) {
  const query = new URLSearchParams();
  for (const [key, value] of Object.entries(params)) {
    if (value === undefined || value === null || value === '') continue;
    query.set(key, value instanceof Date ? value.toISOString() : String(value));
  }
  const text = query.toString();
  return text ? path + '?' + text : path;
}
