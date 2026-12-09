package com.ledgerline.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** ADR-014 over HTTP: creating a striped account, paying into it, reading it back, and the rejections. */
class StripedAccountApiTest extends ApiTest {

    @Autowired
    private JdbcTemplate jdbc;

    private UUID createStriped(Credentials owner, int stripes) throws Exception {
        MvcResult result = postJson("/api/v1/accounts", owner.bearer(), null,
                "{\"type\":\"ASSET\",\"currency\":\"USD\",\"disallowNegativeBalance\":false,\"stripeCount\":%d}".formatted(stripes))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.stripeCount").value(stripes))
                .andExpect(jsonPath("$.balance").value(0))
                .andReturn();
        return UUID.fromString(read(result, "$.id"));
    }

    @Test
    @DisplayName("Credits spread over stripes; GET shows the summed balance; the statement merges stripes newest-first")
    void payIntoStripedAccountAndReadItBack() throws Exception {
        Credentials client = newClient();
        UUID source = fundedAccountViaApi(client, "USD", 10_000);
        UUID sink = createStriped(client, 4);

        for (int amount = 100; amount <= 600; amount += 100) {
            postJson("/api/v1/transfers", client.bearer(), "fee-" + UUID.randomUUID(), transferJson(source, sink, amount, "USD"))
                    .andExpect(status().isCreated());
        }
        // 100 + 200 + ... + 600 = 2100

        getAs("/api/v1/accounts/" + sink, client.bearer())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(2_100))
                .andExpect(jsonPath("$.stripeCount").value(4));

        MvcResult page = getAs("/api/v1/accounts/" + sink + "/postings?limit=50", client.bearer())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.balance").value(2_100))
                .andReturn();
        List<Map<String, Object>> lines = read(page, "$.postings");
        assertThat(lines).extracting(l -> ((Number) l.get("signedAmountMinor")).longValue())
                .containsExactly(600L, 500L, 400L, 300L, 200L, 100L);
        assertThat(((Number) lines.get(0).get("balanceAfterMinor")).longValue()).isEqualTo(2_100L);
        assertThat(((Number) lines.get(5).get("balanceAfterMinor")).longValue()).isEqualTo(100L);
    }

    @Test
    @DisplayName("Paying OUT of a striped account → 400 (receive-only); naming a stripe directly → 400; a stripe shows its parent")
    void receiveOnlyRulesAreEnforced() throws Exception {
        Credentials client = newClient();
        UUID source = fundedAccountViaApi(client, "USD", 10_000);
        UUID sink = createStriped(client, 4);
        MvcResult paid = postJson("/api/v1/transfers", client.bearer(), "fee-" + UUID.randomUUID(), transferJson(source, sink, 500, "USD"))
                .andExpect(status().isCreated()).andReturn();
        UUID stripe = UUID.fromString(read(paid, "$.legs[1].accountId"));

        postJson("/api/v1/transfers", client.bearer(), "out-" + UUID.randomUUID(), transferJson(sink, source, 100, "USD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("receive-only")));
        postJson("/api/v1/transfers", client.bearer(), "direct-" + UUID.randomUUID(), transferJson(source, stripe, 100, "USD"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("is a stripe of account " + sink)));

        getAs("/api/v1/accounts/" + stripe, client.bearer())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.parentAccountId").value(sink.toString()))
                .andExpect(jsonPath("$.balance").value(500));
        getAs("/api/v1/accounts/" + sink, client.bearer()).andExpect(jsonPath("$.balance").value(500));
    }

    private static String sweepJson(UUID to, long amount) {
        return "{\"description\":\"fee payout\",\"toAccountId\":\"%s\",\"amountMinor\":%d}".formatted(to, amount);
    }

    @Test
    @DisplayName("Sweep (ADR-016): money leaves the stripes in one entry; a retry replays; key reuse with another amount → 422")
    void sweepMovesMoneyOutOnce() throws Exception {
        Credentials client = newClient();
        UUID source = fundedAccountViaApi(client, "USD", 10_000);
        UUID sink = createStriped(client, 4);
        UUID payout = createAccount(client, "ASSET", "USD", true);
        for (int amount = 100; amount <= 600; amount += 100) {
            postJson("/api/v1/transfers", client.bearer(), "fee-" + UUID.randomUUID(), transferJson(source, sink, amount, "USD"))
                    .andExpect(status().isCreated());
        }

        MvcResult swept = postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "payout-1", sweepJson(payout, 1_500))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.legs[-1].accountId").value(payout.toString()))
                .andExpect(jsonPath("$.legs[-1].direction").value("DEBIT"))
                .andExpect(jsonPath("$.legs[-1].amountMinor").value(1_500))
                .andReturn();
        List<Map<String, Object>> legs = read(swept, "$.legs");
        List<UUID> stripes = jdbc.queryForList("SELECT id FROM accounts WHERE parent_account_id = ?", UUID.class, sink);
        assertThat(legs.subList(0, legs.size() - 1)).allSatisfy(leg -> {
            assertThat(stripes).contains(UUID.fromString((String) leg.get("accountId")));
            assertThat(leg.get("direction")).isEqualTo("CREDIT");
        });

        getAs("/api/v1/accounts/" + sink, client.bearer()).andExpect(jsonPath("$.balance").value(600));
        getAs("/api/v1/accounts/" + payout, client.bearer()).andExpect(jsonPath("$.balance").value(1_500));
        assertThat(jdbc.queryForObject("SELECT MIN(balance) FROM accounts WHERE parent_account_id = ?", Long.class, sink))
                .as("no stripe overdrawn").isNotNegative();

        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "payout-1", sweepJson(payout, 1_500))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Cache-Lookup", "HIT-IDEMPOTENT"));
        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "payout-1", sweepJson(payout, 1_400))
                .andExpect(status().isUnprocessableEntity());
        getAs("/api/v1/accounts/" + payout, client.bearer()).andExpect(jsonPath("$.balance").value(1_500));
    }

    @Test
    @DisplayName("Sweep rules: more than the balance → 422; plain source, parent or stripe as destination → 400; not yours → 404")
    void sweepRulesAreEnforced() throws Exception {
        Credentials client = newClient();
        UUID source = fundedAccountViaApi(client, "USD", 10_000);
        UUID sink = createStriped(client, 4);
        UUID payout = createAccount(client, "ASSET", "USD", true);
        MvcResult paid = postJson("/api/v1/transfers", client.bearer(), "fee-" + UUID.randomUUID(), transferJson(source, sink, 500, "USD"))
                .andExpect(status().isCreated()).andReturn();
        UUID stripe = UUID.fromString(read(paid, "$.legs[1].accountId"));

        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "s-1", sweepJson(payout, 501))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.currentBalance").value(500));
        postJson("/api/v1/accounts/" + source + "/sweeps", client.bearer(), "s-2", sweepJson(payout, 1))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("is not a striped account")));
        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "s-3", sweepJson(sink, 1))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), "s-4", sweepJson(stripe, 1))
                .andExpect(status().isBadRequest());
        postJson("/api/v1/accounts/" + sink + "/sweeps", newClient().bearer(), "s-5", sweepJson(payout, 1))
                .andExpect(status().isNotFound());
        postJson("/api/v1/accounts/" + sink + "/sweeps", client.bearer(), null, sweepJson(payout, 1))
                .andExpect(status().isBadRequest());
        getAs("/api/v1/accounts/" + sink, client.bearer()).andExpect(jsonPath("$.balance").value(500));
    }

    @Test
    @DisplayName("Striping an account with a balance check → 400; stripeCount outside 0..64 → 400")
    void creationIsValidated() throws Exception {
        Credentials client = newClient();
        postJson("/api/v1/accounts", client.bearer(), null,
                "{\"type\":\"ASSET\",\"currency\":\"USD\",\"disallowNegativeBalance\":true,\"stripeCount\":4}")
                .andExpect(status().isBadRequest());
        postJson("/api/v1/accounts", client.bearer(), null,
                "{\"type\":\"ASSET\",\"currency\":\"USD\",\"disallowNegativeBalance\":false,\"stripeCount\":65}")
                .andExpect(status().isBadRequest());
        postJson("/api/v1/accounts", client.bearer(), null,
                "{\"type\":\"ASSET\",\"currency\":\"USD\",\"disallowNegativeBalance\":false,\"stripeCount\":-1}")
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("Drifted striped parent: book-missing-posting → 400 (parents hold no postings); rebuild-balance resets it to 0")
    void driftedParentIsRepairedByRebuildNotByBooking() throws Exception {
        Credentials client = newClient();
        UUID source = fundedAccountViaApi(client, "USD", 10_000);
        UUID sink = createStriped(client, 4);
        postJson("/api/v1/transfers", client.bearer(), "fee-" + UUID.randomUUID(), transferJson(source, sink, 300, "USD"))
                .andExpect(status().isCreated());
        jdbc.update("UPDATE accounts SET balance = balance + 777 WHERE id = ?", sink); // corrupt the parent's cache

        postJson("/api/v1/admin/accounts/" + sink + "/book-missing-posting", ADMIN, null, reason("ops ticket 1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("rebuild-balance")));

        postJson("/api/v1/admin/accounts/" + sink + "/rebuild-balance", ADMIN, null, reason("ops ticket 1"))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT balance FROM accounts WHERE id = ?", Long.class, sink)).isZero();
        getAs("/api/v1/accounts/" + sink, client.bearer()).andExpect(jsonPath("$.balance").value(300));
    }
}
