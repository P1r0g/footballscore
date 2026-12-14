package edu.rutmiit.demo.demorest.service;

import edu.rutmiit.demo.demorest.config.AuditProtectionSettings;
import edu.rutmiit.demo.demorest.exception.AuditUpstreamException;
import edu.rutmiit.demo.demorest.exception.AuditUpstreamException.Reason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;

class AuditProtectionTest {
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private AuditProtection protection(int quota, Duration openWait) {
        var settings = new AuditProtectionSettings(10, 5, 50, openWait, 2, 1, quota, Duration.ofSeconds(30));
        return new AuditProtection(new AuditRetry(50, 200, 600, 2100, 100), settings, meters);
    }

    private double state(String name) {
        return meters.get("footballscore.audit.breaker.state").tag("state", name).gauge().value();
    }

    private void expect(Reason reason, Supplier<String> operation) {
        assertEquals(reason, assertThrows(AuditUpstreamException.class, operation::get).reason());
    }

    private String awaitFirstProbe(AuditProtection protection) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        long pollInterval = TimeUnit.MILLISECONDS.toNanos(50);
        AuditUpstreamException lastRejection;
        do {
            try {
                return protection.execute(() -> "first");
            } catch (AuditUpstreamException ex) {
                if (ex.reason() != Reason.CIRCUIT_OPEN) {
                    throw ex;
                }
                lastRejection = ex;
            }
            long remaining = deadline - System.nanoTime();
            if (remaining <= 0) {
                break;
            }
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(pollInterval, remaining));
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                return fail("Interrupted while waiting for the first circuit breaker probe", ex);
            }
        } while (System.nanoTime() - deadline < 0);
        return fail("Circuit breaker did not permit the first probe within 3 seconds", lastRejection);
    }

    @Test
    void fiveLogicalFailuresOpenCircuitAndTwoSuccessfulProbesRecover() {
        var protection = protection(100, Duration.ofMillis(500));
        var attempts = new AtomicInteger();
        for (int i = 0; i < 5; i++) {
            expect(Reason.DEPENDENCY_UNAVAILABLE, () -> protection.execute(() -> {
                attempts.incrementAndGet();
                throw new RestClientResponseException("unavailable", 503, "", null, null, null);
            }));
        }
        assertEquals(10, attempts.get());
        assertEquals(1, state("open"));
        expect(Reason.CIRCUIT_OPEN, () -> protection.execute(() -> fail("HTTP called while OPEN")));
        assertEquals("first", awaitFirstProbe(protection));
        assertEquals(1, state("half_open"));
        assertEquals("second", protection.execute(() -> "second"));
        assertEquals(1, state("closed"));
    }

    @Test
    void deniedUpstreamCallsAreIgnoredByBreakerAndNeverRetried() {
        var protection = protection(100, Duration.ofSeconds(10));
        var attempts = new AtomicInteger();
        for (int i = 0; i < 8; i++) {
            expect(Reason.UPSTREAM_ERROR, () -> protection.execute(() -> {
                attempts.incrementAndGet();
                throw new RestClientResponseException("forbidden", 403, "", null, null, null);
            }));
        }
        assertEquals(8, attempts.get());
        assertEquals(1, state("closed"));
    }

    @Test
    void excessConcurrencyRejectsLocallyAndReleasesSlot() throws Exception {
        var protection = protection(100, Duration.ofSeconds(10));
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var active = pool.submit(() -> protection.execute(() -> {
                entered.countDown();
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("release timed out");
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException(ex);
                }
                return "ok";
            }));
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                for (int i = 0; i < 8; i++) {
                    expect(Reason.CAPACITY_LIMIT, () -> protection.execute(() -> fail("HTTP called while full")));
                }
            } finally {
                release.countDown();
            }
            assertEquals("ok", active.get(5, TimeUnit.SECONDS));
        }
        assertEquals(1, meters.get("footballscore.audit.bulkhead.available").gauge().value());
        assertEquals("recovered", protection.execute(() -> "recovered"));
    }

    @Test
    void retrySpendsOneRatePermissionAndTimeoutHasItsOwnReason() {
        var protection = protection(2, Duration.ofSeconds(10));
        var attempts = new AtomicInteger();
        expect(Reason.DEPENDENCY_TIMEOUT, () -> protection.execute(() -> {
            attempts.incrementAndGet();
            throw new ResourceAccessException("timeout", new SocketTimeoutException());
        }));
        assertEquals(2, attempts.get());
        assertEquals("ok", protection.execute(() -> "ok"));
        expect(Reason.RATE_LIMIT, () -> protection.execute(() -> fail("HTTP called above quota")));
        assertEquals(1, meters.get("footballscore.audit.results").tag("outcome", "RATE_LIMIT").counter().count());
    }

    @Test
    void excessiveRetryAfterExhaustsBudgetWithoutSecondAttempt() {
        var protection = protection(100, Duration.ofSeconds(10));
        var headers = new org.springframework.http.HttpHeaders();
        headers.set("Retry-After", "30");
        var attempts = new AtomicInteger();
        expect(Reason.BUDGET_EXHAUSTED, () -> protection.execute(() -> {
            attempts.incrementAndGet();
            throw new RestClientResponseException("busy", 503, "", headers, null, null);
        }));
        assertEquals(1, attempts.get());
    }
}
