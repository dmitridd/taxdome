package com.taxdome.payments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
class BulkPaymentsIntegrationTest {

    // Seeded by schema.sql
    private static final String PINECREST = "3f1c9a2e-7b4d-4c1e-9a55-2d8e6f0b7c41"; // 50 000.00
    private static final String LOPEZ = "8b2e4c71-0d3a-4f6e-b1c9-5a7d2e9f4c10";     //    500.00
    private static final String NAIR = "e5f18b3c-2a9d-4c07-8e6b-1d4a7f9c3b25";      //  2 000.00
    private static final long SEEDED_TOTAL = 5_000_000 + 50_000 + 200_000;

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcClient jdbcClient;
    @Autowired
    private BulkPaymentProcessor processor;

    @AfterEach
    void resetDatabase() {
        jdbcClient.sql("DELETE FROM payments").update();
        jdbcClient.sql("DELETE FROM idempotency_keys").update();
        jdbcClient.sql("""
                UPDATE firms SET balance_cents = CASE id
                    WHEN 1 THEN 5000000 WHEN 2 THEN 50000 WHEN 3 THEN 200000 END
                """).update();
    }

    // ---------------------------------------------------------------- HTTP contract

    @Test
    void validBatchReturns201AndMovesMoney() throws Exception {
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        {"payerFirmUUID": "%s", "paymentDetails": [
                          {"payeeFirmUUID": "%s", "amount": "120.50", "description": "Overflow returns"},
                          {"payeeFirmUUID": "%s", "amount": "30",     "description": "Referral fee"},
                          {"payeeFirmUUID": "%s", "amount": "0.25",   "description": "Rounding"}
                        ]}
                        """.formatted(PINECREST, LOPEZ, NAIR, LOPEZ)))
                .andExpect(status().isCreated())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.paymentsCount").value(3))
                .andExpect(jsonPath("$.totalAmount").value("150.75"));

        assertThat(balance(PINECREST)).isEqualTo(5_000_000 - 15_075);
        assertThat(balance(LOPEZ)).isEqualTo(50_000 + 12_050 + 25);
        assertThat(balance(NAIR)).isEqualTo(200_000 + 3_000);
        assertThat(paymentsCount()).isEqualTo(3);
    }

    @Test
    void batchExceedingBalanceReturns422AndChangesNothing() throws Exception {
        // Each payment alone is affordable (500.00 balance), together they are not.
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        {"payerFirmUUID": "%s", "paymentDetails": [
                          {"payeeFirmUUID": "%s", "amount": "300.00", "description": "a"},
                          {"payeeFirmUUID": "%s", "amount": "200.01", "description": "b"}
                        ]}
                        """.formatted(LOPEZ, PINECREST, NAIR)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(content().string(""));

        assertBalancesUnchanged();
        assertThat(paymentsCount()).isZero();
    }

    @Test
    void batchSpendingExactBalanceSucceeds() throws Exception {
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        {"payerFirmUUID": "%s", "paymentDetails": [
                          {"payeeFirmUUID": "%s", "amount": "500.00", "description": "everything"}
                        ]}
                        """.formatted(LOPEZ, NAIR)))
                .andExpect(status().isCreated());
        assertThat(balance(LOPEZ)).isZero();
    }

    @Test
    void unknownPayeeReturns404AndChangesNothing() throws Exception {
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        {"payerFirmUUID": "%s", "paymentDetails": [
                          {"payeeFirmUUID": "%s", "amount": "1.00", "description": "ok"},
                          {"payeeFirmUUID": "00000000-0000-0000-0000-000000000000", "amount": "1.00", "description": "?"}
                        ]}
                        """.formatted(PINECREST, LOPEZ)))
                .andExpect(status().isNotFound());
        assertBalancesUnchanged();
        assertThat(paymentsCount()).isZero();
    }

    /** Each case: request body -> the field the Bean Validation error must point at. */
    @Test
    void constraintViolationsReturn400WithFieldErrors() throws Exception {
        String[][] cases = {
                {"{\"payerFirmUUID\": \"%s\", \"paymentDetails\": []}".formatted(PINECREST), "paymentDetails"},
                {"{\"payerFirmUUID\": \"%s\"}".formatted(PINECREST), "paymentDetails"},
                {"{\"paymentDetails\": [{\"payeeFirmUUID\": \"%s\", \"amount\": \"1\", \"description\": \"x\"}]}"
                        .formatted(LOPEZ), "payerFirmUUID"},
                {"{\"payerFirmUUID\": \"%s\", \"paymentDetails\": [null]}".formatted(PINECREST), "paymentDetails[0]"},
                {body(PINECREST, LOPEZ, "-5.00"), "paymentDetails[0].amount"},
                {body(PINECREST, LOPEZ, "0"), "paymentDetails[0].amount"},
                {body(PINECREST, LOPEZ, "1.001"), "paymentDetails[0].amount"},
                {body(PINECREST, LOPEZ, "1e30"), "paymentDetails[0].amount"},
                {body(PINECREST, "not-a-uuid", "1.00"), "paymentDetails[0].payeeFirmUUID"},
                {body(PINECREST, PINECREST, "1.00"), "paymentDetails[0].payeeFirmUUID"},       // paying yourself
                {body(PINECREST, PINECREST.toUpperCase(), "1.00"), "paymentDetails[0].payeeFirmUUID"},
                {"""
                 {"payerFirmUUID": "%s", "paymentDetails": [{"payeeFirmUUID": "%s", "amount": "1", "description": " "}]}
                 """.formatted(PINECREST, LOPEZ), "paymentDetails[0].description"},
        };
        for (String[] c : cases) {
            mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content(c[0]))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.title").value("Invalid payment request"))
                    .andExpect(jsonPath("$.errors[*].field").value(org.hamcrest.Matchers.hasItem(c[1])));
        }
        assertBalancesUnchanged();
        assertThat(paymentsCount()).isZero();
    }

    @Test
    void allViolationsAreReportedAtOnce() throws Exception {
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content("""
                        {"payerFirmUUID": "nope", "paymentDetails": [
                          {"payeeFirmUUID": "%s", "amount": "-1", "description": ""}
                        ]}
                        """.formatted(LOPEZ)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.length()").value(3))
                .andExpect(jsonPath("$.errors[*].field").value(org.hamcrest.Matchers.containsInAnyOrder(
                        "payerFirmUUID", "paymentDetails[0].amount", "paymentDetails[0].description")));
    }

    @Test
    void unparseableBodyReturns400() throws Exception {
        for (String b : new String[]{"{not json", body(PINECREST, LOPEZ, "abc")}) {
            mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON).content(b))
                    .andExpect(status().isBadRequest());
        }
        assertBalancesUnchanged();
    }

    @Test
    void uppercaseUuidsAreAccepted() throws Exception {
        mockMvc.perform(post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON)
                        .content(body(PINECREST.toUpperCase(), LOPEZ.toUpperCase(), "1.00")))
                .andExpect(status().isCreated());
        assertThat(balance(LOPEZ)).isEqualTo(50_000 + 100);
    }

    // ---------------------------------------------------------------- idempotency

    @Test
    void retryWithSameKeyReplaysResultAndPaysOnlyOnce() throws Exception {
        String key = "batch-2026-11-30-001";
        String first = mockMvc.perform(bulk(key, body(PINECREST, LOPEZ, "10.00")))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(PaymentsController.IDEMPOTENT_REPLAYED))
                .andReturn().getResponse().getContentAsString();

        // Same request, amount written differently and UUID in upper case: still the same request.
        String second = mockMvc.perform(bulk(key, body(PINECREST.toUpperCase(), LOPEZ, "10")))
                .andExpect(status().isCreated())
                .andExpect(header().string(PaymentsController.IDEMPOTENT_REPLAYED, "true"))
                .andReturn().getResponse().getContentAsString();

        assertThat(second).isEqualTo(first);
        assertThat(balance(PINECREST)).isEqualTo(5_000_000 - 1_000);
        assertThat(balance(LOPEZ)).isEqualTo(50_000 + 1_000);
        assertThat(paymentsCount()).isEqualTo(1);
    }

    @Test
    void sameKeyWithDifferentRequestReplaysOriginalResult() throws Exception {
        mockMvc.perform(bulk("k1", body(PINECREST, LOPEZ, "10.00"))).andExpect(status().isCreated());

        // The body is not compared: the key alone identifies the request.
        mockMvc.perform(bulk("k1", body(PINECREST, LOPEZ, "11.00")))
                .andExpect(status().isCreated())
                .andExpect(header().string(PaymentsController.IDEMPOTENT_REPLAYED, "true"))
                .andExpect(jsonPath("$.totalAmount").value("10.00"));
        assertThat(paymentsCount()).isEqualTo(1);
        assertThat(balance(PINECREST)).isEqualTo(5_000_000 - 1_000);
    }

    @Test
    void deniedRequestIsReplayedEvenIfBalanceLaterSuffices() throws Exception {
        mockMvc.perform(bulk("k1", body(LOPEZ, NAIR, "600.00"))).andExpect(status().isUnprocessableContent());

        jdbcClient.sql("UPDATE firms SET balance_cents = 100000 WHERE uuid = ?").param(LOPEZ).update();

        // A retry of the denied request must not silently turn into a payment. Replayed denials carry no
        // Idempotent-Replayed header: the controller returns a bare 422 for every denial.
        mockMvc.perform(bulk("k1", body(LOPEZ, NAIR, "600.00")))
                .andExpect(status().isUnprocessableContent())
                .andExpect(header().doesNotExist(PaymentsController.IDEMPOTENT_REPLAYED));
        assertThat(paymentsCount()).isZero();
        assertThat(balance(LOPEZ)).isEqualTo(100_000);

        // A new key is a new request.
        mockMvc.perform(bulk("k2", body(LOPEZ, NAIR, "600.00"))).andExpect(status().isCreated());
    }

    @Test
    void keysAreScopedToThePayer() throws Exception {
        mockMvc.perform(bulk("shared", body(PINECREST, NAIR, "1.00"))).andExpect(status().isCreated());
        mockMvc.perform(bulk("shared", body(LOPEZ, NAIR, "1.00")))
                .andExpect(status().isCreated())
                .andExpect(header().doesNotExist(PaymentsController.IDEMPOTENT_REPLAYED));
        assertThat(paymentsCount()).isEqualTo(2);
    }

    @Test
    void failedRequestDoesNotConsumeTheKey() throws Exception {
        String unknownPayee = "00000000-0000-0000-0000-000000000000";
        mockMvc.perform(bulk("k1", body(PINECREST, unknownPayee, "1.00"))).andExpect(status().isNotFound());
        // 404 rolled the key claim back together with everything else.
        mockMvc.perform(bulk("k1", body(PINECREST, LOPEZ, "1.00"))).andExpect(status().isCreated());
    }

    @Test
    void invalidKeyReturns400() throws Exception {
        for (String key : new String[]{"x".repeat(256), "has space"}) {
            mockMvc.perform(bulk(key, body(PINECREST, LOPEZ, "1.00")))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[*].field").value(org.hamcrest.Matchers.hasItem("Idempotency-Key")));
        }
        // Body errors are still reported with their paths when the header is present too.
        mockMvc.perform(bulk("ok", body(PINECREST, LOPEZ, "-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors[*].field").value(org.hamcrest.Matchers.hasItem("paymentDetails[0].amount")));
        assertThat(paymentsCount()).isZero();
    }

    /**
     * A client firing the same request many times at once (double click, aggressive retries): it must be paid
     * exactly once and every response must carry the same batch.
     */
    @Test
    void concurrentDuplicatesWithSameKeyArePaidOnce() throws Exception {
        ValidatedPaymentsBatch batch = ValidatedPaymentsBatch.from(request(PINECREST, LOPEZ, "10.00", NAIR, "5.00"));
        List<Callable<BulkPaymentOutcome>> tasks = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            tasks.add(() -> processor.process(batch, "same-key"));
        }

        List<BulkPaymentOutcome> outcomes = runConcurrently(tasks);

        assertThat(outcomes).allMatch(o -> o instanceof BulkPaymentOutcome.Paid);
        assertThat(outcomes.stream().map(o -> ((BulkPaymentOutcome.Paid) o).response().batchId()).distinct())
                .hasSize(1);
        assertThat(outcomes.stream().filter(o -> !o.replayed())).hasSize(1);
        assertThat(paymentsCount()).isEqualTo(2);
        assertThat(balance(PINECREST)).isEqualTo(5_000_000 - 1_500);
    }

    // ---------------------------------------------------------------- concurrency

    /**
     * 100 concurrent requests of 10.00 each from a firm holding 500.00: exactly 50 must succeed and the
     * balance must end at exactly 0, never negative. Without the row locks, several requests would read
     * "500.00" at the same time and all be approved.
     */
    @Test
    void concurrentRequestsCannotOverspendTheSameBalance() throws Exception {
        int requests = 100;
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            ValidatedPaymentsBatch batch = ValidatedPaymentsBatch.from(request(LOPEZ, NAIR, "10.00"));
            tasks.add(() -> processor.process(batch, null) instanceof BulkPaymentOutcome.Paid);
        }

        List<Boolean> results = runConcurrently(tasks);

        assertThat(results.stream().filter(ok -> ok).count()).isEqualTo(50);
        assertThat(balance(LOPEZ)).isZero();
        assertThat(balance(NAIR)).isEqualTo(200_000 + 50_000);
        assertThat(paymentsCount()).isEqualTo(50);
        assertThat(totalMoney()).isEqualTo(SEEDED_TOTAL);
    }

    /**
     * Firms paying each other in opposite directions at the same time (A->B while B->A, plus a three-way cycle).
     * With naive "lock payer, then lock payee" ordering this deadlocks; with ordered locking every request
     * must complete, and no money may be created or destroyed.
     */
    @Test
    void crossPaymentsDoNotDeadlockAndConserveMoney() throws Exception {
        List<Callable<Boolean>> tasks = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            ValidatedPaymentsBatch batch = switch (i % 3) {
                case 0 -> ValidatedPaymentsBatch.from(request(PINECREST, LOPEZ, "1.00", NAIR, "2.00"));
                case 1 -> ValidatedPaymentsBatch.from(request(LOPEZ, PINECREST, "1.00", NAIR, "1.00"));
                default -> ValidatedPaymentsBatch.from(request(NAIR, LOPEZ, "3.00", PINECREST, "1.00"));
            };
            tasks.add(() -> processor.process(batch, null) instanceof BulkPaymentOutcome.Paid);
        }

        List<Boolean> results = runConcurrently(tasks);

        assertThat(results).hasSize(60).containsOnly(true);
        assertThat(paymentsCount()).isEqualTo(120);
        assertThat(totalMoney()).isEqualTo(SEEDED_TOTAL);
        // 20 rounds of each pattern
        assertThat(balance(PINECREST)).isEqualTo(5_000_000 + 20 * (-300 + 100 + 100));
        assertThat(balance(LOPEZ)).isEqualTo(50_000 + 20 * (100 - 200 + 300));
        assertThat(balance(NAIR)).isEqualTo(200_000 + 20 * (200 + 100 - 400));
    }

    // ---------------------------------------------------------------- helpers

    /** Starts all tasks at the same instant (via a latch) to maximise contention. */
    private static <T> List<T> runConcurrently(List<Callable<T>> tasks) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        try (ExecutorService pool = Executors.newFixedThreadPool(16)) {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) {
                results.add(f.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    /** payer, then alternating payee/amount pairs. */
    private static PaymentsBatchRequest request(String payer, String... payeeAmountPairs) {
        List<PaymentsBatchPayeeDetails> details = new ArrayList<>();
        for (int i = 0; i < payeeAmountPairs.length; i += 2) {
            details.add(new PaymentsBatchPayeeDetails(
                    new java.math.BigDecimal(payeeAmountPairs[i + 1]), payeeAmountPairs[i], "test"));
        }
        return new PaymentsBatchRequest(payer, details);
    }

    private static org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder bulk(String key, String body) {
        return post("/api/payments/bulk").contentType(MediaType.APPLICATION_JSON)
                .header(PaymentsController.IDEMPOTENCY_KEY, key).content(body);
    }

    private static String body(String payer, String payee, String amount) {
        return """
                {"payerFirmUUID": "%s", "paymentDetails": [
                  {"payeeFirmUUID": "%s", "amount": "%s", "description": "x"}]}
                """.formatted(payer, payee, amount);
    }

    private void assertBalancesUnchanged() {
        assertThat(balance(PINECREST)).isEqualTo(5_000_000);
        assertThat(balance(LOPEZ)).isEqualTo(50_000);
        assertThat(balance(NAIR)).isEqualTo(200_000);
    }

    private long balance(String uuid) {
        return jdbcClient.sql("SELECT balance_cents FROM firms WHERE uuid = ?").param(uuid).query(Long.class).single();
    }

    private long paymentsCount() {
        return jdbcClient.sql("SELECT COUNT(*) FROM payments").query(Long.class).single();
    }

    private long totalMoney() {
        return jdbcClient.sql("SELECT SUM(balance_cents) FROM firms").query(Long.class).single();
    }
}
