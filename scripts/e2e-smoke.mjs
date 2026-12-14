// End-to-end smoke test of the three Milestone 3 use cases against the running stack.
// Start the prototype first (docker compose up --build), then run:  node scripts/e2e-smoke.mjs
// Needs Node 18 or newer (built-in fetch). Exits with code 1 if any step fails.
import { readFile } from 'node:fs/promises';
import { fileURLToPath } from 'node:url';
import path from 'node:path';

const AUTH = process.env.AUTH_URL ?? 'http://localhost:8081';
const CAND = process.env.CANDIDATE_URL ?? 'http://localhost:8082';
const APP = process.env.APPLICATION_URL ?? 'http://localhost:8083';
const ACCEPT = 'application/json;version=1.0';
const INTERVIEWER_ID = '10000000-0000-4000-8000-000000000003';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

let failures = 0;
function check(label, ok, detail = '') {
  console.log(`${ok ? 'PASS' : 'FAIL'}  ${label}${detail ? '  (' + detail + ')' : ''}`);
  if (!ok) failures++;
}

async function call(base, method, url, { token, json, form } = {}) {
  const headers = { Accept: ACCEPT };
  if (token) headers.Authorization = `Bearer ${token}`;
  let body;
  if (json !== undefined) { headers['Content-Type'] = ACCEPT; body = JSON.stringify(json); }
  if (form) body = form;
  const started = performance.now();
  const res = await fetch(base + url, { method, headers, body });
  const ms = Math.round(performance.now() - started);
  const text = await res.text();
  let data = null;
  try { data = text ? JSON.parse(text) : null; } catch { data = text; }
  return { status: res.status, data, ms };
}

async function login(email) {
  const r = await call(AUTH, 'POST', '/api/auth/login', { json: { email, password: 'password123' } });
  check(`login ${email}`, r.status === 200, `HTTP ${r.status}, ${r.ms} ms`);
  return r.data?.accessToken;
}

const run = Date.now();

// Use case A: FR-01, FR-05, FR-06. HR logs in, creates a candidate, uploads a CV.
console.log('\nUse case A: start a candidate');
const hr = await login('hr@company.com');
const cand = await call(CAND, 'POST', '/api/candidates', {
  token: hr, json: { firstName: 'Smoke', lastName: `Test${run}`, email: `smoke.${run}@example.com`, tags: ['java'] },
});
check('HR creates candidate', cand.status === 201, `HTTP ${cand.status}`);
const candidateId = cand.data?.id;
const pdf = await readFile(path.join(root, 'samples', 'cv', 'Alice_Smith_CV.pdf'));
const form = new FormData();
form.append('file', new Blob([pdf], { type: 'application/pdf' }), 'Alice_Smith_CV.pdf');
const cv = await call(CAND, 'POST', `/api/candidates/${candidateId}/cv`, { token: hr, form });
check('HR uploads a real PDF CV', cv.status === 201, `HTTP ${cv.status}, ${cv.ms} ms`);
const badForm = new FormData();
badForm.append('file', new Blob(['#!/bin/sh\necho hi\n'], { type: 'application/pdf' }), 'malware.pdf');
const bad = await call(CAND, 'POST', `/api/candidates/${candidateId}/cv`, { token: hr, form: badForm });
check('A script renamed to .pdf is rejected (QAS-01)', bad.status === 400, `HTTP ${bad.status}, ${bad.ms} ms`);

// Use case B: FR-07, FR-08, FR-09. Create and publish a job, apply, move the stage.
console.log('\nUse case B: open a hire');
const job = await call(APP, 'POST', '/api/jobs', {
  token: hr, json: { title: `Smoke Engineer ${run}`, employmentType: 'FULL_TIME', department: 'QA', tags: ['java'] },
});
check('HR creates job (DRAFT)', job.status === 201, `HTTP ${job.status}`);
const jobId = job.data?.id;
const pub = await call(APP, 'POST', `/api/jobs/${jobId}/publish`, { token: hr });
check('HR publishes job', pub.status === 200 && pub.data?.jobStatus === 'PUBLISHED', `HTTP ${pub.status}`);
const appl = await call(APP, 'POST', '/api/applications', { token: hr, json: { jobId, candidateId } });
check('HR creates application (application-service checks candidate-service)', appl.status === 201, `HTTP ${appl.status}, ${appl.ms} ms`);
const applicationId = appl.data?.id;
const illegal = await call(APP, 'POST', `/api/applications/${applicationId}/stage-changes`, { token: hr, json: { toStage: 'HIRED' } });
check('Illegal move APPLIED -> HIRED is refused', illegal.status === 400, `HTTP ${illegal.status}`);
const screen = await call(APP, 'POST', `/api/applications/${applicationId}/stage-changes`, { token: hr, json: { toStage: 'SCREENING', note: 'smoke' } });
check('HR moves application to SCREENING', screen.status === 201, `HTTP ${screen.status}`);

// Use case C: FR-10, FR-11. Assign an interviewer, interviewer evaluates.
console.log('\nUse case C: interview and evaluate');
const asg = await call(APP, 'POST', `/api/applications/${applicationId}/assignments`, {
  token: hr, json: { userId: INTERVIEWER_ID, assignmentRole: 'INTERVIEWER' },
});
check('HR assigns interviewer (application-service checks auth-service)', asg.status === 201, `HTTP ${asg.status}, ${asg.ms} ms`);
const iv = await login('interviewer@company.com');
const mine = await call(APP, 'GET', '/api/assignments', { token: iv });
check('Interviewer sees the new assignment', mine.status === 200 && mine.data.items.some((a) => a.applicationId === applicationId), `HTTP ${mine.status}`);
const profile = await call(CAND, 'GET', `/api/candidates/${candidateId}`, { token: iv });
check('Interviewer can open the assigned candidate (candidate-service asks application-service)', profile.status === 200, `HTTP ${profile.status}, ${profile.ms} ms`);
const list = await call(CAND, 'GET', '/api/candidates', { token: iv });
check('Interviewer cannot list all candidates (QAS-03)', list.status === 403, `HTTP ${list.status}`);
const ev = await call(APP, 'POST', `/api/applications/${applicationId}/evaluations`, { token: iv, json: { score: 4, feedback: 'Smoke test evaluation' } });
check('Interviewer submits evaluation', ev.status === 201, `HTTP ${ev.status}`);
const evs = await call(APP, 'GET', `/api/applications/${applicationId}/evaluations`, { token: hr });
check('HR sees the evaluation', evs.status === 200 && evs.data.items.length === 1, `HTTP ${evs.status}`);

// Close the hire: OFFER -> HIRED also updates the candidate in candidate-service (ADR-002).
console.log('\nHire (cross-service write)');
const offer = await call(APP, 'POST', `/api/applications/${applicationId}/stage-changes`, { token: hr, json: { toStage: 'OFFER' } });
check('HR moves application to OFFER', offer.status === 201, `HTTP ${offer.status}`);
const hire = await call(APP, 'POST', `/api/applications/${applicationId}/stage-changes`, { token: hr, json: { toStage: 'HIRED' } });
check('HR hires (application-service PATCHes candidate-service)', hire.status === 201, `HTTP ${hire.status}, ${hire.ms} ms`);
const hired = await call(CAND, 'GET', `/api/candidates/${candidateId}`, { token: hr });
check('Candidate talent status is HIRED', hired.data?.talentStatus === 'HIRED', hired.data?.talentStatus);
const parsedDoc = hired.data?.documents?.[0];
check('CV was parsed in the background', parsedDoc?.parseStatus === 'PARSED', parsedDoc?.parseStatus);

// Clean up the records this run created.
await call(APP, 'DELETE', `/api/jobs/${jobId}`, { token: hr });
await call(CAND, 'DELETE', `/api/candidates/${candidateId}`, { token: hr });

console.log(failures === 0 ? '\nAll end-to-end checks passed.' : `\n${failures} check(s) failed.`);
process.exit(failures === 0 ? 0 : 1);
