# Recruitment Platform

Internal hiring workspace for Jobless4Life. Staff sign in as Admin, HR, or Interviewer. Candidates do not have accounts. The system keeps candidate profiles and CVs, job openings, and the hiring pipeline (applications, stage history, interviewer assignments, and evaluations).

Course write-ups:

- [Project idea](Documents/Project_Idea_Recruitment_Platform.pdf)
- [Milestone 1](Documents/Jobless4Life_RecruitmentPlatform.pdf) — requirements and quality scenarios
- [Milestone 2](Documents/Jobless4Life_RecruitmentPlatform_Milestone2.pdf) — architecture

## Architecture

Three Java services, each with its own MySQL database, plus a React client. The browser calls each service directly. There is no API gateway and no shared database.

| Service | Port | Database | Owns |
|---------|------|----------|------|
| `auth-service` | 8081 | `auth_db` (3307) | Login, LDAP, JWT, account lock |
| `candidate-service` | 8082 | `candidate_db` (3308) | Candidates, tags, CV files |
| `application-service` | 8083 | `application_db` (3309) | Jobs, applications, stages, assignments, evaluations |
| `frontend` | 5173 | none | Role-aware UI |

auth-service is the only service that talks to OpenLDAP. application-service calls the other two before it saves an application, an assignment, or a hire, and it rolls back if that call fails. A hire is first saved as pending, so if the service stops halfway or gets no answer, the hire is finished automatically afterwards. candidate-service asks application-service before it shows a profile or a CV to an interviewer. Each service checks the JWT itself. Outbound calls time out after 1.5 seconds. A CV upload answers as soon as the file is stored; the CV is parsed in the background a moment later (`parseStatus` goes from `PENDING` to `PARSED`).

Deployment view: [docs/diagrams/m3-deployment-docker.svg](docs/diagrams/m3-deployment-docker.svg).

Inside each service the packages are `controller`, `service`, `domain`, `repository`, and `client`. ArchUnit tests fail `mvnw test` if a controller talks to a repository, or if an outbound HTTP call appears outside `client` and `config`.

## Demo accounts

Password for every seeded account: `password123`.

| Email | Role |
|-------|------|
| `admin@company.com` | ADMIN |
| `hr@company.com` | HR |
| `interviewer@company.com` | INTERVIEWER |
| `ldap.hr@company.com` | HR, checked against OpenLDAP |

## Run

There are two ways to run the system. Use one at a time, because they use the same ports.

### Option 1: everything in Docker (one command)

Prerequisite: Docker Desktop, running. Nothing else.

```bash
docker compose up --build
```

Run it from the repository root. It builds the three services and the web client, starts MySQL ×3 and OpenLDAP, waits until each one is healthy, then starts the services. The first build downloads Maven and npm dependencies and takes a few minutes; later starts take about 30 seconds.

- UI: http://localhost:5173
- APIs: http://localhost:8081, :8082, :8083 (Swagger at `/swagger-ui.html`)
- Health: `/actuator/health` on each service

Every container has `restart: unless-stopped`, so a crashed service or database comes back on its own.

The services share one JWT secret, passed in as the `JWT_SECRET` environment variable. It has a development default so the command works as is. For anything beyond a local demo, copy `.env.example` to `.env` next to `compose.yaml` and set a long random value.

Stop with `Ctrl+C` or `docker compose down`. `docker compose down -v` also deletes the data, so the demo seed data loads again on the next start.

### Option 2: services in IntelliJ, databases in Docker (development)

Stop option 1 first: `docker compose down`.

Run the three main classes from IntelliJ (see [IntelliJ](#intellij)). Each service starts its own database container from its own `compose.yaml` (Spring Boot Docker Compose support), and every setting falls back to `localhost`. Then start the web client with `npm run dev` in `frontend/`.

On Windows, `.\scripts\up.ps1` does the same in one step (databases, then one window per service and the web client), and `.\scripts\down.ps1` stops the containers.

## Tests

From each service directory (or right-click `src/test/java` → Run 'All Tests' in IntelliJ):

```bash
./mvnw test        # Windows: .\mvnw.cmd test
```

79 tests (auth-service 24, candidate-service 19, application-service 36): unit tests, ArchUnit layer rules, and integration tests with an in-memory database. `CrossServiceIntegrationTest` (application-service) and `CandidateApiIntegrationTest` (candidate-service) replace the other service with a small HTTP stub, so they cross the service boundary without needing it running. `AccountLockIntegrationTest` (auth-service) checks that five wrong passwords lock the account, and `HireRecoveryIntegrationTest` (application-service) checks that an interrupted hire is finished. The tests need only Java 21.

### Quality-scenario evidence (with option 1 running)

| What | Command | Output |
|------|---------|--------|
| End-to-end use cases A, B, C and the hire | `node scripts/e2e-smoke.mjs` | one line per check |
| QAS-07 fault injection (crash, DB crash, stall) | `node scripts/qas07-fault-injection.mjs` | `docs/evidence/qas07-results.json` |
| QAS-06 load test, 50 users uploading CVs | `docker run --rm -v "${PWD}:/work" -w /work --network recruitment-platform_default grafana/k6 run scripts/load/qas06-cv-upload.js` | k6 summary, pass/fail thresholds |

The scripts need Node.js 18+. The k6 test runs in a container, so k6 itself does not need to be installed. Results from our runs are in `docs/evidence/`.

## Stack

- Java 21, Spring Boot
- MySQL (one database per service)
- OpenLDAP (optional login path in auth-service)
- JWT shared across services
- Swagger / OpenAPI per service
- Postman collection for end-to-end flows

## Services

| Service | App port | DB port | Database | What it does |
|---------|----------|---------|----------|--------------|
| `auth-service` | 8081 | 3307 | `auth_db` | Login, register users, JWT, LDAP |
| `candidate-service` | 8082 | 3308 | `candidate_db` | Candidates, tags, CV upload/parse |
| `application-service` | 8083 | 3309 | `application_db` | Jobs, applications, stages, assignments, evaluations |

Swagger:

- http://localhost:8081/swagger-ui.html
- http://localhost:8082/swagger-ui.html
- http://localhost:8083/swagger-ui.html

API version header used by clients (Postman / Swagger examples):

```http
Accept: application/json;version=1.0
```

## Prerequisites

- Java 21
- Docker Desktop (running)
- IntelliJ IDEA (recommended) or Maven wrapper (`mvnw` / `mvnw.cmd`)
- Postman (optional, for the collection under `postman/`)

## Docker per service (databases + LDAP only, for option 2)

Each service has its own `compose.yaml` with only its infrastructure. The root `compose.yaml` includes these and adds the services themselves (option 1).

From the repo root:

```bash
cd auth-service && docker compose up -d
cd ../candidate-service && docker compose up -d
cd ../application-service && docker compose up -d
```

On Windows PowerShell you can run the same commands one folder at a time.

What starts:

| Container | Port | Notes |
|-----------|------|--------|
| `recruitment-auth-db` | 3307 | MySQL for auth |
| `recruitment-openldap` | 1389 | LDAP users (kept across DB resets) |
| `recruitment-candidate-db` | 3308 | MySQL for candidates |
| `recruitment-application-db` | 3309 | MySQL for jobs/applications |

DB credentials (local only): user `root` / password `root`.

Check containers:

```bash
docker ps
```

Stop infra (keeps data volumes):

```bash
cd auth-service && docker compose stop
cd ../candidate-service && docker compose stop
cd ../application-service && docker compose stop
```

## Run the applications

The one-step start is `docker compose up --build` (see [Run](#run)). To start a single service by hand, start Docker first, then run the apps in this order: auth, candidate, application.

### IntelliJ

Run these main classes:

1. `com.recruitment.authservice.AuthServiceApplication`
2. `com.recruitment.candidateservice.CandidateServiceApplication`
3. `com.recruitment.applicationservice.ApplicationServiceApplication`

### Maven

```bash
cd auth-service && ./mvnw spring-boot:run
cd candidate-service && ./mvnw spring-boot:run
cd application-service && ./mvnw spring-boot:run
```

Windows: use `mvnw.cmd` instead of `./mvnw`.

Spring Boot may also start the related compose file when an app launches (`spring.docker.compose.lifecycle-management=start-and-stop`). Starting compose manually first is still the most reliable approach.

## Database schema (Flyway)

Each service uses **Flyway** to create its schema on startup from SQL files under `src/main/resources/db/migration/`:

| Service | Migration |
|---------|-----------|
| auth-service | `V1__create_auth_schema.sql`, …, `V3__login_lock.sql` |
| candidate-service | `V1__create_candidate_schema.sql`, …, `V3__cv_parse_status.sql` |
| application-service | `V1__create_application_schema.sql`, …, `V4__pending_hires.sql` |

Hibernate is set to `ddl-auto=validate` (it no longer creates tables). Demo seed data still comes from the Java seeders after the schema exists.

If you already had old Docker volumes created before Flyway, recreate them once:

```bash
cd auth-service && docker compose down -v
cd ../candidate-service && docker compose down -v
cd ../application-service && docker compose down -v
```

Then start compose and the apps again.

## Initial data (on first startup)

If the tables are empty, each service inserts starter rows so you can demo without creating everything by hand.

| Area | Seeded data |
|------|-------------|
| Auth | `admin@company.com`, `hr@company.com`, `interviewer@company.com`, `ldap.hr@company.com` — password `password123` |
| Candidates | Alice (`alice@example.com`), Bob (`bob@example.com`) |
| Hiring | Published job **Java Engineer**, Alice’s application at **INTERVIEW**, assigned to the interviewer user |

Useful IDs (stable across restarts as long as you keep the same DB volume):

| Entity | ID |
|--------|----|
| HR user | `10000000-0000-4000-8000-000000000002` |
| Interviewer user | `10000000-0000-4000-8000-000000000003` |
| Alice candidate | `20000000-0000-4000-8000-000000000001` |
| Java Engineer job | `30000000-0000-4000-8000-000000000001` |
| Alice application | `30000000-0000-4000-8000-000000000002` |

LDAP demo user: `ldap.hr@company.com` / `password123` (also exists in OpenLDAP as `ldap.hr`).

## Roles (quick)

| Role | Typical use |
|------|-------------|
| `ADMIN` | Register users (including LDAP-linked accounts) |
| `HR` | Candidates, jobs, applications, assignments, stage changes |
| `INTERVIEWER` | See assigned applications, submit evaluations |

All three apps share the same JWT secret (`JWT_SECRET` in Docker, overridable in `.env`; the `jwt.secret` default in each `application.properties` in IntelliJ). Tokens from auth-service work on the other services.

Login returns a short-lived **access token** (15 minutes) and a **refresh token** (7 days). Use `POST /api/auth/refresh` with `{ "refreshToken": "..." }` to get a new pair. The old refresh token is replaced. Use `POST /api/auth/logout` with the same body to revoke the refresh token (204). Response fields are `accessToken` and `refreshToken` only.

`GET /api/auth/users?role=INTERVIEWER` (HR/ADMIN) lists teammates for assignment pickers — the UI never asks HR to paste UUIDs.

**Tags** on candidates and jobs must be lowercase (2–32 chars, letters/digits/hyphens), max 12 per request. Invalid tags return **400**.

**Pipeline stages** move forward only (skips allowed, e.g. APPLIED → INTERVIEW). `HIRED` only from `OFFER`. `DISQUALIFIED` can reopen to `APPLIED`. No backwards moves.

`application-service` calls auth-service and candidate-service through Spring **HTTP Exchange** interfaces (`AuthApi`, `CandidateApi`).

## Frontend

React app in `frontend/` (Vite + TypeScript).

```bash
cd frontend
npm install
npm run dev
```

Open http://localhost:5173 — CORS is enabled on all three APIs for that origin.

Role-aware workspace: HR/Admin manage candidates, jobs, pipeline, and interviewer assignment by name; Interviewers see assigned applications and submit evaluations; Admin registers team members.

## Postman

Files:

- `postman/Recruitment-Platform.postman_collection.json` — full API flow
- `postman/Local.postman_environment.json` — local URLs + variables
- `samples/cv/` — sample CV PDFs for upload requests (`Alice_Smith_CV.pdf`, `Bob_Jones_CV.pdf`); the `Load_Test_CV_*` files are for the k6 test

Setup:

1. Import the collection and the **Local** environment into Postman.
2. Select environment **Local**.
3. Run **Auth → Login** with `hr@company.com` / `password123`.
4. The login request saves `access_token` and `refresh_token` automatically; other requests use `Authorization: Bearer {{access_token}}`.
5. If the access token expires, run **Auth → Refresh Token**.
6. Run **Auth → Logout** to revoke the refresh token and clear saved tokens.
7. Create/list flows also fill `candidate_id`, `job_id`, `application_id`, etc. when those requests succeed.

Suggested happy path:

1. Login as HR  
2. List candidates / create candidate / upload CV  
3. Create or list jobs → publish if needed  
4. Create application → change stage → assign interviewer  
5. Login as `interviewer@company.com` → **My Assignments** → create evaluation  

For LDAP: use **Auth → Login LDAP** with `ldap.hr@company.com` / `password123`.

## Database architecture

Diagrams in `docs/diagrams/` (open the `.svg` files in a browser or IDE):

| File | What it shows |
|------|----------------|
| `01-system-overview.svg` | Three databases and how they relate |
| `02-auth-db.svg` | `auth_db` ER |
| `03-candidate-db.svg` | `candidate_db` ER |
| `04-application-db.svg` | `application_db` ER |
| `05-cross-service-links.svg` | UUID links across services (no cross-DB FKs) |
| `m3-deployment-docker.svg` | Deployment view in Docker Compose (Milestone 3) |
| `m3-sequence-cv-upload.svg` | CV upload with background parsing (ADR-011) |
| `m3-qas06-chart.svg` | QAS-06 load test results |
| `m4-utility-tree.svg`, `m4-evolution.svg` | Milestone 4 utility tree and evolution scenario |

## Project layout

```text
software_architecture_project/
  auth-service/          # :8081 + compose (MySQL 3307, OpenLDAP 1389)
  candidate-service/     # :8082 + compose (MySQL 3308), CV files under uploads/
  application-service/   # :8083 + compose (MySQL 3309); calls auth + candidate over HTTP
  frontend/              # :5173 React client
  compose.yaml           # option 1: the whole system (includes the per-service compose files)
  .env.example           # copy to .env to set JWT_SECRET for option 1
  scripts/               # e2e-smoke.mjs, qas07-fault-injection.mjs, load/ (k6); up.ps1 / down.ps1 for option 2
  postman/               # collection and local environment
  samples/cv/            # sample CV PDFs used in Postman upload requests
  docs/                  # diagrams/ (SVG) and evidence/ (raw test results)
  Documents/             # project idea and milestone documents (PDF)
  Diagram source files/  # C4 diagram source (draw.io)
  README.md
```

## Troubleshooting

| Problem | What to check |
|---------|----------------|
| App can’t connect to MySQL | `docker ps` — DB container healthy? Ports 3307/3308/3309 free? |
| LDAP login fails | OpenLDAP container up on 1389; use seeded `ldap.hr@company.com` |
| 401 on candidate/application APIs | Login again; paste Bearer token; confirm `jwt.secret` is identical in all three services |
| 403 | Wrong role for that endpoint (e.g. evaluations need interviewer + assignment) |
| application-service 502 | auth-service and/or candidate-service not running, or slower than the 1.5 s timeout |
| Port already allocated on `docker compose up` | Option 2 is still running: stop the Java processes and run `docker compose down` |
| CV stays “reading CV…” | Check candidate-service logs; a parse that was queued when the container was killed is not retried yet (known debt) |
| Port already in use | Stop the old Java process or change `server.port` in that service’s `application.properties` |

CV uploads are stored under `candidate-service/uploads/` in option 2 (gitignored) and in the `cv_uploads` Docker volume in option 1.
