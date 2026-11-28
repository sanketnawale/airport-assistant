package com.cloudnova.airport.flight.provider;

import com.cloudnova.airport.contracts.flight.AirportFlightProvider;
import com.cloudnova.airport.contracts.flight.FlightStatus;
import com.cloudnova.airport.contracts.flight.MappingSpec;
import com.cloudnova.airport.flight.config.FlightProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Registry of configured connectors. Configuration is validated eagerly and
 * invalid configuration fails startup (fail fast), including missing
 * Schiphol OAuth credentials.
 */
@Component
public class ProviderRegistry {

    private static final Logger LOG = LoggerFactory.getLogger(ProviderRegistry.class);

    private final Map<String, AirportFlightProvider> providers = new LinkedHashMap<>();

    public ProviderRegistry(FlightProperties properties) {
        properties.getProviders().forEach((key, props) -> {
            if (!props.isEnabled()) {
                LOG.info("Provider '{}' disabled", key);
                return;
            }
            switch (props.getType()) {
                case "configurable-json" -> providers.put(key, buildConfigurableJson(key, props));
                case "schiphol" -> providers.put(SchipholFlightProvider.PROVIDER_ID,
                        buildSchiphol(key, props));
                default -> throw new IllegalStateException(
                        "Unknown provider type '" + props.getType() + "' for '" + key + "'");
            }
        });
    }

    private ConfigurableJsonFlightProvider buildConfigurableJson(String key, FlightProperties.ProviderProperties props) {
        if (props.getTenantId() == null || props.getTenantId().isBlank()) {
            throw new IllegalStateException("Provider '" + key + "' needs a tenantId");
        }
        String airportIata = props.getAliases().get("airportIata");
        if (airportIata == null || !airportIata.matches("[A-Z]{3}")) {
            throw new IllegalStateException("Provider '" + key + "' needs aliases.airportIata (3-letter IATA)");
        }

        MappingSpec.Builder builder = MappingSpec.builder(
                        key.toLowerCase(Locale.ROOT),
                        props.getTenantId(),
                        airportIata,
                        props.getBaseUrl(),
                        props.getTimezone())
                .airportIcao(props.getAliases().get("airportIcao"))
                .directionTokens(props.getDepartureToken(), props.getArrivalToken())
                .partialUpdates(props.isPartialUpdates())
                .trustedHosts(props.getTrustedHosts().toArray(String[]::new));
        // Apply every configured canonical-field -> source-key alias. Without
        // this, the connector silently falls back to default field names and
        // any real feed with its own naming returns nothing.
        props.getAliases().forEach(builder::alias);
        props.getStatuses().forEach((raw, canonical) -> {
            try {
                builder.status(raw, FlightStatus.valueOf(canonical.trim().toUpperCase(Locale.ROOT)));
            } catch (IllegalArgumentException e) {
                throw new IllegalStateException("Unknown canonical status '" + canonical
                        + "' for provider '" + key + "'");
            }
        });
        MappingSpec spec = builder.build();

        // Credential indirection: config names env vars, connectors resolve them
        // themselves at use time. Missing env vars are a startup warning, not a
        // secret leak.
        props.getCredentialEnvVars().forEach((configKey, envVar) -> {
            if (System.getenv(envVar) == null || System.getenv(envVar).isBlank()) {
                LOG.warn("Credential '{}' (env var '{}') is not set for provider '{}'", configKey, envVar, key);
            }
        });

        RestrictedHttpTransport transport = new RestrictedHttpTransport(
                Map.copyOf(props.getHeaders()),
                spec.trustedEndpointHosts(),
                Duration.ofSeconds(10));
        ConfigurableJsonFlightProvider provider = new ConfigurableJsonFlightProvider(spec, transport);
        provider.initialise();
        LOG.info("Provider '{}' registered (configurable-json, tenant '{}')", spec.providerId(), spec.tenantId());
        return provider;
    }

    /**
     * Schiphol uses OAuth 2.0 client credentials. Credential values are read
     * from environment variables named in configuration; a missing value is a
     * startup error naming the variable, never a silent anonymous call.
     */
    private SchipholFlightProvider buildSchiphol(String key, FlightProperties.ProviderProperties props) {
        if (props.getTenantId() == null || props.getTenantId().isBlank()) {
            throw new IllegalStateException("Provider '" + key + "' needs a tenantId");
        }
        String baseUrl = blankToDefault(props.getBaseUrl(), SchipholFlightProvider.DEFAULT_BASE_URL);
        String tokenUrl = blankToDefault(props.getTokenUrl(), SchipholFlightProvider.DEFAULT_TOKEN_URL);
        String audience = blankToDefault(props.getAudience(), SchipholFlightProvider.DEFAULT_AUDIENCE);

        String clientIdEnv = props.getCredentialEnvVars()
                .getOrDefault("clientId", "SCHIPHOL_CLIENT_ID");
        String clientSecretEnv = props.getCredentialEnvVars()
                .getOrDefault("clientSecret", "SCHIPHOL_CLIENT_SECRET");
        String clientId = envValue(clientIdEnv, "Client ID");
        String clientSecret = envValue(clientSecretEnv, "Client Secret");

        Set<String> trustedHosts = props.getTrustedHosts().isEmpty()
                ? Set.of("api.schiphol.nl", "api.auth.schiphol.nl")
                : Set.copyOf(props.getTrustedHosts());
        String apiHost = host(baseUrl, "base-url");
        String authHost = host(tokenUrl, "token-url");
        if (!trustedHosts.contains(apiHost) || !trustedHosts.contains(authHost)) {
            throw new IllegalStateException("Provider '" + key + "' trusted-hosts must contain '"
                    + apiHost + "' and '" + authHost + "'");
        }

        RestrictedHttpTransport transport = new RestrictedHttpTransport(
                Map.of(), trustedHosts, Duration.ofSeconds(10));
        SchipholFlightProvider provider = new SchipholFlightProvider(
                props.getTenantId(), baseUrl, tokenUrl, audience,
                clientId, clientSecret, transport, java.time.Clock.systemUTC());
        provider.initialise();
        LOG.info("Provider 'schiphol' registered (tenant '{}', base '{}')",
                props.getTenantId(), baseUrl);
        return provider;
    }

    private String envValue(String envVar, String label) {
        String value = System.getenv(envVar);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Schiphol connector needs the " + label
                    + " in environment variable '" + envVar + "'");
        }
        return value;
    }

    private String host(String url, String name) {
        try {
            String host = java.net.URI.create(url).getHost();
            if (host == null) {
                throw new IllegalStateException("Schiphol " + name + " is not a valid URL");
            }
            return host;
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("Schiphol " + name + " is not a valid URL");
        }
    }

    private String blankToDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    public Optional<AirportFlightProvider> get(String providerId) {
        return Optional.ofNullable(providers.get(providerId));
    }

    public Set<String> ids() {
        return providers.keySet();
    }
}
