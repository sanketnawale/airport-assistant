package com.cloudnova.airport.contracts.flight;

import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Validated, data-only mapping configuration for a provider connector.
 *
 * <p>This supports ordinary declarative configuration only: field aliases,
 * raw-status-to-canonical mappings, timezone and endpoint settings.
 * Complex nested formats, XML or streaming protocols need a dedicated
 * connector implementation. No scripts or expressions are executed - the
 * configuration carries data, never code.</p>
 */
public final class MappingSpec {

    private final String providerId;
    private final String tenantId;
    private final String airportIata;
    private final String airportIcao;
    private final String baseUrl;
    private final String timezone;
    private final Map<String, String> fieldAliases;
    private final Map<String, FlightStatus> statusMapping;
    private final boolean partialUpdates;
    private final String departureToken;
    private final String arrivalToken;
    private final Set<String> trustedEndpointHosts;
    private final Map<String, String> credentialsRef; // env var names only, never values

    private MappingSpec(Builder b) {
        this.providerId = b.providerId;
        this.tenantId = b.tenantId;
        this.airportIata = b.airportIata;
        this.airportIcao = b.airportIcao;
        this.baseUrl = b.baseUrl;
        this.timezone = b.timezone;
        this.fieldAliases = Map.copyOf(b.fieldAliases);
        this.statusMapping = Map.copyOf(b.statusMapping);
        this.partialUpdates = b.partialUpdates;
        this.departureToken = b.departureToken;
        this.arrivalToken = b.arrivalToken;
        this.trustedEndpointHosts = Set.copyOf(b.trustedEndpointHosts);
        this.credentialsRef = Map.copyOf(b.credentialsRef);
    }

    public static Builder builder(String providerId, String tenantId, String airportIata,
                                  String baseUrl, String timezone) {
        return new Builder(providerId, tenantId, airportIata, baseUrl, timezone);
    }

    public void validate() {
        if (providerId == null || !providerId.matches("[a-z0-9-]{2,40}")) {
            throw new IllegalArgumentException("providerId must be lowercase slug: " + providerId);
        }
        if (tenantId == null || !tenantId.matches("[a-z0-9-]{2,40}")) {
            throw new IllegalArgumentException("tenantId must be lowercase slug: " + tenantId);
        }
        if (airportIata == null || !airportIata.matches("[A-Z]{3}")) {
            throw new IllegalArgumentException("airportIata must be a 3-letter IATA code");
        }
        if (baseUrl == null || !baseUrl.startsWith("https://") && !baseUrl.startsWith("http://")) {
            throw new IllegalArgumentException("baseUrl must be http(s)");
        }
        ZoneId.of(timezone);
        if (departureToken == null || departureToken.isBlank()
                || arrivalToken == null || arrivalToken.isBlank()
                || departureToken.equalsIgnoreCase(arrivalToken)) {
            throw new IllegalArgumentException("departureToken/arrivalToken must differ and be set");
        }
        if (trustedEndpointHosts.isEmpty()) {
            throw new IllegalArgumentException("trustedEndpointHosts must list at least the provider host");
        }
        String host = uriHost(baseUrl);
        if (!trustedEndpointHosts.contains(host)) {
            throw new IllegalArgumentException("baseUrl host must be inside trustedEndpointHosts");
        }
    }

    public static String uriHost(String url) {
        try {
            return java.net.URI.create(url).getHost();
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("Invalid URL: " + url, e);
        }
    }

    /** Looks up the source payload key for a canonical field alias. */
    public String alias(String canonicalField, String fallback) {
        return fieldAliases.getOrDefault(canonicalField, fallback);
    }

    /** Canonical status for a raw status; null when not mapped (caller records UNKNOWN_STATUS). */
    public FlightStatus mapStatus(String rawStatus) {
        if (rawStatus == null) return null;
        return statusMapping.get(rawStatus.trim().toUpperCase());
    }

    public String providerId() { return providerId; }
    public String tenantId() { return tenantId; }
    public String airportIata() { return airportIata; }
    public String airportIcao() { return airportIcao; }
    public String baseUrl() { return baseUrl; }
    public String timezone() { return timezone; }
    public Map<String, String> fieldAliases() { return fieldAliases; }
    public Map<String, FlightStatus> statusMapping() { return statusMapping; }
    public boolean partialUpdates() { return partialUpdates; }
    public String departureToken() { return departureToken; }
    public String arrivalToken() { return arrivalToken; }
    public Set<String> trustedEndpointHosts() { return trustedEndpointHosts; }
    /** Environment variable names that hold credentials; values never live here. */
    public Map<String, String> credentialsRef() { return credentialsRef; }

    public static final class Builder {
        private final String providerId;
        private final String tenantId;
        private final String airportIata;
        private String airportIcao;
        private final String baseUrl;
        private final String timezone;
        private final Map<String, String> fieldAliases = new LinkedHashMap<>();
        private final Map<String, FlightStatus> statusMapping = new LinkedHashMap<>();
        private boolean partialUpdates;
        private String departureToken = "DEP";
        private String arrivalToken = "ARR";
        private final Set<String> trustedEndpointHosts = new java.util.LinkedHashSet<>();
        private final Map<String, String> credentialsRef = new LinkedHashMap<>();

        private Builder(String providerId, String tenantId, String airportIata,
                        String baseUrl, String timezone) {
            this.providerId = providerId;
            this.tenantId = tenantId;
            this.airportIata = airportIata;
            this.baseUrl = baseUrl;
            this.timezone = timezone;
        }

        public Builder airportIcao(String value) {
            this.airportIcao = value;
            return this;
        }

        public Builder alias(String canonical, String sourceField) {
            fieldAliases.put(canonical, sourceField);
            return this;
        }

        public Builder status(String raw, FlightStatus canonical) {
            statusMapping.put(raw.trim().toUpperCase(), canonical);
            return this;
        }

        public Builder partialUpdates(boolean value) {
            this.partialUpdates = value;
            return this;
        }

        public Builder directionTokens(String departureToken, String arrivalToken) {
            this.departureToken = departureToken;
            this.arrivalToken = arrivalToken;
            return this;
        }

        public Builder trustedHost(String host) {
            trustedEndpointHosts.add(host);
            return this;
        }

        public Builder trustedHosts(String... hosts) {
            for (String host : hosts) {
                trustedEndpointHosts.add(host);
            }
            return this;
        }

        /** Credential indirection only; values must come from the environment/secrets. */
        public Builder credentialRef(String configKey, String envVarName) {
            credentialsRef.put(configKey, envVarName);
            return this;
        }

        public MappingSpec build() {
            MappingSpec spec = new MappingSpec(this);
            spec.validate();
            return spec;
        }
    }
}
