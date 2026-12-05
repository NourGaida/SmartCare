// TASK 04: the PWAs ask for bounded windows, page with the server cursor, list open alerts first
// and export through the server CSV route. Mocked HTTP only; no server is started.
import assert from 'node:assert/strict';
import test from 'node:test';
import { readFileSync } from 'node:fs';
import { createCareApi, withQuery } from '../shared/care-api.mjs';
import { connectedAlertBoard } from '../shared/connected-views.mjs';
import { createMeasurementsAdapter } from '../frontoffice/measurements-adapter.mjs';
import { createHistoryModel, historyWindow, mountHistory } from '../frontoffice/history.mjs';

const base = new URL('https://smartcare.test/smartcare/api/');
const reading = at => ({ acquiredAtUtc: at, heartRate: 72, spo2: 97, quality: 'good', reason: null,
  deviceId: 'sc-1', source: 'simulated' });

test('query parameters are sent only when defined, dates as ISO-8601 UTC', () => {
  assert.equal(withQuery('me/alerts', {}), 'me/alerts');
  assert.equal(withQuery('me/alerts', { status: 'open', cursor: null, limit: '' }), 'me/alerts?status=open');
  assert.equal(withQuery('x', { from: new Date(Date.UTC(2026, 11, 5, 10)), limit: 60 }),
    'x?from=2026-12-05T10%3A00%3A00.000Z&limit=60');
});

test('professional measurements are paged with the server cursor', async () => {
  const urls = [];
  const api = createCareApi(base, {}, async url => {
    urls.push(url);
    return Response.json({ measurements: [reading('2026-12-05T10:00:00Z')], window: null, nextCursor: 'abc' });
  });
  const page = await api.patientMeasurements('p 1', undefined, { limit: 60, cursor: 'prev' });
  assert.equal(urls[0].pathname, '/smartcare/api/patients/p%201/measurements');
  assert.equal(urls[0].search, '?limit=60&cursor=prev');
  assert.equal(page.rows.length, 1);
  assert.equal(page.nextCursor, 'abc');
});

test('the alert board lists every open alert first, then the capped history without duplicates', async () => {
  const urls = [];
  const alert = (id, extra = {}) => ({ id, deviceId: 'sc-1', anomalyType: 'LOW_SPO2', status: 'open',
    confirmedAt: '2026-12-05T10:00:00Z', startedAt: null, acknowledgedAt: null, resolvedAt: null, ...extra });
  const old = alert('old-open', { confirmedAt: '2026-10-01T10:00:00Z' });
  const closed = alert('closed', { status: 'resolved', acknowledgedAt: '2026-12-01T10:00:00Z',
    resolvedAt: '2026-12-01T10:05:00Z', note: 'Seen' });
  const api = createCareApi(base, {}, async url => {
    urls.push(url.pathname + url.search);
    return Response.json(url.searchParams.get('status') === 'open'
      ? { alerts: [old], nextCursor: null } : { alerts: [closed, old], nextCursor: null });
  });
  const board = await api.patientAlertBoard('p1');
  assert.deepEqual(urls.sort(), ['/smartcare/api/patients/p1/alerts', '/smartcare/api/patients/p1/alerts?status=open']);
  assert.deepEqual(board.open.map(row => row.id), ['old-open']);
  assert.deepEqual(board.history.map(row => row.id), ['closed']);
  const markup = connectedAlertBoard(board, { acknowledge: true });
  assert.ok(markup.indexOf('Open rule alerts') < markup.indexOf('Alert history'));
  assert.equal((markup.match(/data-ack-alert=/g) || []).length, 1);
  assert.match(markup, /data-ack-alert="old-open"/);
  assert.match(markup, /Note: Seen/);
  assert.match(connectedAlertBoard({ open: [], history: [] }, { patient: true }), /Aucune alerte en cours/);
  const mine = createCareApi(base, {}, async url => {
    urls.push(url.pathname + url.search);
    return Response.json({ alerts: [], nextCursor: null });
  });
  await mine.myAlertBoard();
  assert.ok(urls.includes('/smartcare/api/me/alerts?status=open'));
});

test('the professional export asks the server for CSV of the chosen window', async () => {
  const calls = [];
  const api = createCareApi(base, {}, async (url, request) => {
    calls.push([url, request]);
    return calls.length === 1 ? new Response('timestamp_utc\r\n', { headers: { 'Content-Type': 'text/csv' } })
      : Response.json({ error: 'window_too_large', message: 'The time window cannot exceed 7 days.' }, { status: 400 });
  });
  const to = new Date(Date.UTC(2026, 11, 5, 12));
  const blob = await api.exportPatientMeasurements('p1', { from: new Date(to - 86400000), to });
  assert.equal(await blob.text(), 'timestamp_utc\r\n');
  assert.equal(calls[0][0].pathname, '/smartcare/api/patients/p1/measurements/export');
  assert.equal(calls[0][0].searchParams.get('from'), '2026-12-04T12:00:00.000Z');
  assert.equal(calls[0][1].headers.Accept, 'text/csv');
  assert.equal(calls[0][1].credentials, 'same-origin');
  await assert.rejects(api.exportPatientMeasurements('p1', {}), /cannot exceed 7 days/);
});

test('history windows follow the range and never exceed 7 days', () => {
  const end = Date.UTC(2026, 11, 5, 12);
  assert.deepEqual(historyWindow('1440', end), { from: new Date(end - 86400000), to: new Date(end) });
  assert.equal(historyWindow('10080', end).from.getTime(), end - 7 * 86400000);
  assert.equal(historyWindow('99999', end).from.getTime(), end - 7 * 86400000);
  assert.equal(historyWindow('all', end).from.getTime(), end - 86400000);
  const today = historyWindow('today', end).from;
  assert.equal(today.getHours() + today.getMinutes() + today.getSeconds(), 0);
});

test('the patient adapter sends the window and cursor, surfaces nextCursor and exports through the server', async () => {
  const calls = [];
  const adapter = createMeasurementsAdapter({ apiBaseUrl: base, request: async (url, options) => {
    calls.push([url, options]);
    if (url.pathname.endsWith('/export')) return new Response('csv');
    return Response.json({ measurements: [reading('2026-12-05T10:00:00Z')], nextCursor: 'next-1' });
  } });
  const from = new Date(Date.UTC(2026, 11, 4, 12)), to = new Date(Date.UTC(2026, 11, 5, 12));
  const result = await adapter.getMeasurements({ from, to, cursor: 'c1', patientId: 'forged' });
  assert.equal(calls[0][0].pathname, '/smartcare/api/me/measurements');
  assert.equal(calls[0][0].searchParams.get('from'), from.toISOString());
  assert.equal(calls[0][0].searchParams.get('to'), to.toISOString());
  assert.equal(calls[0][0].searchParams.get('cursor'), 'c1');
  assert.equal(calls[0][0].searchParams.has('patientId'), false);
  assert.equal(result.nextCursor, 'next-1');
  assert.equal(await (await adapter.exportMeasurements({ from, to })).text(), 'csv');
  assert.equal(calls[1][0].pathname, '/smartcare/api/me/measurements/export');
  assert.equal(calls[1][1].headers.Accept, 'text/csv');
  const demo = createMeasurementsAdapter({ mode: 'demo', request: async () => Response.json({ measurements: [] }) });
  await assert.rejects(demo.exportMeasurements(), { code: 'DEMO' });
});

test('loading older readings appends the next server page and stops at the last one', async () => {
  const pages = {
    '': { measurements: [reading('2026-12-05T11:00:00Z'), reading('2026-12-05T11:00:01Z')], nextCursor: 'p2' },
    p2: { measurements: [reading('2026-12-05T10:00:00Z')], nextCursor: null }
  };
  const cursors = [];
  const adapter = createMeasurementsAdapter({ apiBaseUrl: base, request: async url => {
    cursors.push(url.searchParams.get('cursor') ?? '');
    return Response.json(pages[url.searchParams.get('cursor') ?? '']);
  } });
  const model = createHistoryModel(adapter);
  await model.load({ from: new Date(0), to: new Date(1) });
  assert.equal(model.getState().nextCursor, 'p2');
  await model.loadMore();
  assert.deepEqual(cursors, ['', 'p2']);
  assert.equal(model.getState().rows.length, 3);
  assert.equal(model.getState().rows[0].timestamp, Date.parse('2026-12-05T10:00:00Z'));
  assert.equal(model.getState().nextCursor, null);
  await model.loadMore();
  assert.equal(cursors.length, 2);
});

// Minimal DOM boundary built from the real history markup, as in patient-history.test.mjs.
function historyRoot() {
  class Node {
    constructor() { this.dataset = {}; this.handlers = new Map(); this.value = ''; }
    setAttribute() {}
    addEventListener(name, callback) { this.handlers.set(name, callback); }
    removeEventListener(name) { this.handlers.delete(name); }
    async emit(name) { await this.handlers.get(name)?.(); }
  }
  const html = readFileSync(new URL('../frontoffice/index.html', import.meta.url), 'utf8');
  const markup = html.slice(html.indexOf('<section id="view-history"'), html.indexOf('<section id="view-alerts"'));
  const nodes = new Map([...markup.matchAll(/id="([^"]+)"/g)].map(match => ['#' + match[1], new Node()]));
  for (const selector of ['[data-export]', '[data-history-chart="hr"]', '[data-history-chart="spo2"]']) nodes.set(selector, new Node());
  assert.match(markup, /<option value="1440" selected>Last 24 hours<\/option><option value="10080">Last 7 days<\/option>/);
  const range = markup.slice(markup.indexOf('id="history-range"'), markup.indexOf('</select>', markup.indexOf('id="history-range"')));
  assert.doesNotMatch(range, /value="all"/);
  nodes.get('#history-range').value = '1440'; nodes.get('#history-quality').value = 'all';
  const element = new Node();
  element.querySelector = selector => nodes.get(selector) || null;
  return { element, get: selector => nodes.get(selector) };
}

test('the history screen requests its window, pages older readings and exports through the server', async () => {
  const end = Date.UTC(2026, 12 - 1, 5, 12);
  const requests = [];
  const saved = [];
  const adapter = createMeasurementsAdapter({ apiBaseUrl: base, request: async url => {
    requests.push(url);
    if (url.pathname.endsWith('/export')) return new Response('timestamp_utc\r\n');
    return Response.json(url.searchParams.get('cursor')
      ? { measurements: [reading('2026-12-05T09:00:00Z')], nextCursor: null }
      : { measurements: [reading('2026-12-05T11:00:00Z')], nextCursor: 'older' });
  } });
  const root = historyRoot();
  const controller = mountHistory(root.element, { adapter, now: () => end, save: (blob, name) => saved.push(name) });
  await controller.load();
  assert.equal(requests[0].searchParams.get('from'), new Date(end - 86400000).toISOString());
  assert.equal(requests[0].searchParams.get('to'), new Date(end).toISOString());
  assert.equal(root.get('#history-more').hidden, false);
  assert.match(root.get('#history-total').textContent, /^1 selected readings .* older readings available/);
  await root.get('#history-more').emit('click');
  assert.equal(requests[1].searchParams.get('cursor'), 'older');
  assert.match(root.get('#history-total').textContent, /^2 selected readings/);
  assert.equal(root.get('#history-more').hidden, true);
  await root.get('[data-export]').emit('click');
  assert.equal(requests[2].pathname, '/smartcare/api/me/measurements/export');
  assert.equal(requests[2].searchParams.get('from'), new Date(end - 86400000).toISOString());
  assert.deepEqual(saved, ['smartcare-history.csv']);
  root.get('#history-range').value = '10080';
  await root.get('#history-range').emit('change');
  assert.equal(requests[3].searchParams.get('from'), new Date(end - 7 * 86400000).toISOString());
  controller.dispose();
});
