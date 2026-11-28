package com.cloudnova.airport.contracts.platform;

/**
 * Contract for internal service-to-service authentication.
 *
 * <p>Foundation: a per-environment bearer token carried in the
 * {@link #HEADER} header, generated per environment (never a default value
 * in production). Documented upgrade path: OAuth2 client-credentials JWTs
 * from the same external OIDC provider with an {@code internal} audience;
 * see docs/security.md.</p>
 */
public final class InternalAuth {

    private InternalAuth() {
    }

    public static final String HEADER = "X-Internal-Token";

    public static boolean matches(String configured, String supplied) {
        if (configured == null || configured.isBlank() || supplied == null || supplied.isBlank()) {
            return false;
        }
        return java.security.MessageDigest.isEqual(
                configured.getBytes(java.nio.charset.StandardCharsets.UTF_8),
                supplied.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}
