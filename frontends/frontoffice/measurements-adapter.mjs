// Provisional API contract: change this single conversion when Person B confirms the DTO.
export class MeasurementHistoryError extends Error {
  constructor(code, message) { super(message); this.code = code; }
}

export function normalizeMeasurements(payload) {
  const measurements = Array.isArray(payload) ? payload : payload?.measurements;
  const invalid = () => { throw new MeasurementHistoryError('FORMAT', 'The measurement API returned an unsupported response. Please retry.'); };
  if (!Array.isArray(measurements)) invalid();
  return measurements.map(item => {
    if (!item || typeof item.acquiredAtUtc !== 'string' ||
        !/(Z|[+-]\d{2}:\d{2})$/.test(item.acquiredAtUtc)) invalid();
    const timestamp = Date.parse(item.acquiredAtUtc);
    if (!Number.isFinite(timestamp) || !['good', 'invalid'].includes(item.quality) ||
        ![item.heartRate, item.spo2].every(value => value === null || (typeof value === 'number' && Number.isFinite(value))) ||
        (item.quality === 'good' && (item.heartRate === null || item.spo2 === null))) invalid();
    return {
      timestamp,
      hr: item.quality === 'good' ? item.heartRate : null,
      spo2: item.quality === 'good' ? item.spo2 : null,
      quality: item.quality,
      reason: typeof item.reason === 'string' ? item.reason : null,
      deviceId: typeof item.deviceId === 'string' ? item.deviceId : '',
      source: typeof item.source === 'string' ? item.source : 'server'
    };
  }).sort((a, b) => a.timestamp - b.timestamp);
}

export function createMeasurementsAdapter({
  mode = 'server',
  apiBaseUrl = new URL('../../api/', import.meta.url),
  exampleUrl = new URL('./fixtures/measurement-history.json', import.meta.url),
  request = globalThis.fetch
} = {}) {
  if (!['server', 'demo'].includes(mode)) throw new Error('Unknown measurement history mode.');
  const url = mode === 'server' ? new URL('me/measurements', apiBaseUrl) : new URL(exampleUrl);
  // Server mode only: the window, page size and cursor of GET /me/measurements. The session
  // alone decides whose readings these are; no patient identifier is ever sent.
  const query = (path, params) => {
    const target = new URL(path, apiBaseUrl);
    for (const [key, value] of Object.entries(params)) {
      if (value !== undefined && value !== null && value !== '') {
        target.searchParams.set(key, value instanceof Date ? value.toISOString() : String(value));
      }
    }
    return target;
  };
  return {
    mode,
    async getMeasurements({ signal, from, to, limit, cursor } = {}) {
      const target = mode === 'server' ? query('me/measurements', { from, to, limit, cursor }) : url;
      let response;
      try {
        response = await request(target, {
          method: 'GET', headers: { Accept: 'application/json' },
          credentials: mode === 'server' ? 'same-origin' : 'omit',
          cache: 'no-store', redirect: 'error', signal
        });
      } catch (error) {
        if (error.name === 'AbortError') throw error;
        throw new MeasurementHistoryError('NETWORK',
          mode === 'server' ? 'Measurement history is unavailable. Check your connection and retry.' :
            'The fictional JSON example is unavailable. Connect to the static server and retry.');
      }
      if (mode === 'server' && response.status === 401) {
        throw new MeasurementHistoryError('SESSION_EXPIRED', 'Your session has expired. Sign in again.');
      }
      if (!response.ok) {
        throw new MeasurementHistoryError('HTTP',
          (mode === 'server' ? 'Measurement history API is unavailable' : 'The fictional JSON example is unavailable') +
          ' (HTTP ' + response.status + '). Please retry.');
      }
      let payload;
      try { payload = await response.json(); }
      catch { throw new MeasurementHistoryError('FORMAT', 'The measurement API returned invalid JSON. Please retry.'); }
      const nextCursor = mode === 'server' && typeof payload?.nextCursor === 'string' ? payload.nextCursor : null;
      return { rows: normalizeMeasurements(payload), origin: mode, nextCursor };
    },
    // CSV of one window (at most 7 days), built and streamed by the server.
    async exportMeasurements({ signal, from, to } = {}) {
      if (mode !== 'server') throw new MeasurementHistoryError('DEMO', 'The demo exports its readings in the browser.');
      let response;
      try {
        response = await request(query('me/measurements/export', { from, to }), {
          method: 'GET', headers: { Accept: 'text/csv' }, credentials: 'same-origin',
          cache: 'no-store', redirect: 'error', signal
        });
      } catch (error) {
        if (error.name === 'AbortError') throw error;
        throw new MeasurementHistoryError('NETWORK', 'The export is unavailable. Check your connection and retry.');
      }
      if (response.status === 401) {
        throw new MeasurementHistoryError('SESSION_EXPIRED', 'Your session has expired. Sign in again.');
      }
      if (!response.ok) {
        const data = await response.json().catch(() => null);
        throw new MeasurementHistoryError('HTTP', data?.message || 'The export is unavailable (HTTP ' + response.status + '). Please retry.');
      }
      return response.blob();
    }
  };
}
