package com.marketplace.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.assertj.MockMvcTester;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class WalletApiTests {

    private static final String KEY = "wallet-dev-key";

    @Autowired
    MockMvcTester mvc;
    @Autowired
    JdbcTemplate jdbc;

    private static String buyer() {
        return "b-" + UUID.randomUUID();
    }

    private MockHttpServletResponse post(String path, String body) {
        return mvc.post().uri(path).header("X-Api-Key", KEY).contentType(MediaType.APPLICATION_JSON)
                .content(body).exchange().getResponse();
    }

    private MockHttpServletResponse topUp(String buyer, String amount) {
        return post("/wallets/" + buyer + "/top-ups", "{\"amount\":" + amount + "}");
    }

    private MockHttpServletResponse debit(String buyer, String txn, String amount) {
        return post("/wallets/" + buyer + "/debits",
                "{\"merchantTxnId\":\"" + txn + "\",\"amount\":" + amount + "}");
    }

    private MockHttpServletResponse get(String buyer) {
        return mvc.get().uri("/wallets/" + buyer).header("X-Api-Key", KEY).exchange().getResponse();
    }

    private static String body(MockHttpServletResponse r) throws Exception {
        return r.getContentAsString();
    }

    private void assertBalance(String buyer, String expected) throws Exception {
        MockHttpServletResponse r = get(buyer);
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(new BigDecimal(com.jayway.jsonpath.JsonPath.<Object>read(body(r), "$.balance").toString()))
                .isEqualByComparingTo(expected);
    }

    private void assertStatus(MockHttpServletResponse r, String status) throws Exception {
        assertThat(r.getStatus()).isEqualTo(200);
        assertThat(com.jayway.jsonpath.JsonPath.<String>read(body(r), "$.status")).isEqualTo(status);
    }

    private int debitRows(String buyer) {
        return jdbc.queryForObject("SELECT count(*) FROM debits WHERE buyer_id = ?", Integer.class, buyer);
    }

    @Test
    void topUp_createsTheWallet_andAddsUp() throws Exception {
        String b = buyer();
        MockHttpServletResponse first = topUp(b, "100.00");
        assertThat(first.getStatus()).isEqualTo(200);
        MockHttpServletResponse second = topUp(b, "50.50");
        assertThat(second.getStatus()).isEqualTo(200);
        assertThat(new BigDecimal(com.jayway.jsonpath.JsonPath.<Object>read(body(second), "$.balance").toString()))
                .isEqualByComparingTo("150.50");
        assertBalance(b, "150.50");
    }

    @Test
    void balance_ofUnknownWallet_isZero() throws Exception {
        assertBalance(buyer(), "0");
    }

    @Test
    void debit_withEnoughMoney_succeeds() throws Exception {
        String b = buyer();
        topUp(b, "100");
        MockHttpServletResponse r = debit(b, "t1-" + b, "30");
        assertStatus(r, "SUCCEEDED");
        assertThat(com.jayway.jsonpath.JsonPath.<String>read(body(r), "$.merchantTxnId")).isEqualTo("t1-" + b);
        assertBalance(b, "70");
    }

    @Test
    void debit_walletNeverToppedUp_isInsufficientFunds() throws Exception {
        String b = buyer();
        assertStatus(debit(b, "t-" + b, "10"), "INSUFFICIENT_FUNDS");
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM debits WHERE buyer_id = ? AND status = 'INSUFFICIENT_FUNDS'",
                Integer.class, b)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wallets WHERE buyer_id = ?", Integer.class, b))
                .isZero();
    }

    @Test
    void debit_moreThanTheBalance_isInsufficientFunds_andBalanceUnchanged() throws Exception {
        String b = buyer();
        topUp(b, "20");
        assertStatus(debit(b, "t-" + b, "20.01"), "INSUFFICIENT_FUNDS");
        assertBalance(b, "20");
    }

    @Test
    void debitTwice_sameTxn_debitsOnce() throws Exception {
        String b = buyer();
        topUp(b, "100");
        assertStatus(debit(b, "t-" + b, "30"), "SUCCEEDED");
        assertStatus(debit(b, "t-" + b, "30.00"), "SUCCEEDED");
        assertBalance(b, "70");
    }

    @Test
    void debitAgain_afterTopUp_returnsTheFirstAnswer() throws Exception {
        String b = buyer();
        String t1 = "t1-" + b;
        assertStatus(debit(b, t1, "10"), "INSUFFICIENT_FUNDS");
        topUp(b, "100");
        assertStatus(debit(b, t1, "10"), "INSUFFICIENT_FUNDS");
        assertBalance(b, "100");
        assertStatus(debit(b, "t2-" + b, "10"), "SUCCEEDED");
    }

    @Test
    void sameTxn_otherAmountOrOtherBuyer_is409() throws Exception {
        String b = buyer();
        String other = buyer();
        String txn = "t-" + b;
        topUp(b, "100");
        assertStatus(debit(b, txn, "30"), "SUCCEEDED");

        MockHttpServletResponse otherAmount = debit(b, txn, "31");
        assertThat(otherAmount.getStatus()).isEqualTo(409);
        assertThat(otherAmount.getContentType()).startsWith("application/problem+json");
        MockHttpServletResponse otherBuyer = debit(other, txn, "30");
        assertThat(otherBuyer.getStatus()).isEqualTo(409);
        assertThat(otherBuyer.getContentType()).startsWith("application/problem+json");

        assertBalance(b, "70");
        assertBalance(other, "0");
    }

    @Test
    void sameTxnConcurrently_debitsOnce() throws Exception {
        String b = buyer();
        topUp(b, "100");
        List<MockHttpServletResponse> results = runConcurrently(8, i -> debit(b, "t1-" + b, "30"));
        for (MockHttpServletResponse r : results) {
            assertStatus(r, "SUCCEEDED");
        }
        assertBalance(b, "70");
        assertThat(debitRows(b)).isEqualTo(1);
    }

    @Test
    void concurrentDebits_neverGoNegative() throws Exception {
        String b = buyer();
        topUp(b, "100");
        List<MockHttpServletResponse> results = runConcurrently(10, i -> debit(b, "t" + i + "-" + b, "30"));
        long ok = 0;
        long insufficient = 0;
        for (MockHttpServletResponse r : results) {
            assertThat(r.getStatus()).isEqualTo(200);
            String s = com.jayway.jsonpath.JsonPath.read(body(r), "$.status");
            if (s.equals("SUCCEEDED")) ok++;
            else if (s.equals("INSUFFICIENT_FUNDS")) insufficient++;
        }
        assertThat(ok).isEqualTo(3);
        assertThat(insufficient).isEqualTo(7);
        assertBalance(b, "10");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "-1", "1.001", "1000000000000.00", "\"abc\""})
    void topUpAndDebit_badAmount_is400_andChangesNothing(String amount) throws Exception {
        String b = buyer();
        topUp(b, "100");

        MockHttpServletResponse top = topUp(b, amount);
        assertThat(top.getStatus()).isEqualTo(400);
        assertThat(top.getContentType()).startsWith("application/problem+json");
        MockHttpServletResponse deb = debit(b, "t-" + b, amount);
        assertThat(deb.getStatus()).isEqualTo(400);
        assertThat(deb.getContentType()).startsWith("application/problem+json");

        assertBalance(b, "100");
        assertThat(debitRows(b)).isZero();
    }

    @Test
    void debit_tooLongMerchantTxnId_is400() throws Exception {
        String b = buyer();
        MockHttpServletResponse r = debit(b, "x".repeat(65), "10");
        assertThat(r.getStatus()).isEqualTo(400);
        assertThat(r.getContentType()).startsWith("application/problem+json");
        assertThat(debitRows(b)).isZero();
    }

    @Test
    void missingOrWrongKey_is401_healthIsOpen() throws Exception {
        String b = buyer();
        String debitBody = "{\"merchantTxnId\":\"t\",\"amount\":10}";
        String topBody = "{\"amount\":10}";
        for (String key : new String[] {null, "wrong"}) {
            var g = mvc.get().uri("/wallets/" + b);
            var d = mvc.post().uri("/wallets/" + b + "/debits").contentType(MediaType.APPLICATION_JSON)
                    .content(debitBody);
            var t = mvc.post().uri("/wallets/" + b + "/top-ups").contentType(MediaType.APPLICATION_JSON)
                    .content(topBody);
            if (key != null) {
                g = g.header("X-Api-Key", key);
                d = d.header("X-Api-Key", key);
                t = t.header("X-Api-Key", key);
            }
            for (var req : List.of(g, d, t)) {
                MockHttpServletResponse r = req.exchange().getResponse();
                assertThat(r.getStatus()).isEqualTo(401);
                assertThat(r.getContentType()).startsWith("application/problem+json");
            }
        }
        assertThat(mvc.get().uri("/actuator/health").exchange().getResponse().getStatus()).isEqualTo(200);
    }

    @Test
    void pathVariants_withoutKey_areRejected_withKeyStillWork() throws Exception {
        String b = buyer();
        String[] paths = {"/wallets;x/" + b + "/top-ups", "/%77allets/" + b + "/top-ups",
                "//wallets/" + b + "/top-ups", "/wallets/;x/" + b + "/top-ups"};
        for (String path : paths) {
            MockHttpServletResponse r = mvc.post().uri(java.net.URI.create(path))
                    .contentType(MediaType.APPLICATION_JSON).content("{\"amount\":10}").exchange().getResponse();
            assertThat(r.getStatus()).as(path).isEqualTo(401);
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM wallets WHERE buyer_id = ?", Integer.class, b))
                .isZero();
        assertThat(mvc.get().uri("/actuator/health").exchange().getResponse().getStatus()).isEqualTo(200);
        assertThat(topUp(b, "10").getStatus()).isEqualTo(200);
    }

    @Test
    void healthProbes_withoutKey_areNotRejected_otherHealthPathsAre() {
        for (String probe : new String[] {"/actuator/health/liveness", "/actuator/health/readiness"}) {
            assertThat(mvc.get().uri(probe).exchange().getResponse().getStatus()).as(probe).isNotEqualTo(401);
        }
        assertThat(mvc.get().uri("/actuator/health/foo").exchange().getResponse().getStatus()).isEqualTo(401);
    }

    private interface Call {
        MockHttpServletResponse run(int i);
    }

    private static List<MockHttpServletResponse> runConcurrently(int n, Call call) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CountDownLatch ready = new CountDownLatch(n);
            CountDownLatch go = new CountDownLatch(1);
            List<Future<MockHttpServletResponse>> futures = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                int idx = i;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return call.run(idx);
                }));
            }
            ready.await();
            go.countDown();
            List<MockHttpServletResponse> out = new ArrayList<>();
            for (Future<MockHttpServletResponse> f : futures) {
                out.add(f.get());
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }
}
