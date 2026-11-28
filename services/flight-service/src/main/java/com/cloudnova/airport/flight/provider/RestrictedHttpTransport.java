package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * HTTP transport for connectors. Only hosts configured as trusted endpoints
 * may be contacted; anything else is rejected before any request leaves the
 * process (SSRF guard). Connectors must not open their own connections.
 */
public final class RestrictedHttpTransport implements AirportFlightProvider.HttpTransport {

    private final HttpClient client;
    private final Map<String, String> defaultHeaders;
    private final Set<String> trustedHosts;
    private final Duration timeout;

    public RestrictedHttpTransport(Map<String, String> defaultHeaders,
                                   Set<String> trustedHosts,
                                   Duration timeout) {
        this.client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        this.defaultHeaders = Map.copyOf(defaultHeaders);
        this.trustedHosts = Set.copyOf(trustedHosts);
        this.timeout = timeout;
    }

    @Override
    public AirportFlightProvider.HttpResponse send(AirportFlightProvider.HttpRequest request) {
        URI uri = URI.create(request.url());
        String host = uri.getHost();
        if (host == null || !trustedHosts.contains(host)) {
            throw new AirportFlightProvider.ProviderException(
                    "Blocked outbound request to untrusted host: " + host);
        }
        if (!"https".equals(uri.getScheme()) && !"http".equals(uri.getScheme())) {
            throw new AirportFlightProvider.ProviderException(
                    "Blocked outbound request with scheme: " + uri.getScheme());
        }
        HttpRequest.Builder builder = HttpRequest.newBuilder(uri)
                .timeout(timeout)
                .header("User-Agent", "cloudnova-flight-service/0.1");
        defaultHeaders.forEach(builder::header);
        request.headers().forEach(builder::header);
        if (request.body() != null && request.body().length > 0) {
            builder.method(request.method(), HttpRequest.BodyPublishers.ofByteArray(request.body()));
        } else {
            builder.GET();
        }
        try {
            HttpResponse<byte[]> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofByteArray());
            return new AirportFlightProvider.HttpResponse(
                    response.statusCode(), response.headers().map(), response.body());
        } catch (java.net.http.HttpTimeoutException e) {
            throw new AirportFlightProvider.ProviderUnavailableException("Provider request timed out", e);
        } catch (java.io.IOException e) {
            throw new AirportFlightProvider.ProviderUnavailableException("Provider unreachable", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AirportFlightProvider.ProviderUnavailableException("Interrupted while calling provider", e);
        }
    }
}
