package edu.rutmiit.demo.demorest.exception;

import org.springframework.http.HttpStatus;

public class AuditUpstreamException extends RuntimeException {
    public enum Reason {
        DEPENDENCY_TIMEOUT(HttpStatus.GATEWAY_TIMEOUT, true),
        DEPENDENCY_UNAVAILABLE(HttpStatus.BAD_GATEWAY, true),
        BUDGET_EXHAUSTED(HttpStatus.GATEWAY_TIMEOUT, true),
        UPSTREAM_ERROR(HttpStatus.BAD_GATEWAY, false),
        CIRCUIT_OPEN(HttpStatus.SERVICE_UNAVAILABLE, false),
        CAPACITY_LIMIT(HttpStatus.SERVICE_UNAVAILABLE, false),
        RATE_LIMIT(HttpStatus.TOO_MANY_REQUESTS, false);

        private final HttpStatus status;
        private final boolean dependencyFailure;

        Reason(HttpStatus status, boolean dependencyFailure) {
            this.status = status;
            this.dependencyFailure = dependencyFailure;
        }

        public boolean isDependencyFailure() {
            return dependencyFailure;
        }
    }

    private final Reason reason;

    public AuditUpstreamException(Reason reason, String message, Throwable cause) {
        super(message, cause);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    public HttpStatus status() {
        return reason.status;
    }
}
