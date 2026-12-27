# Interview guide

**How would you prove a payment happened once after a timeout?** Retry with the original UUID and payload. Compare payment IDs and check for exactly two offsetting postings. A different payload under that key must conflict. Retrying with a fresh key creates a new instruction.

**What happens when two ₹80 withdrawals race on ₹100?** Both require the source row lock. After the first transaction commits, the next debit sees ₹20 and updates no rows. The service throws, rolling back the transaction. Database balance constraints add a second line of defense.

**Why record the clearing leg?** Simulated deposits, withdrawals and external transfers have only one customer account. An equal and opposite signed amount with a null account represents the simulator. This preserves zero-sum accounting without pretending a bank settled funds.

**What if Kafka goes down?** A committed outbox row remains pending if publication fails. After recovery the relay retries. Consumer failures go through retries and dead-letter handling. A notification delay says nothing about the payment outcome.

**Can staff or an AI issue payments for someone else?** Staff analysis reads scoped evidence. The model has no posting tool. The ledger independently checks the authenticated owner before debiting. A valid bearer token alone does not grant access to another customer's source account.

**What would you measure next?** Compare disjoint account pairs with a shared source, inspect PostgreSQL lock waits and audit serialization, then test broker downtime and recovery. The supplied short local run checks correctness under contention and cannot establish sustainable capacity.
