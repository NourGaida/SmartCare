import test from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { problems } from './secret-check.mjs';
const read = path => readFileSync(new URL(path, import.meta.url), 'utf8');

test('four optional values are blank in the example and forwarded only to the API runtime', () => {
  const example = read('../../.env.example');
  const compose = read('../../docker-compose.yml');
  const api = compose.slice(compose.indexOf('  wildfly:'), compose.indexOf('  mongodb:'));
  const remainder = compose.slice(compose.indexOf('  mongodb:'));
  for (const variable of ['VAPID_PUBLIC_KEY', 'VAPID_PRIVATE_KEY', 'VAPID_SUBJECT', 'PUSH_ENDPOINT_ALLOWLIST']) {
    assert.match(example, new RegExp('^' + variable + '=$', 'm'));
    assert.ok(api.includes(variable + ': ${' + variable + ':-}'));
    assert.ok(!remainder.includes(variable));
  }
  assert.doesNotMatch(compose, /trustStore|push-ci|JAVA_TOOL_OPTIONS/);
});

test('release smoke enables an isolated HTTPS fixture, seeds one subscription and observes the actual alert', () => {
  const workflow = read('../../../.github/workflows/ci.yml');
  assert.ok(workflow.includes('-f deploy/tests/push/compose.yml'));
  assert.ok(workflow.includes('bash deploy/tests/push/prepare-ci.sh'));
  assert.ok(workflow.includes('bash deploy/tests/push/release-smoke.sh "$jar" "$user"'));
  assert.ok(workflow.includes('Stop disposable smoke services'));
  const override = read('./compose.yml');
  const apiOnly = override.slice(0, override.indexOf('  push-ci:'));
  assert.match(apiOnly, /trustStore=/); assert.doesNotMatch(override, /wildfly-iam|ports:|disableHostnameVerification/);
  assert.doesNotMatch(read('../../../middleware/api/src/main/java/com/smartcare/api/push/WebPushTransport.java'), /TrustAll|trustAll|setDefault|SSLContext/);
  const smoke = read('./release-smoke.sh');
  assert.match(smoke, /smartcare\/v1\/raw\/sc-ci-001/);
  assert.match(smoke, /db\.push_subscriptions\.countDocuments\(\)!==1/);
  assert.match(smoke, /db\.push_subscriptions\.countDocuments\(\{userId:pro\.userId\}\)!==0/);
  assert.match(smoke, /db\.alerts\.findOne\(\{_id:'\$alert'/);
  assert.equal((smoke.match(/--data-binary/g) || []).length, 1);
});

test('targeted secret checks recognize private material and endpoints without reporting values', () => {
  const value = 'a'.repeat(43);
  assert.ok(problems('deploy/.env.example', 'VAPID_PRIVATE_KEY=' + value).includes('nonempty VAPID environment value'));
  assert.ok(problems('accidental.key', '').includes('key/certificate file'));
  assert.ok(problems('example.md', '-'.repeat(5) + 'BEGIN PRIVATE KEY' + '-'.repeat(5)).includes('PEM material'));
  assert.ok(problems('source.mjs', 'https://fcm.googleapis.com/fcm/send/' + 'x'.repeat(30)).includes('push capability endpoint'));
  assert.deepEqual(problems('deploy/.env.example', 'VAPID_PRIVATE_KEY=\nVAPID_PUBLIC_KEY=\n'), []);
});
