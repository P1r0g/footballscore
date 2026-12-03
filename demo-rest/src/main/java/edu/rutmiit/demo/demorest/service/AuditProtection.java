package edu.rutmiit.demo.demorest.service;

import edu.rutmiit.demo.demorest.config.AuditProtectionSettings;
import edu.rutmiit.demo.demorest.exception.AuditUpstreamException;
import edu.rutmiit.demo.demorest.exception.AuditUpstreamException.Reason;
import io.github.resilience4j.bulkhead.*;
import io.github.resilience4j.circuitbreaker.*;
import io.github.resilience4j.ratelimiter.*;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

@Component
@EnableConfigurationProperties(AuditProtectionSettings.class)
public class AuditProtection {
    private static final Logger log = LoggerFactory.getLogger(AuditProtection.class);
    private final AuditRetry retry;
    private final CircuitBreaker breaker;
    private final Bulkhead bulkhead;
    private final RateLimiter limiter;
    private final Map<String, Counter> results;

    public AuditProtection(AuditRetry retry, AuditProtectionSettings settings, MeterRegistry registry) {
        this.retry = retry;
        breaker = CircuitBreaker.of("audit", CircuitBreakerConfig.custom()
                .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                .slidingWindowSize(settings.windowSize()).minimumNumberOfCalls(settings.minimumCalls())
                .failureRateThreshold(settings.failureThreshold())
                .waitDurationInOpenState(settings.openWait())
                .permittedNumberOfCallsInHalfOpenState(settings.halfOpenCalls())
                .automaticTransitionFromOpenToHalfOpenEnabled(false)
                // Ошибки запроса и настройки не становятся ни успехами, ни отказами зависимости.
                .ignoreException(failure -> !(failure instanceof AuditUpstreamException ex && ex.reason().isDependencyFailure())).build());
        bulkhead = Bulkhead.of("audit", BulkheadConfig.custom()
                .maxConcurrentCalls(settings.maxConcurrentCalls()).maxWaitDuration(Duration.ZERO).build());
        limiter = RateLimiter.of("audit", RateLimiterConfig.custom()
                .limitForPeriod(settings.limitForPeriod()).limitRefreshPeriod(settings.limitRefreshPeriod())
                .timeoutDuration(Duration.ZERO).build());
        var counters = new HashMap<String, Counter>();
        counters.put("success", registry.counter("footballscore.audit.results", "outcome", "success"));
        for (Reason reason : Reason.values()) {
            counters.put(reason.name(), registry.counter("footballscore.audit.results", "outcome", reason.name()));
        }
        results = Map.copyOf(counters);
        for (CircuitBreaker.State state : List.of(CircuitBreaker.State.CLOSED, CircuitBreaker.State.OPEN,
                CircuitBreaker.State.HALF_OPEN)) {
            Gauge.builder("footballscore.audit.breaker.state", breaker, value -> value.getState() == state ? 1 : 0)
                    .tag("state", state.name().toLowerCase(java.util.Locale.ROOT)).register(registry);
        }
        Gauge.builder("footballscore.audit.bulkhead.available", bulkhead,
                value -> value.getMetrics().getAvailableConcurrentCalls()).register(registry);
        breaker.getEventPublisher().onStateTransition(event -> {
            String from = event.getStateTransition().getFromState().name();
            String to = event.getStateTransition().getToState().name();
            registry.counter("footballscore.audit.breaker.transitions", "from", from, "to", to).increment();
            log.atInfo().addKeyValue("event", "audit.breaker.transition")
                    .addKeyValue("from", from).addKeyValue("to", to).log("Изменилось состояние защиты аудита");
        });
    }

    public String execute(Supplier<String> request) {
        try {
            String result = limiter.executeSupplier(() ->
                    bulkhead.executeSupplier(() ->
                            breaker.executeSupplier(() -> retry.execute(request))));
            results.get("success").increment();
            return result;
        } catch (CallNotPermittedException ex) {
            throw rejection(Reason.CIRCUIT_OPEN, "Вызовы аудита временно приостановлены", ex);
        } catch (BulkheadFullException ex) {
            throw rejection(Reason.CAPACITY_LIMIT, "Все слоты чтения аудита заняты", ex);
        } catch (RequestNotPermitted ex) {
            throw rejection(Reason.RATE_LIMIT, "Превышен лимит частоты чтения аудита", ex);
        } catch (AuditUpstreamException ex) {
            results.get(ex.reason().name()).increment();
            throw ex;
        }
    }

    private AuditUpstreamException rejection(Reason reason, String message, RuntimeException cause) {
        results.get(reason.name()).increment();
        return new AuditUpstreamException(reason, message, cause);
    }
}
