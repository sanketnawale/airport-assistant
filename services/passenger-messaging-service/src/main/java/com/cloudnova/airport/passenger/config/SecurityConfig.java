package com.cloudnova.airport.passenger.config;

import com.cloudnova.airport.contracts.platform.InternalAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtDecoders;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Security foundation:
 * - deny by default,
 * - /actuator/health/** narrowly open for probes,
 * - /internal/** requires the internal service identity token,
 * - /api/** requires a validated JWT (signature via the external OIDC
 *   provider's JWKS, issuer, audience, expiry; RS256 pinned where the
 *   decoder is built directly),
 * - everything else denied. There is no public staff registration.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public InternalTokenFilter internalTokenFilter(AppProperties properties) {
        return new InternalTokenFilter(properties.getInternalToken());
    }

    @Bean
    public JwtDecoder jwtDecoder(AppProperties properties) {
        String jwkSetUri = firstNonBlank(properties.getJwtJwkSetUri(), env("JWT_JWK_SET_URI"));
        String issuerUri = firstNonBlank(properties.getJwtIssuer(), env("JWT_ISSUER_URI"));
        if (jwkSetUri.isBlank() && issuerUri.isBlank()) {
            throw new IllegalStateException(
                    "JWT_JWK_SET_URI or JWT_ISSUER_URI must point at the external OIDC provider");
        }

        NimbusJwtDecoder decoder;
        if (jwkSetUri.isBlank()) {
            decoder = JwtDecoders.fromIssuerLocation(issuerUri);
        } else {
            // Pin allowed algorithms: RS256 only.
            decoder = NimbusJwtDecoder.withJwkSetUri(jwkSetUri)
                    .jwsAlgorithm(SignatureAlgorithm.RS256)
                    .build();
        }

        List<OAuth2TokenValidator<Jwt>> validators = new ArrayList<>();
        // Always validate exp/nbf; add issuer validation when configured.
        validators.add(issuerUri.isBlank()
                ? JwtValidators.createDefault()
                : JwtValidators.createDefaultWithIssuer(issuerUri));
        // Audience validation in addition to issuer/expiry validation.
        validators.add(new JwtClaimValidator<List<Object>>("aud",
                aud -> aud != null && aud.stream().map(String::valueOf)
                        .anyMatch(a -> a.equals(properties.getJwtAudience()))));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(validators));
        return decoder;
    }

    private static String env(String name) {
        String value = System.getenv(name);
        return value == null ? "" : value.trim();
    }

    private static String firstNonBlank(String primary, String fallback) {
        return primary != null && !primary.isBlank() ? primary.trim() : fallback;
    }

    @Bean
    public Converter<Jwt, ? extends AbstractAuthenticationToken> jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Object roles = jwt.getClaims().get("roles");
            List<String> roleList = roles instanceof List<?> list
                    ? list.stream().map(String::valueOf).toList() : List.of();
            return roleList.stream()
                    .map(r -> "ROLE_" + r.trim().toUpperCase())
                    .map(AuthorityUtils::createAuthorityList)
                    .flatMap(List::stream)
                    .collect(Collectors.toList());
        });
        return converter;
    }

    @Bean
    public SecurityFilterChain passengerSecurityFilterChain(
            HttpSecurity http,
            InternalTokenFilter internalTokenFilter,
            JwtDecoder decoder,
            Converter<Jwt, ? extends AbstractAuthenticationToken> converter) throws Exception {
        http
                .csrf(csrf -> csrf.disable()) // no browser surface; token-authenticated APIs
                .addFilterBefore(internalTokenFilter, UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/internal/**", "/actuator/**",
                                "/v3/api-docs/**", "/swagger-ui/**").hasRole("INTERNAL")
                        .requestMatchers("/api/**").hasAnyRole("VIEWER", "OPERATIONS", "MARKETING", "AIRPORT_ADMIN")
                        .anyRequest().denyAll())
                .exceptionHandling(ex -> ex.authenticationEntryPoint((request, response, authException) -> {
                    // Internal callers authenticate with a service token, not
                    // OAuth2: answer 403 (not a misleading 401 + Bearer challenge).
                    if (request.getRequestURI().startsWith("/internal/")) {
                        response.sendError(HttpServletResponse.SC_FORBIDDEN);
                    } else {
                        response.setHeader("WWW-Authenticate", "Bearer");
                        response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                    }
                }))
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter)));
        return http.build();
    }

    /**
     * Validates the internal service token and registers ROLE_INTERNAL.
     * Missing/invalid token results in anonymous authentication, which the
     * authorization rules reject.
     */
    static class InternalTokenFilter extends OncePerRequestFilter {

        private final String configuredToken;

        InternalTokenFilter(String configuredToken) {
            this.configuredToken = configuredToken;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request,
                                        HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            String supplied = request.getHeader(InternalAuth.HEADER);
            if (InternalAuth.matches(configuredToken, supplied)) {
                Authentication auth = new AnonymousAuthenticationToken(
                        "internal", "internal-service",
                        AuthorityUtils.createAuthorityList("ROLE_INTERNAL"));
                SecurityContextHolder.getContext().setAuthentication(auth);
                try {
                    chain.doFilter(request, response);
                } finally {
                    SecurityContextHolder.clearContext();
                }
                return;
            }
            if (request.getRequestURI().startsWith("/internal/")) {
                // Internal routes authenticate only via the service token:
                // reject immediately with 403 instead of a Bearer challenge.
                response.sendError(HttpServletResponse.SC_FORBIDDEN);
                return;
            }
            chain.doFilter(request, response);
        }
    }
}
