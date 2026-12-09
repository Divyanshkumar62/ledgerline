package com.ledgerline.integration;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** ADR-016 settlement matching over HTTP: the three buckets, ownership, striped parents and bad files. */
class SettlementMatchApiTest extends ApiTest {

    private ResultActions match(UUID account, String bearer, String csv) throws Exception {
        return mvc.perform(post("/api/v1/accounts/" + account + "/settlement-matches")
                .header("Authorization", bearer).contentType("text/csv").content(csv));
    }

    @Test
    @DisplayName("Matched, amount mismatch and unmatched lines; signs follow the account's balance; nothing is written")
    void bucketsEveryLine() throws Exception {
        Credentials client = newClient();
        UUID wallet = fundedAccountViaApi(client, "USD", 10_000);
        UUID merchant = createAccount(client, "ASSET", "USD", true);
        postJson("/api/v1/transfers", client.bearer(), "ord-1", transferJson(wallet, merchant, 500, "USD")).andExpect(status().isCreated());
        postJson("/api/v1/transfers", client.bearer(), "ord-2", transferJson(wallet, merchant, 700, "USD")).andExpect(status().isCreated());

        String csv = "reference,amount_minor\nord-1,500\nord-2,750\nord-9,100\n";
        match(merchant, client.bearer(), csv)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(1))
                .andExpect(jsonPath("$.amountMismatch").value(1))
                .andExpect(jsonPath("$.unmatched").value(1))
                .andExpect(jsonPath("$.lines[0].line").value(2))
                .andExpect(jsonPath("$.lines[0].status").value("MATCHED"))
                .andExpect(jsonPath("$.lines[1].status").value("AMOUNT_MISMATCH"))
                .andExpect(jsonPath("$.lines[1].ledgerAmountMinor").value(700))
                .andExpect(jsonPath("$.lines[2].status").value("UNMATCHED"))
                .andExpect(jsonPath("$.lines[2].ledgerAmountMinor").doesNotExist());

        // The paying side sees the same references as money going out.
        match(wallet, client.bearer(), "ord-1,-500\nord-2,-700")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(2));
        getAs("/api/v1/accounts/" + merchant, client.bearer()).andExpect(jsonPath("$.balance").value(1_200));
    }

    @Test
    @DisplayName("Another client's account → 404; the same key used by another client never matches; admin may match")
    void ownershipAndKeyScope() throws Exception {
        Credentials alice = newClient();
        Credentials bob = newClient();
        UUID aliceWallet = fundedAccountViaApi(alice, "USD", 10_000);
        UUID aliceShop = createAccount(alice, "ASSET", "USD", true);
        UUID bobWallet = fundedAccountViaApi(bob, "USD", 10_000);
        UUID bobShop = createAccount(bob, "ASSET", "USD", true);
        postJson("/api/v1/transfers", alice.bearer(), "same-key", transferJson(aliceWallet, aliceShop, 300, "USD")).andExpect(status().isCreated());
        postJson("/api/v1/transfers", bob.bearer(), "same-key", transferJson(bobWallet, bobShop, 900, "USD")).andExpect(status().isCreated());

        match(aliceShop, bob.bearer(), "same-key,300").andExpect(status().isNotFound());
        match(aliceShop, alice.bearer(), "same-key,300").andExpect(jsonPath("$.matched").value(1));
        match(bobShop, ADMIN, "same-key,900").andExpect(jsonPath("$.matched").value(1));
    }

    @Test
    @DisplayName("A striped parent matches across its stripes")
    void stripedParentMatchesItsStripes() throws Exception {
        Credentials client = newClient();
        UUID wallet = fundedAccountViaApi(client, "USD", 10_000);
        UUID fees = UUID.fromString(read(postJson("/api/v1/accounts", client.bearer(), null,
                "{\"type\":\"ASSET\",\"currency\":\"USD\",\"disallowNegativeBalance\":false,\"stripeCount\":4}")
                .andExpect(status().isCreated()).andReturn(), "$.id"));
        StringBuilder csv = new StringBuilder();
        for (int i = 0; i < 8; i++) {
            postJson("/api/v1/transfers", client.bearer(), "fee-" + i, transferJson(wallet, fees, 10 + i, "USD")).andExpect(status().isCreated());
            csv.append("fee-").append(i).append(',').append(10 + i).append('\n');
        }
        match(fees, client.bearer(), csv.toString()).andExpect(status().isOk()).andExpect(jsonPath("$.matched").value(8));
    }

    @Test
    @DisplayName("A malformed file → 400 naming the line")
    void badFileIsRejected() throws Exception {
        Credentials client = newClient();
        UUID account = createAccount(client, "ASSET", "USD", true);
        match(account, client.bearer(), "ord-1,500\nord-2,five")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("line 2")));
    }
}
