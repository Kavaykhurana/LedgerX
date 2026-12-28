# LedgerX

**[Open the live demo](https://ledgerx-kavay-z7st.onrender.com)** · The free Render instance can take a few minutes to wake up.

A banking simulator for studying concurrent transfers, double-entry accounting and event delivery. All amounts are simulated INR. Use fictional details only. External payments book against a clearing leg and never contact a bank.

[Desktop](docs/dashboard.png) · [Mobile](docs/mobile.png) · [Architecture decisions](docs/decisions.md) · [Interview guide](docs/interview.md) · [Benchmark output](docs/benchmark.txt)

Choose **Explore demo accounts** for a separate two-hour session with three accounts, 16 fictional payments, four beneficiaries and two upcoming transfers. Demo ledger records persist after logout. Ordinary registrations start empty.

![Demo dashboard with spending and savings](docs/dashboard.png)

## Run locally

Install Docker with Compose v2. From the repository root run

```sh
docker compose up --build
```

Open [LedgerX](http://localhost:18080), choose **Create a profile**, open two accounts and deposit ₹100 into one. Use the other account's UUID to transfer ₹20. Check the activity and download the CSV. Open the transfer details to refund it. Reload to confirm that both balances persist.

The first launch creates random secrets in Docker volumes. Keep the keys and database volumes together. Run `docker compose down` to stop without removing storage. Flyway migrates PostgreSQL before Hibernate validates the schema.

| Local endpoint | Purpose |
|---|---|
| [Swagger UI](http://localhost:18080/swagger-ui/index.html) · [OpenAPI](http://localhost:18080/v3/api-docs) | API discovery |
| [Actuator](http://localhost:19091/actuator/health) · [Metrics](http://localhost:19091/actuator/prometheus) | Internal health and metrics |
| [Prometheus](http://localhost:19090) · [Grafana](http://localhost:13000) | Local monitoring with anonymous dashboard viewing |

New registrations always receive CUSTOMER. To try the staff dashboard locally, register a separate fictional profile, then open `docker compose exec postgres psql -U ledgerx` and run the following with its exact lowercase email. Sign out and back in. Use ADMIN in place of COMPLIANCE to test the other staff role. Both have read-only operational access.

```sql
UPDATE users SET role='COMPLIANCE' WHERE email='reviewer@example.org';
SELECT * FROM audit_violations;
```

## Architecture

```mermaid
flowchart LR
  UI[React 19 + TypeScript] -->|HTTPS / REST| API[Spring Boot 4 · Java 21]
  API -->|JDBC + JPA| DB[(PostgreSQL)]
  Worker[Scheduled jobs] -->|claim due rows| DB
  Worker -->|publish outbox| K[Kafka]
  K --> Consumer[Notification listener]
  Consumer --> DB
  Consumer -->|exhausted retries| DLT[Dead letters]
  API -->|limits + notification cache| R[(Redis)]
  API -->|staff analysis only| AI[Spring AI or local rules]
  P[Prometheus] -->|scrape| API
  G[Grafana] --> P
```

The API and workers share one process. PostgreSQL owns balances. Keeping the posting path together avoids a distributed transaction between debit and credit. Spring Data JPA and Hibernate manage versioned schedules. Spring JDBC makes lock order and accounting SQL explicit. Maven builds the service with Lombok. Vite builds the same-origin client.

```mermaid
erDiagram
  USERS ||--o{ ACCOUNTS : owns
  USERS ||--o{ REFRESH_SESSIONS : authenticates
  USERS ||--o{ BENEFICIARIES : saves
  USERS ||--o{ SCHEDULES : plans
  USERS ||--o{ AUDIT : acts
  ACCOUNTS ||--o{ PAYMENTS : initiates
  PAYMENTS ||--|{ POSTINGS : balances
  ACCOUNTS o|--o{ POSTINGS : receives
  PAYMENTS ||--o| OUTBOX : queues
  PAYMENTS ||--o{ NOTIFICATIONS : generates
  USERS ||--o{ NOTIFICATIONS : reads
```

### Payment lifecycle

1. Validate the authenticated owner, amount (₹0.01–₹100,000), destination and UUID idempotency key. Retry an uncertain response with the same key and payload. A changed payload returns 409.
2. Under READ COMMITTED, serialize a customer's key using an advisory transaction lock. Lock account rows in UUID order, apply a conditional debit and credit using decimal arithmetic. The database rejects negative balances and requires two immutable, offsetting postings at commit. A null account represents clearing.
3. Commit the POSTED payment, postings, audit digest and event together. A refund or reversal adds compensating entries and moves the original to REFUNDED or REVERSED. Customers cannot recall another customer's funds.
4. Workers claim pending rows with SKIP LOCKED. Kafka acknowledgement precedes marking sent. Unique payment/user pairs absorb replay. Three retries precede the dead-letter topic. Inspect failures before replaying a corrected payment ID. Browser notifications poll every ten seconds.
5. The staff dashboard compares balances with posting totals. Schedules support once, daily and weekly transfers in UTC. Missed periods are skipped after one execution. Review failed schedules before creating replacements.

## API and security

See the [request and response contract](CONTRACT.md). Register or log in with JSON email and password at `POST /api/auth/register` or `/api/auth/login`. Send the returned accessToken as a Bearer token. For example, after setting TOKEN and ACCOUNT locally

```sh
curl -fsS http://localhost:18080/api/payments \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $(uuidgen)" \
  -H 'Content-Type: application/json' \
  -d "{\"kind\":\"DEPOSIT\",\"accountId\":\"$ACCOUNT\",\"amount\":100.00}"
```

BCrypt protects passwords. JWTs expire after five minutes. The HttpOnly SameSite Strict refresh cookie rotates within a seven-day family, or two hours for demo sessions. Reusing a spent token revokes its family. Production enables Secure cookies. API access is same-origin and stateless. Staff cannot use customer endpoints. Correlation IDs connect responses to structured request logs. Per-IP limits are 30 combined login, registration and demo session requests and 600 other API requests per minute. Treat the management port as private.

Optional Google OIDC requires client credentials and a registered callback at `/login/oauth2/code/google` on the application origin. Configure both Google variables from [.env.example](.env.example) in the app process. Do not commit secrets. OAuth accounts are matched by Google subject, never silently linked to a password account.

Staff can query the latest 50 payments of at least ₹50,000. Local rules filter by payment kind and summarize gross amounts and statuses. With OPENAI_API_KEY set, Spring AI sends the question and kind, amount and status fields to OpenAI. Avoid identifiers in questions. Structured results are validated and provider failures fall back to rules. No model has transaction tools or approval rights.

## Verification

See the [deep test report](docs/deep-test-report.md) for the full feature matrix, reproduced defects, fixes and external-service limits.

Use Java 21, Docker and Node 24. The integration suite launches an isolated PostgreSQL 16 Testcontainer and a real HTTP server. Do not point LEDGER_TEST_URL at shared data.

```sh
./mvnw -B -ntp clean verify
docker compose up -d --build --wait
(cd frontend && npm ci && npm audit && npm run build && npx playwright install chromium && BASE_URL=http://127.0.0.1:18080 npm run e2e)
docker compose run --rm --no-deps k6
```

Nineteen JUnit 5 tests cover concurrent overspending, journal balance, rollback, replay, staff roles, refresh reuse, throttling, authorization, scheduled execution, reconciliation, fallback analysis and mocked broker/database failures. Mockito isolates failed sends and consumer errors. Two Playwright projects exercise registration, deposits, overdraft rejection, transfer, refund, session restoration, CSV download and logout on desktop and a 375 px viewport.

### Measured local results

Docker Desktop, Java 21 application container, PostgreSQL 16, Redis 7 and Kafka 4.1.1. Four k6 virtual users each made 20 transfers from a shared funded account, reading balances after every write. The short run includes setup and teardown. These are observed rates, not sustained capacity or Render measurements.

| Metric | Result |
|---|---:|
| Posted transfers | 80 at 105.67/s |
| Transfer p50 / p95 / p99 | 12.05 / 23.27 / 34.25 ms |
| HTTP requests | 165 at 217.94/s |
| HTTP failures | 0 of 165 |
| Final balances | ₹0 source, ₹80 destination |

All conservation checks passed. In a separate simultaneous-start regression, 12 workers competed for ₹10 in ₹1 increments. Exactly ten succeeded and two received insufficient-funds errors. See [raw k6 output](docs/benchmark.txt) and [test source](src/test/java/io/ledgerx/LedgerTest.java).

## Deployment

Connect the repository as a Render Blueprint using [render.yaml](render.yaml). Review the free PostgreSQL and Docker service plan before applying. The blueprint generates a signing secret, injects database credentials and uses the generated PGHOST and PGDATABASE values. The React bundle ships in the application image. Verify the health path `/api/auth/options` and register a fictional customer to check database writes.

GitHub Actions runs verification on pull requests and main pushes. Render is configured to deploy after passing checks. The optional version-tag release job requires a RENDER_DEPLOY_HOOK secret in the production environment. Leave it unset unless using tag releases.

The free profile uses in-transaction notifications and an in-process rate limiter. It does not provision Kafka, Redis or monitoring. A sleeping process cannot run schedules until it wakes. Free database storage is temporary. Use Compose for the distributed workflow. For a persistent deployment, provision an always-on process and backed-up database, configure authenticated brokers and Redis with TLS, then enable LEDGER_EVENTS and LEDGER_REDIS.

## Limits and next steps

- A single audit-chain lock serializes appends. A database owner could rewrite the chain. Anchor digests outside PostgreSQL for stronger evidence.
- Large histories and statements load into memory. Add keyset pagination and streaming before increasing volumes.
- Polling introduces notification lag. Add server-sent events for low-latency delivery and monitor old outbox rows.
- The risk threshold is a demonstration heuristic. Staff must evaluate findings. Add reviewed case management and independent approvals before expanding scope.
- This simulator has no real settlement, KYC or regulatory certification. Do not enter real financial data.
