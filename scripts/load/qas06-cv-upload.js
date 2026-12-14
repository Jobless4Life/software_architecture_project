// QAS-06 load test: 50 HR users upload CV PDFs (up to 5 MB) at the same time.
// Response measure: 95% acknowledged in under 2 s, 99% succeed with no dropped connections
// or HTTP 500, parsed data on the candidate record within 30 s.
//
// Run against the Docker stack (from the repository root, PowerShell or bash):
//   docker run --rm -v "${PWD}:/work" -w /work --network recruitment-platform_default grafana/k6 run scripts/load/qas06-cv-upload.js
import http from 'k6/http';
import { check } from 'k6';
import { Trend, Rate } from 'k6/metrics';

const AUTH = __ENV.AUTH_URL || 'http://auth-service:8081';
const CAND = __ENV.CANDIDATE_URL || 'http://candidate-service:8082';
const ACCEPT = 'application/json;version=1.0';
const USERS = 50;
const UPLOADS_PER_USER = Number(__ENV.UPLOADS_PER_USER || 4);

const smallCv = open('/work/samples/cv/Load_Test_CV_194KB.pdf', 'b'); // 194 KB
const largeCv = open('/work/samples/cv/Load_Test_CV_4MB.pdf', 'b');     // 3.8 MB

const ackSmall = new Trend('cv_ack_small_ms', true);
const ackLarge = new Trend('cv_ack_large_ms', true);
const parsedOnRecord = new Rate('cv_parsed_on_record');
const parseLag = new Trend('cv_parse_lag_ms', true);

export const options = {
  scenarios: {
    hr_users: { executor: 'per-vu-iterations', vus: USERS, iterations: UPLOADS_PER_USER, maxDuration: '5m' },
  },
  thresholds: {
    'http_req_duration{name:upload}': ['p(95)<2000'],   // 95% of uploads acknowledged in under 2 s
    checks: ['rate>0.99'],               // 99% succeed
    cv_parsed_on_record: ['rate>0.99'],  // parsed fields present on the record
  },
  summaryTrendStats: ['min', 'med', 'avg', 'p(90)', 'p(95)', 'p(99)', 'max'],
};

export function setup() {
  const login = http.post(`${AUTH}/api/auth/login`,
    JSON.stringify({ email: 'hr@company.com', password: 'password123' }),
    { headers: { 'Content-Type': 'application/json', Accept: ACCEPT } });
  const token = login.json('accessToken');
  const headers = { Authorization: `Bearer ${token}`, 'Content-Type': ACCEPT, Accept: ACCEPT };
  const run = Date.now();
  const ids = [];
  for (let i = 0; i < USERS; i++) {
    const r = http.post(`${CAND}/api/candidates`, JSON.stringify({
      firstName: 'Load', lastName: `User${i}`, email: `load.${run}.${i}@example.com`,
    }), { headers });
    ids.push(r.json('id'));
  }
  return { token, ids };
}

export default function (data) {
  const candidateId = data.ids[__VU - 1];
  const large = __ITER % 2 === 1;
  const body = {
    file: http.file(large ? largeCv : smallCv, large ? 'large_cv.pdf' : 'cv.pdf', 'application/pdf'),
  };
  const res = http.post(`${CAND}/api/candidates/${candidateId}/cv`, body, {
    headers: { Authorization: `Bearer ${data.token}`, Accept: ACCEPT },
    tags: { size: large ? 'large' : 'small', name: 'upload' },
  });
  (large ? ackLarge : ackSmall).add(res.timings.duration);
  check(res, {
    'status is 201': (r) => r.status === 201,
    'no server error': (r) => r.status < 500,
  });
}

// After the burst: every stored CV must be PARSED, and parsedAt - uploadedAt must be within 30 s.
export function teardown(data) {
  const headers = { Authorization: `Bearer ${data.token}`, Accept: ACCEPT };
  const deadline = Date.now() + 60000;
  let docs = [];
  while (Date.now() < deadline) {
    docs = [];
    for (const id of data.ids) {
      const r = http.get(`${CAND}/api/candidates/${id}`, { headers, tags: { phase: 'verify' } });
      docs = docs.concat(r.json('documents') || []);
    }
    if (docs.every((d) => d.parseStatus !== 'PENDING')) break;
  }
  let worst = 0;
  for (const d of docs) {
    const lag = Date.parse(d.parsedAt) - Date.parse(d.uploadedAt);
    if (d.parseStatus === 'PARSED') worst = Math.max(worst, lag);
    const ok = d.parseStatus === 'PARSED' && lag <= 30000;
    parsedOnRecord.add(ok);
    parseLag.add(lag);
  }
  console.log(`documents=${docs.length} parsed=${docs.filter((d) => d.parseStatus === 'PARSED').length} worstParseLagMs=${worst}`);
  for (const id of data.ids) http.del(`${CAND}/api/candidates/${id}`, null, { headers, tags: { phase: 'verify' } });
}
