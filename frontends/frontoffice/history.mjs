import { chartMarkup, downloadCSV, escapeHTML as h, formatTime, saveBlob } from '../shared/ui.mjs';
import { paginate } from '../shared/domain.mjs';

const MAX_WINDOW_MINUTES = 7 * 24 * 60;
const DEFAULT_WINDOW_MINUTES = 24 * 60;

export function createHistoryModel(adapter, { onChange = () => {}, onSessionExpired = () => {} } = {}) {
  let state = { status: 'idle', rows: [], origin: adapter.mode, error: '', nextCursor: null, loadingMore: false };
  let revision = 0, pending = null, query = {};
  const set = value => { state = { ...state, ...value }; onChange(state); };
  const fail = error => {
    if (error.code === 'SESSION_EXPIRED') {
      set({ status: 'expired', rows: [], error: error.message, nextCursor: null, loadingMore: false });
      onSessionExpired(error.message);
    } else set({ status: 'error', rows: [], error: error.message, nextCursor: null, loadingMore: false });
  };
  return {
    getState: () => state,
    // window: { from, to } for the server; omitted, the server applies its default (last 24 h).
    async load(window = {}) {
      const current = ++revision;
      pending?.abort(); pending = new AbortController();
      query = window;
      set({ status: 'loading', rows: [], error: '', nextCursor: null, loadingMore: false });
      try {
        const result = await adapter.getMeasurements({ ...window, signal: pending.signal });
        if (current !== revision) return;
        set({ status: result.rows.length ? 'ready' : 'empty', rows: result.rows, origin: result.origin,
          nextCursor: result.nextCursor ?? null });
      } catch (error) {
        if (current !== revision) return;
        fail(error);
      }
    },
    // Next server page of the same window: older readings, appended in chronological order.
    async loadMore() {
      if (!state.nextCursor || state.status !== 'ready' || state.loadingMore) return;
      const current = revision;
      set({ loadingMore: true });
      try {
        const result = await adapter.getMeasurements({ ...query, cursor: state.nextCursor, signal: pending?.signal });
        if (current !== revision) return;
        set({ rows: [...result.rows, ...state.rows].sort((a, b) => a.timestamp - b.timestamp),
          nextCursor: result.nextCursor ?? null, loadingMore: false });
      } catch (error) {
        if (current !== revision) return;
        fail(error);
      }
    },
    reset() {
      ++revision; pending?.abort(); pending = null; query = {};
      set({ status: 'idle', rows: [], error: '', nextCursor: null, loadingMore: false });
    }
  };
}

export function historyStatus(state) {
  return {
    originLabel: state.origin === 'demo'
      ? 'FICTIONAL DEMO · JSON example response, fixed example dates. No server health data.'
      : 'Measurements saved to your account.',
    message: {
      idle: 'Sign in to load measurement history.',
      loading: 'Loading measurements…',
      ready: '',
      empty: 'No measurements are available yet.',
      error: state.error,
      expired: 'Your session has expired. Returning to sign in…'
    }[state.status],
    canRetry: state.status === 'error',
    showContent: state.status === 'ready'
  };
}

export function selectHistoryRows(rows, { range = 'all', quality = 'all', end = Date.now() } = {}) {
  let start = 0;
  if (range === 'today') { const date = new Date(end); date.setHours(0, 0, 0, 0); start = date.getTime(); }
  else if (range !== 'all') start = end - Number(range) * 60000;
  return rows.filter(row => (range === 'all' || (row.timestamp >= start && row.timestamp <= end)) &&
    (quality === 'all' || row.quality === quality));
}

// The server window for a range option: today since local midnight, otherwise the last N
// minutes, never more than 7 days (the API refuses longer windows).
export function historyWindow(range, end) {
  const start = new Date(end);
  if (range === 'today') start.setHours(0, 0, 0, 0);
  else {
    const minutes = Number(range) > 0 ? Math.min(Number(range), MAX_WINDOW_MINUTES) : DEFAULT_WINDOW_MINUTES;
    start.setTime(end - minutes * 60000);
  }
  return { from: start, to: new Date(end) };
}

export function mountHistory(element, { adapter, onSessionExpired, now = () => Date.now(), save = saveBlob }) {
  const $ = selector => element.querySelector(selector);
  // Server mode: the server applies the time window and pages; the browser filters quality only.
  // Demo mode: the fictional rows are filtered in the browser, as before.
  const server = adapter.mode === 'server';
  let page = 1, end = now(), window = null;
  let selected = [];
  const model = createHistoryModel(adapter, { onChange: render, onSessionExpired });
  const listeners = [];
  function listen(target, event, callback) {
    if (!target) return;
    target.addEventListener(event, callback);
    listeners.push(() => target.removeEventListener(event, callback));
  }
  function render(state) {
    const status = historyStatus(state);
    element.setAttribute('aria-busy', String(state.status === 'loading'));
    element.dataset.historyState = state.status;
    $('#history-origin').textContent = status.originLabel;
    $('#history-message').textContent = status.message;
    $('#history-feedback').hidden = !status.message;
    $('#history-retry').hidden = !status.canRetry;
    $('#history-refresh').disabled = state.status === 'loading';
    $('#history-content').hidden = !status.showContent;
    selected = selectHistoryRows(state.rows, server
      ? { range: 'all', quality: $('#history-quality').value }
      : { range: $('#history-range').value, quality: $('#history-quality').value, end });
    $('[data-export]').disabled = !status.showContent || (!server && !selected.length);
    const more = $('#history-more');
    if (more) {
      more.hidden = !(server && status.showContent && state.nextCursor);
      more.disabled = Boolean(state.loadingMore);
    }
    const current = paginate(selected, page);
    page = current.page;
    $('#history-body').innerHTML = current.rows.length ? current.rows.map(reading =>
      '<tr><td>' + h(formatTime(reading.timestamp)) + '</td><td>' + h(reading.hr == null ? '—' : reading.hr + ' bpm') +
      '</td><td>' + h(reading.spo2 == null ? '—' : reading.spo2 + '%') + '</td><td>' +
      '<span class="status-chip' + (reading.quality !== 'good' ? ' warning' : '') + '">' +
      h(reading.quality === 'good' ? 'Good signal' : 'Invalid signal') +
      '</span></td><td>' + h(reading.source) + '</td></tr>').join('') :
      '<tr><td colspan="5">No readings match these filters.</td></tr>';
    $('#history-total').textContent = selected.length + ' selected readings · oldest to newest' +
      (server && state.nextCursor ? ' · older readings available' : '');
    $('#page-label').textContent = 'Page ' + current.page + ' of ' + current.pages;
    $('#previous-page').disabled = current.page <= 1;
    $('#next-page').disabled = current.page >= current.pages;
    const chartEnd = selected.length ? selected[selected.length - 1].timestamp + 1000 : end;
    const chartStart = selected.length ? selected[0].timestamp - 1000 : chartEnd - 900000;
    for (const metric of ['hr', 'spo2']) {
      $('[data-history-chart="' + metric + '"]').innerHTML = status.showContent
        ? chartMarkup(selected, metric, chartEnd, Math.max(1000, chartEnd - chartStart) / 60000) : '';
    }
  }
  async function load() {
    page = 1;
    end = now();
    window = server ? historyWindow($('#history-range').value, end) : null;
    await model.load(window ?? {});
    const state = model.getState();
    if (!server && state.origin === 'demo' && state.rows.length) end = state.rows[state.rows.length - 1].timestamp;
    render(state);
  }
  async function exportSelection() {
    if (!server) {
      if (selected.length) downloadCSV(selected, 'smartcare-history.csv');
      return;
    }
    try {
      save(await adapter.exportMeasurements(window), 'smartcare-history.csv');
    } catch (error) {
      if (error.code === 'SESSION_EXPIRED') { onSessionExpired?.(error.message); return; }
      $('#history-message').textContent = error.message;
      $('#history-feedback').hidden = false;
    }
  }
  listen($('#history-range'), 'change', () => {
    page = 1;
    if (server) return load();
    render(model.getState());
  });
  listen($('#history-quality'), 'change', () => { page = 1; render(model.getState()); });
  listen($('#history-retry'), 'click', load);
  listen($('#history-refresh'), 'click', load);
  listen($('#history-more'), 'click', async () => { await model.loadMore(); render(model.getState()); });
  listen($('#previous-page'), 'click', () => { --page; render(model.getState()); });
  listen($('#next-page'), 'click', () => { ++page; render(model.getState()); });
  listen($('[data-export]'), 'click', exportSelection);
  render(model.getState());
  return {
    load,
    reset() {
      page = 1; $('#history-range').value = String(DEFAULT_WINDOW_MINUTES); $('#history-quality').value = 'all';
      model.reset();
    },
    dispose() { model.reset(); listeners.forEach(remove => remove()); }
  };
}
