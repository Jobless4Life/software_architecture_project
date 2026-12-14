# Recruitment Platform

Internal hiring workspace for Jobless4Life. Staff sign in as Admin, HR, or Interviewer. Candidates do not have accounts. The system keeps candidate profiles and CVs, job openings, and the hiring pipeline (applications, stage history, interviewer assignments, and evaluations).

Course: CSE4203 Principles of Software Architecture.

## Milestones

- [Project idea](Milestones/Project_Idea_Recruitment_Platform.pdf)
- [Milestone 1](Milestones/Jobless4Life_RecruitmentPlatform.pdf): requirements and quality attribute scenarios
- [Milestone 2](Milestones/Jobless4Life_RecruitmentPlatform_Milestone2.pdf): software architecture document
- [Milestone 3](Milestones/Jobless4Life_RecruitmentPlatform_Milestone3.pdf): architectural prototype, quality evidence, conformance, ADR-009 to ADR-012
- [Milestone 4](Milestones/Jobless4Life_RecruitmentPlatform_Milestone4.pdf): ATAM-style evaluation, technical debt, evolution scenario

## Architecture

Three Java services, each with its own MySQL database, plus a React client. The browser calls each service directly. There is no API gateway and no shared database.

| Service | Port | Database | Owns |
|---------|------|----------|------|
| `auth-service` | 8081 | `auth_db` | Login, LDAP, JWT, account lock |
| `candidate-service` | 8082 | `candidate_db` | Candidates, tags, CV files |
| `application-service` | 8083 | `application_db` | Jobs, applications, stages, assignments, evaluations |
| `frontend` | 5173 | none | Role-aware web client |

- auth-service is the only service that talks to OpenLDAP (the company directory).
- application-service calls the other two before it saves an application, an assignment, or a hire, and rolls back if that call fails (fail closed). A hire is first saved as pending, so if the service stops halfway or gets no answer, the hire is finished automatically afterwards (ADR-012).
- candidate-service asks application-service before it shows a profile or a CV to an interviewer.
- Each service checks the JWT itself. Calls between services time out after 1.5 seconds.
- A CV upload answers as soon as the file is stored; the CV is parsed in the background a moment later (`parseStatus` goes from `PENDING` to `PARSED`).

Inside each service the packages are `controller`, `service`, `domain`, `repository`, and `client`. ArchUnit tests fail the build if a controller uses a repository, or if an outbound HTTP call appears outside `client` and `config`.

Diagrams: deployment view [docs/diagrams/m3-deployment-docker.svg](docs/diagrams/m3-deployment-docker.svg); full list under [Diagrams](#diagrams).

## Run

Prerequisite: Docker Desktop, running. Nothing else.

```bash
docker compose up --build
```

Run it from the repository root. It builds the three services and the web client, starts the three MySQL databases and OpenLDAP, waits until each one is healthy, then starts the services (eight containers). The first build downloads the Maven and npm dependencies and can take 10 to 15 minutes; later starts take about 30 seconds.

- Web client: http://localhost:5173
- APIs: http://localhost:8081, :8082, :8083 (Swagger UI at `/swagger-ui.html` on each)
- Health: `/actuator/health` on each service

Every container has a health check and `restart: unless-stopped`, so a crashed service or database comes back on its own.

The services share one JWT secret, passed in as the `JWT_SECRET` environment variable. It has a development default so the command works as is. To set your own, copy `.env.example` to `.env` next to `compose.yaml` and set a long random value.

Stop with `Ctrl+C` or `docker compose down`. `docker compose down -v` also deletes the data, so the demo data loads again on the next start.

## Demo accounts

Password for every account: `password123`.

| Email | Role |
|-------|------|
| `admin@company.com` | ADMIN |
| `hr@company.com` | HR |
| `interviewer@company.com` | INTERVIEWER |
| `ldap.hr@company.com` | HR, password checked against OpenLDAP |

On first start each service also loads demo data: candidates Alice and Bob, a published job **Java Engineer**, and Alice's application at **INTERVIEW**, assigned to the interviewer.

| Role | What it can do |
|------|----------------|
| `ADMIN` | Register staff (including LDAP-linked accounts), change roles, enable or disable accounts |
| `HR` | Candidates and CVs, jobs, applications, stage changes, interviewer assignment |
| `INTERVIEWER` | See assigned applications only, submit evaluations |

## Tests

From each service folder (`auth-service`, `candidate-service`, `application-service`), with Java 21:

```bash
./mvnw test        # Windows: mvnw.cmd test
```

79 tests (auth-service 24, candidate-service 19, application-service 36): unit tests, ArchUnit layer rules, and integration tests with an in-memory database.

- `CrossServiceIntegrationTest` (application-service) and `CandidateApiIntegrationTest` (candidate-service) replace the other service with a small HTTP stub, so they cross the service boundary for real.
- `AccountLockIntegrationTest` (auth-service) checks that five wrong passwords lock the account.
- `HireRecoveryIntegrationTest` (application-service) checks that an interrupted hire is finished.

### Quality scenario evidence

With the system running (`docker compose up --build`) and Node.js 18+:

| What | Command | Output |
|------|---------|--------|
| End-to-end use cases A, B and C | `node scripts/e2e-smoke.mjs` | one line per check |
| QAS-07 fault injection (service crash, database crash, stall) | `node scripts/qas07-fault-injection.mjs` | `docs/evidence/qas07-results.json` |
| QAS-06 load test, 50 users uploading CVs | `docker run --rm -v "${PWD}:/work" -w /work --network recruitment-platform_default grafana/k6 run scripts/load/qas06-cv-upload.js` | k6 summary with pass/fail thresholds |

The k6 test runs in a container, so k6 does not need to be installed. The results reported in Milestone 3 are in `docs/evidence/`.

## API notes

- Login returns a 15-minute **access token** and a 7-day **refresh token**. `POST /api/auth/refresh` returns a new pair; `POST /api/auth/logout` revokes the refresh token.
- Clients send `Accept: application/json;version=1.0`.
- Pipeline stages move forward only (skips allowed, e.g. APPLIED → INTERVIEW). `HIRED` only from `OFFER`. `DISQUALIFIED` can reopen to `APPLIED`.
- Tags are lowercase, 2–32 characters (letters, digits, hyphens), at most 12 per request.
- Each service creates its schema with Flyway (`src/main/resources/db/migration/`).

### Postman

- `postman/Recruitment-Platform.postman_collection.json` and `postman/Local.postman_environment.json`
- `samples/cv/`: sample CVs for the upload requests

Import both files, select the **Local** environment, and run **Auth → Login** as `hr@company.com`. The token and created IDs are saved automatically for the following requests. Suggested path: create a candidate and upload a CV, publish a job, create an application and move its stage, assign the interviewer, then log in as `interviewer@company.com` and submit an evaluation.

## Diagrams

SVG files in `docs/diagrams/`. The C4 context diagram source (draw.io) is in `Diagram source files/`.

| File | What it shows |
|------|---------------|
| `01-system-overview.svg` | The three databases and how they relate |
| `02-auth-db.svg`, `03-candidate-db.svg`, `04-application-db.svg` | Entity–relationship diagram per database |
| `05-cross-service-links.svg` | UUID links across services (no cross-database foreign keys) |
| `m3-deployment-docker.svg` | Deployment view in Docker Compose |
| `m3-sequence-cv-upload.svg` | CV upload with background parsing (ADR-011) |
| `m3-qas06-chart.svg` | QAS-06 load test results |
| `m4-utility-tree.svg`, `m4-evolution.svg` | Utility tree and evolution scenario |

## Stack

- Java 21, Spring Boot, Flyway, ArchUnit
- MySQL (one database per service), OpenLDAP
- React with Vite and TypeScript, served by nginx
- Docker Compose
- k6 (load test), Postman

## Repository layout

```text
auth-service/          :8081, login, JWT, LDAP
candidate-service/     :8082, candidates, CV upload and parsing
application-service/   :8083, jobs and hiring pipeline
frontend/              :5173, React web client
compose.yaml           the whole system in one command
.env.example           optional JWT_SECRET override
scripts/               end-to-end, fault-injection and load-test scripts
postman/               API collection and environment
samples/cv/            sample CVs
docs/                  diagrams/ (SVG) and evidence/ (raw test results)
Milestones/            project idea and milestone reports (PDF)
Diagram source files/  C4 diagram source (draw.io)
```

## Team

Mahmoud Ahmed, Ahmed Farouk, Abdullah Emad Abdelmoniem, Hanin Maged Gamal, Omar Khaled Yosri.
