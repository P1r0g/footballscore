package edu.rutmiit.demo.demorest.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import java.time.Duration;

@ConfigurationProperties("audit.protection")
public record AuditProtectionSettings(int windowSize, int minimumCalls, float failureThreshold,
        Duration openWait, int halfOpenCalls, int maxConcurrentCalls,
        int limitForPeriod, Duration limitRefreshPeriod) {
    public AuditProtectionSettings {
        if (windowSize < 1 || minimumCalls < 1 || minimumCalls > windowSize
                || !Float.isFinite(failureThreshold) || failureThreshold <= 0 || failureThreshold > 100
                || openWait == null || openWait.isNegative() || openWait.isZero()
                || halfOpenCalls < 1 || maxConcurrentCalls < 1 || limitForPeriod < 1
                || limitRefreshPeriod == null || limitRefreshPeriod.isNegative() || limitRefreshPeriod.isZero()) {
            throw new IllegalArgumentException("Некорректные параметры audit.protection");
        }
    }
}
