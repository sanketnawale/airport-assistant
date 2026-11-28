package com.cloudnova.airport.passenger.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "app")
public class AppProperties {

    /** Internal service identity token; must be set per environment. */
    private String internalToken = "";
    /** Base URL of the flight-service internal API. */
    private String flightServiceBaseUrl = "";
    /** Telegram bot token resolved from the environment by the adapter. */
    private String telegramTokenEnvVar = "TELEGRAM_BOT_TOKEN";
    /** Audience required inside JWTs (validated in addition to signature/issuer). */
    private String jwtAudience = "airport-assistant";
    /** Issuer that must match JWT iss; from the external OIDC provider. */
    private String jwtIssuer = "";
    /** JWKS endpoint of the external OIDC provider (or use the issuer). */
    private String jwtJwkSetUri = "";
    /** Tenants listed in the JWT claim used for membership enforcement. */
    private String tenantClaim = "airports";
    /** Passenger-facing Telegram journey configuration. */
    private Telegram telegram = new Telegram();

    /**
     * Trusted bot configuration. Tenant/provider/airport are never taken from
     * passenger input; the chat can only search within this configuration.
     */
    public static class Telegram {
        /** Long polling is opt-in; tests never enable it. */
        private boolean enabled = false;
        /** Non-secret identity of the bot used for the single-consumer lease. */
        private String botKey = "cloudnova-airport-bot";
        private String tenantId = "ams-demo";
        private String providerId = "mock-alpha";
        private String airportIata = "AMS";
        private String airportName = "Amsterdam Airport Schiphol";
        private String timezone = "Europe/Amsterdam";
        /** Prefix for manual-test notifications; empty in real use. */
        private String simulatedLabel = "";
        /** Test/dev override; production uses the Telegram API default. */
        private String apiBaseUrl = "https://api.telegram.org";
        private int pollTimeoutSeconds = 25;
        private long pollIntervalMs = 1000;
        private int leaseSeconds = 60;
        private int deliveryMaxAttempts = 8;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getBotKey() { return botKey; }
        public void setBotKey(String botKey) { this.botKey = botKey; }
        public String getTenantId() { return tenantId; }
        public void setTenantId(String tenantId) { this.tenantId = tenantId; }
        public String getProviderId() { return providerId; }
        public void setProviderId(String providerId) { this.providerId = providerId; }
        public String getAirportIata() { return airportIata; }
        public void setAirportIata(String airportIata) { this.airportIata = airportIata; }
        public String getAirportName() { return airportName; }
        public void setAirportName(String airportName) { this.airportName = airportName; }
        public String getTimezone() { return timezone; }
        public void setTimezone(String timezone) { this.timezone = timezone; }
        public String getSimulatedLabel() { return simulatedLabel; }
        public void setSimulatedLabel(String simulatedLabel) { this.simulatedLabel = simulatedLabel; }
        public String getApiBaseUrl() { return apiBaseUrl; }
        public void setApiBaseUrl(String apiBaseUrl) { this.apiBaseUrl = apiBaseUrl; }
        public int getPollTimeoutSeconds() { return pollTimeoutSeconds; }
        public void setPollTimeoutSeconds(int pollTimeoutSeconds) { this.pollTimeoutSeconds = pollTimeoutSeconds; }
        public long getPollIntervalMs() { return pollIntervalMs; }
        public void setPollIntervalMs(long pollIntervalMs) { this.pollIntervalMs = pollIntervalMs; }
        public int getLeaseSeconds() { return leaseSeconds; }
        public void setLeaseSeconds(int leaseSeconds) { this.leaseSeconds = leaseSeconds; }
        public int getDeliveryMaxAttempts() { return deliveryMaxAttempts; }
        public void setDeliveryMaxAttempts(int deliveryMaxAttempts) { this.deliveryMaxAttempts = deliveryMaxAttempts; }
    }

    /** Voice-note and ticket-photo processing. */
    private Media media = new Media();

    public static class Media {
        private boolean enabled = false;
        private String processingServiceUrl = "http://localhost:8090";
        private String tokenEnvVar = "MEDIA_TOKEN";
        private int connectTimeoutSeconds = 2;
        private int processingTimeoutSeconds = 90;
        private int workerIntervalMs = 1000;
        private int workerLeaseSeconds = 120;
        private int maxAttempts = 3;
        private int retryBackoffSeconds = 10;
        private int maxQueue = 50;
        private int maxPendingPerPassenger = 1;
        private int maxPerPassengerPer10Minutes = 6;
        private long maxDownloadBytes = 10_000_000;
        private int maxAudioSeconds = 60;
        private int maxImageDimension = 6000;
        private long maxImagePixels = 24_000_000;
        private String tempDir = "";
        private int tempRetentionMinutes = 60;
        private int jobRetentionHours = 168;
        private long cleanupIntervalMs = 600_000;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean enabled) { this.enabled = enabled; }
        public String getProcessingServiceUrl() { return processingServiceUrl; }
        public void setProcessingServiceUrl(String processingServiceUrl) { this.processingServiceUrl = processingServiceUrl; }
        public String getTokenEnvVar() { return tokenEnvVar; }
        public void setTokenEnvVar(String tokenEnvVar) { this.tokenEnvVar = tokenEnvVar; }
        public int getConnectTimeoutSeconds() { return connectTimeoutSeconds; }
        public void setConnectTimeoutSeconds(int connectTimeoutSeconds) { this.connectTimeoutSeconds = connectTimeoutSeconds; }
        public int getProcessingTimeoutSeconds() { return processingTimeoutSeconds; }
        public void setProcessingTimeoutSeconds(int processingTimeoutSeconds) { this.processingTimeoutSeconds = processingTimeoutSeconds; }
        public int getWorkerIntervalMs() { return workerIntervalMs; }
        public void setWorkerIntervalMs(int workerIntervalMs) { this.workerIntervalMs = workerIntervalMs; }
        public int getWorkerLeaseSeconds() { return workerLeaseSeconds; }
        public void setWorkerLeaseSeconds(int workerLeaseSeconds) { this.workerLeaseSeconds = workerLeaseSeconds; }
        public int getMaxAttempts() { return maxAttempts; }
        public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
        public int getRetryBackoffSeconds() { return retryBackoffSeconds; }
        public void setRetryBackoffSeconds(int retryBackoffSeconds) { this.retryBackoffSeconds = retryBackoffSeconds; }
        public int getMaxQueue() { return maxQueue; }
        public void setMaxQueue(int maxQueue) { this.maxQueue = maxQueue; }
        public int getMaxPendingPerPassenger() { return maxPendingPerPassenger; }
        public void setMaxPendingPerPassenger(int maxPendingPerPassenger) { this.maxPendingPerPassenger = maxPendingPerPassenger; }
        public int getMaxPerPassengerPer10Minutes() { return maxPerPassengerPer10Minutes; }
        public void setMaxPerPassengerPer10Minutes(int maxPerPassengerPer10Minutes) { this.maxPerPassengerPer10Minutes = maxPerPassengerPer10Minutes; }
        public long getMaxDownloadBytes() { return maxDownloadBytes; }
        public void setMaxDownloadBytes(long maxDownloadBytes) { this.maxDownloadBytes = maxDownloadBytes; }
        public int getMaxAudioSeconds() { return maxAudioSeconds; }
        public void setMaxAudioSeconds(int maxAudioSeconds) { this.maxAudioSeconds = maxAudioSeconds; }
        public int getMaxImageDimension() { return maxImageDimension; }
        public void setMaxImageDimension(int maxImageDimension) { this.maxImageDimension = maxImageDimension; }
        public long getMaxImagePixels() { return maxImagePixels; }
        public void setMaxImagePixels(long maxImagePixels) { this.maxImagePixels = maxImagePixels; }
        public String getTempDir() { return tempDir; }
        public void setTempDir(String tempDir) { this.tempDir = tempDir; }
        public int getTempRetentionMinutes() { return tempRetentionMinutes; }
        public void setTempRetentionMinutes(int tempRetentionMinutes) { this.tempRetentionMinutes = tempRetentionMinutes; }
        public int getJobRetentionHours() { return jobRetentionHours; }
        public void setJobRetentionHours(int jobRetentionHours) { this.jobRetentionHours = jobRetentionHours; }
        public long getCleanupIntervalMs() { return cleanupIntervalMs; }
        public void setCleanupIntervalMs(long cleanupIntervalMs) { this.cleanupIntervalMs = cleanupIntervalMs; }
    }
    public String getInternalToken() { return internalToken; }
    public void setInternalToken(String internalToken) { this.internalToken = internalToken; }
    public String getFlightServiceBaseUrl() { return flightServiceBaseUrl; }
    public void setFlightServiceBaseUrl(String flightServiceBaseUrl) { this.flightServiceBaseUrl = flightServiceBaseUrl; }
    public String getTelegramTokenEnvVar() { return telegramTokenEnvVar; }
    public void setTelegramTokenEnvVar(String telegramTokenEnvVar) { this.telegramTokenEnvVar = telegramTokenEnvVar; }
    public String getJwtAudience() { return jwtAudience; }
    public void setJwtAudience(String jwtAudience) { this.jwtAudience = jwtAudience; }
    public String getJwtIssuer() { return jwtIssuer; }
    public void setJwtIssuer(String jwtIssuer) { this.jwtIssuer = jwtIssuer; }
    public String getJwtJwkSetUri() { return jwtJwkSetUri; }
    public void setJwtJwkSetUri(String jwtJwkSetUri) { this.jwtJwkSetUri = jwtJwkSetUri; }
    public String getTenantClaim() { return tenantClaim; }
    public void setTenantClaim(String tenantClaim) { this.tenantClaim = tenantClaim; }
    public Media getMedia() { return media; }
    public void setMedia(Media media) { this.media = media; }
    public Telegram getTelegram() { return telegram; }
    public void setTelegram(Telegram telegram) { this.telegram = telegram; }
}

