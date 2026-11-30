# Bulk Payments

**Audience:** product, support, finance and engineering
**Status:** implemented, `POST /api/payments/bulk`

---

## 1. Summary

Firms on the platform often owe money to several other firms at once: overflow work sent to solo preparers, tax returns handed to a partner, referral fees. Paying each one separately is slow and error-prone.

**Bulk Payments lets a firm pay many firms in one request, straight from its platform balance.**

The rule is simple: **all or nothing**. If the paying firm's balance covers every payment in the request, all payments go through together. If it doesn't, none of them do, and the request is denied.

---

## 2. How it works (product view)

### Example

Pinecrest CPA Group has a balance of **$1,000** and sends one bulk request:

| Pay to | Amount | Reason |
|---|---|---|
| Lopez Bookkeeping | $600 | Overflow returns |
| Nair Tax Services | $300 | Referral fee |
| **Total** | **$900** | |

- $900 ≤ $1,000, so the request is **accepted**. Pinecrest's balance drops to $100, Lopez gets +$600, Nair gets +$300, and both payments are recorded.
- If the total had been $1,100, the request would be **denied**. Nobody gets paid and no balance changes, not even for the payments that would have fit.

### What the paying firm gets back

| Result | Meaning | What to do |
|---|---|---|
| **Accepted** (201) | All payments made. The response includes a batch ID, the number of payments and the total. | Nothing |
| **Denied** (422) | The balance doesn't cover the total. Nothing was paid. | Top up the balance or pay less, then send a **new** request. |
| **Invalid request** (400) | Something in the request is wrong (amount, firm ID, missing description...). The response lists every problem. | Fix the listed fields and resend. |
| **Firm not found** (404) | The payer or one of the payees doesn't exist. Nothing was paid. | Check the firm IDs. |
| **Busy** (503) / **In progress** (409) | Too many payments for the same firm at the same moment, or the same request is still being processed. Nothing was paid by *this* attempt. | Retry after a second. |

### Rules for a valid request

- Between 1 and 1,000 payments per request.
- Each amount must be positive with at most 2 decimal places (e.g. `125.50`).
- Each payment needs a description (up to 500 characters).
- A firm cannot pay itself.
- The same firm can appear more than once, for example two separate invoices to the same preparer.

---

## 3. Flow

```mermaid
flowchart TD
    A["Firm sends a bulk payment"] --> B{"Is the request valid?"}
    B -- No --> R400["Rejected: list of problems"]
    B -- Yes --> C{"Seen this request before?<br/>(same Idempotency-Key)"}
    C -- Yes --> R0["Return the original result<br/>(no new payment)"]
    C -- No --> D{"Do all firms exist?"}
    D -- No --> R404["Rejected: firm not found"]
    D -- Yes --> E{"Does the balance cover<br/>the total?"}
    E -- No --> R422["Denied: nothing is paid"]
    E -- Yes --> F["Debit payer, credit payees,<br/>record all payments"]
    F --> R201["Accepted"]
```

Everything from "Seen this request before?" onwards happens as **one single step** in the database. It either fully happens or doesn't happen at all.

---

## 4. Safe retries (Idempotency-Key)

Networks fail. A firm's system may send a payment, lose the connection and not know whether it went through. Sending it again must **not** pay twice.

To prevent this, the client can attach an `Idempotency-Key` header: a unique value it picks for each bulk payment, such as a UUID.

- **First time the platform sees a key:** the request is processed normally and its result is saved under that key.
- **Same key again:** the platform returns the saved result and does nothing else. No second payment.
- **Denials are saved too.** If a request was denied, retrying it with the same key stays denied, even if the balance has been topped up since. To try again, use a **new key**. This keeps a retry from silently turning a "no" into a "yes" hours later.
- **Errors are not saved.** If the request failed (invalid, firm not found, busy), the key stays unused and can be reused.
- **Keys belong to the paying firm.** Two firms using the same key value don't affect each other.
- **The key is optional.** Without it, requests work normally but retries are not protected.

---

## 5. Many requests at the same time (technical)

Thousands of firms use the platform, and one firm's integration may send several requests in parallel. The feature guarantees:

1. **No overspending.** Two parallel requests can never both spend the same money. A firm with $500 that sends 100 parallel requests of $10 gets exactly 50 accepted and 50 denied, and ends at $0, never below.
2. **No deadlocks.** "A pays B" and "B pays A" at the same moment both complete.
3. **No double payment** when the same request (same key) arrives several times at once. It is paid exactly once, and every copy gets the same answer.
4. **Unrelated firms don't wait for each other.** Only requests that involve the same firm are processed one after another.

### How it's achieved

- **One database transaction per request.** The balance check, the debit, the credits, the payment records and the idempotency record are saved together or not at all.
- **Row locks on the involved firms.** Before checking the balance, the request locks the payer and all payees. A second request touching any of those firms waits until the first one finishes, so it always sees the up-to-date balance.
- **Locks are always taken in the same order.** That rule is what prevents deadlocks.
- **Safety nets in the database.** A balance can never go below zero, and payment amounts must be positive, whatever the application code does.
- **Duplicate keys are handled in the database.** The idempotency key is a unique row. A second request with the same key waits for the first, then returns its saved result.

### Main components

| Component | Responsibility |
|---|---|
| `PaymentsController` | HTTP endpoint and request validation (Spring Bean Validation) |
| `BulkPaymentProcessor` | Runs the whole request in one transaction and handles the idempotency key |
| `BulkPaymentService` | **Only checks:** do the firms exist, and does the balance cover the total |
| `PaymentLedger` | **Only moves money:** debit, credits, payment records |
| `IdempotencyRepository` | Stores and looks up results per key |

Checking and moving money are deliberately separate, so each part is easy to read, test and change on its own.

---

## 6. Edge cases

| Situation | Behaviour |
|---|---|
| Total is exactly equal to the balance | Accepted. The balance ends at 0. |
| Each payment fits on its own, but the total doesn't | Denied. The whole request counts, not single payments. |
| One payee ID is unknown | Rejected (404). Nobody is paid, including the valid payees. |
| Payer appears among the payees | Rejected (400). |
| Same payee listed twice | Allowed. Both payments are recorded and the payee is credited the sum. |
| Amount like `10`, `10.0`, `10.00` | All treated as $10.00. |
| Amount like `10.001`, `0`, `-5`, `abc` | Rejected (400). |
| Upper-case firm IDs | Accepted. IDs are not case-sensitive. |
| Same key, same request, sent twice | Second call returns the first result. Paid once. |
| Same key, **different** request | Returns the first request's result. The new content is ignored, not paid. (See trade-offs.) |
| Denied request retried with the same key after a top-up | Still denied. Use a new key. |
| Same key sent many times in parallel | Paid once. All copies get the same result. |
| Firms paying each other at the same moment | All complete, no deadlock, no money lost or created. |
| A firm under very heavy parallel load | A request may wait up to 10 s for its turn, then gets "busy" (503) and is safe to retry. |

---

## 7. Decisions and trade-offs

| Decision | Why | Trade-off |
|---|---|---|
| **All or nothing** | Partial payment is confusing for finance teams ("which ones went out?") and hard to reconcile. | A single bad payee or a small shortfall blocks the whole batch. |
| **Lock firms and wait** (rather than "try and retry on conflict") | Balances are hot data where conflicts are expected. Waiting is simple and always correct. | Requests for the *same* firm run one at a time, which limits throughput for one very busy firm. Different firms are unaffected. |
| **Validate before touching the database** | Bad requests are rejected cheaply and never hold locks. | Firm existence and balance can only be checked later, under lock. |
| **Money stored as whole cents** | No rounding errors, unlike floating-point numbers. | Amounts with more than 2 decimals are rejected rather than rounded. |
| **Limits: 1,000 payments, 13-digit amounts** | Keeps each request short (locks are held briefly) and makes overflow impossible. | Very large payouts need several requests. |
| **Idempotency key is optional** | Doesn't break simple clients or manual use. | Clients that skip it get no retry protection. |
| **Denials are remembered per key** | A retry must give the same answer as the original. A delayed "yes" could surprise the payer. | Clients must use a new key to try again after a top-up. |
| **Request content is not compared on key reuse** | Not needed yet; keeps storage and logic simple. | A client bug that reuses a key for a different batch is silently answered with the old result instead of an error. |
| **Keys scoped per paying firm** | Firms generate keys independently, so collisions between firms must not matter. | None in practice. |

---

## 8. Constraints and known gaps

- **Single currency.** Amounts have no currency field.
- **Keys are kept forever.** A cleanup job (for example, delete keys older than 24 hours) is still to be added.
- **No "replayed" marker.** A replayed answer looks exactly like the original, so clients can't tell them apart.
- **Denied responses have no body.** The 422 carries no explanation text (e.g. available vs. required amount).
- **Database.** Currently runs on H2 (in-memory, for development). Moving to PostgreSQL needs one small change in how a duplicate idempotency key is detected. The locking approach works the same.
- **Synchronous.** The firm waits for the result. Very large or scheduled payouts would need an asynchronous version.
- **No way to look up a past batch yet.** The response includes a batch location (`/api/payments/batches/{id}`), but that endpoint doesn't exist yet.

---

## 9. Glossary

| Term | Meaning |
|---|---|
| **Payer** | The firm sending money. |
| **Payee** | A firm receiving money. |
| **Batch** | All payments from one accepted bulk request, sharing one batch ID. |
| **Idempotency-Key** | A unique value the client attaches to a request so that sending it again never pays twice. |
| **Lock** | A short reservation on a firm's balance, so only one request at a time can change it. |
| **Transaction** | A group of database changes that are saved together or not at all. |
