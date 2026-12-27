# Architecture decision records

## 001 · Keep one write boundary · Accepted

A debit, credit, payment, audit record and outbox row have to survive or disappear together. Put the HTTP API, schedule worker, ledger and notification consumer in one Spring Boot process. Use PostgreSQL transactions across Spring JDBC and JPA. Build the React client into the same image to keep cookies and the API on one origin.

This couples releases and scaling. If notification work starts blocking API capacity, the Kafka consumer is the first candidate to move. Splitting the debit and credit would add a distributed commit or compensation problem.

## 002 · Serialize conflicting operations in PostgreSQL · Accepted

A preflight balance read can be stale by the time a debit runs. Under READ COMMITTED, serialize identical customer/key pairs with a transaction advisory lock. Recheck the full key and request fields after acquiring it. A hash collision can delay another request but cannot return its payment. A unique constraint backs this up.

Lock affected accounts by UUID using FOR NO KEY UPDATE, then debit conditionally. Disjoint account pairs can proceed concurrently until the audit append. Use an optimistic JPA version for schedule changes, where conflicts are rare. An append-only pair of signed postings makes the mutable balance independently checkable. The single audit chain serializes its tail and remains vulnerable to a database owner rewriting history. Anchor digests externally before relying on it for forensic evidence.

## 003 · Deliver events at least once · Accepted

Publishing before commit can announce rolled-back transfers. Publishing after commit without durable work can lose them. Save an outbox row in the posting transaction, claim pending rows with SKIP LOCKED and mark sent only after broker acknowledgement. A crash between those last steps can duplicate delivery. A unique payment/customer constraint on notifications absorbs replay.

This introduces lag and a polling cost. Outbox batches hold database locks during broker acknowledgement. Watch unsent age and dead letters. Keep balances out of Redis and Kafka. A profile without Kafka writes notifications in the posting transaction instead.
