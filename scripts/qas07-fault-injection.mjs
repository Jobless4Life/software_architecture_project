// QAS-07 fault-injection experiment (Milestone 3, section 2).
// Start the whole prototype first:   docker compose up --build -d
// Then run from the repository root:  node scripts/qas07-fault-injection.mjs
//
// Three faults are injected into the running containers:
//   1. candidate-service crashes   (every process in the container is killed with SIGKILL)
//   2. candidate-db (MySQL) crashes (same, inside the database container)
//   3. candidate-service stalls     (docker pause: TCP connects, nothing answers)
// While each fault lasts, the script keeps calling auth-service and application-service on
// paths that do not need candidate-service, and calls the two commands that do need it.
// Response measure: back within 30 s, dependent requests fail within 2 s, no downtime elsewhere.
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

const AUTH = 'http://localhost:8081';
const CAND = 'http://localhost:8082';
const APP = 'http://localhost:8083';
const ACCEPT = 'application/json;version=1.0';
const JAVA_JOB = '30000000-0000-4000-8000-000000000001';

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const docker = (...args) => execFileSync('docker', args, { encoding: 'utf8' }).trim();
const crash = (container) => {
  // "kill -9 -1" kills every process the caller may signal except the container's init.
  // The main process dies as in a real crash, so the restart policy applies (docker kill would not).
  try { docker('exec', container, 'sh', '-c', 'kill -9 -1'); } catch { /* the exec dies with the container */ }
};
const restarts = (container) => Number(docker('inspect', '-f', '{{.RestartCount}}', container));

async function call(base, method, url, token, json, timeoutMs = 10_000) {
  const headers = { Accept: ACCEPT };
  if (token) headers.Authorization = `Bearer ${token}`;
  if (json) headers['Content-Type'] = ACCEPT;
  const started = performance.now();
  try {
    const res = await fetch(base + url, {
      method, headers, body: json ? JSON.stringify(json) : undefined, signal: AbortSignal.timeout(timeoutMs),
    });
    const text = await res.text();
    return { status: res.status, ms: performance.now() - started, body: text };
  } catch (e) {
    return { status: 0, ms: performance.now() - started, body: String(e) };
  }
}

async function login(email) {
  const r = await call(AUTH, 'POST', '/api/auth/login', null, { email, password: 'password123' });
  if (r.status !== 200) throw new Error(`login failed for ${email}: ${r.status}`);
  return JSON.parse(r.body).accessToken;
}

// Calls that must keep working while candidate-service or its database is down.
function startIndependentProbe(hr) {
  const stats = { total: 0, failed: 0, maxMs: 0 };
  let running = true;
  const loop = async () => {
    while (running) {
      for (const [base, url] of [[AUTH, '/api/auth/me'], [APP, '/api/jobs'], [APP, '/api/applications']]) {
        const r = await call(base, 'GET', url, hr);
        stats.total++;
        stats.maxMs = Math.max(stats.maxMs, r.ms);
        if (r.status !== 200) stats.failed++;
      }
      await sleep(200);
    }
  };
  const done = loop();
  return async () => { running = false; await done; return stats; };
}

async function measureFault(name, inject, recoverWhen, hr, candidateId) {
  console.log(`\n== ${name}`);
  const stopProbe = startIndependentProbe(hr);
  await sleep(1000);
  const t0 = performance.now();
  await inject();
  const dependent = [];
  const unexpected = [];
  let recoveredMs = null;
  while (performance.now() - t0 < 90_000) {
    // A command that needs candidate-service: create an application (ADR-002, fail closed).
    const r = await call(APP, 'POST', '/api/applications', hr, { jobId: JAVA_JOB, candidateId });
    if (r.status === 201) {
      // The dependency answered in time, so the command was correctly accepted. Remove the row so
      // the next attempt is the same test again (otherwise it would be a 409 duplicate).
      await call(APP, 'DELETE', `/api/applications/${JSON.parse(r.body).id}`, hr);
    }
    if (r.status !== 201) dependent.push({ status: r.status, ms: Math.round(r.ms) });
    else { console.log('   201: the dependency answered, so the command was accepted'); unexpected.push(Math.round(performance.now() - t0)); }
    if (await recoverWhen()) { recoveredMs = performance.now() - t0; break; }
    await sleep(500);
  }
  const independent = await stopProbe();
  const failFastMax = Math.max(...dependent.map((d) => d.ms));
  const result = {
    fault: name,
    recoveredSeconds: recoveredMs === null ? null : +(recoveredMs / 1000).toFixed(1),
    dependentRequests: dependent.length,
    acceptedAfterDependencyAnswered: unexpected.length,
    dependentStatuses: [...new Set(dependent.map((d) => d.status))],
    dependentMaxMs: failFastMax,
    dependentMedianMs: dependent.map((d) => d.ms).sort((a, b) => a - b)[Math.floor(dependent.length / 2)],
    independentRequests: independent.total,
    independentFailures: independent.failed,
    independentMaxMs: Math.round(independent.maxMs),
  };
  console.log(result);
  return result;
}

const candidateReady = async (hr) => (await call(CAND, 'GET', '/api/candidates', hr, undefined, 1_000)).status === 200;

const hr = await login('hr@company.com');
// A fresh candidate with no application, so we can prove nothing was saved during the outage.
const created = await call(CAND, 'POST', '/api/candidates', hr, {
  firstName: 'Fault', lastName: `Probe${Date.now()}`, email: `fault.${Date.now()}@example.com`,
});
const candidateId = JSON.parse(created.body).id;
console.log('probe candidate', candidateId);

const results = [];
const svcRestartsBefore = restarts('recruitment-candidate-service');
results.push(await measureFault('1. candidate-service crashes (SIGKILL)',
  async () => crash('recruitment-candidate-service'), () => candidateReady(hr), hr, candidateId));
await sleep(3000);
const dbRestartsBefore = restarts('recruitment-candidate-db');
const svcRestartsMid = restarts('recruitment-candidate-service');
results.push(await measureFault('2. candidate-db (MySQL) crashes (SIGKILL)',
  async () => crash('recruitment-candidate-db'), () => candidateReady(hr), hr, candidateId));
await sleep(3000);
results.push(await measureFault('3. candidate-service stalls for 10 s (docker pause)',
  async () => { docker('pause', 'recruitment-candidate-service'); setTimeout(() => docker('unpause', 'recruitment-candidate-service'), 10_000); },
  () => candidateReady(hr), hr, candidateId));

const leaked = await call(APP, 'GET', `/api/applications?candidateId=${candidateId}`, hr);
// Every acknowledged row was deleted, so any row left was saved behind a failed call.
const orphanRows = JSON.parse(leaked.body).items.length;
const summary = {
  measuredAt: new Date().toISOString(),
  results,
  restarts: {
    candidateServiceAfterCrash: restarts('recruitment-candidate-service') - svcRestartsBefore,
    candidateServiceDuringDbCrash: restarts('recruitment-candidate-service') - svcRestartsMid,
    candidateDbAfterCrash: restarts('recruitment-candidate-db') - dbRestartsBefore,
  },
  applicationsSavedForProbeCandidateDuringOutages: orphanRows,
};
await call(CAND, 'DELETE', `/api/candidates/${candidateId}`, hr);

console.log('\nSummary');
console.log(JSON.stringify(summary, null, 2));
mkdirSync('docs/evidence', { recursive: true });
writeFileSync('docs/evidence/qas07-results.json', JSON.stringify(summary, null, 2));
const ok = results.every((r) => r.recoveredSeconds !== null && r.recoveredSeconds <= 30 && r.dependentMaxMs < 2000 && r.independentFailures === 0)
  && orphanRows === 0;
console.log(ok ? '\nQAS-07 response measure met.' : '\nQAS-07 response measure NOT met.');
process.exit(ok ? 0 : 1);
