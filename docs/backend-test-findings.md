# Backend financial and authorization checks

Run: `./mvnw -Dtest=DeepLedgerTest test` from the repository root. The test starts a fresh PostgreSQL 16 Testcontainer and real Spring HTTP servers with random ports. Redis, Kafka event relay, and external AI are disabled. Log: `../../work/deep-ledger-test.log`.

Eight integration scenarios cover:

- Deposit, withdrawal, internal transfer and external beneficiary payment; successful compensation, same-key replay, different-key repeated compensation (409), and compensation of a compensation (400).
- Zero, negative, excess fractional digits, over-limit values, nonfinite strings, exact ₹100,000 limit, insufficient funds, missing/extra/self destinations and unknown beneficiary.
- Eight simultaneous identical deposits produce one payment and one balance change; changed amount/kind under the same key returns 409.
- Twelve opposing transfers finish without deadlock and conserve balances; simultaneous refund/reversal produces exactly one 200 and one 409.
- Insufficient-funds reversal preserves original POSTED status, balances, payment count, notification count and audit count.
- Another customer cannot debit an account, use a private beneficiary, compensate an original payment, or read its history/statement/notifications. Incoming cross-customer transfers remain visible to recipients and cannot be recalled by senders.
- ADMIN and COMPLIANCE can read ops and use analysis, while all customer collection endpoints reject both roles with 403.
- Concurrent reuse of one refresh cookie yields one success and one 401; replay revokes the successful descendant.
- Running an unfunded due schedule through the actual transaction runner persists FAILED. Cancelling FAILED or already CANCELLED schedules returns 409; another customer gets 400. Funding the source later cannot execute either inactive schedule.
- Internal transfer compensation history retains original targetId and originalKind, covering the integrated history correction.

Every financial scenario checks zero account/posting discrepancies, exactly two balanced legs per journal, and zero rows in the existing audit integrity view. These are functional correctness checks of existing mechanisms.

## SQL and transaction review

`V1__ledger.sql:5-23` constrains nonnegative account balances, positive capped payment amounts, account ownership, unique user/idempotency keys, original compensation uniqueness, and destination shape. `V1__ledger.sql:27-52` supplies deferred journal pair and missing-leg checks; `V1__ledger.sql:78-83` prevents journal/audit updates and deletes. Balance-to-posting equality is checked by application reconciliation rather than a database constraint. Payment rows permit their expected status transitions; they do not have the append-only trigger used by postings and audit.

`Ledger.post` obtains the idempotency lock before looking up an existing request, locks transfer accounts in UUID order, and writes balance, payment, postings, notification/outbox and audit in one transaction. The original-payment lock serializes competing compensations. `RecurringPayments.java:21-43` rolls back rejected posting work and persists FAILED plus audit in a separate transaction.

## Result and limits

The final run passed all eight scenarios, including the compensation-history assertion: zero failures, errors or skips; BUILD SUCCESS (19.161 seconds). No reproducible financial or authorization defect was found in these tested flows. Invalid requests returned deliberate 400/401/403/409 responses, with no observed 500.

This isolated suite does not certify production deployment settings, OAuth provider callbacks, live Redis/Kafka behavior, large-scale throughput, or database administrator privileges. Existing LedgerTest and FailureTest separately exercise happy-path recurring execution, immutable journal rejection, origin rejection, throttling and event failure handling.

The primary agent subsequently added actual DAILY/WEEKLY runner execution and a compliance category-limit regression. The final combined Maven run passed 19 tests with zero failures, errors or skips.
