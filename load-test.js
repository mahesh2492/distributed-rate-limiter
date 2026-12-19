import http from 'k6/http';
import { check } from 'k6';
import { Counter } from 'k6/metrics';

const nodes = [
  'http://localhost:8081/api/v1/resource',
  'http://localhost:8082/api/v1/resource',
  'http://localhost:8083/api/v1/resource',
];

const allowedRequests = new Counter('rate_limit_allowed_200');
const blockedRequests = new Counter('rate_limit_blocked_429');
const otherRequests = new Counter('rate_limit_other');

export const options = {
  scenarios: {
    shared_quota_burst: {
      executor: 'constant-vus',
      vus: 10,
      duration: '15s',
    },
  },
  thresholds: {
    http_req_duration: ['p(95)<100'], // 95% of requests under 100ms
    rate_limit_other: ['count==0'],   // no 5xx or connection errors
  },
};

export default function () {
  // Round-robin across all 3 JVM instances
  const url = nodes[(__VU + __ITER) % nodes.length];

  const res = http.get(url);

  if (res.status === 200) {
    allowedRequests.add(1);
  } else if (res.status === 429) {
    blockedRequests.add(1);
  } else {
    otherRequests.add(1);
  }

  check(res, {
    'status is 200 or 429': (r) => r.status === 200 || r.status === 429,
  });
}