package com.cloudnova.airport.passenger.security;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Locale;

/**
 * Tenant/airport membership enforcement at the service layer. Membership
 * comes from the signed JWT claim configured by the OIDC provider - never
 * from a caller-supplied airportId alone. Staff roles for this service.
 */
public final class TenantAccess {

    private TenantAccess() {
    }

    public static List<String> tenants(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token && token.getToken() instanceof Jwt jwt) {
            Object claim = jwt.getClaims().get("airports");
            if (claim instanceof List<?> list) {
                return list.stream().map(String::valueOf).toList();
            }
        }
        return List.of();
    }

    public static boolean hasRole(Authentication authentication, String role) {
        if (authentication == null) {
            return false;
        }
        return authentication.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equalsIgnoreCase("ROLE_" + role));
    }

    public static void requireTenant(Authentication authentication, String tenantId) {
        if (!tenants(authentication).contains(tenantId)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "No membership for this airport");
        }
    }

    public static void requireRole(Authentication authentication, String role) {
        if (!hasRole(authentication, role)) {
            throw new ResponseStatusException(org.springframework.http.HttpStatus.FORBIDDEN,
                    "Insufficient role");
        }
    }

    public static String subject(Authentication authentication) {
        if (authentication instanceof JwtAuthenticationToken token) {
            return token.getToken().getSubject();
        }
        return "anonymous";
    }

    public static String normalized(String role) {
        return role.trim().toUpperCase(Locale.ROOT);
    }
}
