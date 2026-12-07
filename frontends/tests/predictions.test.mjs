
import { strict as assert } from 'node:assert';
import { readFile } from 'node:fs/promises';
import { test } from 'node:test';

import { createCareApi } from '../shared/care-api.mjs';
import { predictionRows } from '../shared/predictions.mjs';

test('prediction and model requests use authenticated, uncached portal routes', async () => {
  const requests = [];
  const api = createCareApi('https://test.invalid/smartcare/api/', {}, async (url, options) => {
    requests.push([url, options]);
    const response = url.pathname.endsWith('model-status')
      ? { available: false } : { predictions: [], nextCursor: 'old' };
    return Response.json(response);
  });
  const signal = new AbortController().signal;
  assert.equal((await api.myPredictions(signal, { limit: 20 })).nextCursor, 'old');
  await api.patientPredictions('patient/b', signal, { cursor: 'older' });
  assert.equal((await api.modelStatus(signal)).available, false);
  assert.deepEqual(requests.map(([url]) => url.pathname), [
    '/smartcare/api/me/predictions', '/smartcare/api/patients/patient%2Fb/predictions', '/smartcare/api/ml/model-status'
  ]);
  for (const [, options] of requests) {
    assert.equal(options.cache, 'no-store');
    assert.equal(options.credentials, 'same-origin');
    assert.equal(options.signal, signal);
  }
});

test('experimental score table escapes versions and scales only rows from one model', () => {
  const markup = predictionRows([
    { anomalyScore: 0.8, threshold: 0.4, windowEnd: 1770000000, modelVersion: '<test>' },
    { anomalyScore: 9, threshold: 0.5, windowEnd: 1770000001, modelVersion: 'another-version' }
  ]);
  assert.match(markup, /&lt;test&gt;/);
  assert.match(markup, /<time datetime=/);
  assert.equal((markup.match(/<meter/g) || []).length, 1);
  assert.match(predictionRows([]), /No experimental predictions/);
});

test('portal service workers cache prediction JavaScript only', async () => {
  for (const portal of ['frontoffice', 'backoffice']) {
    const worker = await readFile(new URL('../' + portal + '/sw.js', import.meta.url), 'utf8');
    assert.match(worker, /'\.\.\/shared\/predictions\.mjs'/);
    assert.match(worker, /if \(!STATIC\.includes\(target\)\) return/);
    assert.doesNotMatch(worker, /['"][^'"]*(?:api\/|model-status)[^'"]*['"]/);
  }
});
