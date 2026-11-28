package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.FlightDirection;
import com.cloudnova.airport.contracts.flight.FlightQuery;
import com.cloudnova.airport.contracts.flight.FlightQueryPage;
import com.cloudnova.airport.contracts.flight.MappingSpec;
import com.cloudnova.airport.contracts.flight.NormalisationResult;
import com.cloudnova.airport.contracts.flight.ProviderCapabilities;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Declarative JSON connector driven by a {@link MappingSpec}: field aliases,
 * direction tokens and a status table. Covers "ordinary" REST JSON feeds.
 * Complex nested formats, XML or streaming protocols require a dedicated
 * connector implementation instead of forcing this class to grow mappings.
 */
public class ConfigurableJsonFlightProvider implements AirportFlightProvider {

    private final MappingSpec spec;
    private final AirportFlightProvider.HttpTransport transport;
    private final JsonFlightNormaliser normaliser;
    private final JsonMapper mapper = JsonMapper.builder().build();

    public ConfigurableJsonFlightProvider(MappingSpec spec, AirportFlightProvider.HttpTransport transport) {
        this.spec = spec;
        this.transport = transport;
        this.normaliser = new JsonFlightNormaliser(spec);
    }

    @Override
    public String id() {
        return spec.providerId();
    }

    @Override
    public String tenantId() {
        return spec.tenantId();
    }

    @Override
    public ProviderCapabilities capabilities() {
        return new ProviderCapabilities(
                true, true, true, false, true,
                true,
                30,
                Set.of("operatingFlightNumber", "direction", "times", "status", "terminal",
                        "gate", "origin", "destination", "codeshares"));
    }

    @Override
    public void initialise() {
        // Validated at construction; nothing mutable to configure at runtime.
    }

    @Override
    public FlightQueryPage queryOccurrences(FlightQuery query) {
        Map<String, String> params = new LinkedHashMap<>();
        params.put("date", query.localDate());
        params.put("direction", query.direction() == FlightDirection.DEPARTURE
                ? spec.departureToken() : spec.arrivalToken());
        if (query.cursor() != null) {
            params.put("cursor", query.cursor());
        }
        if (query.limit() != null) {
            params.put("limit", String.valueOf(query.limit()));
        }
        String url = spec.baseUrl() + listPath() + queryString(params);
        AirportFlightProvider.HttpResponse response = transport.send(
                new AirportFlightProvider.HttpRequest("GET", url, Map.of(), null));
        throwOnHttpError(response);
        JsonNode root = mapper.readTree(new String(response.body(), StandardCharsets.UTF_8));
        List<NormalisationResult> items = new ArrayList<>();
        JsonNode records = root.isArray() ? root : root.path(recordsKey());
        Instant retrievedAt = Instant.now();
        for (JsonNode record : records) {
            items.add(normaliser.normalise(record, retrievedAt));
        }
        String nextCursor = root.path(nextCursorKey()).asStringOpt().orElse(null);
        return new FlightQueryPage(items, nextCursor, false, normaliser.snapshotType());
    }

    @Override
    public Optional<com.cloudnova.airport.contracts.flight.CanonicalFlightOccurrence> findByProviderFlightId(
            String tenantId, String providerFlightId, FlightDirection direction) {
        String url = spec.baseUrl() + byIdPath() + "/" + urlEncode(providerFlightId);
        AirportFlightProvider.HttpResponse response = transport.send(
                new AirportFlightProvider.HttpRequest("GET", url, Map.of(), null));
        if (response.statusCode() == 404) {
            return Optional.empty();
        }
        throwOnHttpError(response);
        JsonNode root = mapper.readTree(new String(response.body(), StandardCharsets.UTF_8));
        // A single-record endpoint may still answer with an unparseable body;
        // that is "not found", never an NPE.
        return Optional.ofNullable(normaliser.normalise(root, Instant.now()).occurrence());
    }

    private void throwOnHttpError(AirportFlightProvider.HttpResponse response) {
        if (response.statusCode() == 429) {
            Optional<String> retryAfter = response.header("Retry-After");
            java.time.Duration wait = retryAfter
                    .flatMap(v -> parseSeconds(v))
                    .orElse(java.time.Duration.ofSeconds(60));
            throw new AirportFlightProvider.ProviderQuotaException("Provider rate limited", wait);
        }
        if (response.statusCode() >= 500 || response.statusCode() == 0) {
            throw new AirportFlightProvider.ProviderUnavailableException(
                    "Provider returned HTTP " + response.statusCode());
        }
        if (response.statusCode() == 401 || response.statusCode() == 403) {
            throw new AirportFlightProvider.ProviderAuthException(
                    "Provider rejected credentials (HTTP " + response.statusCode() + ")");
        }
        if (response.statusCode() >= 400) {
            throw new AirportFlightProvider.ProviderException(
                    "Unexpected provider response HTTP " + response.statusCode());
        }
    }

    private Optional<java.time.Duration> parseSeconds(String value) {
        try {
            return Optional.of(java.time.Duration.ofSeconds(Long.parseLong(value.trim())));
        } catch (NumberFormatException e) {
            return Optional.empty();
        }
    }

    /** Overridable paths/keys per source layout. */
    protected String listPath() {
        return "/flights";
    }

    protected String byIdPath() {
        return "/flights";
    }

    protected String recordsKey() {
        return "flights";
    }

    protected String nextCursorKey() {
        return "nextCursor";
    }

    private String queryString(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        params.forEach((k, v) -> {
            sb.append(sb.isEmpty() ? '?' : '&');
            sb.append(k).append('=').append(urlEncode(v));
        });
        return sb.toString();
    }

    private String urlEncode(String value) {
        return java.net.URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}
