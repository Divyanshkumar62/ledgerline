package com.ledgerline.integration;

import com.ledgerline.application.dto.TransferOutcome;
import com.ledgerline.application.dto.TransferRequest;
import com.ledgerline.domain.model.Account;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;

import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-015's central claim: Redis is an optimisation only. Kill it in the middle of a duplicate stampede and the
 * database claim must still give exactly one ledger effect, with no request failing.
 * Own class (and Spring context): it stops its Redis container for good.
 */
@SpringBootTest(properties = {
        "ledgerline.idempotency.redis.enabled=true",
        "ledgerline.idempotency.redis.poll-interval-ms=10ms"
})
class RedisOutageTest extends PostgresIntegrationTest {

    @ServiceConnection(name = "redis")
    static final GenericContainer<?> redis = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry meters;

    @Test
    @DisplayName("Redis stopped mid-stampede: 500 duplicates still give exactly 1 entry, no failures, DB fallback used")
    void redisDiesMidStampede() throws Exception {
        String client = newClient().clientId();
        Account source = fundedAccount(1_000_000L, client);
        Account target = newAccount(client);
        TransferRequest request = transfer(source.getId(), target.getId(), 700L);
        Queue<TransferOutcome> outcomes = new ConcurrentLinkedQueue<>();
        double fallbacksBefore = meters.counter("ledger.idempotency.fastpath.fallback").count();

        // Warm the fast path so the outage really happens mid-flight, then stop Redis from one worker while
        // the others keep sending the same request.
        outcomes.add(transferService.executeIdempotent(client, "k-outage", request));
        Outcomes run = runConcurrently(POOL_SIZE, 500, i -> {
            if (i == 100) {
                redis.stop();
            }
            outcomes.add(transferService.executeIdempotent(client, "k-outage", request));
        });

        assertThat(redis.isRunning()).isFalse();
        assertThat(run.failures()).as("no request may fail because Redis died").isEmpty();
        assertThat(outcomes).hasSize(501);
        assertThat(outcomes).filteredOn(o -> !o.replayed()).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM journal_entries WHERE idempotency_reference = ?",
                Integer.class, client + ":k-outage")).isEqualTo(1);
        assertThat(balanceOf(source.getId())).isEqualTo(1_000_000L - 700L);
        assertThat(balanceOf(target.getId())).isEqualTo(700L);
        assertThat(meters.counter("ledger.idempotency.fastpath.fallback").count() - fallbacksBefore)
                .as("requests after the outage went down the DB path").isPositive();
    }
}
