package com.cloudnova.airport.flight.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Flight-service configuration. Secrets are never carried here; credential
 * properties only reference environment variable names resolved at runtime.
 */
@ConfigurationProperties(prefix = "app")
public class FlightProperties {

    /** Internal service-to-service bearer token. Must be set per environment. */
    private String internalToken = "";

    private Tracking tracking = new Tracking();
    private Relay relay = new Relay();
    /** providerId -> provider config */
    private Map<String, ProviderProperties> providers = new LinkedHashMap<>();

    public static class Tracking {
        /** Scheduler wake-up interval, ms. */
        private long schedulerMs = 5_000;
        /** Max jobs claimed per wake-up. */
        private int batchSize = 5;
        /** Lease duration seconds; expired leases can be recovered by replicas. */
        private int leaseSeconds = 120;
        /** Base polling interval per occurrence, seconds. */
        private int pollIntervalSeconds = 60;
        /** Minimum interval the source tolerates (quota awareness), seconds. */
        private int minimumPollIntervalSeconds = 30;
        /** Max backoff seconds after repeated failures. */
        private int maxBackoffSeconds = 900;
        /** Jitter added to backoff, seconds. */
        private int jitterSeconds = 30;
        /** Consider stored data stale when older than this, seconds. */
        private int freshWindowSeconds = 300;

        public long getSchedulerMs() { return schedulerMs; }
        public void setSchedulerMs(long schedulerMs) { this.schedulerMs = schedulerMs; }
        public int getBatchSize() { return batchSize; }
        public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
        public int getLeaseSeconds() { return leaseSeconds; }
        public void setLeaseSeconds(int leaseSeconds) { this.leaseSeconds = leaseSeconds; }
        public int getPollIntervalSeconds() { return pollIntervalSeconds; }
        public void setPollIntervalSeconds(int pollIntervalSeconds) { this.pollIntervalSeconds = pollIntervalSeconds; }
        public int getMinimumPollIntervalSeconds() { return minimumPollIntervalSeconds; }
        public void setMinimumPollIntervalSeconds(int minimumPollIntervalSeconds) { this.minimumPollIntervalSeconds = minimumPollIntervalSeconds; }
        public int getMaxBackoffSeconds() { return maxBackoffSeconds; }
        public void setMaxBackoffSeconds(int maxBackoffSeconds) { this.maxBackoffSeconds = maxBackoffSeconds; }
        public int getJitterSeconds() { return jitterSeconds; }
        public void setJitterSeconds(int jitterSeconds) { this.jitterSeconds = jitterSeconds; }
        public int getFreshWindowSeconds() { return freshWindowSeconds; }
        public void setFreshWindowSeconds(int freshWindowSeconds) { this.freshWindowSeconds = freshWindowSeconds; }
    }

    public static class Relay {
        /**
         * Internal endpoint of the passenger-messaging-service that receives
         * durable flight events. Empty disables relaying; events stay pending.
         */
        private String endpoint = "";
        /** Milliseconds between relay attempts. */
        private long intervalMs = 10_000;

        public String getEndpoint() { return endpoint; }
        public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
        public long getIntervalMs() { return intervalMs; }
        public void setIntervalMs(long intervalMs) { this.intervalMs = intervalMs; }
    }

    public String getInternalToken() { return internalToken; }
    public void setInternalToken(String internalToken) { this.internalToken = internalToken; }
    public Tracking getTracking() { return tracking; }
    public void setTracking(Tracking tracking) { this.tracking = tracking; }
    public Relay getRelay() { return relay; }
    public void setRelay(Relay relay) { this.relay = relay; }
    public Map<String, ProviderProperties> getProviders() { return providers; }
    public void setProviders(Map<String, ProviderProperties> providers) { this.providers = providers; }

    /** Connector configuration for one provider. */
    public static class ProviderProperties {
        private boolean enabled = false;
        /** Implementation key: "configurable-json" (declarative) or "schiphol". */
        private String type = "configurable-json";
        private String tenantId = "";
        private String baseUrl = "";
        /** OAuth2 token endpoint; only used by connectors that authenticate. */
        private String tokenUrl = "";
        /** OAuth2 audience for the token request; connector-specific. */
        private String audience = "";
        /** Airport IANA timezone, e.g. Europe/Amsterdam. */
        private String timezone = "";
        /** Canonical field -> source JSON key. */
        private Map<String, String> aliases = new LinkedHashMap<>();
        /** Raw source status -> canonical status (FlightStatus names). */
        private Map<String, String> statuses = new LinkedHashMap<>();
        /** Source sends partial updates rather than full snapshots. */
        private boolean partialUpdates = false;
        /** Hosts the connector may contact (SSRF guard). */
        private List<String> trustedHosts = List.of();
        /** Static headers for the source, e.g. auth header name. */
        private Map<String, String> headers = new LinkedHashMap<>();
        /**
         * Credential indirection: config key -> environment variable name that
         * holds the secret value. Values are never stored in configuration.
         */
        private Map<String, String> credentialEnvVars = new LinkedHashMap<>();
        /** Direction value tokens: DEPARTURE/ARRIVAL. */
        private String departureToken = "DEP";
        private String arrivalToken = "ARR";

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getType() { return type; }
        public void setType(String type) { this.type = type; }
        public String getTenantId() { return tenantId; }
        public void setTenantId(String tenantId) { this.tenantId = tenantId; }
        public String getBaseUrl() { return baseUrl; }
        public void setBaseUrl(String baseUrl) { this.baseUrl = baseUrl; }
        public String getTokenUrl() { return tokenUrl; }
        public void setTokenUrl(String tokenUrl) { this.tokenUrl = tokenUrl; }
        public String getAudience() { return audience; }
        public void setAudience(String audience) { this.audience = audience; }
        public String getTimezone() { return timezone; }
        public void setTimezone(String timezone) { this.timezone = timezone; }
        public Map<String, String> getAliases() { return aliases; }
        public void setAliases(Map<String, String> aliases) { this.aliases = aliases; }
        public Map<String, String> getStatuses() { return statuses; }
        public void setStatuses(Map<String, String> statuses) { this.statuses = statuses; }
        public boolean isPartialUpdates() { return partialUpdates; }
        public void setPartialUpdates(boolean partialUpdates) { this.partialUpdates = partialUpdates; }
        public List<String> getTrustedHosts() { return trustedHosts; }
        public void setTrustedHosts(List<String> trustedHosts) { this.trustedHosts = trustedHosts; }
        public Map<String, String> getHeaders() { return headers; }
        public void setHeaders(Map<String, String> headers) { this.headers = headers; }
        public Map<String, String> getCredentialEnvVars() { return credentialEnvVars; }
        public void setCredentialEnvVars(Map<String, String> credentialEnvVars) { this.credentialEnvVars = credentialEnvVars; }
        public String getDepartureToken() { return departureToken; }
        public void setDepartureToken(String departureToken) { this.departureToken = departureToken; }
        public String getArrivalToken() { return arrivalToken; }
        public void setArrivalToken(String arrivalToken) { this.arrivalToken = arrivalToken; }
    }
}
