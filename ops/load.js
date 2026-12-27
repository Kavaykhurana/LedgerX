import http from 'k6/http';
import { check, fail } from 'k6';
import { Trend, Counter } from 'k6/metrics';

const api = (__ENV.BASE_URL || 'http://127.0.0.1:18080') + '/api';
const vus = Number(__ENV.VUS || 4);
const iterations = Number(__ENV.COUNT || 20);
const transfers = new Counter('transfers_posted');
const latency = new Trend('transfer_latency', true);

export const options = {
  scenarios: { shared_account: { executor: 'per-vu-iterations', vus, iterations } },
  summaryTrendStats: ['avg', 'p(50)', 'p(95)', 'p(99)', 'max'],
  thresholds: {
    checks: ['rate==1'],
    http_req_failed: ['rate==0'],
    transfers_posted: ['count==' + vus * iterations],
  },
};

function post(path, payload, headers) {
  const response = http.post(api + path, JSON.stringify(payload), {
    headers: { ...headers, 'Content-Type': 'application/json' },
  });
  if (!check(response, { [path + ' accepted']: r => r.status === 200 }))
    fail(path + ' HTTP ' + response.status);
  return response;
}

export function setup() {
  const token = post('/auth/register', {
    email: crypto.randomUUID() + '@example.org', password: crypto.randomUUID(),
  }).json('accessToken');
  const headers = { Authorization: 'Bearer ' + token };
  const accountId = post('/accounts', { name: 'Source' }, headers).json('id');
  const targetId = post('/accounts', { name: 'Destination' }, headers).json('id');
  post('/payments', { kind: 'DEPOSIT', accountId, amount: vus * iterations },
    { ...headers, 'Idempotency-Key': crypto.randomUUID() });
  return { headers, accountId, targetId };
}

function balances(headers) {
  const response = http.get(api + '/accounts', { headers });
  if (!check(response, { 'read balances': r => r.status === 200 })) fail('Read failed');
  return response.json();
}

export default function ({ headers, accountId, targetId }) {
  const result = post('/payments', { kind: 'TRANSFER', accountId, targetId, amount: 1 },
    { ...headers, 'Idempotency-Key': crypto.randomUUID() });
  latency.add(result.timings.duration);
  if (check(result, { 'posted': r => r.json('status') === 'POSTED' })) transfers.add(1);
  check(balances(headers), {
    'total conserved': rows => rows.reduce((sum, a) => sum + Number(a.balance), 0) === vus * iterations,
  });
}

export function teardown({ headers, accountId, targetId }) {
  check(balances(headers), {
    'exact final balances': rows =>
      rows.find(a => a.id === accountId).balance == 0 &&
      rows.find(a => a.id === targetId).balance == vus * iterations,
  });
}
