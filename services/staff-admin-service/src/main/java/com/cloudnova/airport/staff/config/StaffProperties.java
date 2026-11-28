package com.cloudnova.airport.staff.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app")
public class StaffProperties {

    /** Audience required inside staff JWTs. */
    private String jwtAudience = "airport-assistant";
    /** Issuer from the external OIDC provider (set per environment). */
    private String jwtIssuer = "";
    /** JWKS endpoint of the external OIDC provider (or use the issuer). */
    private String jwtJwkSetUri = "";
    private String internalToken = "";
    private String flightServiceUrl = "http://localhost:8080";
    private int dashboardFlightLimit = 25;
    private final Oidc oidc = new Oidc();

    public String getJwtAudience() { return jwtAudience; }
    public void setJwtAudience(String jwtAudience) { this.jwtAudience = jwtAudience; }
    public String getJwtIssuer() { return jwtIssuer; }
    public void setJwtIssuer(String jwtIssuer) { this.jwtIssuer = jwtIssuer; }
    public String getJwtJwkSetUri() { return jwtJwkSetUri; }
    public void setJwtJwkSetUri(String jwtJwkSetUri) { this.jwtJwkSetUri = jwtJwkSetUri; }
    public String getInternalToken() { return internalToken; }
    public void setInternalToken(String internalToken) { this.internalToken = internalToken; }
    public String getFlightServiceUrl() { return flightServiceUrl; }
    public void setFlightServiceUrl(String flightServiceUrl) { this.flightServiceUrl = flightServiceUrl; }
    public int getDashboardFlightLimit() { return dashboardFlightLimit; }
    public void setDashboardFlightLimit(int dashboardFlightLimit) { this.dashboardFlightLimit = dashboardFlightLimit; }
    public Oidc getOidc() { return oidc; }

    public static class Oidc {

        private String clientId = "";
        private String clientSecret = "";
        private String issuerUri = "";
        private String authorizationUri = "";
        private String tokenUri = "";
        private String jwkSetUri = "";
        private String userInfoUri = "";

        public boolean isConfigured() {
            return configured(clientId) && configured(clientSecret) && configured(issuerUri)
                    && configured(authorizationUri) && configured(tokenUri) && configured(jwkSetUri);
        }

        private static boolean configured(String value) {
            return value != null && !value.isBlank();
        }

        public String getClientId() { return clientId; }
        public void setClientId(String clientId) { this.clientId = clientId; }
        public String getClientSecret() { return clientSecret; }
        public void setClientSecret(String clientSecret) { this.clientSecret = clientSecret; }
        public String getIssuerUri() { return issuerUri; }
        public void setIssuerUri(String issuerUri) { this.issuerUri = issuerUri; }
        public String getAuthorizationUri() { return authorizationUri; }
        public void setAuthorizationUri(String authorizationUri) { this.authorizationUri = authorizationUri; }
        public String getTokenUri() { return tokenUri; }
        public void setTokenUri(String tokenUri) { this.tokenUri = tokenUri; }
        public String getJwkSetUri() { return jwkSetUri; }
        public void setJwkSetUri(String jwkSetUri) { this.jwkSetUri = jwkSetUri; }
        public String getUserInfoUri() { return userInfoUri; }
        public void setUserInfoUri(String userInfoUri) { this.userInfoUri = userInfoUri; }
    }
}
