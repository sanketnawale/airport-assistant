package com.cloudnova.airport.contracts.flight;

import java.util.Optional;

/**
 * Connector SPI. Each airport source format gets one implementation.
 * Provider-specific DTOs, parsers, auth, endpoints, pagination, status maps
 * and timestamp parsing live entirely inside the connector implementation.
 *
 * <p>Implementations must not depend on a specific transport library; they
 * receive an {@link HttpTransport} bound to configured trusted endpoints
 * (SSRF guard).</p>
 */
public interface AirportFlightProvider {

    /** Stable provider id, e.g. "mock-alpha", "schiphol". */
    String id();

    /**
     * Tenant this connector is configured to serve. Subscribe requests for a
     * different tenant are rejected: a provider instance is bound to one
     * airport/tenant, and its records must carry that tenant id.
     */
    String tenantId();

    ProviderCapabilities capabilities();

    /** Validates configuration and prepares HTTP/auth state. Fails fast. */
    void initialise();

    /** Query occurrences of one airport/date/direction window. */
    FlightQueryPage queryOccurrences(FlightQuery query);

    /** Only called when capabilities().supportsGetByProviderFlightId(). */
    default Optional<CanonicalFlightOccurrence> findByProviderFlightId(
            String tenantId, String providerFlightId, FlightDirection direction) {
        return Optional.empty();
    }

    /**
     * HTTP transport abstraction restricted to configured trusted endpoints.
     * Connector implementations must only talk through this interface.
     */
    interface HttpTransport {
        HttpResponse send(HttpRequest request);
    }

    record HttpRequest(String method, String url, java.util.Map<String, String> headers, byte[] body) {
        public HttpRequest {
            headers = headers == null ? java.util.Map.of() : java.util.Map.copyOf(headers);
        }
    }

    record HttpResponse(int statusCode, java.util.Map<String, java.util.List<String>> headers, byte[] body) {
        public Optional<String> header(String name) {
            return headers.entrySet().stream()
                    .filter(e -> e.getKey().equalsIgnoreCase(name))
                    .flatMap(e -> e.getValue().stream())
                    .findFirst();
        }
    }

    /** Provider quota exceeded (HTTP 429 or equivalent). Carries retry hint. */
    class ProviderQuotaException extends ProviderException {
        private final java.time.Duration retryAfter;

        public ProviderQuotaException(String message, java.time.Duration retryAfter) {
            super(message);
            this.retryAfter = retryAfter;
        }

        public java.util.Optional<java.time.Duration> retryAfter() {
            return java.util.Optional.ofNullable(retryAfter);
        }
    }

    /** Source unreachable, timeout, or 5xx. */
    class ProviderUnavailableException extends ProviderException {
        public ProviderUnavailableException(String message) {
            super(message);
        }

        public ProviderUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Auth/token problems with the source. */
    class ProviderAuthException extends ProviderException {
        public ProviderAuthException(String message) {
            super(message);
        }
    }

    /** Base provider error. */
    class ProviderException extends RuntimeException {
        public ProviderException(String message) {
            super(message);
        }

        public ProviderException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
