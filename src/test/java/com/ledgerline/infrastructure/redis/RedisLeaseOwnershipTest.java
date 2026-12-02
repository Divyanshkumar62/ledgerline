package com.ledgerline.infrastructure.redis;

import com.ledgerline.application.service.IdempotencyFastPath;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ADR-015 known limit, fixed: a request whose lease expired (slow transaction) must not, when it finally finishes,
 * delete the lease that a later request acquired on the same key. Real Redis, no Spring context.
 */
class RedisLeaseOwnershipTest {

    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7-alpine").withExposedPorts(6379);
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;

    @BeforeAll
    static void startRedis() {
        REDIS.start();
        connections = new LettuceConnectionFactory(REDIS.getHost(), REDIS.getMappedPort(6379));
        connections.afterPropertiesSet();
        redis = new StringRedisTemplate(connections);
        redis.afterPropertiesSet();
    }

    @AfterAll
    static void stopRedis() {
        connections.destroy();
        REDIS.stop();
    }

    private static RedisIdempotencyFastPath fastPathWithLeaseTtl(Duration leaseTtl) {
        return new RedisIdempotencyFastPath(Optional.of(redis), Optional.empty(), new SimpleMeterRegistry(),
                true, Duration.ofHours(24), leaseTtl, Duration.ofMillis(20));
    }

    @Test
    @DisplayName("A late release by an expired lease holder leaves the new holder's lease in place")
    void expiredHolderCannotReleaseNewHoldersLease() throws Exception {
        RedisIdempotencyFastPath fastPath = fastPathWithLeaseTtl(Duration.ofSeconds(1));
        String inflightKey = "idempotency:inflight:client-x:k-race";

        IdempotencyFastPath.Lease slow = fastPath.acquireLease("client-x", "k-race", "hash-1");
        assertThat(slow.acquired()).isTrue();
        Thread.sleep(1_300); // the slow request's lease expires while its transaction is still running

        IdempotencyFastPath.Lease next = fastPath.acquireLease("client-x", "k-race", "hash-1");
        assertThat(next.acquired()).as("a later duplicate takes the free lease").isTrue();

        slow.close(); // the slow request finally finishes
        assertThat(redis.hasKey(inflightKey)).as("the new holder's lease survives the late release").isTrue();

        next.close();
        assertThat(redis.hasKey(inflightKey)).as("the holder itself can release it").isFalse();
    }
}
