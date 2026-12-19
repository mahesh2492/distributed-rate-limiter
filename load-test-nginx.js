import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const BASE_URL = 'http://localhost:8080/api/v1/resource';

const allowed = new Counter('rate_limit_allowed_200');
const blocked = new Counter('rate_limit_blocked_429');
const other = new Counter('rate_limit_other');

export const options = {
  scenarios: {
    // 1) Hot key: 10 VUs share the same default client key (tests atomicity)
    hot_key_atomicity: {
      executor: 'constant-vus',
      vus: 10,
      duration: '15s',
      exec: 'hotKey',
    },
    // 2) Multi-tenant: each VU uses its own X-API-Key (tests throughput)
    multi_tenant: {
      executor: 'constant-vus',
      vus: 10,
      duration: '15s',
      startTime: '17s',
      exec: 'multiTenant',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<100'],
    rate_limit_other: ['count==0'],
  },
};

export function hotKey() {
  const res = http.get(BASE_URL, {
    headers: { 'X-API-Key': 'bench-shared' },
  });
  record(res);
}

export function multiTenant() {
  const res = http.get(BASE_URL, {
    headers: { 'X-API-Key': `bench-user-${__VU}` },
  });
  record(res);
}

function record(res) {
  if (res.status === 200) allowed.add(1);
  else if (res.status === 429) blocked.add(1);
  else other.add(1);

  check(res, {
    'status is 200 or 429': (r) => r.status === 200 || r.status === 429,
  });
}