# LedgerX end-to-end verification

Three independent agents examined customer journeys, backend financial/security controls, and staff/distributed operations. The primary agent integrated fixes and owns the final verification.

## Final integrated results

The final primary-agent run passed all 19 Java tests against isolated PostgreSQL and all 16 desktop/mobile browser scenarios in 47.2 seconds. It includes regression checks for the six defects above. Frontend dependency audit reported zero vulnerabilities. Real external OAuth and AI-provider callbacks remain outside this result.

Earlier attempts failed when the local Docker runtime was stopped or unavailable. After restoring the test runtime, the remaining two mobile failures revealed hidden authentication errors and passed after the CSS correction.

The final operational script also passed. Paused Redis returned HTTP 503 in 2.01 seconds and recovered after unpause. A payment committed during Kafka outage, retained a pending outbox row and delivered its notification after recovery. Scheduler success/failure, event replay/DLT, Swagger, Grafana and Prometheus checks passed. All six local services were restored.

## Reproduced defects and corrections

- Internal transfer refunds were omitted from the destination account's activity filter. History now retains the original destination for compensation entries.
- Compensating payments lacked a signed movement. History now includes the original payment kind, so deposit refunds show a debit and withdrawal/external reversals show a credit.
- A registration flag survived authentication. Logout or session expiry could show the registration form while asking the user to sign in. Successful authentication and expiry now reset that flag.

- Paused Redis left API requests waiting beyond 15 seconds. Explicit two-second Redis connection and command timeouts now bound failure and allow the rate limiter to return 503.

- Mobile styles hid every paragraph on the sign-in screen, including authentication errors. The narrow-screen rule now hides only introductory copy.
- Local compliance analysis rejected more than ten payment/status groups. It now summarizes the extra groups explicitly within its ten-indicator output limit.

## Coverage

| Area | Verification |
|---|---|
| Customer controls | Register, login, logout, demo, account creation, all four payment kinds, beneficiary creation, duplicate rejection, details, refunds, reversals, notifications, filters, CSV content, navigation, modal Close/Escape |
| Schedules | Once/daily/weekly creation, future date validation, cancel/dismiss, real scheduled execution, insufficient funds and terminal state handling |
| Financial correctness | Real PostgreSQL transactions, decimal limits, debit/credit totals, concurrent duplicates, conflicting keys, opposing transfers, competing compensations, rollback, reconciliation, journal and audit integrity |
| Access controls | Anonymous/invalid-token requests, customer ownership, staff/customer role boundaries, refresh rotation/replay/concurrency, successful and failed refresh |
| Staff controls | ADMIN and COMPLIANCE monitoring, audit, refresh, analysis, required input, fallback output, reload and logout |
| Failure feedback | Failed account loading/retry, failed statement export, unavailable notifications, rejected financial requests, failed session refresh |
| Infrastructure | Docker startup, migrations, OpenAPI/Swagger, management health, Prometheus scrape/query and Grafana dashboard |
| Event processing | Real Kafka publication, duplicate event replay, poison-message dead letters, delayed broker recovery |
| Responsive behavior | Desktop and 375-pixel mobile browser projects |

Network error tests deliberately intercept requests in an isolated browser context. Ledger, CSV, schedule, authorization and infrastructure checks exercise the actual application. Every test uses fictional data. Local staff tests promote only their own test accounts and skip automatically against remote origins.

## Final integrated results

The final primary-agent run passed all 19 Java tests against isolated PostgreSQL and all 16 desktop/mobile browser scenarios in 47.2 seconds. It includes regression checks for the six defects above. Frontend dependency audit reported zero vulnerabilities. Real external OAuth and AI-provider callbacks remain outside this result.

Earlier attempts failed when the local Docker runtime was stopped or unavailable. After restoring the test runtime, the remaining two mobile failures revealed hidden authentication errors and passed after the CSS correction.

The final operational script also passed. Paused Redis returned HTTP 503 in 2.01 seconds and recovered after unpause. A payment committed during Kafka outage, retained a pending outbox row and delivered its notification after recovery. Scheduler success/failure, event replay/DLT, Swagger, Grafana and Prometheus checks passed. All six local services were restored.

## Reproduce

From the repository root, with Java 21, Docker, Node and Chrome or Playwright Chromium available

```sh
./mvnw -B -ntp verify
docker compose up --build -d --wait
cd frontend
CHANNEL=chrome BASE_URL=http://127.0.0.1:18080 npm run e2e
cd ..
python3 ops/deep-check.py --outages
```

Run outage checks only against an isolated local Compose stack after browser tests finish. The script restores paused services in finally blocks. GitHub Actions runs the operational script after browser and load tests.

## Additional schedule checks

The primary agent added database integration coverage for DAILY and WEEKLY execution. It moves the due timestamp backward inside an isolated test transaction, executes the actual runner, verifies one payment, confirms that the next timestamp lies in the future, and cancels the schedule. Missed periods do not produce a burst of catch-up debits.

## Evidence and external dependencies

Detailed findings live in [customer](customer-test-findings.md), [backend](backend-test-findings.md), and [operations](ops-test-findings.md) reports. External Google OIDC login and paid AI-provider responses require credentials and are not verified against those external services. The configured local AI fallback is exercised. No external banking or real settlement exists. Test coverage records exercised scenarios and does not establish absence of all defects.
