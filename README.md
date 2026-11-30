# TaxDome Bulk Payments Service

A Spring Boot web service that lets an accounting firm pay many other firms **in one request**, directly from its balance on the platform.

The rule is **all or nothing**: if the paying firm's balance covers the total of all payments, every payment is made and the service returns `201 Created`. Otherwise nothing is paid and the service returns `422 Unprocessable Content`.

The service is built to stay correct when many requests arrive at the same time. It never overspends a balance, never deadlocks, and never pays the same request twice.

> For the product view (flow diagram, edge cases, trade-offs), see [product-docs.md](product-docs.md).

---

## Contents

- [Features](#features)
- [Tech stack](#tech-stack)
- [Getting started](#getting-started)
- [API](#api)
- [Project structure](#project-structure)
- [How it works](#how-it-works)
- [Testing](#testing)
- [Configuration](#configuration)
- [Known limitations](#known-limitations)

---

## Features

- **Bulk payments:** one payer, up to 1,000 payees per request.
- **All-or-nothing:** the balance check, debit, credits and payment records are saved in a single database transaction.
- **Safe with parallel requests:** row-level locking in a fixed order prevents both overspending and deadlocks.
- **Idempotent retries:** a required `Idempotency-Key` header guarantees the same request is never paid twice.
- **Declarative validation:** Jakarta Bean Validation, plus a custom `@NoSelfPayment` rule.
- **Standard error format:** errors are returned as [RFC 9457](https://www.rfc-editor.org/rfc/rfc9457) `application/problem+json`, with field-level details.

---

## Tech stack

| Area | Technology |
|---|---|
| Language | Java 21 |
| Framework | Spring Boot 4.2 (Spring MVC, Spring JDBC) |
| Data access | `JdbcClient` / `NamedParameterJdbcTemplate` (plain SQL, no ORM) |
| Database | H2, in-memory |
| Validation | Jakarta Bean Validation (Hibernate Validator) |
| Build | Gradle 9 (wrapper included) |
| Utilities | Lombok |
| Tests | JUnit 5, Spring Boot Test, MockMvc, AssertJ |

---

## Getting started

### Prerequisites

- **JDK 21 or newer**. Gradle uses a Java 21 toolchain.
- Nothing else. Gradle comes with the wrapper and the database runs in memory.

### Run the application

```bash
# macOS / Linux
./gradlew bootRun

# Windows
gradlew.bat bootRun
```

The service starts on **http://localhost:8080**. On every start the database is recreated and seeded with three firms:

| Firm | UUID | Balance |
|---|---|---|
| Pinecrest CPA Group | `3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41` | 50,000.00 |
| Lopez Bookkeeping | `8b2e4c71-0d3a-4f6e-b1c9-5a7d2e9f4c10` | 500.00 |
| Nair Tax Services | `e5f18b3c-2a9d-4c07-8e6b-1d4a7f9c3b25` | 2,000.00 |

### Build a runnable JAR

```bash
./gradlew bootJar
java -jar build/libs/taxdome-0.0.1-SNAPSHOT.jar
```

### Inspect the database

Open the H2 console at **http://localhost:8080/h2-console** and log in with:

- JDBC URL: `jdbc:h2:mem:taxdome`
- User: `sa`
- Password: *(empty)*

---

## API

### `POST /api/payments/bulk`

**Headers**

| Header | Required | Description |
|---|---|---|
| `Content-Type` | yes | `application/json` |
| `Idempotency-Key` | yes | A unique value per bulk payment, such as a UUID. 1–255 visible ASCII characters. Scoped to the paying firm. |

**Request body**

```json
{
  "payerFirmUUID": "3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41",
  "paymentDetails": [
    { "payeeFirmUUID": "8b2e4c71-0d3a-4f6e-b1c9-5a7d2e9f4c10", "amount": "120.50", "description": "Overflow returns" },
    { "payeeFirmUUID": "e5f18b3c-2a9d-4c07-8e6b-1d4a7f9c3b25", "amount": "30",     "description": "Referral fee" }
  ]
}
```

**Validation rules**

- `payerFirmUUID`: required, a valid UUID.
- `paymentDetails`: between 1 and 1,000 items.
- `amount`: required, positive, at most 13 integer digits and 2 decimal places.
- `payeeFirmUUID`: required, a valid UUID, different from the payer.
- `description`: required, not blank, at most 500 characters.

**Example**

```bash
curl -i -X POST http://localhost:8080/api/payments/bulk \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 6c1f0a52-4f7e-4f43-9a35-1b2f7c1d9e10" \
  -d '{
        "payerFirmUUID": "3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41",
        "paymentDetails": [
          { "payeeFirmUUID": "8b2e4c71-0d3a-4f6e-b1c9-5a7d2e9f4c10", "amount": "120.50", "description": "Overflow returns" }
        ]
      }'
```

**Responses**

| Status | Meaning |
|---|---|
| `201 Created` | All payments were made. The body contains `batchId`, `payerFirmUUID`, `paymentsCount` and `totalAmount`. |
| `400 Bad Request` | Malformed JSON, a validation failure or a missing/invalid `Idempotency-Key`. The body lists every problem in `errors[]`. |
| `404 Not Found` | The payer or a payee does not exist. Nothing was paid. |
| `409 Conflict` | A request with the same key is still being processed. Retry shortly. |
| `422 Unprocessable Content` | The balance does not cover the total. Nothing was paid. Empty body. |
| `503 Service Unavailable` | The firm's balance stayed locked by other requests for too long. Nothing was paid. Safe to retry (`Retry-After: 1`). |

Example `201` body:

```json
{
  "batchId": "a6d7c3e2-3b0f-4a51-9a8c-0f6f2d1b7e44",
  "payerFirmUUID": "3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41",
  "paymentsCount": 1,
  "totalAmount": "120.50"
}
```

Example `400` body:

```json
{
  "type": "urn:taxdome:payments:invalid-request",
  "title": "Invalid payment request",
  "status": 400,
  "detail": "Request validation failed",
  "errors": [
    { "field": "paymentDetails[0].amount", "message": "must be greater than 0" }
  ]
}
```

**Idempotency:** sending a request again with the same `Idempotency-Key` (for the same payer) returns the stored result of the first request and moves no money. This applies to both `201` and `422` results. To retry a denied payment after a top-up, use a new key.

---

## Project structure

```
taxdome/
├── build.gradle                        # Dependencies and build configuration
├── product-docs.md                     # Product and technical feature documentation
└── src/
    ├── main/
    │   ├── java/com/taxdome/
    │   │   ├── TaxdomeApplication.java     # Spring Boot entry point
    │   │   ├── firms/
    │   │   │   └── Firm.java               # Firm domain model
    │   │   └── payments/
    │   │       ├── PaymentsController.java      # REST endpoint, request validation
    │   │       ├── BulkPaymentProcessor.java    # Runs a request in one transaction, handles idempotency
    │   │       ├── BulkPaymentService.java      # Checks only: firms exist, balance is sufficient
    │   │       ├── PaymentLedger.java           # Moves money only: debit, credits, payment records
    │   │       ├── FirmBalanceRepository.java   # Lock / debit / credit SQL on firm balances
    │   │       ├── PaymentRepository.java       # Batch insert of payments
    │   │       ├── PaymentsBatchRequest.java    # Request DTO (with validation constraints)
    │   │       ├── PaymentsBatchPayeeDetails.java
    │   │       ├── PaymentsBatchResponse.java   # Response DTO
    │   │       ├── ValidatedPaymentsBatch.java  # Normalised request: amounts in cents, total
    │   │       ├── BulkPaymentOutcome.java      # Paid / Denied result
    │   │       ├── Money.java                   # Cents <-> display formatting
    │   │       ├── idempotency/                 # Idempotency key storage
    │   │       ├── validation/                  # Custom @NoSelfPayment constraint
    │   │       └── exception/                   # Domain exceptions and problem+json handler
    │   └── resources/
    │       ├── application.properties      # Datasource, H2 console, problem details
    │       └── schema.sql                  # Tables, constraints and seed data
    └── test/java/com/taxdome/
        ├── TaxdomeApplicationTests.java        # Context smoke test
        └── payments/
            └── BulkPaymentsIntegrationTest.java  # API, idempotency and concurrency tests
```

---

## How it works

Each request flows through four layers:

1. **Validate** (`PaymentsController`): Bean Validation rejects malformed input before any database work.
2. **Claim the idempotency key** (`BulkPaymentProcessor`): the key is inserted as a unique row. If it already exists, the stored result is returned.
3. **Check** (`BulkPaymentService`): payer and payees are locked with `SELECT … FOR UPDATE`, always ordered by id. Then existence and the balance are checked.
4. **Move money** (`PaymentLedger`): debit the payer, credit the payees (several payments to the same payee are summed), record the payments.

Steps 2–4 run in **one transaction**, so either everything is saved or nothing is.

**Concurrency guarantees**

- **No overspending.** Requests touching the same firm are processed one at a time, under a lock, so each one sees the current balance.
- **No deadlocks.** All requests lock firms in the same order.
- **No double payment.** A duplicate idempotency key waits for the first request, then replays its result.
- **Database safety nets.** `CHECK (balance_cents >= 0)` and `CHECK (amount_cents > 0)`.
- **Exact money.** Amounts are stored as whole cents (`BIGINT`), never as floating point.

See [product-docs.md](product-docs.md) for the reasoning behind each decision.

---

## Testing

```bash
./gradlew test
```

The tests are integration tests that start the full Spring context against the in-memory H2 database. They cover:

- **The HTTP contract:** `201`, `400` with field errors, `404` and `422`.
- **Idempotency:** missing or invalid key rejected, replay, denials stored per key, keys scoped per payer, a failed request not using up its key.
- **Concurrency:**
  - 100 parallel payments against one balance: exactly the affordable number succeed and the balance never goes below zero.
  - Firms paying each other in opposite directions at the same time: every request completes and the total money is unchanged.
  - 30 parallel copies of one request with the same key: paid exactly once.

The HTML report is written to `build/reports/tests/test/index.html`.

---

## Configuration

All settings live in `src/main/resources/application.properties`.

| Property | Default | Purpose |
|---|---|---|
| `spring.datasource.url` | `jdbc:h2:mem:taxdome;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000` | In-memory database. `LOCK_TIMEOUT` (ms) is how long a request waits for a locked firm before returning `503`. |
| `spring.sql.init.mode` | `always` | Runs `schema.sql` (tables and seed data) on startup. |
| `spring.h2.console.enabled` | `true` | Enables the H2 web console. Disable it outside local development. |
| `spring.mvc.problemdetails.enabled` | `true` | RFC 9457 error responses. |

---

## Known limitations

- **In-memory database.** Data is lost on restart. Moving to PostgreSQL needs `INSERT … ON CONFLICT DO NOTHING` for the idempotency claim; the locking strategy works the same.
- **Idempotency keys never expire.** A cleanup job (for example, delete keys older than 24 hours) is still to do.
- **Key reuse with a different body** replays the original result instead of returning an error.
- **`422` has no body**, so the client isn't told the available vs. required amount.
- **No batch lookup endpoint.** The `Location` header points to `/api/payments/batches/{id}`, which isn't implemented yet.
- **Single currency, synchronous processing.**
