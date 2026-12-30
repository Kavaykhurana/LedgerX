<div align="center">

# LedgerX

**A banking simulator for tracing money from a payment request to a balanced journal.**

[![Verification](https://github.com/Kavaykhurana/LedgerX/actions/workflows/verify.yml/badge.svg?branch=main)](https://github.com/Kavaykhurana/LedgerX/actions/workflows/verify.yml)
![Java 21](https://img.shields.io/badge/Java-21-254869)
![Spring Boot 4](https://img.shields.io/badge/Spring_Boot-4-397737)
![PostgreSQL 16](https://img.shields.io/badge/PostgreSQL-16-345B80)
![React 19](https://img.shields.io/badge/React-19-12637B)

**[Open the live demo](https://ledgerx-kavay-z7st.onrender.com)** · [Quick start](#run-locally) · [API contract](CONTRACT.md) · [Design decisions](docs/decisions.md) · [Test report](docs/deep-test-report.md)

</div>

![LedgerX overview with three accounts, four weeks of spending and an upcoming payment](docs/dashboard.png)

> [!NOTE]
> Use fictional details only. LedgerX simulates INR transfers and never contacts a bank. The free Render instance can take a few minutes to wake up.

## Try it in a minute

Choose **Explore demo accounts** for a two-hour session with ₹66,337.70 across three accounts, 16 payments, four beneficiaries and two upcoming transfers. Each session gets a separate dataset. Its ledger entries remain in the database after sign-out.

1. **Find a payment.** Open Activity, search for `Orchard` and choose External. Three grocery payments match. Open Details on the ₹643.80 payment to print a receipt or save it as a PDF.
2. **Follow both sides.** Clear the filters and search for `Train ticket`. Select Everyday to see a ₹3,000 debit, then Travel Savings to see the matching credit. All accounts shows the movement once with no net change.
3. **Check a refund.** Open the transfer details and choose Refund. The original stays in history. A new entry moves the money back. Download **Full statement** to compare the signed entries across all accounts.

[Mobile overview](docs/mobile.png) · [Filtered payment history](docs/activity.png) · [Recorded load test](docs/benchmark.txt)

## What you can do

| Workspace | Available actions |
| --- | --- |
| Customer | Register, open accounts, deposit or withdraw simulated cash, transfer funds and pay saved beneficiaries |
| Activity | Search by name, reference, amount or payment ID. Combine account, type and status filters. Inspect receipts, refund or reverse eligible payments and export a full CSV |
| Schedules | Plan one-time, daily or weekly transfers, cancel active instructions and check execution status |
| Staff | Review reconciliation differences, alerts and audit events. Summarize flagged activity with local rules or optional AI assistance |

## Run locally

With Docker and Compose v2 running, start the full stack from the repository root.

```sh
docker compose up --build -d --wait
```

Open [LedgerX](http://localhost:18080), choose **Create a profile**, open two accounts and deposit ₹100 into one. Use the other account’s UUID to transfer ₹20. Check the activity and download the CSV. Open the transfer details to refund it. Reload to confirm that both balances persist.

The first launch creates random secrets in Docker volumes. Keep the keys and database volumes together. Run `docker compose down` to stop without removing storage. Flyway migrates PostgreSQL before Hibernate validates the schema.

| Local endpoint | Purpose |
|---|---|
| [Swagger UI](http://localhost:18080/swagger-ui/index.html) · [OpenAPI](http://localhost:18080/v3/api-docs) | API discovery |
| [Actuator](http://localhost:19091/actuator/health) · [Metrics](http://localhost:19091/actuator/prometheus) | Internal health and metrics |
| [Prometheus](http://localhost:19090) · [Grafana](http://localhost:13000) | Local monitoring with anonymous dashboard viewing |

<details>
<summary><strong>Set up a local staff account</strong></summary>

New registrations always receive CUSTOMER. To try the staff dashboard locally, register a separate fictional profile, then open `docker compose exec postgres psql -U ledgerx` and run the following with its exact lowercase email. Sign out and back in. Use ADMIN in place of COMPLIANCE to test the other staff role. Both have read-only operational access.

```sql
UPDATE users SET role='COMPLIANCE' WHERE email='reviewer@example.org';
SELECT * FROM audit_violations;
```

</details>

## How a transfer works

A ₹500 transfer between two accounts produces a −₹500 posting and a +₹500 posting. Both must commit together. The customer’s combined balance stays unchanged, even if the client retries the same request.

```mermaid
flowchart LR
  UI["React 19 · TypeScript"] -->|REST| API["Spring Boot 4 · Java 21"]
  API -->|Single transaction| PG[("PostgreSQL")]
  Jobs["Scheduled workers"] -->|Due transfers| PG
  PG -->|Pending events| Relay["Outbox relay"]
  Relay --> Kafka --> Listener["Notification listener"]
  Listener --> PG
  Listener -->|Exhausted retries| DLT["Dead letters"]
  API --> Redis[("Redis")]
  Grafana --> Prometheus -->|Metrics| API
```

The diagram shows the Compose stack. The API, scheduler, relay and listener run in one Spring Boot process. Keeping the debit and credit in one PostgreSQL transaction avoids coordinating separate services for a single transfer.

| Guarantee | Implementation |
| --- | --- |
| Safe retries | A customer-scoped idempotency key and transaction lock serialize matching requests. The same payload returns the prior payment. Reusing a key with different data returns HTTP 409. |
| No overdrafts | Lock account rows in UUID order and debit only if funds are available. Amounts use decimal arithmetic and must be between ₹0.01 and ₹1,00,000. |
| Balanced journal | Deferred database triggers require two offsetting, immutable postings. A null account represents the clearing side of a simulated cash or external payment. |
| Traceable corrections | Refunds and reversals add new postings. They update the original status without removing history. Customers cannot recall funds sent to another customer. |
| Recoverable notifications | With `LEDGER_EVENTS=true`, the transaction also saves an outbox row. The relay marks it sent after Kafka acknowledges it. A unique payment and user pair prevents duplicate notifications. |
| Scheduled execution | Workers claim due rows with `SKIP LOCKED`. Daily and weekly schedules advance after a single execution, skipping missed periods. |

### Explore the implementation

| Source | What to look for |
| --- | --- |
| [Ledger.java](src/main/java/io/ledgerx/Ledger.java) | Ordered locks, conditional debits, journal writes and reconciliation |
| [Database migrations](src/main/resources/db/migration) | PostgreSQL constraints, deferred triggers, audit chain and session tables |
| [PaymentEvents.java](src/main/java/io/ledgerx/PaymentEvents.java) | Kafka publishing, three retries and dead-letter handling |
| [RecurringPayments.java](src/main/java/io/ledgerx/RecurringPayments.java) | Due transfers, transaction rollback and failed schedules |
| [React workspace](frontend/main.tsx) · [API client](frontend/api.ts) | Account views, payment forms, access-token refresh and retry handling |

<details>
<summary><strong>Database relationships</strong></summary>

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

</details>

## API and security

The [API contract](CONTRACT.md) documents payloads and responses. Register or sign in with an email and password at `POST /api/auth/register` or `POST /api/auth/login`. Set `TOKEN` to the returned `accessToken` and `ACCOUNT` to a local account UUID. This example deposits ₹100.

```sh
KEY=$(uuidgen)
```

Keep the same key and body if you need to retry this request.

```sh
curl -fsS http://localhost:18080/api/payments \
  -H "Authorization: Bearer $TOKEN" -H "Idempotency-Key: $KEY" \
  -H 'Content-Type: application/json' \
  -d "{\"kind\":\"DEPOSIT\",\"accountId\":\"$ACCOUNT\",\"amount\":100.00}"
```

### Access and optional services

BCrypt protects passwords. JWTs expire after five minutes. The HttpOnly SameSite Strict refresh cookie rotates within a seven-day family, or two hours for demo sessions. Reusing a spent token revokes its family. Production enables Secure cookies. API access is same-origin and stateless. Staff cannot use customer endpoints. Correlation IDs connect responses to structured request logs. Per-IP limits are 30 combined login, registration and demo session requests and 600 other API requests per minute. Treat the management port as private.

The default Compose service does not pass optional provider credentials to the application. Inject them into the app process explicitly if needed.

Optional Google OIDC requires client credentials and a registered callback at `/login/oauth2/code/google` on the application origin. Configure both Google variables from [.env.example](.env.example) in the app process. Do not commit secrets. OAuth accounts are matched by Google subject, never silently linked to a password account.

Staff can query the latest 50 payments of at least ₹50,000. Local rules filter by payment kind and summarize gross amounts and statuses. With `OPENAI_API_KEY` set, Spring AI sends the question and kind, amount and status fields to OpenAI. Avoid identifiers in questions. Structured results are validated and provider failures fall back to rules. No model has transaction tools or approval rights.

## Verification

See the [deep test report](docs/deep-test-report.md) for the full feature matrix, reproduced defects, fixes and external-service limits.

Use Java 21, Docker, Node 24 and Python 3. The integration suite launches an isolated PostgreSQL 16 Testcontainer and a real HTTP server. Do not point LEDGER_TEST_URL at shared data.

```sh
./mvnw -B -ntp clean verify
docker compose up -d --build --wait
(cd frontend && npm ci && npm audit && npm run build && npx playwright install chromium && BASE_URL=http://127.0.0.1:18080 npm run e2e)
docker compose run --rm --no-deps k6
```

To reproduce the final CI check, run `python3 ops/deep-check.py --outages` after the browser and load tests. Use an isolated local Compose stack because the script temporarily pauses Redis and Kafka.

Nineteen JUnit 5 tests cover concurrent overspending, journal balance, rollback, replay, staff roles, refresh reuse, throttling, authorization, scheduled execution, reconciliation, fallback analysis and mocked broker/database failures. Mockito isolates failed sends and consumer errors. Two Playwright projects exercise registration, deposits, overdraft rejection, transfer, refund, session restoration, CSV download and logout on desktop and a 375 px viewport.

### Local benchmark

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

| Capability | Local Compose | Free Render demo |
| --- | --- | --- |
| Payment storage | PostgreSQL 16 | Managed PostgreSQL |
| Notifications | Outbox and Kafka | Written in the payment transaction |
| Rate limits | Redis | In-process counters |
| Monitoring | Prometheus and Grafana | No dedicated monitoring stack |
| Scheduled jobs | Run while the app is up | Delayed during sleep |

Treat the free database as temporary. For a persistent deployment, provision an always-on process and backed-up database, configure authenticated brokers and Redis with TLS, then enable LEDGER_EVENTS and LEDGER_REDIS.

## Limits and next steps

- A single audit-chain lock serializes appends. A database owner could rewrite the chain. Anchor digests outside PostgreSQL for stronger evidence.
- Large histories and statements load into memory. Add keyset pagination and streaming before increasing volumes.
- Polling introduces notification lag. Add server-sent events for low-latency delivery and monitor old outbox rows.
- The risk threshold is a demonstration heuristic. Staff must evaluate findings. Add reviewed case management and independent approvals before expanding scope.
- This simulator has no real settlement, KYC or regulatory certification. Do not enter real financial data.
