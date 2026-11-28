package com.cloudnova.airport.contracts.platform;

import java.util.Locale;

/**
 * Staff roles. Mapped from the external OIDC provider's claim by every
 * service; never issued locally.
 */
public enum StaffRole {
    VIEWER,
    OPERATIONS,
    MARKETING,
    AIRPORT_ADMIN;

    public static StaffRole fromClaim(String raw) {
        if (raw == null) return null;
        try {
            return StaffRole.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
