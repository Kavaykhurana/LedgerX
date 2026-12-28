# Staff and operations deep checks

Scope: local Docker Compose PostgreSQL 16, Redis 7 and Kafka 4.1.1, actual HTTP API, installed Chrome desktop/mobile. Fictional accounts only; staff promotions target only the newly registered test email. No production credentials used.

## Commands and results

From `frontend`:

```sh
BASE_URL=http://127.0.0.1:18080 CHANNEL=chrome npx playwright test staff-deep.spec.ts --workers=1 --reporter=line
```

Passed 4/4 in 17.5s: ADMIN and COMPLIANCE on desktop/mobile. Covered Monitoring, Refresh, Audit log, Analysis, required question validation, local-rules advisory, analysis audit entry after Refresh, session reload, Sign out, hidden customer mutation/notification buttons, and 403 for six customer routes. Staff analysis rejects a blank question with 400. Tests skip remote URLs because promotion requires local Compose.

From repository root:

```sh
python3 -u ops/deep-check.py
python3 -u ops/deep-check.py --outages
```

Normal checks passed: management health/Prometheus, Grafana health, healthy Prometheus scrape target, Swagger/OpenAPI, anonymous 401 and customer 403 on operations, Kafka notification replay deduplication, malformed payload routed to DLT, actual scheduler execution and exactly one resulting payment. Expanded outage run additionally passed dashboard provisioning, Prometheus query data, zero audit violations, and insufficient-funds scheduled execution transitioning to FAILED without balance changes.

## Reproduced defect

Paused Redis caused an authenticated GET `/api/accounts` to exceed the 15-second HTTP client timeout, rather than return the intended 503 promptly. `Security.Limits.doFilterInternal` waits on synchronous `redis.execute`; initial `application.yml` provided no bounded Redis command/connect timeout. Parent added two-second timeouts. Final primary-agent recovery verification passed after rebuild. Paused Redis returned fail-closed 503 in 2.01 seconds, then normal access recovered.

The original outage run restored Redis in `finally`. A separate Kafka outage check passed: payment POST succeeded while Kafka was paused, PostgreSQL outbox retained `sent_at IS NULL`, and after unpause exactly one notification arrived. All six services were confirmed running afterward. The reusable outage check restores paused services in `finally` and propagates Redis failure after completing Kafka coverage.

## Limits

No real external AI or OAuth credentials were available: provider success, provider error fallback, Google redirect/account linking and live provider authorization remain unverified. Local rules with no key were exercised. No deployment/public URL was tested by this staff check. Health/dashboard/API checks verify provisioned services and query availability, not visual chart rendering. Refresh-token expiry purge and recurring DAILY/WEEKLY execution were not time-accelerated. Initial browser failures were an overly strict exact-text test locator (audit rows also contain timestamps), corrected before the passing run; an earlier normal ops run was interrupted by a coordinated app rebuild.

The final primary-agent run of python3 -u ops/deep-check.py --outages passed every operational assertion, including successful and failed scheduled execution, Kafka DLT/replay/recovery, Redis 503 and recovery, scrape/query and dashboard checks.
