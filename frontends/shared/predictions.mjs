
import { careState, panelMarkup } from './connected-views.mjs';
import { escapeHTML as h } from './ui.mjs';

const scoreFormat = new Intl.NumberFormat(undefined, { maximumSignificantDigits: 5 });
const dateFormat = new Intl.DateTimeFormat(undefined, { dateStyle: 'medium', timeStyle: 'short' });

function modelIdentity(row) {
  if (typeof row.modelVersion === 'string' && row.modelVersion) return row.modelVersion;
  return typeof row.modelChecksum === 'string' && row.modelChecksum ? row.modelChecksum.slice(0, 12) : 'Unknown version';
}

function formatTimestamp(date) {
  return Number.isFinite(date.valueOf())
    ? '<time datetime="' + date.toISOString() + '">' + h(dateFormat.format(date)) + '</time>'
    : 'Unavailable';
}

export function predictionRows(rows) {
  const valid = rows.filter(row => Number.isFinite(row.anomalyScore));
  if (!valid.length) return careState('No experimental predictions in the last 24 hours.');
  const chartVersion = modelIdentity(valid[0]);
  const chartRows = valid.filter(row => modelIdentity(row) === chartVersion);
  const min = Math.min(0, ...chartRows.map(row => row.anomalyScore));
  const max = Math.max(min + 1e-9, ...chartRows.map(row => row.anomalyScore));
  return '<div class="prediction-table"><table><caption>Experimental scores. Score bars use the range for ' +
    h(chartVersion) + ' on this page.</caption><thead><tr><th scope="col">Window end</th><th scope="col">Scored at</th><th scope="col">Score</th>' +
    '<th scope="col">Threshold</th><th scope="col">Model</th><th scope="col">Window quality</th></tr></thead><tbody>' +
    valid.map(row => {
      const version = modelIdentity(row);
      const score = scoreFormat.format(row.anomalyScore);
      const bar = version === chartVersion
        ? ' <meter min="' + min + '" max="' + max + '" value="' + row.anomalyScore +
          '" aria-hidden="true"></meter>' : '';
      const windowEnd = Number.isFinite(row.windowEnd) ? new Date(row.windowEnd * 1000) : new Date(NaN);
      const scoredAt = typeof row.createdAt === 'string' ? new Date(row.createdAt) : new Date(NaN);
      return '<tr><th scope="row">' + formatTimestamp(windowEnd) + '</th><td>' +
        formatTimestamp(scoredAt) + '</td><td>' + h(score) + bar +
        '</td><td>' + h(Number.isFinite(row.threshold) ? scoreFormat.format(row.threshold) : 'Unavailable') +
        (row.isAnomaly === true ? ' · Flagged' : '') +
        '</td><td>' + h(version) + '</td><td>Usable signals</td></tr>';
    }).join('') + '</tbody></table></div>';
}

export function mountPredictions(target, { api, load, signal, onSessionExpired }) {
  target.innerHTML = panelMarkup('Experimental anomaly scores',
    'Engineering evaluation only. Rule-based alerts appear in the alerts panel.',
    '<div data-ml-status aria-live="polite">Checking model availability…</div>' +
    '<div data-ml-history aria-live="polite">' + careState('Loading experimental scores…') + '</div>');
  const status = target.querySelector('[data-ml-status]');
  const history = target.querySelector('[data-ml-history]');

  function handleExpired(error) {
    if (!signal.aborted && error.code === 'SESSION_EXPIRED') onSessionExpired(error.message);
  }

  api.modelStatus(signal).then(data => {
    if (signal.aborted) return;
    status.textContent = data.available && typeof data.modelVersion === 'string'
      ? 'Model available · ' + data.modelVersion : 'Model unavailable';
  }).catch(error => {
    handleExpired(error);
    if (!signal.aborted) status.textContent = 'Model status unavailable';
  });

  async function showPage(cursor) {
    history.setAttribute('aria-busy', 'true');
    try {
      const page = await load(signal, { limit: 20, cursor });
      if (signal.aborted) return;
      history.innerHTML = predictionRows(page.rows) + '<div class="care-actions">' +
        (cursor ? '<button type="button" class="button button-outline" data-ml-newest>Newest scores</button>' : '') +
        (page.nextCursor ? '<button type="button" class="button button-outline" data-ml-older>Older scores</button>' : '') +
        '</div>';
      history.querySelector('[data-ml-newest]')?.addEventListener('click', () => showPage(null));
      history.querySelector('[data-ml-older]')?.addEventListener('click', () => showPage(page.nextCursor));
    } catch (error) {
      handleExpired(error);
      if (signal.aborted) return;
      history.innerHTML = careState('Prediction history is temporarily unavailable.') +
        '<button type="button" class="button button-outline" data-ml-retry>Retry scores</button>';
      history.querySelector('[data-ml-retry]').addEventListener('click', () => showPage(cursor));
    } finally {
      if (!signal.aborted) history.removeAttribute('aria-busy');
    }
  }

  history.addEventListener('click', event => {
    if (event.target.tagName === 'BUTTON' && history.getAttribute('aria-busy') === 'true') {
      event.stopImmediatePropagation();
    }
  }, { capture: true });
  showPage(null);
}
